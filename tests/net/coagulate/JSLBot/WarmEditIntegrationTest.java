package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.ObjectData;
import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WarmEditIntegrationTest {
	@TempDir Path directory;
	static final String TEXTURE="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
	static class Fake extends Prims {
		final HudReadTest.OfflineBot client;
		final Layout.Snapshot snapshot;
		final Map<Integer,PrimTracking.State> states=new HashMap<>();
		final Map<Integer,String> names=new HashMap<>();
		final List<Integer> reads=new ArrayList<>();
		final List<Integer> bindingOrder=new ArrayList<>();
		int captures,writes,inventoryRequests,failLocal;
		boolean conflictAfterTransform,revertNameAfterTransform,reflectImmediately=true;
		double conflictingPosition=99;
		Fake(HudReadTest.OfflineBot bot,Configuration config) {
			super(bot,config); client=bot;
			List<Layout.Prim> prims=new ArrayList<>();
			String texture=Base64.getEncoder().encodeToString(new byte[47]);
			var faces=new TextureEntry(new byte[47]).faces(6);
			for (int link=1;link<=82;link++) {
				String uuid=String.format("00000000-0000-0000-0000-%012d",link);
				var state=new PrimTracking.State(uuid,link,link==1?0:1,9,0,4,new Layout.Vec(0,0,0),
					new Layout.Rotation(0,0,0,1),new Layout.Vec(1,1,1),PrimPackets.boxShape(),texture,
					new Layout.Text("",new Layout.Vec(1,1,1),1),"",1);
				states.put(link,state);
				names.put(link,"prim"+link);
				bindingOrder.add(link);
				ObjectData object=bot.region.getObject(link); object.fullid=new LLUUID(uuid); object.primState=state;
				object.fullProperties=properties(link); object.completePrimRevision=1; object.fullPropertiesRevision=1; object.noExtraParams=true;
				prims.add(new Layout.Prim(link,uuid,link,"prim"+link,"",state.position(),state.rotation(),state.scale(),
					state.shape(),6,faces,state.text(),texture,""));
			}
			snapshot=new Layout.Snapshot(1,prims.get(0).uuid(),null,0,bot.region.handle(),"stopped",1,82,prims);
		}
		ObjectData.Properties properties(int link) {
			return new ObjectData.Properties(names.get(link),"",HudReadTest.WEARER,"","",HudReadTest.WEARER,0x4000,0,0,"test",1);
		}
		@Override public Layout.Snapshot captureHUD(String root,String state) { captures++; return snapshot; }
		@Override protected void send(Regional region,Message message) {
			if (message instanceof RequestMultipleObjects request) {
				for (var item:request.bobjectdata) {
					int local=item.vid.value; reads.add(local);
					ObjectData object=region.getObject(local); object.primState=states.get(local); object.completePrimRevision++;
				}
			} else if (message instanceof ObjectSelect select) {
				for (var item:select.bobjectdata) {
					ObjectData object=region.getObject(item.vobjectlocalid.value);
					object.fullProperties=properties(item.vobjectlocalid.value); object.fullPropertiesRevision++;
				}
			} else if (message instanceof ScriptDialogReply request) {
				String[] fields=PrimTracking.string(request.bdata.vbuttonlabel.value).split("\\|");
				assertEquals("bindings",fields[2]);
				StringBuilder map=new StringBuilder();
				for (int i=0;i<82;i++) { if (i>0) { map.append(','); } map.append(snapshot.byLink(bindingOrder.get(i)).uuid()).append(":6"); }
				int count=(map.length()+499)/500;
				for (int part=0;part<count;part++) {
					String data=map.substring(part*500,Math.min(map.length(),(part+1)*500));
					ChatFromSimulator reply=new ChatFromSimulator();
					reply.bchatdata.vsourceid=new LLUUID(snapshot.root()); reply.bchatdata.vchattype=new U8(8);
					reply.bchatdata.vmessage=new Variable2("JSLBIND|"+fields[1]+"|"+part+"|"+count+"|"+data);
					chatFromSimulatorUDPImmediate(new UDPEvent(client,region,reply,"ChatFromSimulator"));
				}
			} else if (message instanceof ObjectImage image) {
				writes++;
				var item=image.bobjectdata.get(0); int local=item.vobjectlocalid.value;
				var s=states.get(local);
				states.put(local,new PrimTracking.State(s.uuid(),s.localId(),s.parentId(),s.pcode(),s.attachmentState(),s.flags(),
					s.position(),s.rotation(),s.scale(),s.shape(),Base64.getEncoder().encodeToString(item.vtextureentry.value),s.text(),s.mediaUrl(),2));
				if (reflectImmediately) { region.getObject(local).primState=states.get(local); region.getObject(local).completePrimRevision++; }
			} else if (message instanceof MultipleObjectUpdate update) {
				writes++;
				var item=update.bobjectdata.get(0); int local=item.vobjectlocalid.value;
				assertEquals(1,item.vtype.value);
				ByteBuffer data=ByteBuffer.wrap(item.vdata.value).order(ByteOrder.LITTLE_ENDIAN);
				var s=states.get(local); var pos=new Layout.Vec(data.getFloat(),data.getFloat(),data.getFloat());
				if (conflictAfterTransform) { pos=new Layout.Vec(conflictingPosition,0,0); }
				states.put(local,new PrimTracking.State(s.uuid(),s.localId(),s.parentId(),s.pcode(),s.attachmentState(),s.flags(),
					pos,s.rotation(),s.scale(),s.shape(),s.textureEntry(),s.text(),s.mediaUrl(),2));
				if (reflectImmediately) { region.getObject(local).primState=states.get(local); region.getObject(local).completePrimRevision++; }
				if (revertNameAfterTransform) {
					names.put(local,"prim"+local); region.getObject(local).fullProperties=properties(local);
					region.getObject(local).fullPropertiesRevision++;
				}
				if (local==failLocal) { throw new IllegalStateException("simulated lost acknowledgement"); }
			} else if (message instanceof ObjectName rename) {
				writes++;
				var item=rename.bobjectdata.get(0); int local=item.vlocalid.value;
				names.put(local,PrimTracking.string(item.vname.value));
				if (reflectImmediately) {
					ObjectData object=region.getObject(local); object.fullProperties=properties(local); object.fullPropertiesRevision++;
				}
			} else if (message instanceof RequestTaskInventory) { inventoryRequests++; }
			else { assertInstanceOf(ObjectDeselect.class,message); }
		}
	}
	@Test void registeredWarmTextureEditUsesOnlyRootAndTargetReads() throws Exception {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		var registered=service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("build.jsonl"));
		assertEquals("registered",registered.status()); assertEquals(1,service.captures);
		service.reads.clear();
		Layout.Prim target=service.snapshot.byLink(82);
		var face=new Layout.Face(0,TEXTURE,null,null,null,null,null,null,null,null,null);
		var edit=new Layout.Edit("update",82,target.uuid(),null,null,null,null,null,null,List.of(face),null);
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),List.of(new LayoutBatch.Item(null,edit)));
		var receipt=service.applyWarmBuild(service.snapshot.root(),batch,true,true);
		assertEquals("verified",receipt.status()); assertEquals(1,receipt.buildRevision()); assertEquals(1,receipt.schemaVersion());
		assertEquals(List.of(82),receipt.verified()); assertEquals(1,service.writes); assertEquals(1,service.captures);
		assertEquals(0,service.inventoryRequests);
		assertEquals(2,service.reads.stream().filter(i->i==82).count());
		assertTrue(service.reads.stream().allMatch(i->i==1||i==82));
		assertTrue(TEXTURE.equalsIgnoreCase(new TextureEntry(Base64.getDecoder().decode(service.states.get(82).textureEntry())).faces(6).get(0).texture()));
		assertEquals(target.faces().subList(1,6),new TextureEntry(Base64.getDecoder().decode(service.states.get(82).textureEntry())).faces(6).subList(1,6));
		assertEquals(2,Files.readAllLines(directory.resolve("build.jsonl")).size());
		var secondFace=new Layout.Face(0,"bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb",null,null,null,null,null,null,null,null,null);
		var secondEdit=new Layout.Edit("update",82,target.uuid(),null,null,null,null,null,null,List.of(secondFace),null);
		var second=new LayoutBatch.Document(1,service.snapshot.root(),List.of(new LayoutBatch.Item(null,secondEdit)));
		var next=service.applyWarmBuild(service.snapshot.root(),second,true,true);
		assertEquals(1,next.baseRevision()); assertEquals(2,next.buildRevision()); assertEquals(1,service.captures);
		assertEquals(3,Files.readAllLines(directory.resolve("build.jsonl")).size());
	}
	@Test void handoffPreviewAndStaleRevisionUseRealJournalWithoutSending() throws Exception {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		var registered=service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("build.jsonl"));
		String id="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
		String folder="bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
		String target="cccccccc-cccc-cccc-cccc-cccccccccccc";
		Path journal=directory.resolve("handoff-"+id+".jsonl");
		var preview=new VersionedHandoff.Plan(id,service.snapshot.root(),registered.registrationId(),7,folder,target,
			0xe000,null,false,false,false,false,false);
		assertEquals("preview",service.handoffWarmBuild(preview).status());
		assertFalse(Files.exists(journal));
		var execute=new VersionedHandoff.Plan(id,service.snapshot.root(),registered.registrationId(),7,folder,target,
			0xe000,null,true,true,true,false,false);
		var result=service.handoffWarmBuild(execute);
		assertEquals("failed",result.status()); assertEquals("prepared",result.lastStage());
		assertTrue(result.detail().contains("revision changed")); assertEquals(0,service.writes);
		assertEquals(2,Files.readAllLines(journal).size());
		var replay=service.handoffWarmBuild(execute);
		assertEquals("failed",replay.status()); assertEquals("prepared",replay.lastStage());
		assertTrue(replay.detail().contains("already journaled"),replay.detail()); assertEquals(2,Files.readAllLines(journal).size());
	}
	@Test void severalTransformsStayScopedAndJournalTamperingInvalidatesBeforeWriting() throws Exception {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config); Path file=directory.resolve("transforms.jsonl");
		service.registerWarmBuild(service.snapshot.root(),"stopped",file); service.reads.clear();
		List<LayoutBatch.Item> items=new ArrayList<>();
		for (int link:List.of(4,20,82)) {
			var p=service.snapshot.byLink(link);
			items.add(new LayoutBatch.Item(null,new Layout.Edit("update",link,p.uuid(),null,null,
				new Layout.Vec(link,0,0),null,null,null,null,null)));
		}
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),items);
		var receipt=service.applyWarmBuild(service.snapshot.root(),batch,true,true);
		assertEquals(List.of(4,20,82),receipt.verified()); assertEquals(3,service.writes);
		assertEquals(1,service.captures); assertEquals(0,service.inventoryRequests);
		assertTrue(service.reads.stream().allMatch(i->List.of(1,4,20,82).contains(i)));
		Files.writeString(file,"tampered",StandardOpenOption.APPEND);
		var failure=assertThrows(IllegalStateException.class,()->service.applyWarmBuild(service.snapshot.root(),batch,true,true));
		assertTrue(failure.getMessage().contains("journal changed")); assertEquals(3,service.writes);
		assertThrows(IllegalStateException.class,()->service.applyWarmBuild(service.snapshot.root(),batch,true,true));
	}
	@Test void changedLinkOrderAndReconnectRejectBeforeWrites() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("drift.jsonl"));
		var p=service.snapshot.byLink(82);
		var edit=new Layout.Edit("update",82,p.uuid(),null,null,new Layout.Vec(1,0,0),null,null,null,null,null);
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),List.of(new LayoutBatch.Item(null,edit)));
		Collections.swap(service.bindingOrder,2,3);
		var failure=assertThrows(IllegalStateException.class,()->service.applyWarmBuild(service.snapshot.root(),batch,true,true));
		assertTrue(failure.getMessage().contains("Link topology changed")); assertEquals(0,service.writes);
		service.loggedIn();
		assertThrows(IllegalStateException.class,()->service.applyWarmBuild(service.snapshot.root(),batch,true,true));
	}
	@Test void unrelatedRuntimeTextChangeDoesNotInvalidateTransform() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("runtime.jsonl"));
		var s=service.states.get(82);
		var text=new Layout.Text("runtime",new Layout.Vec(1,1,1),1);
		service.states.put(82,new PrimTracking.State(s.uuid(),s.localId(),s.parentId(),s.pcode(),s.attachmentState(),
			s.flags(),s.position(),s.rotation(),s.scale(),s.shape(),s.textureEntry(),text,s.mediaUrl(),2));
		var edit=new Layout.Edit("update",82,s.uuid(),null,null,new Layout.Vec(1,0,0),null,null,null,null,null);
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),List.of(new LayoutBatch.Item(null,edit)));
		assertEquals("verified",service.applyWarmBuild(service.snapshot.root(),batch,true,true).status());
		assertEquals(text,service.states.get(82).text()); assertEquals(1,service.captures);
	}
	@Test void failedSecondWriteReportsAttemptedAndPreviouslyVerifiedTargets() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("partial.jsonl"));
		List<LayoutBatch.Item> items=new ArrayList<>();
		for (int link:List.of(4,20)) {
			var p=service.snapshot.byLink(link);
			items.add(new LayoutBatch.Item(null,new Layout.Edit("update",link,p.uuid(),null,null,
				new Layout.Vec(link,0,0),null,null,null,null,null)));
		}
		service.failLocal=20;
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),items);
		var failure=assertThrows(IllegalStateException.class,()->service.applyWarmBuild(service.snapshot.root(),batch,true,true));
		var receipt=com.google.gson.JsonParser.parseString(failure.getMessage()).getAsJsonObject();
		assertEquals("failed",receipt.get("status").getAsString());
		assertEquals("[4,20]",receipt.getAsJsonArray("attempted").toString());
		assertEquals("[4]",receipt.getAsJsonArray("verified").toString());
		assertEquals(2,service.writes);
		assertThrows(IllegalStateException.class,()->service.applyWarmBuild(service.snapshot.root(),batch,true,true));
	}
	@Test void untrackedExtraParametersRequireFullCaptureBeforeWrite() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		bot.region.getObject(82).noExtraParams=false;
		service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("extras.jsonl"));
		var p=service.snapshot.byLink(82);
		var edit=new Layout.Edit("update",82,p.uuid(),null,null,new Layout.Vec(1,0,0),null,null,null,null,null);
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),List.of(new LayoutBatch.Item(null,edit)));
		var failure=assertThrows(IllegalStateException.class,()->service.applyWarmBuild(service.snapshot.root(),batch,true,true));
		assertTrue(failure.getMessage().contains("extra parameters")); assertEquals(0,service.writes);
	}
	@Test void immediateTransformAndTextureAcknowledgementsDoNotConflict() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("mixed.jsonl"));
		var p=service.snapshot.byLink(82);
		var face=new Layout.Face(0,TEXTURE,null,null,null,null,null,null,null,null,null);
		var edit=new Layout.Edit("update",82,p.uuid(),null,null,new Layout.Vec(1,0,0),null,null,null,List.of(face),null);
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),List.of(new LayoutBatch.Item(null,edit)));
		var result=service.applyWarmBuild(service.snapshot.root(),batch,true,true);
		assertEquals("verified",result.status()); assertEquals(2,service.writes);
		assertEquals(new Layout.Vec(1,0,0),service.states.get(82).position());
		assertTrue(TEXTURE.equalsIgnoreCase(new TextureEntry(Base64.getDecoder().decode(service.states.get(82).textureEntry())).faces(6).get(0).texture()));
		assertEquals(1,service.captures); assertEquals(0,service.inventoryRequests);
	}
	@Test void mergedRenameAndTransformAcceptOwnImmediateAcknowledgement() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("merged.jsonl"));
		var p=service.snapshot.byLink(82);
		var rename=new Layout.Edit("update",82,p.uuid(),"new name",null,null,null,null,null,null,null);
		var move=new Layout.Edit("update",82,p.uuid(),null,null,new Layout.Vec(1,0,0),null,null,null,null,null);
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),List.of(new LayoutBatch.Item(null,rename),new LayoutBatch.Item(null,move)));
		var result=service.applyWarmBuild(service.snapshot.root(),batch,true,true);
		assertEquals("verified",result.status()); assertEquals(2,service.writes);
		assertEquals("new name",service.names.get(82)); assertEquals(new Layout.Vec(1,0,0),service.states.get(82).position());
		assertEquals(1,service.captures); assertEquals(0,service.inventoryRequests);
	}
	@Test void conflictingExternalChangeStopsRemainingPacketAndReportsUncertainWrite() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("conflict.jsonl"));
		service.conflictAfterTransform=true;
		var p=service.snapshot.byLink(82);
		var face=new Layout.Face(0,TEXTURE,null,null,null,null,null,null,null,null,null);
		var edit=new Layout.Edit("update",82,p.uuid(),null,null,new Layout.Vec(1,0,0),null,null,null,List.of(face),null);
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),List.of(new LayoutBatch.Item(null,edit)));
		var failure=assertThrows(IllegalStateException.class,()->service.applyWarmBuild(service.snapshot.root(),batch,true,true));
		var receipt=com.google.gson.JsonParser.parseString(failure.getMessage()).getAsJsonObject();
		assertEquals("[82]",receipt.getAsJsonArray("attempted").toString()); assertEquals("[]",receipt.getAsJsonArray("verified").toString());
		assertTrue(receipt.get("reason").getAsString().contains("Submitted property changed")); assertEquals(1,service.writes);
		var packets=receipt.getAsJsonArray("packets");
		assertEquals("submitted-unverified",packets.get(0).getAsJsonObject().get("outcome").getAsString());
		assertEquals("[\"position\"]",packets.get(0).getAsJsonObject().getAsJsonArray("properties").toString());
		assertEquals("attempted-unconfirmed",packets.get(1).getAsJsonObject().get("outcome").getAsString());
		assertEquals("[\"faces\"]",packets.get(1).getAsJsonObject().getAsJsonArray("properties").toString());
	}
	@Test void pendingAcknowledgementMayStillShowOriginalValues() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("pending.jsonl"));
		service.reflectImmediately=false;
		var p=service.snapshot.byLink(82);
		var face=new Layout.Face(0,TEXTURE,null,null,null,null,null,null,null,null,null);
		var edit=new Layout.Edit("update",82,p.uuid(),null,null,new Layout.Vec(1,0,0),null,null,null,List.of(face),null);
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),List.of(new LayoutBatch.Item(null,edit)));
		assertEquals("verified",service.applyWarmBuild(service.snapshot.root(),batch,true,true).status());
		assertEquals(2,service.writes);
	}
	@Test void acknowledgedPropertyRevertingIsRejectedBeforeLaterPacket() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("reverted.jsonl"));
		service.revertNameAfterTransform=true;
		var p=service.snapshot.byLink(82);
		var face=new Layout.Face(0,TEXTURE,null,null,null,null,null,null,null,null,null);
		var edit=new Layout.Edit("update",82,p.uuid(),"new name",null,new Layout.Vec(1,0,0),null,null,null,List.of(face),null);
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),List.of(new LayoutBatch.Item(null,edit)));
		var failure=assertThrows(IllegalStateException.class,()->service.applyWarmBuild(service.snapshot.root(),batch,true,true));
		assertTrue(failure.getMessage().contains("Submitted property changed")); assertEquals(2,service.writes);
	}
	@Test void nearButConflictingTransformIsNotAcceptedAsOurAcknowledgement() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); var bot=new HudReadTest.OfflineBot(config);
		var service=new Fake(bot,config);
		service.registerWarmBuild(service.snapshot.root(),"stopped",directory.resolve("near-conflict.jsonl"));
		service.conflictAfterTransform=true; service.conflictingPosition=1.0005;
		var p=service.snapshot.byLink(82);
		var face=new Layout.Face(0,TEXTURE,null,null,null,null,null,null,null,null,null);
		var edit=new Layout.Edit("update",82,p.uuid(),null,null,new Layout.Vec(1,0,0),null,null,null,List.of(face),null);
		var batch=new LayoutBatch.Document(1,service.snapshot.root(),List.of(new LayoutBatch.Item(null,edit)));
		var failure=assertThrows(IllegalStateException.class,()->service.applyWarmBuild(service.snapshot.root(),batch,true,true));
		assertTrue(failure.getMessage().contains("Submitted property changed")); assertEquals(1,service.writes);
	}
}
