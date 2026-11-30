package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Supplier;
import static org.junit.jupiter.api.Assertions.*;

class BulkInventoryReadTest {
	static String uuid(int local) { return local==42?HudReadTest.ROOT:String.format("abcdefab-0000-0000-0000-%012d",local); }
	static class Service extends TaskInventoryReadTest.Service {
		final Map<Integer,Short> serials=new HashMap<>();
		final Map<Integer,String> contents=new HashMap<>();
		final Set<Integer> unknown=new HashSet<>();
		int updates,selects,stateQueries;
		boolean loseState,headerMismatch;
		Service(HudReadTest.OfflineBot bot,Configuration config) { super(bot,config); }
		<T> T operation(Supplier<T> action) { return operationReads(action); }
		<T> T batch(Layout.Snapshot snapshot,Supplier<T> action) { return batchedReads(snapshot,false,action); }
		void mutableRoot() {
			try {
				var field=Prims.class.getDeclaredField("readOperation"); field.setAccessible(true);
				Object operation=((ThreadLocal<?>)field.get(this)).get();
				var root=operation.getClass().getDeclaredField("mutableInventoryRoot"); root.setAccessible(true);
				root.set(operation,HudReadTest.ROOT);
			} catch (ReflectiveOperationException e) { throw new AssertionError(e); }
		}
		<T> T forcedBatch(Layout.Snapshot snapshot,Supplier<T> action) {
			try {
				var field=Prims.class.getDeclaredField("readOperation"); field.setAccessible(true);
				Object operation=((ThreadLocal<?>)field.get(this)).get();
				var force=operation.getClass().getDeclaredField("forceInventory"); force.setAccessible(true);
				force.setBoolean(operation,true);
				try { return batch(snapshot,action); }
				finally { force.setBoolean(operation,false); }
			} catch (ReflectiveOperationException e) { throw new AssertionError(e); }
		}
		void update(int local) {
			var d=new ObjectUpdate_bObjectData();
			d.vid=new U32(local); d.vfullid=new LLUUID(uuid(local)); d.vpcode=new U8(9);
			d.vparentid=new U32(local==42?0:42); d.vownerid=new LLUUID(HudReadTest.WEARER);
			d.vscale=new LLVector3(1,1,1); d.vobjectdata.value=new byte[60];
			client.region.getObject(local).requested=true;
			var packet=new ObjectUpdate(); packet.bobjectdata=List.of(d);
			((net.coagulate.JSLBot.Handlers.Objects)client.getHandler("Objects")).objectUpdateUDPImmediate(
				new UDPEvent(client,client.region,packet,"ObjectUpdate"));
		}
		@Override protected void send(Regional region,Message message) {
			sent.add(message);
			if (message instanceof RequestMultipleObjects request) {
				updates++;
				for (var d:request.bobjectdata) { update(d.vid.value); }
			} else if (message instanceof ObjectSelect select) {
				selects++;
				if (!properties) { return; }
				var packet=new ObjectProperties(); packet.bobjectdata=new ArrayList<>();
				for (var selected:select.bobjectdata) {
					int local=selected.vobjectlocalid.value;
					var d=new ObjectProperties_bObjectData(); d.vobjectid=new LLUUID(uuid(local));
					d.vownerid=new LLUUID(HudReadTest.WEARER); d.vownermask=new U32(581632);
					if (unknown.contains(local)) { d.vinventoryserial=null; }
					else { d.vinventoryserial.value=serials.getOrDefault(local,(short)10); }
					packet.bobjectdata.add(d);
				}
				((net.coagulate.JSLBot.Handlers.Objects)client.getHandler("Objects")).objectPropertiesUDPImmediate(
					new UDPEvent(client,region,packet,"ObjectProperties"));
			} else if (message instanceof RequestTaskInventory request) {
				headers++;
				int local=request.binventorydata.vlocalid.value;
				reply(uuid(local),region,"inventory-"+local+".txt",serials.getOrDefault(local,(short)10)+(headerMismatch?1:0));
			} else if (message instanceof RequestXfer request) {
				xfers++;
				String filename=PrimTracking.string(request.bxferid.vfilename.value);
				int local=Integer.parseInt(filename.substring(10,filename.length()-4));
				String text=contents.getOrDefault(local,TaskInventoryReadTest.INVENTORY.replace(HudReadTest.ROOT,uuid(local)));
				byte[] data=text.getBytes(StandardCharsets.UTF_8);
				try {
					Object download=state("downloads").get(request.bxferid.vid.value);
					var accessor=download.getClass().getDeclaredMethod("transfer"); accessor.setAccessible(true);
					((TaskInventory.Transfer)accessor.invoke(download)).accept(0x80000000,
						ByteBuffer.allocate(data.length+4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.length).put(data).array());
				} catch (ReflectiveOperationException e) { throw new AssertionError(e); }
			} else if (message instanceof GetScriptRunning request) {
				stateQueries++;
				if (!loseState) {
					var reply=new ScriptRunningReply(); reply.bscript.vobjectid=request.bscript.vobjectid;
					reply.bscript.vitemid=request.bscript.vitemid; reply.bscript.vrunning=new BOOL();
					scriptRunningReplyUDPImmediate(new UDPEvent(client,region,reply,"ScriptRunningReply"));
				}
			} else { assertInstanceOf(ObjectDeselect.class,message,"Read batches cannot mutate or start scripts"); }
		}
	}
	Service fixture() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); config.put("refreshTimeoutMillis","60");
		return new Service(new HudReadTest.OfflineBot(config),config);
	}
	Layout.Snapshot scene(Service service,int count) {
		List<Layout.Prim> prims=new ArrayList<>();
		for (int i=0;i<count;i++) {
			int local=42+i; service.update(local);
			prims.add(new Layout.Prim(i+1,uuid(local),local,"","",new Layout.Vec(0,0,0),
				new Layout.Rotation(0,0,0,1),new Layout.Vec(1,1,1),PrimPackets.boxShape(),6,
				new TextureEntry(new byte[47]).faces(6),new Layout.Text("",new Layout.Vec(1,1,1),1),null,""));
		}
		return new Layout.Snapshot(1,HudReadTest.ROOT,null,0,service.client.region.handle(),"stopped",1,count,prims);
	}
	void inventories(Service service,Layout.Snapshot snapshot) {
		for (Layout.Prim p:snapshot.prims()) { service.taskList(p.uuid()); }
	}
	@Test void eightyPrimAdditionReusesOnlyMatchingFreshInventoryVersionsAndNeverCachesRunningState() {
		Service legacy=fixture(); var oldScene=scene(legacy,80);
		for (int walk=0;walk<7;walk++) {
			inventories(legacy,oldScene);
			for (int i=0;i<22;i++) { assertFalse(legacy.scriptRunning(HudReadTest.ROOT,TaskInventoryReadTest.ITEM)); }
		}
		assertEquals(560,legacy.headers); assertEquals(560,legacy.xfers);
		assertEquals(154,legacy.stateQueries); assertEquals(714,legacy.updates); assertEquals(714,legacy.selects);
		legacy.clean();
		Service service=fixture(); var scene=scene(service,80);
		service.operation(()->{
			service.batch(scene,()->{ inventories(service,scene); return null; });
			assertEquals(80,service.headers); assertEquals(80,service.xfers);
			service.updates=0; service.selects=0;
			service.batch(scene,()->{
				inventories(service,scene);
				for (int i=0;i<44;i++) { assertFalse(service.scriptRunning(HudReadTest.ROOT,TaskInventoryReadTest.ITEM)); }
				return null;
			});
			assertEquals(80,service.headers,"No per-addition header downloads for 80 unchanged prims; legacy seven walks sent 560");
			assertEquals(80,service.xfers); assertEquals(80,service.updates); assertEquals(80,service.selects);
			assertEquals(44,service.stateQueries,"Both state gates send every query; no cached stopped success");
			service.serials.put(51,(short)11);
			service.batch(scene,()->{ inventories(service,scene); return null; });
			assertEquals(81,service.headers,"Only the changed inventory is downloaded"); assertEquals(81,service.xfers);
			service.forcedBatch(scene,()->{ inventories(service,scene); return null; });
			assertEquals(161,service.headers,"Final verification downloads all 80 inventories even when versions match");
			assertEquals(161,service.xfers);
			return null;
		});
		service.clean();
		service.taskList(HudReadTest.ROOT);
		assertEquals(162,service.headers,"Public commands stay fresh and operation cache is discarded");
	}
	@Test void missingOrDifferentHeaderSerialNeverAuthorizesReuseAndFailedFreshReadNeverFallsBack() {
		Service service=fixture(); var scene=scene(service,1);
		service.operation(()->{
			service.batch(scene,()->{ inventories(service,scene); return null; });
			service.unknown.add(42);
			service.batch(scene,()->{ inventories(service,scene); return null; });
			service.batch(scene,()->{ inventories(service,scene); return null; });
			assertEquals(3,service.headers);
			service.unknown.clear(); service.headerMismatch=true;
			service.batch(scene,()->{ inventories(service,scene); return null; });
			service.batch(scene,()->{ inventories(service,scene); return null; });
			assertEquals(5,service.headers,"A header newer than ObjectProperties cannot be cached");
			service.properties=false;
			assertThrows(IllegalStateException.class,()->service.batch(scene,()->{ inventories(service,scene); return null; }));
			assertEquals(5,service.headers,"Lost freshness cannot fall back to old inventory");
			return null;
		});
		service.clean();
	}
	@Test void changingMigrationRootAlwaysDownloadsAndCannotHidePermissionDriftBehindAnUnchangedSerial() {
		Service service=fixture(); var scene=scene(service,2);
		String privateItem=TaskInventoryReadTest.INVENTORY.replace("0008a000","0000e000");
		service.contents.put(42,privateItem);
		service.operation(()->{
			service.mutableRoot();
			service.batch(scene,()->{
				inventories(service,scene);
				ScriptMigration.requirePrivateItem(service.taskList(HudReadTest.ROOT).get(0),HudReadTest.WEARER);
				return null;
			});
			assertEquals(3,service.headers);
			service.contents.put(42,privateItem.replace("group_mask 00000000","group_mask 00008000"));
			service.batch(scene,()->{
				inventories(service,scene);
				assertThrows(IllegalStateException.class,()->
					ScriptMigration.requirePrivateItem(service.taskList(HudReadTest.ROOT).get(0),HudReadTest.WEARER));
				return null;
			});
			assertEquals(5,service.headers,"Root read twice again; unchanged child reused; source is never sent by these reads");
			return null;
		});
		service.clean();
	}
	@Test void sessionAndIdentityDriftAndLostScriptStateCannotUsePreviousSuccessfulReads() {
		for (int kind=0;kind<3;kind++) {
			Service service=fixture(); var scene=scene(service,1); final int drift=kind;
			service.operation(()->{
				service.batch(scene,()->{
					inventories(service,scene); assertFalse(service.scriptRunning(HudReadTest.ROOT,TaskInventoryReadTest.ITEM));
					if (drift==0) { service.client.session=LLUUID.random(); }
					if (drift==1) { service.client.region.getObject(42).id.value=43; }
					service.loseState=drift==2;
					assertThrows(IllegalStateException.class,()->service.scriptRunning(HudReadTest.ROOT,TaskInventoryReadTest.ITEM));
					return null;
				});
				return null;
			});
			service.clean();
		}
	}
}
