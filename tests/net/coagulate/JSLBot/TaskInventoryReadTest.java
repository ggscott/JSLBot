package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.TaskInventory;
import org.junit.jupiter.api.Test;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntConsumer;
import static org.junit.jupiter.api.Assertions.*;

class TaskInventoryReadTest {
	static final String ITEM="66666666-6666-6666-6666-666666666666";
	static final String INVENTORY="""
		inv_item 0
		{
			item_id %s
			parent_id %s
			asset_id 00000000-0000-0000-0000-000000000000
			creator_id %s
			owner_id %s
			group_id 00000000-0000-0000-0000-000000000000
			base_mask 0008a000
			owner_mask 0008a000
			group_mask 00000000
			everyone_mask 00000000
			next_owner_mask 00080000
			type lsltext
			inv_type lsltext
			flags 00000000
			sale_type not
			sale_price 0
			name Runtime|
			desc saved|
			creation_date 123
		}
		""".formatted(ITEM,HudReadTest.ROOT,HudReadTest.WEARER,HudReadTest.WEARER);
	static class Service extends HudReadTest.TestPrims {
		int headers,drops,xfers;
		IntConsumer headerReplies;
		Runnable xferReply;
		String inventory=INVENTORY;
		boolean rejectXfer;
		Service(HudReadTest.OfflineBot bot,Configuration config) { super(bot,config); owner=HudReadTest.WEARER; }
		Map<?,?> state(String name) {
			try { var field=Prims.class.getDeclaredField(name); field.setAccessible(true); return (Map<?,?>)field.get(this); }
			catch (ReflectiveOperationException e) { throw new AssertionError(e); }
		}
		void reply(String uuid,Regional region,String filename,int serial) {
			var message=new ReplyTaskInventory(); message.binventorydata.vtaskid=new LLUUID(uuid);
			message.binventorydata.vfilename=new Variable1(filename); message.binventorydata.vserial=new S16();
			message.binventorydata.vserial.value=(short)serial;
			replyTaskInventoryUDPImmediate(new UDPEvent(client,region,message,"ReplyTaskInventory"));
		}
		@Override protected void send(Regional region,Message message) {
			if (message instanceof RequestTaskInventory request) {
				sent.add(message); headers++;
				assertEquals(42,request.binventorydata.vlocalid.value);
				assertEquals(new LLUUID(HudReadTest.WEARER),request.bagentdata.vagentid);
				assertEquals(new LLUUID("44444444-4444-4444-4444-444444444444"),request.bagentdata.vsessionid);
				assertEquals(1,state("taskRequests").size());
				if (headerReplies!=null) { headerReplies.accept(headers); }
				else if (headers>drops) { reply(HudReadTest.ROOT,region,"inventory.txt",10); }
			} else if (message instanceof RequestXfer xfer) {
				sent.add(message); xfers++;
				assertEquals("inventory.txt",net.coagulate.JSLBot.Prims.PrimTracking.string(xfer.bxferid.vfilename.value));
				assertEquals(4,xfer.bxferid.vfilepath.value); assertEquals(1,xfer.bxferid.vdeleteoncompletion.value);
				if (xferReply!=null) { xferReply.run(); }
				Object download=state("downloads").get(xfer.bxferid.vid.value);
				assertNotNull(download,"The exact requested xfer ID is registered before sending");
				try {
					var accessor=download.getClass().getDeclaredMethod("transfer"); accessor.setAccessible(true);
					var transfer=(TaskInventory.Transfer)accessor.invoke(download);
					if (rejectXfer) { transfer.abort("Synthetic simulator rejection"); }
					else {
						byte[] text=inventory.getBytes(StandardCharsets.UTF_8);
						byte[] frame=ByteBuffer.allocate(text.length+4).order(ByteOrder.LITTLE_ENDIAN).putInt(text.length).put(text).array();
						transfer.accept(0x80000000,frame);
					}
				} catch (ReflectiveOperationException e) { throw new AssertionError(e); }
			} else {
				assertTrue(message instanceof RequestMultipleObjects||message instanceof ObjectSelect||message instanceof ObjectDeselect,
					"Read must not send mutations: "+message.getClass().getSimpleName());
				super.send(region,message);
			}
		}
		void clean() { assertTrue(state("taskRequests").isEmpty()); assertTrue(state("downloads").isEmpty()); }
	}
	Service fixture() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); config.put("refreshTimeoutMillis","60");
		var bot=new HudReadTest.OfflineBot(config);
		var avatar=bot.region.getObject(7); avatar.fullid=new LLUUID(HudReadTest.WEARER); avatar.agent=true;
		var service=new Service(bot,config); service.update(); return service;
	}
	@Test void droppedHeaderIsRetriedForExactTargetAndDownloadsOnlyOneBoundInventory() {
		var service=fixture(); service.drops=1;
		var items=service.taskList(HudReadTest.ROOT);
		assertEquals(1,items.size()); assertEquals(ITEM,items.get(0).id()); assertEquals("Runtime",items.get(0).name());
		assertEquals(565248,items.get(0).ownerMask()); assertEquals(2,service.headers); assertEquals(1,service.xfers);
		service.clean();
		service.drops=0; assertEquals(1,service.taskList(HudReadTest.ROOT).size()); service.clean();
		assertEquals(3,service.headers);
	}
	@Test void persistentLossFailsWithExactTargetAndTwoRetriesAndAllowsSubsequentFreshRead() {
		var service=fixture(); service.drops=Integer.MAX_VALUE;
		assertTimeoutPreemptively(Duration.ofSeconds(2),()->{
			String error=assertThrows(IllegalStateException.class,()->service.taskList(HudReadTest.ROOT)).getMessage();
			assertTrue(error.contains("Task inventory reply timed out"));
			assertTrue(error.contains(HudReadTest.ROOT+" local:42")); assertTrue(error.contains("retries: 2"));
		});
		assertEquals(3,service.headers); assertEquals(0,service.xfers); service.clean();
		service.drops=0; assertEquals(1,service.taskList(HudReadTest.ROOT).size()); service.clean();
	}
	@Test void wrongTaskAndWrongRegionEmptyRepliesCannotSatisfyThePendingRequest() {
		var service=fixture(); Regional other=new Circuit(service.client,"127.0.0.1",0,2L,null).regional();
		service.headerReplies=round->{
			if (round==1) {
				service.reply(HudReadTest.OWNER,service.client.region,"",10);
				service.reply(HudReadTest.ROOT,other,"",10);
			} else { service.reply(HudReadTest.ROOT,service.client.region,"inventory.txt",10); }
		};
		assertEquals(1,service.taskList(HudReadTest.ROOT).size()); assertEquals(2,service.headers); service.clean();
	}
	@Test void sessionRegionUuidOrLocalIdentityChangeFailsBeforeAnyRetryOrDownload() {
		for (int kind=0;kind<4;kind++) {
			var service=fixture(); Regional original=service.client.region; final int change=kind;
			service.headerReplies=round->{
				switch (change) {
					case 0->service.client.session=LLUUID.random();
					case 1->service.client.region=new Circuit(service.client,"127.0.0.1",0,2L,null).regional();
					case 2->original.getObject(42).fullid=new LLUUID(HudReadTest.OWNER);
					case 3->original.getObject(42).id.value=43;
					default->throw new AssertionError();
				}
				service.reply(HudReadTest.ROOT,original,"",10);
			};
			String error=assertThrows(IllegalStateException.class,()->service.taskList(HudReadTest.ROOT)).getMessage();
			assertTrue(error.contains(kind<2?"Connection changed":"target identity changed"));
			assertEquals(1,service.headers); assertEquals(0,service.xfers); service.clean();
		}
	}
	@Test void concurrentSameTargetReadCannotReplaceTheOriginalPendingRequest() {
		var service=fixture();
		service.headerReplies=round->{
			assertTrue(assertThrows(IllegalStateException.class,()->service.taskList(HudReadTest.ROOT)).getMessage().contains("already active"));
			assertEquals(1,service.state("taskRequests").size());
			service.reply(HudReadTest.ROOT,service.client.region,"inventory.txt",10);
		};
		assertEquals(1,service.taskList(HudReadTest.ROOT).size()); assertEquals(1,service.headers); service.clean();
	}
	@Test void exactDuplicateHeadersKeepOneXferAndConflictingNamesSerialsOrEmptyHeadersFailClosed() {
		for (int kind=0;kind<4;kind++) {
			var service=fixture(); final int conflict=kind;
			service.headerReplies=round->{
				service.reply(HudReadTest.ROOT,service.client.region,"inventory.txt",10);
				service.reply(HudReadTest.ROOT,service.client.region,conflict==1?"other.txt":conflict==3?"":"inventory.txt",conflict==2?11:10);
			};
			if (kind==0) { assertEquals(1,service.taskList(HudReadTest.ROOT).size()); assertEquals(1,service.xfers); }
			else {
				String error=assertThrows(IllegalStateException.class,()->service.taskList(HudReadTest.ROOT)).getMessage();
				assertTrue(error.contains("Conflicting task inventory headers")); assertTrue(error.contains(HudReadTest.ROOT+" local:42"));
				assertEquals(0,service.xfers);
			}
			assertEquals(1,service.headers); service.clean();
		}
	}
	@Test void explicitMatchedEmptyHeaderStillRepresentsEmptyInventoryNotMissingHeader() {
		var service=fixture(); service.headerReplies=round->service.reply(HudReadTest.ROOT,service.client.region,"",10);
		assertEquals(List.of(),service.taskList(HudReadTest.ROOT)); assertEquals(1,service.headers); assertEquals(0,service.xfers); service.clean();
	}
	@Test void malformedMatchedHeaderFailsInsteadOfReturningEmptyInventory() {
		var service=fixture(); service.headerReplies=round->{
			var message=new ReplyTaskInventory(); message.binventorydata.vtaskid=new LLUUID(HudReadTest.ROOT);
			message.binventorydata.vfilename.value=null;
			service.replyTaskInventoryUDPImmediate(new UDPEvent(service.client,service.client.region,message,"ReplyTaskInventory"));
		};
		assertTrue(assertThrows(IllegalStateException.class,()->service.taskList(HudReadTest.ROOT)).getMessage().contains("Invalid task inventory header"));
		assertEquals(1,service.headers); assertEquals(0,service.xfers); service.clean();
	}
	@Test void transferAbortAndInvalidPayloadRemainFailuresWithoutRestartingHeaderOrXfer() {
		for (int kind=0;kind<3;kind++) {
			var service=fixture(); service.rejectXfer=kind==0; service.inventory=kind==2?"":"not inventory";
			if (kind==0) { assertThrows(IllegalStateException.class,()->service.taskList(HudReadTest.ROOT)); }
			else { assertThrows(IllegalArgumentException.class,()->service.taskList(HudReadTest.ROOT)); }
			assertEquals(1,service.headers); assertEquals(1,service.xfers); service.clean();
		}
	}
	@Test void conflictingHeaderDuringDownloadCannotRebindFilenameOrReturnParsedInventory() {
		var service=fixture(); service.xferReply=()->service.reply(HudReadTest.ROOT,service.client.region,"other.txt",10);
		assertTrue(assertThrows(IllegalStateException.class,()->service.taskList(HudReadTest.ROOT)).getMessage().contains("Conflicting task inventory headers"));
		assertEquals(1,service.headers); assertEquals(1,service.xfers); service.clean();
	}
	@Test void sessionChangeDuringDownloadStillRejectsOtherwiseValidInventory() {
		var service=fixture(); service.xferReply=()->service.client.session=LLUUID.random();
		assertTrue(assertThrows(IllegalStateException.class,()->service.taskList(HudReadTest.ROOT)).getMessage().contains("Connection changed"));
		assertEquals(1,service.headers); assertEquals(1,service.xfers); service.clean();
	}
	@Test void lateHeaderDuringRateLimitWaitAvoidsAnUnnecessaryRetry() throws Exception {
		var service=fixture(); var scheduler=Executors.newSingleThreadScheduledExecutor();
		try {
			service.headerReplies=round->{
				try {
					var field=Prims.class.getDeclaredField("nextSend"); field.setAccessible(true);
					field.setLong(service,System.nanoTime()+150_000_000L);
				} catch (ReflectiveOperationException e) { throw new AssertionError(e); }
				scheduler.schedule(()->service.reply(HudReadTest.ROOT,service.client.region,"inventory.txt",10),50,TimeUnit.MILLISECONDS);
			};
			assertEquals(1,service.taskList(HudReadTest.ROOT).size()); assertEquals(1,service.headers); service.clean();
		} finally { scheduler.shutdownNow(); assertTrue(scheduler.awaitTermination(2,TimeUnit.SECONDS)); }
	}
}
