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
		final Map<Integer,Float> rotations=new HashMap<>();
		final Map<Integer,byte[]> extras=new HashMap<>();
		final Map<Integer,byte[]> textures=new HashMap<>();
		final Set<Integer> foreignOwned=new HashSet<>();
		final Map<String,List<TaskInventory.Item>> childItems=new HashMap<>();
		int rootReads,childReads,probes,bindingReads,rootSelects,childSelects,readPackets,stateReads;
		boolean reordered,driftDuringUpload,serialDuringUpload,startSiblingDuringUpload;
		boolean extrasDuringUpload,terseDuringUpload;
		int terseX=32767,terseW=65535;
		float tersePosition;
		Layout.Rotation observedTerse;
		Runnable afterColdBindings,afterRevalidationBindings;
		int updateFlags;
		boolean whiteEmptyText;
		boolean properties=true;
		Service(InventoryHandoffTest.Bot bot,Configuration config) { super(bot,config); }
		void update(int local) {
			var data=new ObjectUpdate_bObjectData();
			data.vid=new U32(local); data.vfullid=new LLUUID(uuid(local)); data.vpcode=new U8(9);
			data.vparentid=new U32(local==42?0:42); data.vownerid=new LLUUID(foreignOwned.contains(local)?HudReadTest.OWNER:HudReadTest.WEARER);
			data.vcrc=new U32(crcs.getOrDefault(local,1000+local)); data.vscale=new LLVector3(1,1,1);
			data.vupdateflags=new U32(updateFlags);
			if (whiteEmptyText) { Arrays.fill(data.vtextcolor.values,0,3,(byte)255); }
			var transform=java.nio.ByteBuffer.allocate(60).order(java.nio.ByteOrder.LITTLE_ENDIAN);
			transform.putFloat(positions.getOrDefault(local,0f)); transform.position(36);
			transform.putFloat(rotations.getOrDefault(local,0f)); data.vobjectdata.value=transform.array();
			if (extras.containsKey(local)) { data.vextraparams.value=extras.get(local); }
			if (textures.containsKey(local)) { data.vtextureentry.value=textures.get(local); }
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
			if (bindingReads==1&&afterColdBindings!=null) { afterColdBindings.run(); }
			if (bindingReads==2&&afterRevalidationBindings!=null) { afterRevalidationBindings.run(); }
			return result;
		}
		@Override public List<TaskInventory.Item> taskList(String selector) {
			if (selector.equalsIgnoreCase(ROOT)) { rootReads++; return List.copyOf(items); }
			childReads++; return childItems.getOrDefault(selector,List.of());
		}
		@Override public boolean scriptRunning(String prim,String item) { stateReads++; return super.scriptRunning(prim,item); }
		void terse() {
			var data=new ImprovedTerseObjectUpdate_bObjectData();
			data.vdata.value=java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
				.putInt(42).put((byte)0).put((byte)0).putFloat(tersePosition).putFloat(0).putFloat(0).put(new byte[12])
				.putShort((short)terseX).putShort((short)32767).putShort((short)32767).putShort((short)terseW)
				.put(new byte[6]).array();
			var packet=new ImprovedTerseObjectUpdate(); packet.bobjectdata=List.of(data);
			objects().improvedTerseObjectUpdateUDPImmediate(new UDPEvent(client,client.region,packet,"ImprovedTerseObjectUpdate"));
			observedTerse=client.region.getObject(42).primState.rotation();
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap body,byte[] source) throws IOException {
			var result=super.uploadTaskScript(region,body,source);
			if (terseDuringUpload) { terse(); }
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
					data.vobjectid=new LLUUID(uuid(local)); data.vownerid=new LLUUID(foreignOwned.contains(local)?HudReadTest.OWNER:HudReadTest.WEARER);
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
	@Test void identityTerseQuantizationDuringCompileDoesNotTriggerFingerprintDrift() throws Exception {
		var service=fixture(); service.terseDuringUpload=true;
		var result=service.compile();
		double component=-1.0/65535.0,norm=Math.sqrt(1+3*component*component);
		assertEquals(component/norm,service.observedTerse.x(),1e-15);
		assertEquals(component/norm,service.observedTerse.y(),1e-15);
		assertEquals(component/norm,service.observedTerse.z(),1e-15);
		assertEquals(1/norm,service.observedTerse.w(),1e-15);
		assertEquals(1,service.uploads);
		assertEquals("compiled-stopped-exact-item-verified",result.get("phase").getAsString());
		assertFalse(result.getAsJsonObject("performance").getAsJsonObject("requests").has("fingerprintEscalations"));
		var before=fixture(); before.afterColdBindings=before::terse;
		var beforeResult=before.compile();
		assertEquals(1,before.uploads);
		assertFalse(beforeResult.getAsJsonObject("performance").getAsJsonObject("requests").has("fingerprintEscalations"));
		var rotated=fixture(); rotated.rotations.put(42,.5f); rotated.update(42);
		rotated.terseDuringUpload=true; rotated.terseX=(int)Math.floor((1.5/2)*65535);
		rotated.terseW=(int)Math.floor(((Math.sqrt(.75)+1)/2)*65535);
		var rotatedResult=rotated.compile(); assertEquals(1,rotated.uploads);
		assertFalse(rotatedResult.getAsJsonObject("performance").getAsJsonObject("requests").has("fingerprintEscalations"));
	}
	@Test void realRotationAndOtherFieldDriftStillEscalateWithNumericEvidence() throws Exception {
		for (int scenario=0;scenario<3;scenario++) {
			var service=fixture(); service.terseDuringUpload=true;
			if (scenario==0) { service.terseX=32772; }
			if (scenario==1) { service.terseW=0; }
			if (scenario==2) { service.tersePosition=.00001f; }
			var error=assertThrows(IOException.class,service::compile); var recovery=StoppedScriptUploadTest.recovery(error);
			assertEquals("fingerprint-readback",recovery.phase()); assertEquals(1,service.uploads);
			var performance=Layout.JSON.toJsonTree(recovery.performance()).getAsJsonObject();
			String escalation=performance.getAsJsonArray("escalations").get(0).getAsString();
			assertTrue(escalation.contains(scenario==2?"state.position":"state.rotation"),escalation);
			assertTrue(escalation.contains("before=")); assertTrue(escalation.contains("observed="));
			if (scenario!=2) { assertTrue(escalation.contains(Double.toString(service.observedTerse.x()))); }
			assertFalse(escalation.contains(StoppedScriptUploadTest.SOURCE));
		}
		var full=fixture(); full.afterColdBindings=()->{ full.rotations.put(42,.00001f); full.update(42); };
		var failure=assertThrows(IOException.class,full::compile);
		assertEquals(0,full.uploads);
		assertTrue(StoppedScriptUploadTest.recovery(failure).errorMessage().contains("rotation before="));
	}
	@Test void failedUploadDiscardsFingerprintAndNextOperationPerformsFreshDeepRegistration() throws Exception {
		var service=fixture(); service.terseDuringUpload=true; service.terseX=32772;
		assertThrows(IOException.class,service::compile); assertEquals(1,service.uploads);
		service.terseDuringUpload=false; service.resetCounters();
		var result=service.compile(); assertEquals(2,service.uploads);
		var requests=result.getAsJsonObject("performance").getAsJsonObject("requests");
		assertEquals(1,requests.get("deepScopeReads").getAsInt()); assertFalse(requests.has("fullCaptures"));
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
				String error=assertThrows(IOException.class,service::compile).getMessage();
				assertTrue(error.contains("Extra parameters differ after deep read"),error);
				assertEquals(1,service.uploads,"No upload on changed raw dependencies");
				assertEquals(81,service.childReads,"A changed fingerprint escalates to deep scope");
			}
		}
	}
	@Test void anUnobservedExtraParameterBlockCannotAuthorizeCachedSuccess() throws Exception {
		var service=fixture(); service.compile(); service.resetCounters();
		service.client.region.getObject(43).extraParams=null;
		assertThrows(IOException.class,service::compile);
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
	@Test void coldTokenDriftCanRevalidateIdenticalScopeWithoutAMeasuredGeometryBaseline() throws Exception {
		var service=fixture(); service.association=ExperienceTest.EXP;
		service.afterColdBindings=()->{ service.crcs.put(43,99); service.update(43); };
		var result=service.compile();
		assertEquals(1,service.uploads); assertTrue(result.get("experienceVerified").getAsBoolean());
		assertEquals(2,result.getAsJsonObject("performance").getAsJsonObject("requests").get("deepScopeReads").getAsInt());
		assertEquals(1,result.getAsJsonObject("performance").getAsJsonObject("requests").get("coldFingerprintRevalidations").getAsInt());
		assertFalse(result.getAsJsonObject("performance").getAsJsonObject("requests").has("fullCaptures"));
	}
	@Test void readOnlySelectionFlagsAndInvisibleTextStyleDoNotInvalidateColdFingerprints() throws Exception {
		var service=fixture(); service.extras.put(43,extra(0x20,1));
		service.afterColdBindings=()->{
			service.updateFlags=2; service.whiteEmptyText=true;
			for (int local=42;local<124;local++) { service.update(local); }
		};
		var result=service.compile();
		assertEquals(1,service.uploads);
		assertEquals(1,result.getAsJsonObject("performance").getAsJsonObject("requests").get("deepScopeReads").getAsInt());
	}
	@Test void coldRegistrationRevalidationPreservesPropertiesInventoryTopologyAndExactScriptScope() throws Exception {
		for (int scenario=0;scenario<9;scenario++) {
			var service=fixture(); final int change=scenario;
			service.afterColdBindings=()->{
				service.crcs.put(43,99); service.update(43);
				switch (change) {
					case 0 -> { service.positions.put(43,1f); service.update(43); }
					case 1 -> { service.extras.put(43,extra(0x20,1)); service.update(43); }
					case 2 -> service.reordered=true;
					case 3 -> {
						var old=service.items.get(0);
						service.items.set(0,StoppedScriptUploadTest.item(old.id(),old.name(),InventoryHandoffTest.OFFER));
					}
					case 4 -> {
						var old=service.items.get(0);
						service.childItems.put(uuid(43),List.of(new TaskInventory.Item(
							InventoryHandoffTest.OFFER,uuid(43),old.asset(),old.creator(),old.owner(),old.group(),
							old.baseMask(),old.ownerMask(),old.groupMask(),old.everyoneMask(),old.nextOwnerMask(),false,
							0,0,0,0,0,"synthetic texture","synthetic-private-description",1)));
					}
					case 5 -> { service.updateFlags=1; service.update(43); }
					case 6 -> service.association=ExperienceTest.EXP;
					case 7 -> { service.foreignOwned.add(43); service.update(43); }
					case 8 -> { service.textures.put(43,new byte[]{1,2,3}); service.update(43); }
					default -> throw new AssertionError();
				}
			};
			var error=assertThrows(IOException.class,service::compile,"scenario "+scenario);
			var recovery=StoppedScriptUploadTest.recovery(error);
			assertEquals(0,service.uploads,"No source sent in scenario "+scenario);
			assertNotNull(recovery.errorMessage()); assertNotNull(recovery.performance());
			assertFalse(error.getMessage().contains(StoppedScriptUploadTest.SOURCE));
			assertFalse(error.getMessage().contains("synthetic-private-description"));
		}
	}
	@Test void coldRevalidationIsBoundedAndAlsoGuardsTheLastPrewriteBoundary() throws Exception {
		var unsettled=fixture();
		unsettled.afterColdBindings=()->{ unsettled.crcs.put(43,99); unsettled.update(43); };
		unsettled.afterRevalidationBindings=()->{ unsettled.crcs.put(43,100); unsettled.update(43); };
		var error=assertThrows(IOException.class,unsettled::compile);
		assertTrue(StoppedScriptUploadTest.recovery(error).errorMessage().contains("did not settle"));
		assertEquals(0,unsettled.uploads); assertEquals(162,unsettled.childReads);
		var lastBoundary=fixture();
		lastBoundary.metadataHook=()->{
			if (lastBoundary.metadataReads==2) { lastBoundary.crcs.put(43,99); lastBoundary.update(43); }
		};
		var result=lastBoundary.compile(); assertEquals(1,lastBoundary.uploads);
		assertEquals(1,result.getAsJsonObject("performance").getAsJsonObject("requests").get("coldFingerprintRevalidations").getAsInt());
		var changedExperience=fixture();
		changedExperience.metadataHook=()->{
			if (changedExperience.metadataReads==2) { changedExperience.crcs.put(43,99); changedExperience.update(43); }
		};
		changedExperience.afterRevalidationBindings=()->changedExperience.association=ExperienceTest.EXP;
		error=assertThrows(IOException.class,changedExperience::compile);
		assertEquals(0,changedExperience.uploads);
		assertTrue(StoppedScriptUploadTest.recovery(error).errorMessage().contains("Experience association changed during cold revalidation"));
	}
	@Test void coldRevalidationMayResolveAnEmptyExtraParamsEncodingButNotNonemptyPayloadChanges() throws Exception {
		for (boolean empty:new boolean[]{true,false}) {
			var service=fixture();
			if (!empty) { service.extras.put(43,extra(0x20,1)); }
			service.afterColdBindings=()->{
				service.extras.put(43,empty?new byte[]{0}:extra(0x20,2)); service.update(43);
			};
			if (empty) {
				var result=service.compile(); assertEquals(1,service.uploads);
				assertEquals(1,result.getAsJsonObject("performance").getAsJsonObject("requests").get("coldFingerprintRevalidations").getAsInt());
			} else {
				var error=assertThrows(IOException.class,service::compile); assertEquals(0,service.uploads);
				assertTrue(StoppedScriptUploadTest.recovery(error).errorMessage().contains("persistent property/ExtraParams drift"));
			}
		}
	}
}
