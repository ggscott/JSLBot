package net.coagulate.JSLBot;

import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class HelperInstallTest {
	static final String SCRIPT="abcdef01-1234-5678-abcd-123456789abc";
	static TaskInventory.Item script(String id,String name,int mask) {
		String zero="00000000-0000-0000-0000-000000000000";
		return new TaskInventory.Item(id,HudReadTest.ROOT,zero,HudReadTest.WEARER,HudReadTest.WEARER,zero,
			mask,mask,0,0,0x80000,false,10,10,0,0,0,name,"",1);
	}
	static class Service extends InventoryHandoffTest.Service {
		final List<TaskInventory.Item> items=new ArrayList<>();
		boolean createReply=true,failCompile,changeSessionOnCreate,running;
		int newMask=0xe000,uploads;
		LLSDMap request;
		byte[] source;
		Service(InventoryHandoffTest.Bot bot,Configuration config) { super(bot,config); }
		@Override public List<TaskInventory.Item> taskList(String selector) { return List.copyOf(items); }
		@Override protected void send(Regional region,Message message) {
			if (message instanceof RezScript) {
				sent.add(message);
				if (createReply) { items.add(script(SCRIPT,"JSLPrimCapture",newMask)); }
				if (changeSessionOnCreate) { client.session=LLUUID.random(); }
			} else if (message instanceof GetScriptRunning query) {
				sent.add(message);
				ScriptRunningReply reply=new ScriptRunningReply();
				reply.bscript.vobjectid=query.bscript.vobjectid; reply.bscript.vitemid=query.bscript.vitemid;
				reply.bscript.vrunning=PrimPackets.bool(running);
				scriptRunningReplyUDPImmediate(new UDPEvent(client,region,reply,"ScriptRunningReply"));
			} else { super.send(region,message); }
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap request,byte[] source) throws IOException {
			uploads++; this.request=request; this.source=source.clone();
			if (failCompile) { throw new IOException("Script compilation failed: syntax error"); }
			running=true;
			LLSDMap result=new LLSDMap(); result.put("state",new LLSDString("complete")); result.put("compiled",new LLSDBoolean(true));
			return result;
		}
	}
	static Service fixture() throws Exception {
		var fixture=InventoryHandoffTest.fixture();
		Service service=new Service(fixture.bot(),HudReadTest.config());
		service.root(HudReadTest.ROOT,42,38,HudReadTest.WEARER,InventoryHandoffTest.ITEM);
		return service;
	}
	@Test void previewConfirmationOwnershipAndExistingHelperPreventCreationOrUpload() throws Exception {
		Service service=fixture();
		assertTrue(service.installHelper(HudReadTest.ROOT,false,false).startsWith("Preview"));
		assertThrows(IllegalArgumentException.class,()->service.installHelper(HudReadTest.ROOT,true,false));
		service.root(HudReadTest.ROOT,42,38,HudReadTest.OWNER,null);
		assertThrows(IllegalArgumentException.class,()->service.installHelper(HudReadTest.ROOT,true,true));
		service.root(HudReadTest.ROOT,42,38,HudReadTest.WEARER,InventoryHandoffTest.ITEM);
		service.items.add(script(SCRIPT,"JSLPrimCapture",0x8000));
		assertThrows(IllegalArgumentException.class,()->service.installHelper(HudReadTest.ROOT,true,true));
		assertEquals(0,service.uploads);
		assertFalse(service.sent.stream().anyMatch(m->m instanceof RezScript));
	}
	@Test void installCreatesStoppedDefaultTaskScriptThenUploadsSourceByAssignedItemId() throws Exception {
		Service service=fixture();
		TaskInventory.Item restricted=script("11111111-2222-3333-4444-555555555555","Restricted existing script",0x8000);
		service.items.add(restricted);
		String result=service.installHelper(HudReadTest.ROOT,true,true);
		assertTrue(result.contains("task script item="+SCRIPT));
		assertTrue(service.items.contains(restricted)); assertEquals(2,service.items.size());
		RezScript packet=(RezScript)service.sent.stream().filter(m->m instanceof RezScript).findFirst().orElseThrow();
		assertEquals(42,packet.bupdateblock.vobjectlocalid.value); assertEquals(0,packet.bupdateblock.venabled.value);
		assertEquals(new LLUUID(),packet.binventoryblock.vitemid);
		assertEquals(new LLUUID(),packet.binventoryblock.vtransactionid);
		assertEquals(new LLUUID(HudReadTest.ROOT),packet.binventoryblock.vfolderid);
		assertEquals(new LLUUID(HudReadTest.WEARER),packet.binventoryblock.vcreatorid);
		assertEquals(new LLUUID(HudReadTest.WEARER),packet.binventoryblock.vownerid);
		assertEquals(10,packet.binventoryblock.vtype.value); assertEquals(10,packet.binventoryblock.vinvtype.value);
		assertEquals(0x7fffffff,packet.binventoryblock.vownermask.value);
		ByteBuffer wire=ByteBuffer.allocate(packet.size()); packet.writeBytes(wire);
		assertEquals(packet.size(),wire.position());
		assertEquals(1,service.uploads);
		assertEquals(new LLUUID(HudReadTest.ROOT),((LLSDUUID)service.request.get("task_id")).toLLUUID());
		assertEquals(new LLUUID(SCRIPT),((LLSDUUID)service.request.get("item_id")).toLLUUID());
		assertEquals("mono",service.request.get("target").toString());
		assertTrue(((LLSDBoolean)service.request.get("is_script_running")).get());
		String source=new String(service.source,StandardCharsets.UTF_8);
		assertTrue(source.contains("key BOT = \""+HudReadTest.WEARER+"\";"));
		assertTrue(source.contains("key OWNER = \""+HudReadTest.WEARER+"\";"));
		assertTrue(service.sent.stream().anyMatch(m->m instanceof GetScriptRunning));
		assertEquals(0,service.client.inventory.queries);
	}
	@Test void incompleteCreationCompileFailureAndSessionDriftNeverRetryOrRemoveItems() throws Exception {
		for (int mode=0;mode<3;mode++) {
			Service service=fixture();
			service.createReply=mode!=0; service.failCompile=mode==1; service.changeSessionOnCreate=mode==2;
			String error=assertThrows(IOException.class,()->service.installHelper(HudReadTest.ROOT,true,true)).getMessage();
			assertTrue(error.contains("No automatic removal/retry"));
			assertEquals(1,service.sent.stream().filter(m->m instanceof RezScript).count());
			assertFalse(service.sent.stream().anyMatch(m->m instanceof RemoveTaskInventory));
			assertFalse(service.running);
			if (mode==1) {
				assertTrue(error.contains("created task item="+SCRIPT)); assertEquals(1,service.items.size());
				assertThrows(IllegalArgumentException.class,()->service.installHelper(HudReadTest.ROOT,true,true));
				assertEquals(1,service.uploads);
			} else { assertEquals(0,service.uploads); }
		}
	}
	@Test void newTaskScriptWithoutModifyPermissionIsNotUploaded() throws Exception {
		Service service=fixture(); service.newMask=0x8000;
		assertTrue(assertThrows(IOException.class,()->service.installHelper(HudReadTest.ROOT,true,true)).getMessage().contains("Modify permission"));
		assertEquals(0,service.uploads); assertFalse(service.running);
		assertEquals(1,service.items.size());
	}
}
