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
		boolean stateReply=true,udpReply,helperReply=true,wrongReplyItem,wrongProbeWearer,changeProbePoint;
		boolean xmlChatReply,wrongProbeSource,wrongProbeToken;
		boolean startupReply=true,staleStartupToken,startupAsMetadata;
		boolean listenerReports;
		String listenerStage="accepted",compilationNonce;
		int chatType=8;
		Regional replyRegion;
		Regional startupRegion;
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
				scriptQuerySent(query);
				sent.add(message);
				if (!stateReply) { return; }
				Regional from=replyRegion==null?region:replyRegion;
				if (udpReply) {
					ScriptRunningReply reply=new ScriptRunningReply();
					reply.bscript.vobjectid=query.bscript.vobjectid; reply.bscript.vitemid=query.bscript.vitemid;
					reply.bscript.vrunning=PrimPackets.bool(running);
					scriptRunningReplyUDPImmediate(new UDPEvent(client,from,reply,"ScriptRunningReply"));
				} else {
					LLSDMap body=new LLSDMap(),script=new LLSDMap(); LLSDArray blocks=new LLSDArray();
					script.put("ObjectID",new LLSDUUID(query.bscript.vobjectid));
					script.put("ItemID",new LLSDString(wrongReplyItem?InventoryHandoffTest.COPY:query.bscript.vitemid.toUUIDString().toLowerCase(Locale.ROOT)));
					script.put("Running",new LLSDBoolean(running)); script.put("Mono",new LLSDBoolean(true));
					blocks.add(script); body.put("Script",blocks);
					try { scriptRunningReplyXMLImmediate(new XMLEvent(client,from,body,"ScriptRunningReply")); }
					catch (IOException e) { throw new IllegalStateException(e); }
				}
			} else if (message instanceof ScriptDialogReply request) {
				sent.add(message);
				if (!helperReply&&!listenerReports) { return; }
				ByteBuffer wire=ByteBuffer.allocate(request.size()); request.writeBytes(wire); wire.flip();
				ScriptDialogReply received=new ScriptDialogReply(); received.readBytes(wire);
				assertEquals(client.getUUID(),received.bagentdata.vagentid);
				assertEquals(client.getSession(),received.bagentdata.vsessionid);
				assertEquals(client.getUUID(),received.bdata.vobjectid);
				assertEquals(-782190,received.bdata.vchatchannel.value);
				assertEquals(0,received.bdata.vbuttonindex.value);
				String[] fields=PrimTracking.string(received.bdata.vbuttonlabel.value).split("\\|",4);
				assertEquals(HudReadTest.ROOT.toLowerCase(Locale.ROOT),fields[3]);
				assertTrue(received.bdata.vbuttonlabel.value.length<=255);
				String token=wrongProbeToken?UUID.randomUUID().toString():fields[1];
				if (listenerReports) {
					if (!listenerStage.equals("none")&&!listenerStage.equals("source_only")) {
						helperMessage("JSLPRIM|"+token+"|listen|entered");
						helperMessage("JSLPRIM|"+token+"|listen|"+listenerStage);
					}
					int entered=listenerStage.equals("none")?0:1;
					helperMessage("JSLPRIMDIAG|"+compilationNonce+"|"+Layout.JSON.toJson(new Capture.ListenerSnapshot(
						HudReadTest.ROOT,2,-782190,true,entered,listenerStage.equals("source_only")?1:0,
						0,0,listenerStage.equals("reject_root")?1:0,0,0,listenerStage.equals("accepted")?1:0)));
				}
				if (!helperReply) { return; }
				if (changeProbePoint) { root(HudReadTest.ROOT,42,37,HudReadTest.WEARER,InventoryHandoffTest.ITEM); }
				helperMessage("JSLPRIM|"+token+"|meta|"+Layout.JSON.toJson(
					new Capture.Meta(HudReadTest.ROOT,wrongProbeWearer?HudReadTest.OWNER:HudReadTest.WEARER,38,1)));
				if (fields[2].equals("capture")) {
					var state=client.region.getObject(42).primState; List<Layout.Face> faces=new ArrayList<>();
					for (int face=0;face<6;face++) {
						faces.add(new Layout.Face(face,HudReadTest.ROOT.toLowerCase(Locale.ROOT),new Layout.Vec(1,1,1),1.0,0.0,false,1.0,1.0,0.0,0.0,0.0));
					}
					helperMessage("JSLPRIM|"+token+"|data|1|0|1|"+Layout.JSON.toJson(
						new Capture.Probe(1,HudReadTest.ROOT,"LSCS","",state.position(),state.rotation(),state.scale(),6,faces,state.text())));
				}
			} else { super.send(region,message); }
		}
		void helperMessage(String text) {
			String from=wrongProbeSource?HudReadTest.OWNER:HudReadTest.ROOT;
			Regional region=replyRegion==null?client.region:replyRegion;
			if (xmlChatReply) {
				LLSDMap body=new LLSDMap(),chat=new LLSDMap(); LLSDArray blocks=new LLSDArray();
				chat.put("SourceID",new LLSDUUID(new LLUUID(from)));
				chat.put("Message",new LLSDString(text)); chat.put("ChatType",new LLSDInteger(chatType));
				blocks.add(chat); body.put("ChatData",blocks);
				try { chatFromSimulatorXMLImmediate(new XMLEvent(client,region,body,"ChatFromSimulator")); }
				catch (IOException e) { throw new IllegalStateException(e); }
			} else {
				ChatFromSimulator reply=new ChatFromSimulator();
				reply.bchatdata.vsourceid=new LLUUID(from); reply.bchatdata.vmessage=new Variable2(text);
				reply.bchatdata.vchattype=new U8(chatType);
				chatFromSimulatorUDPImmediate(new UDPEvent(client,region,reply,"ChatFromSimulator"));
			}
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap request,byte[] source) throws IOException {
			uploads++; this.request=request; this.source=source.clone();
			if (failCompile) { throw new IOException("Script compilation failed: syntax error"); }
			running=true;
			var nonce=java.util.regex.Pattern.compile("(?m)^string STARTUP_TOKEN = \"([^\"]+)\";")
				.matcher(new String(source,StandardCharsets.UTF_8));
			assertTrue(nonce.find()); InventoryHandoff.id(nonce.group(1));
			compilationNonce=nonce.group(1);
			if (startupReply) {
				String token=staleStartupToken?UUID.randomUUID().toString():nonce.group(1);
				Regional previous=replyRegion;
				try {
					if (startupRegion!=null) { replyRegion=startupRegion; }
					helperMessage("JSLPRIM|"+token+"|"+(startupAsMetadata?"meta":"ready")+"|"+Layout.JSON.toJson(
						new Capture.Meta(HudReadTest.ROOT,HudReadTest.WEARER,38,1)));
				} finally { replyRegion=previous; }
			}
			if (listenerReports) {
				helperMessage("JSLPRIMDIAG|"+compilationNonce+"|"+Layout.JSON.toJson(new Capture.ListenerSnapshot(
					HudReadTest.ROOT,1,-782190,true,0,0,0,0,0,0,0,0)));
			}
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
		assertTrue(source.contains("key BOT = \""+HudReadTest.WEARER.toLowerCase(Locale.ROOT)+"\";"));
		assertTrue(source.contains("key OWNER = \""+HudReadTest.WEARER.toLowerCase(Locale.ROOT)+"\";"));
		assertTrue(result.contains("startup/listener acknowledgement verified"));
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
	@Test void eventQueueAndLegacyUdpStateRepliesCorrelateIdsAndKeepFalseDistinctFromUnknown() throws Exception {
		Service service=fixture();
		assertFalse(service.scriptRunning(HudReadTest.ROOT,SCRIPT));
		service.running=true;
		assertTrue(service.scriptRunning(HudReadTest.ROOT,SCRIPT.toUpperCase(Locale.ROOT)));
		service.udpReply=true;
		assertTrue(service.scriptRunning(HudReadTest.ROOT,SCRIPT));
		service.udpReply=false; service.wrongReplyItem=true;
		String error=assertThrows(IllegalStateException.class,()->service.scriptRunning(HudReadTest.ROOT,SCRIPT)).getMessage();
		assertTrue(error.contains("running state is unknown")); assertTrue(error.contains(SCRIPT));
		service.wrongReplyItem=false;
		service.replyRegion=new Circuit(service.client,"127.0.0.1",0,2L,null).regional();
		assertThrows(IllegalStateException.class,()->service.scriptRunning(HudReadTest.ROOT,SCRIPT));
	}
	@Test void recoverSelectsExistingHelperWithoutCreatingRemovingOrOverwritingRestrictedItemsThenCaptures() throws Exception {
		Service service=fixture();
		service.xmlChatReply=true;
		TaskInventory.Item helper=script(SCRIPT,"JSLPrimCapture",0x7fffffff);
		TaskInventory.Item restricted=script("11111111-2222-3333-4444-555555555555","Restricted script",0x8000);
		service.items.addAll(List.of(helper,restricted));
		assertTrue(service.recoverHelper(HudReadTest.ROOT,SCRIPT,false,false).startsWith("Preview"));
		assertThrows(IllegalArgumentException.class,()->service.recoverHelper(HudReadTest.ROOT,SCRIPT,true,false));
		assertThrows(IllegalArgumentException.class,()->service.recoverHelper(HudReadTest.ROOT,restricted.id(),true,true));
		assertEquals(0,service.uploads);
		String result=service.recoverHelper(HudReadTest.ROOT,SCRIPT,true,true);
		assertTrue(result.contains("running state and authenticated response verified")); assertEquals(1,service.uploads);
		assertEquals(List.of(helper,restricted),service.items);
		assertFalse(service.sent.stream().anyMatch(m->m instanceof RezScript||m instanceof RemoveTaskInventory||m instanceof ScriptReset));
		String source=new String(service.source,StandardCharsets.UTF_8);
		assertTrue(source.contains("key BOT = \""+HudReadTest.WEARER.toLowerCase(Locale.ROOT)+"\";"));
		assertTrue(source.contains("BOT = (key)llToLower((string)BOT);"));
		assertTrue(source.contains("llOwnerSay(message)")); assertFalse(source.contains("llRegionSayTo"));
		assertTrue(source.indexOf("llListen(CHANNEL")<source.indexOf("sendMetadata(STARTUP_TOKEN, \"ready\")"));
		assertTrue(result.contains("startup/listener acknowledgement verified"));
		assertEquals(1,service.captureHUD(HudReadTest.ROOT,"expanded").primCount());
	}
	@Test void startupMustMatchThisCompilationSourceRegionAndReadyKindWithoutRetrying() throws Exception {
		for (int mode=0;mode<6;mode++) {
			Service service=fixture(); service.xmlChatReply=mode%2==0;
			service.items.add(script(SCRIPT,"JSLPrimCapture",0x7fffffff));
			service.startupReply=mode!=0; service.staleStartupToken=mode==1; service.startupAsMetadata=mode==2;
			service.wrongProbeSource=mode==3;
			if (mode==4) { service.startupRegion=new Circuit(service.client,"127.0.0.1",0,2L,null).regional(); }
			if (mode==5) { service.chatType=1; }
			String error=assertThrows(IOException.class,()->service.recoverHelper(HudReadTest.ROOT,SCRIPT,true,true)).getMessage();
			assertTrue(service.running); assertEquals(1,service.uploads);
			assertEquals(1,service.items.size());
			assertTrue(error.contains("no creation/removal/retry"));
			if (mode==0||mode==1||mode==3||mode==4) { assertTrue(error.contains("startup/listener acknowledgement unavailable")); }
			if (mode==1) { assertTrue(error.contains("matchingToken=0")); }
			if (mode==3) { assertTrue(error.contains("wrongSource=1")); }
			if (mode==4) { assertTrue(error.contains("wrongRegion=1")); }
			if (mode==5) { assertTrue(error.contains("not private owner-say")); }
			assertFalse(service.sent.stream().anyMatch(m->m instanceof RezScript||m instanceof RemoveTaskInventory||m instanceof ScriptReset));
			service.wrongProbeSource=false; service.replyRegion=null;
			assertEquals(1,service.probeHelper(HudReadTest.ROOT).count());
		}
	}
	@Test void eachConfirmedRecoveryGetsAFreshStartupNonceDistinctFromItsProbe() throws Exception {
		Service service=fixture(); service.items.add(script(SCRIPT,"JSLPrimCapture",0x7fffffff));
		Set<String> nonces=new HashSet<>();
		for (int i=0;i<2;i++) {
			assertTrue(service.recoverHelper(HudReadTest.ROOT,SCRIPT,true,true).contains("startup/listener acknowledgement verified"));
			var nonce=java.util.regex.Pattern.compile("(?m)^string STARTUP_TOKEN = \"([^\"]+)\";")
				.matcher(new String(service.source,StandardCharsets.UTF_8));
			assertTrue(nonce.find()); assertTrue(nonces.add(nonce.group(1)));
			ScriptDialogReply probe=(ScriptDialogReply)service.sent.stream().filter(m->m instanceof ScriptDialogReply).reduce((a,b)->b).orElseThrow();
			assertNotEquals(nonce.group(1),PrimTracking.string(probe.bdata.vbuttonlabel.value).split("\\|")[1]);
		}
		assertEquals(2,service.uploads); assertEquals(1,service.items.size());
	}
	@Test void compiledRunningAndAuthenticatedResponseAreSeparateRequirements() throws Exception {
		Service service=fixture(); service.stateReply=false;
		String error=assertThrows(IOException.class,()->service.installHelper(HudReadTest.ROOT,true,true)).getMessage();
		assertTrue(error.contains("running state is unknown")); assertTrue(service.running);
		assertEquals(1,service.probeHelper(HudReadTest.ROOT).count());
		service.stateReply=true; service.helperReply=false;
		error=assertThrows(IOException.class,()->service.recoverHelper(HudReadTest.ROOT,SCRIPT,true,true)).getMessage();
		assertTrue(error.contains("does not prove the helper is absent or stopped"));
		assertTrue(error.contains("Passed phases: compilation, running state, startup/listener acknowledgement; failed phase: probe"));
		service.helperReply=true; service.wrongProbeWearer=true;
		assertThrows(IllegalStateException.class,()->service.probeHelper(HudReadTest.ROOT));
		service.wrongProbeWearer=false; service.changeProbePoint=true;
		assertThrows(IllegalStateException.class,()->service.probeHelper(HudReadTest.ROOT));
	}
	@Test void negativeChannelProbeUsesViewerRouteAndRejectsUnsupportedVolumeWithoutFallback() throws Exception {
		Service service=fixture(); service.helperReply=false;
		String error=assertThrows(IllegalStateException.class,()->service.probeHelper(HudReadTest.ROOT)).getMessage();
		assertTrue(error.contains("speech=normal")); assertTrue(error.contains("no automatic speech-mode fallback"));
		assertEquals(1,service.sent.stream().filter(m->m instanceof ScriptDialogReply).count());
		service.helperReply=true;
		assertEquals(1,Layout.parse(service.primHelperProbeCommand(null,HudReadTest.ROOT,"normal"),Capture.Meta.class).count());
		assertEquals(2,service.sent.stream().filter(m->m instanceof ScriptDialogReply).count());
		int before=service.sent.size();
		assertThrows(IllegalArgumentException.class,()->service.probeHelper(HudReadTest.ROOT,"public"));
		assertThrows(IllegalArgumentException.class,()->service.probeHelper(HudReadTest.ROOT,"whisper"));
		assertThrows(IllegalArgumentException.class,()->service.probeHelper(HudReadTest.ROOT,"shout"));
		assertEquals(before,service.sent.size()); assertEquals(0,service.uploads);
		assertFalse(service.sent.stream().anyMatch(m->m instanceof RezScript||m instanceof RemoveTaskInventory||m instanceof ScriptReset));
		service.root(HudReadTest.ROOT,42,38,HudReadTest.OWNER,null);
		assertThrows(IllegalArgumentException.class,()->service.probeHelper(HudReadTest.ROOT));
		assertEquals(2,service.sent.stream().filter(m->m instanceof ScriptDialogReply).count());
		assertFalse(service.sent.stream().anyMatch(m->m instanceof ChatFromViewer));
	}
	@Test void oneExistingItemRecoveryCorrelatesListenerDiagnosticsWithoutAnotherUploadOrMetadataFallback() throws Exception {
		for (String stage:List.of("none","source_only","reject_root","accepted")) {
			Service service=fixture(); service.listenerReports=true; service.listenerStage=stage;
			service.helperReply=false; service.xmlChatReply=stage.equals("source_only");
			TaskInventory.Item helper=script(SCRIPT,"JSLPrimCapture",0x7fffffff);
			TaskInventory.Item restricted=script("11111111-2222-3333-4444-555555555555","Restricted script",0x8000);
			service.items.addAll(List.of(helper,restricted));
			String error=assertThrows(IOException.class,()->service.recoverHelper(HudReadTest.ROOT,SCRIPT,true,true)).getMessage();
			assertTrue(error.contains("Passed phases: compilation, running state, startup/listener acknowledgement; failed phase: probe"));
			assertTrue(error.contains("compilationListener{frames=2")); assertFalse(error.contains(service.compilationNonce));
			if (stage.equals("none")) { assertTrue(error.contains("\"entered\":0")); }
			if (stage.equals("source_only")) { assertTrue(error.contains("\"sourceRejected\":1")); }
			if (stage.equals("reject_root")) { assertTrue(error.contains("rejected request: root check")); }
			if (stage.equals("accepted")) { assertTrue(error.contains("requestListen{entered=true, accepted=true")); }
			assertEquals(1,service.uploads); assertEquals(List.of(helper,restricted),service.items);
			assertEquals(1,service.sent.stream().filter(m->m instanceof ScriptDialogReply).count());
			assertFalse(service.sent.stream().anyMatch(m->m instanceof RezScript||m instanceof RemoveTaskInventory||m instanceof ScriptReset));
			String source=new String(service.source,StandardCharsets.UTF_8);
			assertTrue(source.contains("if (id != BOT)")); assertTrue(source.contains("if (llGetOwner() != OWNER)"));
			assertTrue(source.contains("if (llList2Key(fields, 3) != rootKey())")); assertTrue(source.contains("llListenRemove(listenerHandle)"));
			assertTrue(source.contains("llListen(CHANNEL, \"\", BOT, \"\")"));
			service.loggedIn();
			assertTrue(assertThrows(IllegalStateException.class,()->service.probeHelper(HudReadTest.ROOT)).getMessage().contains("not armed/expired"));
			assertEquals(1,service.uploads);
		}
	}
	@Test void recoveryRejectsRestrictedOrAmbiguousHelpersAndMalformedEventReplies() throws Exception {
		Service service=fixture();
		service.items.add(script(SCRIPT,"JSLPrimCapture",0x8000));
		assertThrows(IllegalArgumentException.class,()->service.recoverHelper(HudReadTest.ROOT,SCRIPT,true,true));
		service.items.clear(); service.items.add(script(SCRIPT,"JSLPrimCapture",0xe000));
		service.items.add(script(InventoryHandoffTest.COPY,"JSLPrimCapture",0xe000));
		assertThrows(IllegalArgumentException.class,()->service.recoverHelper(HudReadTest.ROOT,SCRIPT,true,true));
		assertEquals(0,service.uploads);
		LLSDMap body=new LLSDMap(),script=new LLSDMap(); LLSDArray blocks=new LLSDArray();
		script.put("ObjectID",new LLSDString(HudReadTest.ROOT)); script.put("ItemID",new LLSDString(SCRIPT));
		script.put("Running",new LLSDString("true")); blocks.add(script); body.put("Script",blocks);
		assertThrows(IOException.class,()->service.scriptRunningReplyXMLImmediate(
			new XMLEvent(service.client,service.client.region,body,"ScriptRunningReply")));
	}
	@Test void probeDiagnosesRejectedChatWithoutRelaxingSourceTokenOrRegionGuards() throws Exception {
		Service service=fixture(); service.xmlChatReply=true;
		assertEquals(1,service.probeHelper(HudReadTest.ROOT).count());
		service.wrongProbeSource=true;
		String error=assertThrows(IllegalStateException.class,()->service.probeHelper(HudReadTest.ROOT)).getMessage();
		assertTrue(error.contains("wrongSource=1")); assertTrue(error.contains("matchingToken=0"));
		service.wrongProbeSource=false; service.wrongProbeToken=true;
		error=assertThrows(IllegalStateException.class,()->service.probeHelper(HudReadTest.ROOT)).getMessage();
		assertTrue(error.contains("rootChatLLSD=1")); assertTrue(error.contains("rootProtocol=1"));
		assertTrue(error.contains("matchingToken=0"));
		service.wrongProbeToken=false;
		service.replyRegion=new Circuit(service.client,"127.0.0.1",0,2L,null).regional();
		error=assertThrows(IllegalStateException.class,()->service.probeHelper(HudReadTest.ROOT)).getMessage();
		assertTrue(error.contains("wrongRegion=1")); assertTrue(error.contains("matchingToken=0"));
		assertEquals(0,service.uploads);
		assertFalse(service.sent.stream().anyMatch(m->m instanceof RezScript||m instanceof RemoveTaskInventory||m instanceof ScriptReset));
		LLSDMap body=new LLSDMap(),chat=new LLSDMap(); LLSDArray blocks=new LLSDArray();
		chat.put("SourceID",new LLSDUUID(new LLUUID(HudReadTest.ROOT)));
		chat.put("ChatType",new LLSDInteger(1)); chat.put("Message",new LLSDInteger(1));
		blocks.add(chat); body.put("ChatData",blocks);
		assertThrows(IOException.class,()->service.chatFromSimulatorXMLImmediate(
			new XMLEvent(service.client,service.client.region,body,"ChatFromSimulator")));
	}
}
