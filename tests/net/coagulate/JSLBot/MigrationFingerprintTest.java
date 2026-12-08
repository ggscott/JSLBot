package net.coagulate.JSLBot;

import net.coagulate.JSLBot.LLSD.LLSDMap;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MigrationFingerprintTest {
	static final String ROOT=StoppedScriptUploadTest.ROOT,ITEM=StoppedScriptUploadTest.ITEM;
	static String uuid(int local) { return local==42?ROOT:String.format("abcd1234-0000-0000-0000-%012d",local); }
	static byte[] extra(int type,int value) {
		return java.nio.ByteBuffer.allocate(23).order(java.nio.ByteOrder.LITTLE_ENDIAN)
			.put((byte)1).putShort((short)type).putInt(16).putInt(value).array();
	}
	static class Service extends StoppedScriptUploadTest.Service {
		final Map<Integer,Integer> crcs=new HashMap<>();
		final Map<Integer,Short> serials=new HashMap<>();
		final Map<Integer,Float> positions=new HashMap<>();
		final Map<Integer,byte[]> extras=new HashMap<>();
		int rootReads,childReads,probes,bindingReads,rootSelects,childSelects,readPackets,stateReads;
		boolean reordered,driftDuringUpload,serialDuringUpload,startSiblingDuringUpload;
		boolean extrasDuringUpload;
		boolean properties=true;
		Service(InventoryHandoffTest.Bot bot,Configuration config) { super(bot,config); }
		void update(int local) {
			var data=new ObjectUpdate_bObjectData();
			data.vid=new U32(local); data.vfullid=new LLUUID(uuid(local)); data.vpcode=new U8(9);
			data.vparentid=new U32(local==42?0:42); data.vownerid=new LLUUID(HudReadTest.WEARER);
			data.vcrc=new U32(crcs.getOrDefault(local,1000+local)); data.vscale=new LLVector3(1,1,1);
			data.vobjectdata.value=java.nio.ByteBuffer.allocate(60).order(java.nio.ByteOrder.LITTLE_ENDIAN)
				.putFloat(positions.getOrDefault(local,0f)).array();
			if (extras.containsKey(local)) { data.vextraparams.value=extras.get(local); }
			client.region.getObject(local).requested=true;
			var reply=new ObjectUpdate(); reply.bobjectdata=List.of(data);
			objects().objectUpdateUDPImmediate(new UDPEvent(client,client.region,reply,"ObjectUpdate"));
		}
		@Override public Capture.Meta probeHelper(String root) { probes++; return new Capture.Meta(ROOT,HudReadTest.WEARER,0,82); }
		@Override protected List<WarmEdits.Binding> migrationBindings(String root) {
			bindingReads++;
			var result=new ArrayList<WarmEdits.Binding>();
			for (int local=42;local<124;local++) { result.add(new WarmEdits.Binding(uuid(local),6)); }
			if (reordered) { Collections.swap(result,1,2); }
			return result;
		}
		@Override public List<TaskInventory.Item> taskList(String selector) {
			if (selector.equalsIgnoreCase(ROOT)) { rootReads++; return List.copyOf(items); }
			childReads++; return List.of();
		}
		@Override public boolean scriptRunning(String prim,String item) { stateReads++; return super.scriptRunning(prim,item); }
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap body,byte[] source) throws IOException {
			var result=super.uploadTaskScript(region,body,source);
			if (driftDuringUpload) { positions.put(43,1f); update(43); }
			if (serialDuringUpload) { serials.put(43,(short)11); }
			if (extrasDuringUpload) { extras.put(43,extra(0x20,2)); update(43); }
			if (startSiblingDuringUpload) { otherRunning=true; }
			return result;
		}
		@Override protected void send(Regional region,Message packet) {
			if (packet instanceof RequestMultipleObjects request) {
				sent.add(packet); readPackets++;
				for (var data:request.bobjectdata) { update(data.vid.value); }
			} else if (packet instanceof ObjectSelect select) {
				sent.add(packet); readPackets++;
				if (!properties) { return; }
				var reply=new ObjectProperties(); reply.bobjectdata=new ArrayList<>();
				for (var selected:select.bobjectdata) {
					int local=selected.vobjectlocalid.value;
					if (local==42) { rootSelects++; } else { childSelects++; }
					var data=new ObjectProperties_bObjectData();
					data.vobjectid=new LLUUID(uuid(local)); data.vownerid=new LLUUID(HudReadTest.WEARER);
					data.vownermask=new U32(0xe000); data.vinventoryserial.value=serials.getOrDefault(local,(short)10);
					reply.bobjectdata.add(data);
				}
				objects().objectPropertiesUDPImmediate(new UDPEvent(client,region,reply,"ObjectProperties"));
			} else if (packet instanceof ObjectDeselect) { sent.add(packet); readPackets++; }
			else { super.send(region,packet); }
		}
		com.google.gson.JsonObject compile() throws Exception {
			return Layout.JSON.fromJson(uploadStoppedScript(ROOT,ROOT,ITEM,StoppedScriptUploadTest.SOURCE,true,true),
				com.google.gson.JsonObject.class);
		}
		void resetCounters() { rootReads=childReads=probes=bindingReads=rootSelects=childSelects=readPackets=stateReads=0; sent.clear(); }
	}
	Service fixture() throws Exception {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); config.put("refreshTimeoutMillis","50");
		var service=new Service(new InventoryHandoffTest.Bot(config),config);
		for (int local=42;local<124;local++) { service.update(local); }
		service.items.add(StoppedScriptUploadTest.item(ITEM,"LSHUD_State",ROOT));
		service.items.add(StoppedScriptUploadTest.item(InventoryHandoffTest.FOLDER,"JSLPrimCapture",ROOT));
		for (int index=0;index<20;index++) {
			service.items.add(StoppedScriptUploadTest.item(String.format("fedc1234-0000-0000-0000-%012d",index),"Runtime"+index,ROOT));
		}
		return service;
	}
	@Test void warmEightyTwoPrimRecompileHasNoChildInventoriesOrFullCaptureAndBatchesTheBoundaryReads() throws Exception {
		var service=fixture(); var original=List.copyOf(service.items.subList(1,service.items.size()));
		var first=service.compile(); assertEquals(81,service.childReads);
		service.resetCounters(); var result=service.compile();
		assertEquals(0,service.childReads); assertEquals(0,service.probes,"Warm path does not deep-walk task inventory");
		assertEquals(162,service.childSelects,"Fresh compact boundary properties cover CRC's undocumented gaps");
		assertEquals(2,service.bindingReads,"Link order/face counts checked without full face captures");
		assertTrue(service.readPackets<60,"82 individual paced selections must not return: "+service.readPackets);
		assertTrue(service.stateReads<60,"Only operation boundaries query all 22 scripts; no repeated all-script walks");
		System.out.printf("Synthetic warm 82-prim/22-script recompile: %d prim-read packets, %d script-state reads, %d root inventories, %d child inventories%n",
			service.readPackets,service.stateReads,service.rootReads,service.childReads);
		assertEquals(original,service.items.subList(1,service.items.size()));
		var fingerprint=result.getAsJsonObject("fingerprint");
		assertEquals(82,fingerprint.getAsJsonObject("prims").size());
		assertNotEquals(first.getAsJsonObject("fingerprint").get("buildRevision"),fingerprint.get("buildRevision"));
		assertEquals(first.getAsJsonObject("fingerprint").get("buildRevision"),fingerprint.get("parentRevision"));
		assertEquals(1,fingerprint.get("schemaVersion").getAsInt());
		assertEquals(2,result.getAsJsonObject("performance").getAsJsonObject("requests").get("fingerprintBoundaryReads").getAsInt());
		assertFalse(result.getAsJsonObject("performance").getAsJsonObject("requests").has("deepScopeReads"));
		assertTrue(service.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset||p instanceof ScriptDialogReply));
		assertFalse(result.toString().contains(StoppedScriptUploadTest.SOURCE));
	}
	@Test void changedOrUnknownCrcReorderedLinksAndUnreportedPositionDriftFailBeforeCompile() throws Exception {
		for (int scenario=0;scenario<7;scenario++) {
			var service=fixture(); service.compile(); int uploads=service.uploads;
			if (scenario==0) { service.crcs.put(43,99); service.update(43); }
			if (scenario==1) { service.client.region.getObject(43).crcKnown=false; }
			if (scenario==2) { service.reordered=true; }
			if (scenario==3) { service.positions.put(43,1f); }
			if (scenario==4) { service.serials.put(43,(short)11); }
			if (scenario==5) { service.serials.put(42,(short)11); }
			if (scenario==6) { service.client.region.getObject(43).updateOwner=new LLUUID(HudReadTest.OWNER); }
			assertThrows(Exception.class,service::compile,"scenario "+scenario);
			assertEquals(uploads,service.uploads,"No mutation on a stale base");
			assertTrue(service.childReads>81,"Anomaly performs deep scope revalidation, never cached success");
		}
	}
	@Test void finalGeometryOrInventoryDriftReportsOneUncertainUploadAndDiscardsWarmCache() throws Exception {
		for (int scenario=0;scenario<3;scenario++) {
			var service=fixture(); service.compile();
			service.driftDuringUpload=scenario==0; service.serialDuringUpload=scenario==1; service.extrasDuringUpload=scenario==2;
			var failure=assertThrows(IOException.class,service::compile);
			assertTrue(failure.getMessage().contains("fingerprint-readback"));
			assertEquals(2,service.uploads,"No automatic retransmission after uncertainty");
			assertFalse(failure.getMessage().contains(StoppedScriptUploadTest.SOURCE));
		}
	}
	@Test void lostRepliesRunningSiblingAndLoginChangeCannotAuthorizeWarmSuccess() throws Exception {
		var service=fixture(); service.compile(); int uploads=service.uploads;
		service.properties=false;
		assertThrows(Exception.class,service::compile); assertEquals(uploads,service.uploads);
		service=fixture(); service.items.set(2,StoppedScriptUploadTest.item(InventoryHandoffTest.OFFER,"HUD",ROOT));
		service.compile(); service.otherRunning=true;
		assertThrows(Exception.class,service::compile); assertEquals(1,service.uploads);
		service=fixture(); service.compile(); service.client.session=LLUUID.random();
		assertThrows(Exception.class,service::compile); assertEquals(1,service.uploads);
		service=fixture(); service.compile(); service.stateReply=false;
		assertThrows(Exception.class,service::compile); assertEquals(1,service.uploads);
	}
	@Test void anUnchangedSiblingStartingDuringCompileIsReportedAsAnUncertainScopeBarrierViolation() throws Exception {
		var service=fixture(); service.items.set(2,StoppedScriptUploadTest.item(InventoryHandoffTest.OFFER,"HUD",ROOT));
		service.compile(); service.startSiblingDuringUpload=true;
		String error=assertThrows(IOException.class,service::compile).getMessage();
		var recovery=Layout.JSON.fromJson(error.substring(error.indexOf("Recovery=")+9),
			net.coagulate.JSLBot.Handlers.Prims.StoppedUploadRecovery.class);
		assertTrue(recovery.runningState().contains("RUNNING - scope startup barrier violated"));
		assertTrue(recovery.runningState().contains("offending="));
		assertEquals(2,service.uploads);
		assertTrue(service.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset));
	}
	@Test void sourceDriftAndAnUnrelatedNewRootItemCannotBeAcceptedAsOurOwnChanges() throws Exception {
		for (boolean source:new boolean[]{true,false}) {
			var service=fixture(); service.compile();
			if (source) { service.items.set(0,StoppedScriptUploadTest.item(ITEM,"LSHUD_State",UUID.randomUUID().toString())); }
			else {
				var i=service.items.get(0);
				service.items.add(new TaskInventory.Item(UUID.randomUUID().toString(),i.parent(),i.asset(),i.creator(),i.owner(),i.group(),
					i.baseMask(),i.ownerMask(),i.groupMask(),i.everyoneMask(),i.nextOwnerMask(),i.groupOwned(),0,0,
					i.flags(),i.saleType(),i.salePrice(),"Unrelated texture","",i.creationDate()));
			}
			assertThrows(Exception.class,service::compile); assertEquals(1,service.uploads);
		}
	}
	@Test void unchangedLightAndUnknownExtraParametersKeepEightyTwoPrimCompilesWarm() throws Exception {
		for (int type:new int[]{0x20,0xf123}) {
			var service=fixture(); byte[] raw=extra(type,1); service.extras.put(43,raw);
			var first=service.compile();
			assertEquals(81,service.childReads); assertEquals(1,service.probes);
			assertEquals(1,first.getAsJsonObject("performance").getAsJsonObject("requests").get("deepScopeReads").getAsInt());
			service.resetCounters(); var result=service.compile();
			assertEquals(0,service.childReads); assertEquals(0,service.probes);
			var tag=result.getAsJsonObject("fingerprint");
			assertEquals("warm-observed-not-cold-trusted",tag.get("status").getAsString());
			var params=tag.getAsJsonObject("prims").getAsJsonObject(uuid(43)).getAsJsonObject("extraParams");
			assertEquals(ScriptMigration.hash(raw),params.get("sha256").getAsString());
			assertEquals(type,params.getAsJsonArray("types").get(0).getAsInt());
			var requests=result.getAsJsonObject("performance").getAsJsonObject("requests");
			assertFalse(requests.has("deepScopeReads")); assertFalse(requests.has("fullCaptures"));
			assertTrue(result.getAsJsonObject("performance").getAsJsonArray("escalations").isEmpty());
			assertFalse(service.client.region.getObject(43).noExtraParams,"Geometry edit/rez guards are not relaxed");
		}
	}
	@Test void extraPayloadTypeLengthAdditionAndRemovalChangesEscalateWithoutTrustingTheSameCrcOrSerial() throws Exception {
		for (int local:new int[]{42,43}) {
			for (int scenario=0;scenario<5;scenario++) {
				var service=fixture(); byte[] raw=extra(0x20,1);
				if (scenario!=4) { service.extras.put(local,raw); }
				service.compile(); service.resetCounters();
				byte[] changed=extra(scenario==1?0xf123:0x20,scenario==0?2:1);
				if (scenario==2) {
					changed=Arrays.copyOf(changed,changed.length+1);
					java.nio.ByteBuffer.wrap(changed).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(3,17);
				}
				if (scenario==3) { changed=new byte[]{0}; }
				service.extras.put(local,changed);
				if (scenario!=2) { service.update(local); }
				String error=assertThrows(IllegalStateException.class,service::compile).getMessage();
				assertTrue(error.contains("Extra parameters differ after deep read"),error);
				assertEquals(1,service.uploads,"No upload on changed raw dependencies");
				assertEquals(81,service.childReads,"A changed fingerprint escalates to deep scope");
			}
		}
	}
	@Test void anUnobservedExtraParameterBlockCannotAuthorizeCachedSuccess() throws Exception {
		var service=fixture(); service.compile(); service.resetCounters();
		service.client.region.getObject(43).extraParams=null;
		assertThrows(IllegalStateException.class,service::compile);
		assertEquals(1,service.uploads); assertEquals(81,service.childReads);
	}
	@Test void cachedCrcMismatchInvalidatesKnownGeometryUntilACompleteUpdateArrives() throws Exception {
		var service=fixture(); var object=service.client.region.getObject(43);
		var requests=new ArrayList<RequestMultipleObjects>();
		var handler=new net.coagulate.JSLBot.Handlers.Objects(service.client,HudReadTest.config()) {
			@Override protected void requestCachedUpdates(Regional region,RequestMultipleObjects request) { requests.add(request); }
		};
		assertTrue(object.crcKnown); assertEquals(1043,object.crc);
		var data=new ObjectUpdateCached_bObjectData(); data.vid=new U32(43); data.vcrc=new U32(99);
		var packet=new ObjectUpdateCached(); packet.bobjectdata=List.of(data);
		handler.objectUpdateCachedUDPImmediate(new UDPEvent(service.client,service.client.region,packet,"ObjectUpdateCached"));
		assertEquals(1,requests.size()); assertEquals(43,requests.get(0).bobjectdata.get(0).vid.value);
		assertFalse(object.crcKnown,"An old decoded object cannot satisfy the new cache token");
		service.crcs.put(43,99); service.update(43);
		assertTrue(object.crcKnown); assertEquals(99,object.crc);
		handler.objectUpdateCachedUDPImmediate(new UDPEvent(service.client,service.client.region,packet,"ObjectUpdateCached"));
		assertEquals(1,requests.size(),"Matching complete cache tokens do not cause repeated update requests");
	}
}
