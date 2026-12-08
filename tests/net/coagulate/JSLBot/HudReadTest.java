package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.CnC;
import net.coagulate.JSLBot.Handlers.ObjectData;
import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.Layout;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class HudReadTest {
	static final String ROOT="ABCDEFAB-1111-1111-1111-111111111111";
	static final String WEARER="ABCDEFCD-2222-2222-2222-222222222222";
	static final String OWNER="33333333-3333-3333-3333-333333333333";
	static Configuration config() {
		Map<String,String> values=new HashMap<>(Map.of("handlers","CnC,Objects,Prims","firstname","Offline",
			"lastname","ReadTest","CnC.authoriser","DenyAll","refreshTimeoutMillis","25","helperTimeoutMillis","25",
			"discoveryTimeoutMillis","500","Prims.discoveryTimeoutMillis","500"));
		return new Configuration() {
			public String get(String key) { return values.get(key); }
			public void put(String key,String value) { values.put(key,value); }
			public Set<String> get() { return Set.copyOf(values.keySet()); }
			public String dump() { return ""; }
			public boolean persistent() { return false; }
		};
	}
	static class OfflineBot extends JSLBot {
		Regional region;
		LLUUID session=new LLUUID("44444444-4444-4444-4444-444444444444");
		Runnable testRun;
		OfflineBot(Configuration config) {
			super(config);
			// Construct only: connect(), start() and login() are never called on this circuit.
			region=new Circuit(this,"127.0.0.1",0,1L,null).regional();
		}
		@Override public Regional getRegional() { return region; }
		@Override public LLUUID getUUID() { return new LLUUID(WEARER); }
		@Override public LLUUID getSession() { return session; }
		@Override public void run() { testRun.run(); }
	}
	static class TestPrims extends Prims {
		final OfflineBot client;
		final List<Message> sent=Collections.synchronizedList(new ArrayList<>());
		boolean geometry=true,properties=true;
		boolean familyReply,helperReply;
		String owner=OWNER;
		String label="LSCS";
		int selections,denyAtSelection=Integer.MAX_VALUE;
		String creator="55555555-5555-5555-5555-555555555555";
		TestPrims(OfflineBot bot,Configuration config) { super(bot,config); client=bot; }
		@Override protected void send(Regional region,Message message) {
			sent.add(message);
			if (message instanceof RequestMultipleObjects&&geometry) { update(); }
			if (message instanceof ObjectSelect&&properties) {
				selections++;
				ObjectProperties reply=new ObjectProperties();
				var data=new ObjectProperties_bObjectData();
				data.vobjectid=new LLUUID(ROOT); data.vownerid=new LLUUID(owner);
				data.vcreatorid=new LLUUID(creator);
				data.vownermask=new U32(selections>=denyAtSelection?0:581632);
				data.vname=new Variable1(label); data.vdescription=new Variable1("current HUD");
				reply.bobjectdata=List.of(data);
				((net.coagulate.JSLBot.Handlers.Objects)client.getHandler("Objects")).objectPropertiesUDPImmediate(
					new UDPEvent(client,region,reply,"ObjectProperties"));
			}
			if (message instanceof ObjectSelect&&familyReply) {
				ObjectPropertiesFamily reply=new ObjectPropertiesFamily();
				reply.bobjectdata.vobjectid=new LLUUID(ROOT); reply.bobjectdata.vownerid=new LLUUID(owner);
				reply.bobjectdata.vname=new Variable1("LSCS");
				((net.coagulate.JSLBot.Handlers.Objects)client.getHandler("Objects")).objectPropertiesFamilyUDPImmediate(
					new UDPEvent(client,region,reply,"ObjectPropertiesFamily"));
			}
			if (message instanceof ScriptDialogReply request&&helperReply) {
				String token=net.coagulate.JSLBot.Prims.PrimTracking.string(request.bdata.vbuttonlabel.value).split("\\|")[1];
				var state=region.getObject(42).primState;
				List<Layout.Face> faces=new ArrayList<>();
				for (int face=0;face<6;face++) {
					faces.add(new Layout.Face(face,ROOT.toLowerCase(Locale.ROOT),new Layout.Vec(1,1,1),1.0,0.0,false,1.0,1.0,0.0,0.0,0.0));
				}
				var probe=new net.coagulate.JSLBot.Prims.Capture.Probe(1,ROOT.toLowerCase(Locale.ROOT),label,"current HUD",
					state.position(),state.rotation(),state.scale(),6,faces,state.text());
				helperMessage("JSLPRIM|"+token+"|meta|"+Layout.JSON.toJson(
					new net.coagulate.JSLBot.Prims.Capture.Meta(ROOT.toLowerCase(Locale.ROOT),WEARER.toLowerCase(Locale.ROOT),38,1)));
				helperMessage("JSLPRIM|"+token+"|data|1|0|1|"+Layout.JSON.toJson(probe));
			}
			if (message instanceof ObjectName rename) {
				label=net.coagulate.JSLBot.Prims.PrimTracking.string(rename.bobjectdata.get(0).vname.value);
			}
		}
		void helperMessage(String text) {
			ChatFromSimulator reply=new ChatFromSimulator();
			reply.bchatdata.vsourceid=new LLUUID(ROOT); reply.bchatdata.vmessage=new Variable2(text);
			chatFromSimulatorUDPImmediate(new UDPEvent(client,client.region,reply,"ChatFromSimulator"));
		}
		void update() {
			ObjectUpdate reply=new ObjectUpdate();
			var data=new ObjectUpdate_bObjectData();
			data.vid=new U32(42); data.vfullid=new LLUUID(ROOT); data.vpcode=new U8(9);
			data.vstate=new U8(0x62); data.vparentid=new U32(7); data.vownerid=new LLUUID(owner);
			data.vupdateflags=new U32(4); data.vscale=new LLVector3(1,1,1);
			data.vobjectdata.value=ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN).array();
			reply.bobjectdata=List.of(data);
			client.region.getObject(42).requested=true;
			((net.coagulate.JSLBot.Handlers.Objects)client.getHandler("Objects")).objectUpdateUDPImmediate(
				new UDPEvent(client,client.region,reply,"ObjectUpdate"));
		}
	}
	record Fixture(OfflineBot bot,TestPrims prims) {
		CommandEvent event() { return new CommandEvent(bot,bot.region,"primRead",Map.of("target",ROOT),null); }
	}
	static Fixture fixture() throws Exception {
		LLCATruster.doNotUse();
		Configuration config=config();
		OfflineBot bot=new OfflineBot(config);
		var prepare=Brain.class.getDeclaredMethod("prepare"); prepare.setAccessible(true); prepare.invoke(bot.brain());
		TestPrims prims=new TestPrims(bot,config);
		ObjectData avatar=bot.region.getObject(7); avatar.fullid=new LLUUID(WEARER); avatar.agent=true;
		prims.update();
		return new Fixture(bot,prims);
	}
	@Test void layoutApplyReusesCapturedPreflightButStillRefreshesBeforeWritingAndReturnsFinalSnapshot() throws Exception {
		var f=fixture(); f.prims.owner=WEARER; f.prims.helperReply=true;
		Layout.Snapshot baseline=f.prims.captureHUD(ROOT,"expanded"); f.prims.sent.clear();
		var edit=new Layout.Edit("update",1,baseline.root(),"Updated",null,null,null,null,null,null,null);
		var result=f.prims.apply(baseline,new Layout.Document(1,baseline.root(),List.of(edit)),
			new Prims.Options(true,false,false,false));
		assertEquals("Updated",result.snapshot().byLink(1).name());
		assertEquals(5,f.prims.sent.stream().filter(message->message instanceof RequestMultipleObjects).count());
		assertEquals(2,f.prims.sent.stream().filter(message->message instanceof ScriptDialogReply).count());
		assertEquals(1,f.prims.sent.stream().filter(message->message instanceof ObjectName).count());
	}
	@Test void layoutApplyRechecksModifyPermissionAfterCapturedPreflightBeforeWriting() throws Exception {
		var f=fixture(); f.prims.owner=WEARER; f.prims.helperReply=true;
		Layout.Snapshot baseline=f.prims.captureHUD(ROOT,"expanded"); f.prims.sent.clear(); f.prims.selections=0;
		f.prims.denyAtSelection=3;
		var edit=new Layout.Edit("update",1,baseline.root(),"Updated",null,null,null,null,null,null,null);
		assertThrows(IllegalStateException.class,()->f.prims.apply(baseline,
			new Layout.Document(1,baseline.root(),List.of(edit)),new Prims.Options(true,false,false,false)));
		assertEquals(3,f.prims.selections);
		assertFalse(f.prims.sent.stream().anyMatch(message->message instanceof ObjectName));
	}
	@Test void baselinePrimSetPreviewAcceptsCaseVariantsButRejectsDifferentTargets(@TempDir Path directory) throws Exception {
		var f=fixture(); f.prims.owner=WEARER; f.prims.helperReply=true;
		Layout.Snapshot baseline=f.prims.captureHUD(ROOT,"expanded"); f.prims.sent.clear();
		Path file=directory.resolve("baseline.json"); Files.writeString(file,Layout.JSON.toJson(baseline));
		var edit=new Layout.Edit("update",1,ROOT,"Updated",null,null,null,null,null,null,null);
		var event=f.event(); event.localConsole(true);
		String result=f.prims.primSetCommand(event,ROOT,null,Layout.JSON.toJson(edit),file.toString(),null,null);
		assertTrue(com.google.gson.JsonParser.parseString(result).getAsJsonObject().get("preview").getAsBoolean());
		assertThrows(IllegalArgumentException.class,()->f.prims.primSetCommand(event,OWNER,null,
			Layout.JSON.toJson(edit),file.toString(),null,null));
		assertTrue(f.prims.sent.isEmpty());
	}
	@Test void repeatedSelectedReadsAcceptNewFullRepliesAndPreserveForeignOwnership() throws Exception {
		Fixture f=fixture();
		for (int attempt=0;attempt<2;attempt++) {
			var result=com.google.gson.JsonParser.parseString(f.prims.primReadCommand(f.event(),ROOT)).getAsJsonObject();
			assertEquals(OWNER,result.get("owner").getAsString());
			assertEquals(f.prims.creator,result.get("creator").getAsString());
			assertEquals(WEARER,result.get("wearer").getAsString());
			assertEquals("ObjectProperties",result.get("propertiesSource").getAsString());
			assertEquals(581632,result.get("ownerMask").getAsInt());
		}
		assertEquals(List.of(RequestMultipleObjects.class,ObjectSelect.class,ObjectDeselect.class,
			RequestMultipleObjects.class,ObjectSelect.class,ObjectDeselect.class),f.prims.sent.stream().map(Object::getClass).toList());
		f.prims.selectPrim(ROOT,true);
		f.prims.sent.clear();
		f.prims.primReadCommand(f.event(),ROOT);
		assertFalse(f.prims.sent.stream().anyMatch(m->m instanceof ObjectDeselect));
	}
	@Test void baseAndNextOwnerMasksRequireFullObservedFieldsAndAreNeverInferredFromFamilyOrOwner() throws Exception {
		Fixture f=fixture();
		var before=com.google.gson.JsonParser.parseString(f.prims.primFindCommand(f.event(),ROOT)).getAsJsonObject();
		assertTrue(before.get("baseMask").isJsonNull()); assertTrue(before.get("nextOwnerMask").isJsonNull());
		var family=new ObjectPropertiesFamily(); family.bobjectdata.vobjectid=new LLUUID(ROOT); family.bobjectdata.vownermask=new U32(0x7fffffff);
		((net.coagulate.JSLBot.Handlers.Objects)f.bot.getHandler("Objects")).objectPropertiesFamilyUDPImmediate(new UDPEvent(f.bot,f.bot.region,family,"ObjectPropertiesFamily"));
		var familyOnly=com.google.gson.JsonParser.parseString(f.prims.primFindCommand(f.event(),ROOT)).getAsJsonObject();
		assertTrue(familyOnly.get("baseMask").isJsonNull()); assertTrue(familyOnly.get("nextOwnerMask").isJsonNull());
		f.prims.primReadCommand(f.event(),ROOT);
		var packet=new ObjectProperties(); var data=new ObjectProperties_bObjectData(); data.vobjectid=new LLUUID(ROOT);
		data.vbasemask=new U32(0x7fffffff); data.vnextownermask=new U32(0x80000000); packet.bobjectdata=List.of(data);
		((net.coagulate.JSLBot.Handlers.Objects)f.bot.getHandler("Objects")).objectPropertiesUDPImmediate(new UDPEvent(f.bot,f.bot.region,packet,"ObjectProperties"));
		var observed=com.google.gson.JsonParser.parseString(f.prims.primFindCommand(f.event(),ROOT)).getAsJsonObject();
		assertEquals(2147483647L,observed.get("baseMask").getAsLong()); assertEquals(2147483648L,observed.get("nextOwnerMask").getAsLong());
	}
	@Test void staleDiagnosticsIdentifyTheMissingReplyAndRestoreSelection() throws Exception {
		Fixture f=fixture(); f.prims.properties=false; f.prims.familyReply=true;
		String missingProperties=assertThrows(IllegalStateException.class,()->f.prims.primReadCommand(f.event(),ROOT)).getMessage();
		assertTrue(missingProperties.contains(ROOT+" local:42"));
		assertTrue(missingProperties.contains("properties/ObjectProperties"));
		assertFalse(missingProperties.contains("prim (last full"));
		assertInstanceOf(ObjectDeselect.class,f.prims.sent.get(f.prims.sent.size()-1));
		assertEquals("ObjectPropertiesFamily",f.bot.region.getObject(42).properties.source());
		assertEquals(0,f.bot.region.getObject(42).fullPropertiesRevision);
		f.prims.properties=true; f.prims.geometry=false;
		String missingPrim=assertThrows(IllegalStateException.class,()->f.prims.primReadCommand(f.event(),ROOT)).getMessage();
		assertTrue(missingPrim.contains("prim (last full"));
		assertFalse(missingPrim.contains("properties/ObjectProperties"));
	}
	@Test void foreignAttachmentCaptureAndScriptInspectionStopAfterReadOnlyRefresh() throws Exception {
		Fixture f=fixture();
		String failure=assertThrows(IllegalStateException.class,()->f.prims.captureHUD(ROOT,"expanded")).getMessage();
		assertTrue(failure.contains("Fresh prim and ObjectProperties read completed"));
		assertTrue(failure.contains("bot-owned editable working copy"));
		assertThrows(IllegalArgumentException.class,()->f.prims.taskList(ROOT));
		assertThrows(IllegalArgumentException.class,()->f.prims.scriptRunning(ROOT,ROOT));
		assertThrows(IllegalArgumentException.class,()->f.prims.installHelper(ROOT,true,true));
		assertFalse(f.prims.sent.stream().anyMatch(m->m instanceof RequestTaskInventory||m instanceof GetScriptRunning||m instanceof ScriptDialogReply||m instanceof ChatFromViewer));
		f.prims.owner=WEARER;
		String missingHelper=assertThrows(IllegalStateException.class,()->f.prims.captureHUD(ROOT,"expanded")).getMessage();
		assertTrue(missingHelper.contains("Capture helper metadata unavailable"));
		assertTrue(missingHelper.contains("fresh prim/properties read completed"));
	}
	@Test void compressedOwnerAtOffset68DoesNotReplaceSelectedPropertyProvenance() throws Exception {
		Fixture f=fixture(); f.prims.primReadCommand(f.event(),ROOT);
		ByteBuffer b=ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
		new LLUUID(ROOT).write(b);
		b.putInt(42).put((byte)9).put((byte)0x62).putInt(0).put((byte)0).put((byte)0);
		b.putFloat(1).putFloat(1).putFloat(1).put(new byte[24]).putInt(0x20);
		String rawOwner="55555555-5555-5555-5555-555555555555";
		new LLUUID(rawOwner).write(b);
		b.putInt(7).put((byte)0);
		b.put((byte)16).putShort((short)0).putShort((short)0).put(new byte[11]);
		b.put((byte)1).putShort((short)0).putShort((short)0).putShort((short)0).putInt(0);
		ObjectUpdateCompressed packet=new ObjectUpdateCompressed();
		var data=new ObjectUpdateCompressed_bObjectData(); data.vdata.value=Arrays.copyOf(b.array(),b.position());
		packet.bobjectdata=List.of(data);
		((net.coagulate.JSLBot.Handlers.Objects)f.bot.getHandler("Objects")).objectUpdateCompressedUDPImmediate(
			new UDPEvent(f.bot,f.bot.region,packet,"ObjectUpdateCompressed"));
		var result=com.google.gson.JsonParser.parseString(f.prims.primFindCommand(f.event(),ROOT)).getAsJsonObject();
		assertEquals(OWNER,result.get("owner").getAsString()); assertEquals(rawOwner,result.get("updateOwner").getAsString());
		assertEquals("ObjectProperties",result.get("propertiesSource").getAsString());
		assertTrue(result.get("noExtraParams").getAsBoolean());
		// Insert one extra parameter at the compressed count byte, retaining the same primitive shape.
		byte[] withExtra=new byte[data.vdata.value.length+6];
		System.arraycopy(data.vdata.value,0,withExtra,0,88);
		withExtra[88]=1; withExtra[89]=0x30;
		System.arraycopy(data.vdata.value,89,withExtra,95,data.vdata.value.length-89);
		data.vdata.value=withExtra;
		((net.coagulate.JSLBot.Handlers.Objects)f.bot.getHandler("Objects")).objectUpdateCompressedUDPImmediate(
			new UDPEvent(f.bot,f.bot.region,packet,"ObjectUpdateCompressed"));
		assertFalse(f.bot.region.getObject(42).noExtraParams);
		var extras=f.bot.region.getObject(42).extraParams;
		assertEquals(List.of(0x30),extras.types());
		assertEquals(net.coagulate.JSLBot.Prims.ScriptMigration.hash(Arrays.copyOfRange(withExtra,88,95)),extras.sha256());
		var request=net.coagulate.JSLBot.Prims.PrimPackets.propertiesFamily(
			new net.coagulate.JSLBot.Prims.PrimPackets.Identity(WEARER,ROOT),ROOT);
		assertEquals(ROOT,request.bobjectdata.vobjectid.toUUIDString()); assertEquals(0,request.bobjectdata.vrequestflags.value);
	}
	static ObjectUpdateCompressed compressedExtra(byte[] extras) {
		ByteBuffer b=ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
		new LLUUID(ROOT).write(b);
		b.putInt(42).put((byte)9).put((byte)0x62).putInt(123).put((byte)0).put((byte)0);
		b.putFloat(1).putFloat(1).putFloat(1).put(new byte[24]).putInt(0x20);
		new LLUUID(OWNER).write(b); b.putInt(7).put(extras);
		b.put((byte)16).putShort((short)0).putShort((short)0).put(new byte[11]);
		b.put((byte)1).putShort((short)0).putShort((short)0).putShort((short)0).putInt(0);
		var data=new ObjectUpdateCompressed_bObjectData(); data.vdata.value=Arrays.copyOf(b.array(),b.position());
		var packet=new ObjectUpdateCompressed(); packet.bobjectdata=List.of(data); return packet;
	}
	static ObjectUpdate fullExtra(byte[] extras) {
		var data=new ObjectUpdate_bObjectData(); data.vid=new U32(42); data.vfullid=new LLUUID(ROOT);
		data.vpcode=new U8(9); data.vscale=new LLVector3(1,1,1); data.vparentid=new U32(7);
		data.vobjectdata.value=new byte[60]; data.vextraparams.value=extras; data.vcrc=new U32(123);
		var packet=new ObjectUpdate(); packet.bobjectdata=List.of(data); return packet;
	}
	@Test void fullAndCompressedUpdatesHashEveryRawExtraParameterByteIncludingUnknownTypes() throws Exception {
		Fixture f=fixture(); var handler=(net.coagulate.JSLBot.Handlers.Objects)f.bot.getHandler("Objects");
		byte[] raw=ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).put((byte)2)
			.putShort((short)0x20).putInt(16).put(new byte[16]).putShort((short)0xf123).putInt(3).put(new byte[]{1,2,3}).array();
		handler.objectUpdateUDPImmediate(new UDPEvent(f.bot,f.bot.region,fullExtra(raw),"ObjectUpdate"));
		var observed=f.bot.region.getObject(42).extraParams;
		assertEquals(net.coagulate.JSLBot.Prims.ScriptMigration.hash(raw),observed.sha256());
		assertEquals(List.of(0x20,0xf123),observed.types());
		assertThrows(UnsupportedOperationException.class,()->observed.types().add(1));
		handler.objectUpdateCompressedUDPImmediate(new UDPEvent(f.bot,f.bot.region,compressedExtra(raw),"ObjectUpdateCompressed"));
		assertEquals(observed,f.bot.region.getObject(42).extraParams);
		raw[raw.length-1]++;
		assertEquals(observed,f.bot.region.getObject(42).extraParams,"Packet buffer reuse cannot mutate the fingerprint");
		handler.objectUpdateCompressedUDPImmediate(new UDPEvent(f.bot,f.bot.region,compressedExtra(raw),"ObjectUpdateCompressed"));
		var changed=f.bot.region.getObject(42).extraParams;
		assertNotEquals(observed.sha256(),changed.sha256()); assertEquals(123,f.bot.region.getObject(42).crc);
		var diagnostic=com.google.gson.JsonParser.parseString(f.prims.primFindCommand(f.event(),ROOT)).getAsJsonObject();
		assertEquals(changed.sha256(),diagnostic.getAsJsonObject("extraParams").get("sha256").getAsString());
	}
	@Test void malformedExtraParametersDiscardPriorObservationsInsteadOfAuthorizingReuse() throws Exception {
		Fixture f=fixture(); var handler=(net.coagulate.JSLBot.Handlers.Objects)f.bot.getHandler("Objects");
		for (byte[] malformed:List.of(new byte[]{1},new byte[]{0,1},
			ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN).put((byte)1).putShort((short)0x20).putInt(-1).array(),
			ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).put((byte)1).putShort((short)0x20).putInt(2).put((byte)0).array())) {
			handler.objectUpdateUDPImmediate(new UDPEvent(f.bot,f.bot.region,fullExtra(new byte[]{0}),"ObjectUpdate"));
			assertNotNull(f.bot.region.getObject(42).extraParams);
			handler.objectUpdateUDPImmediate(new UDPEvent(f.bot,f.bot.region,fullExtra(malformed),"ObjectUpdate"));
			assertNull(f.bot.region.getObject(42).extraParams); assertNull(f.bot.region.getObject(42).primState);
			assertFalse(f.bot.region.getObject(42).noExtraParams);
		}
		handler.objectUpdateUDPImmediate(new UDPEvent(f.bot,f.bot.region,fullExtra(new byte[]{0}),"ObjectUpdate"));
		var compressed=compressedExtra(new byte[]{1});
		compressed.bobjectdata.get(0).vdata.value=Arrays.copyOf(compressed.bobjectdata.get(0).vdata.value,90);
		handler.objectUpdateCompressedUDPImmediate(new UDPEvent(f.bot,f.bot.region,compressed,"ObjectUpdateCompressed"));
		assertNull(f.bot.region.getObject(42).extraParams); assertNull(f.bot.region.getObject(42).primState);
		assertFalse(f.bot.region.getObject(42).noExtraParams);
	}
	@Test void discoveryWaitsForLateAutoAttachmentWithoutOwnerFiltering() throws Exception {
		Fixture f=fixture(); f.bot.region.killObject(42);
		ExecutorService executor=Executors.newSingleThreadExecutor();
		try {
			Future<List<Map<String,Object>>> result=executor.submit(f.prims::discoverHUDs);
			Thread.sleep(75); assertFalse(result.isDone());
			f.prims.update();
			var huds=result.get(2,TimeUnit.SECONDS);
			assertEquals(ROOT,huds.get(0).get("uuid")); assertEquals(38,huds.get(0).get("attachmentPoint"));
		} finally { executor.shutdownNow(); }
	}
	@Test void lowercaseHelperKeysReconcileWithUppercaseSimulatorUUIDs() throws Exception {
		Fixture f=fixture(); f.prims.owner=WEARER; f.prims.helperReply=true;
		var snapshot=f.prims.captureHUD(ROOT,"expanded");
		assertEquals(ROOT.toLowerCase(Locale.ROOT),snapshot.root());
		assertEquals(WEARER.toLowerCase(Locale.ROOT),snapshot.wearer());
		assertEquals(1,snapshot.primCount()); assertEquals(6,snapshot.prims().get(0).faceCount());
	}
	@Test void blockingReadsRejectTheBotThreadWithoutStartingItsLoginLoop() throws Exception {
		Fixture f=fixture(); AtomicReference<Exception> failure=new AtomicReference<>();
		f.bot.testRun=()->{ try { f.prims.primReadCommand(f.event(),ROOT); } catch (Exception e) { failure.set(e); } };
		f.bot.start(); f.bot.join(1000);
		assertFalse(f.bot.isAlive()); assertTrue(failure.get().getMessage().contains("separate API thread"));
		assertTrue(f.prims.sent.isEmpty());
	}
	@Test void cncEnqueuesBehindBlockedWorkAndQueueRejectionIsExplicit() throws Exception {
		Fixture f=fixture(); Prims registered=f.bot.api().prims();
		CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1),finished=new CountDownLatch(1);
		PrintStream original=System.out; ByteArrayOutputStream output=new ByteArrayOutputStream();
		try {
			registered.submitCommand(f.event(),()->{
				started.countDown();
				try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
				return "first";
			},reply->{});
			assertTrue(started.await(1,TimeUnit.SECONDS));
			System.setOut(new PrintStream(output));
			((CnC)f.bot.getHandler("CnC")).runLocalCommands("primHelperInstall target "+ROOT);
			assertTrue(output.toString().contains("Queued prim command"));
			for (int count=0;count<7;count++) { registered.submitCommand(f.event(),()->"queued",reply->{}); }
			assertTrue(assertThrows(IllegalStateException.class,
				()->registered.submitCommand(f.event(),()->"overflow",reply->{})).getMessage().contains("queue full"));
			release.countDown();
			// Wait for a sentinel only after the bounded queue drains.
			long deadline=System.nanoTime()+2_000_000_000L;
			boolean submitted=false;
			while (!submitted&&System.nanoTime()<deadline) {
				try { registered.submitCommand(f.event(),()->"done",reply->finished.countDown()); submitted=true; }
				catch (IllegalStateException e) { Thread.sleep(10); }
			}
			assertTrue(finished.await(2,TimeUnit.SECONDS));
			assertTrue(output.toString().contains("Preview"));
		} finally { release.countDown(); System.setOut(original); }
	}
}
