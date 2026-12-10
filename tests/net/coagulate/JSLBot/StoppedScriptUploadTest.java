package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class StoppedScriptUploadTest {
	static final String ROOT=HudReadTest.ROOT,ITEM=HelperInstallTest.SCRIPT,ASSET=InventoryHandoffTest.COPY;
	static final String SOURCE="default { state_entry() { llSetPos(<1,2,3>); } }";
	static TaskInventory.Item item(String uuid,String name,String asset) {
		return new TaskInventory.Item(uuid,ROOT,asset,HudReadTest.WEARER,HudReadTest.WEARER,ROOT,
			0xe000,0xe000,0,0,0xe000,false,10,10,0,0,0,name,"saved description",1);
	}
	static class Service extends HelperInstallTest.Service {
		boolean failCompile,missingAsset,replaceIdentity,wrongAsset,startDespiteFalse,changeSession,otherRunning,hiddenAsset;
		boolean denyExperience,missingExperience,wrongExperience;
		final Set<Integer> emptyMetadataAt=new HashSet<>();
		final Deque<LLSDMap> metadataReplies=new ArrayDeque<>();
		int nullMetadataAt,failMetadataAt;
		Runnable metadataHook,uploadHook;
		CAPS metadataCaps;
		String association=Experience.ZERO;
		int metadataReads;
		int callbacks;
		Service(InventoryHandoffTest.Bot bot,Configuration config) { super(bot,config); }
		@Override protected LLSDMap experienceRequest(Regional region,String capability,String suffix,LLSDMap body) throws IOException {
			if (capability.equals("GetCreatorExperiences")) { return denyExperience?ExperienceTest.list():ExperienceTest.list(ExperienceTest.EXP); }
			assertEquals("GetMetadata",capability); metadataReads++;
			assertEquals(new LLUUID(ROOT),((LLSDUUID)body.get("object-id")).toLLUUID());
			assertEquals(new LLUUID(ITEM),((LLSDUUID)body.get("item-id")).toLLUUID());
			if (metadataHook!=null) { metadataHook.run(); }
			if (metadataCaps!=null) { return metadataCaps.invokeCAPS("GetMetadata","",new LLSD(body)); }
			if (metadataReads==nullMetadataAt) { return null; }
			if (metadataReads==failMetadataAt) { throw new IllegalStateException("untrusted-metadata-configuration-text"); }
			if (!metadataReplies.isEmpty()) { return metadataReplies.removeFirst(); }
			if (emptyMetadataAt.contains(metadataReads)) { return new LLSDMap(); }
			return missingExperience?new LLSDMap():ExperienceTest.association(association);
		}
		@Override public Capture.Meta probeHelper(String root) { return new Capture.Meta(ROOT,HudReadTest.WEARER,0,1); }
		@Override public boolean scriptRunning(String uuid,String item) {
			if (item.equalsIgnoreCase(InventoryHandoffTest.FOLDER)) { return true; }
			if (item.equalsIgnoreCase(InventoryHandoffTest.OFFER)) { return otherRunning; }
			return super.scriptRunning(uuid,item);
		}
		@Override protected Map<String,Boolean> scriptRunningBatch(Map<String,TaskInventory.Item> scripts) {
			Map<String,Boolean> result=new TreeMap<>();
			for (var entry:scripts.entrySet()) {
				String[] ids=entry.getKey().split(":");
				result.put(entry.getKey(),scriptRunning(ids[0],ids[1]));
			}
			return result;
		}
		@Override void root(String uuid,int local,int point,String owner,String inventoryItem) {
			client.region.getObject(local).requested=true;
			var d=new ObjectUpdate_bObjectData(); d.vid=new U32(local); d.vfullid=new LLUUID(uuid); d.vpcode=new U8(9);
			d.vparentid=new U32(point==0?0:7); d.vstate=new U8(((point&15)<<4)|((point&0xf0)>>4));
			d.vownerid=new LLUUID(owner); d.vscale=new LLVector3(1,1,1); d.vobjectdata.value=new byte[60];
			d.vnamevalue=new Variable2("");
			var update=new ObjectUpdate(); update.bobjectdata=List.of(d);
			objects().objectUpdateUDPImmediate(new UDPEvent(client,client.region,update,"ObjectUpdate"));
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap body,byte[] source) throws IOException {
			uploads++; request=body; this.source=source;
			assertEquals(ROOT.toLowerCase(Locale.ROOT),((LLSDUUID)body.get("task_id")).toLLUUID().toUUIDString().toLowerCase(Locale.ROOT));
			assertEquals(ITEM.toLowerCase(Locale.ROOT),((LLSDUUID)body.get("item_id")).toLLUUID().toUUIDString().toLowerCase(Locale.ROOT));
			assertFalse(((LLSDBoolean)body.get("is_script_running")).get(),"False must be sent before simulator compilation");
			assertFalse(running,"Upload must not be used to stop a running source");
			if (failCompile) { throw new IOException("Simulator script compilation failed: syntax error"); }
			if (changeSession) { client.session=LLUUID.random(); }
			assertTrue(body.get("experience") instanceof LLSDUUID,"Never rely on unspecified omitted-field semantics");
			association=wrongExperience?ROOT:((LLSDUUID)body.get("experience")).toLLUUID().toUUIDString();
			items.set(0,item(replaceIdentity?InventoryHandoffTest.OFFER:ITEM,"LSHUD_State",
				hiddenAsset?"00000000-0000-0000-0000-000000000000":wrongAsset?ROOT:ASSET));
			running=startDespiteFalse;
			if (running) { callbacks++; }
			if (uploadHook!=null) { uploadHook.run(); }
			LLSDMap result=new LLSDMap(); result.put("state",new LLSDString("complete")); result.put("compiled",new LLSDBoolean(true));
			if (!missingAsset) { result.put("new_asset",new LLSDUUID(new LLUUID(ASSET))); }
			return result;
		}
	}
	Service fixture() throws Exception {
		LLCATruster.doNotUse(); Configuration config=HudReadTest.config(); config.put("refreshTimeoutMillis","30");
		InventoryHandoffTest.Bot bot=new InventoryHandoffTest.Bot(config); Service s=new Service(bot,config);
		s.root(ROOT,42,0,HudReadTest.WEARER,null);
		s.items.add(item(ITEM,"LSHUD_State",ROOT));
		s.items.add(item(InventoryHandoffTest.FOLDER,"JSLPrimCapture",ROOT));
		return s;
	}
	String execute(Service s) throws Exception { return s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true); }
	void noStartupPackets(Service s) {
		assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset||
			p instanceof ObjectPosition||p instanceof ScriptDialogReply),"No start/reset/helper invocation or geometry edits");
	}
	@Test void stoppedFlagPrecedesCompilationAndExactAssetReadbackLeavesScriptStoppedWithoutCallbacks() throws Exception {
		Service s=fixture(); var helper=s.items.get(1);
		var result=Layout.JSON.fromJson(execute(s),Prims.StoppedUploadRecovery.class);
		assertEquals("compiled-stopped-exact-item-verified",result.phase()); assertEquals("stopped",result.runningState());
		assertEquals(ASSET.toLowerCase(Locale.ROOT),result.compiledAsset()); assertEquals(ITEM,result.observed().id());
		assertFalse(s.running); assertEquals(0,s.callbacks); assertEquals(helper,s.items.get(1)); noStartupPackets(s);
	}
	@Test void editableUpdateUploadsOneCombinedAssetAndPreservesObservedExperience() throws Exception {
		Service s=fixture(); s.association=ExperienceTest.EXP;
		String asset=FirestormScript.pack("#include \"GPHUD/LSL/LSHUD_State.lsl\"",SOURCE);
		var result=Layout.JSON.fromJson(s.uploadStoppedScript(ROOT,ROOT,ITEM,asset,true,true),Prims.StoppedUploadRecovery.class);
		assertArrayEquals(asset.getBytes(java.nio.charset.StandardCharsets.UTF_8),s.source);
		assertEquals(1,s.uploads); assertEquals("stopped",result.runningState());
		assertEquals(Reindex.id(ExperienceTest.EXP),result.experienceObserved()); noStartupPackets(s);
	}
	@Test void previewMissingConfirmationRunningSourceHelperAndWornTargetNeverUpload() throws Exception {
		Service s=fixture(); assertTrue(s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,false,false).startsWith("Preview"));
		assertTrue(s.sent.isEmpty());
		assertThrows(IllegalArgumentException.class,()->s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,false));
		s.running=true; assertThrows(IllegalStateException.class,()->execute(s)); s.running=false;
		assertThrows(IllegalArgumentException.class,()->s.uploadStoppedScript(ROOT,ROOT,InventoryHandoffTest.FOLDER,SOURCE,true,true));
		s.root(ROOT,42,38,HudReadTest.WEARER,null);
		assertThrows(IllegalArgumentException.class,()->execute(s)); assertEquals(0,s.uploads); noStartupPackets(s);
	}
	@Test void compileFailureReportsExactRecoveryAndDoesNotRetryOrStart() throws Exception {
		Service s=fixture(); s.failCompile=true;
		String error=assertThrows(IOException.class,()->execute(s)).getMessage();
		assertFalse(error.contains("syntax error")); assertFalse(error.contains("saved description"));
		assertTrue(error.contains("IOException")); assertTrue(error.contains(ITEM.toLowerCase(Locale.ROOT)));
		assertTrue(error.contains("\"runningState\": \"stopped\"")); assertEquals(1,s.uploads); assertFalse(s.running); noStartupPackets(s);
	}
	@Test void missingCompiledAssetChangedItemWrongAssetAndSessionDriftCannotReportSuccess() throws Exception {
		for (int scenario=0;scenario<4;scenario++) {
			Service s=fixture(); s.missingAsset=scenario==0; s.replaceIdentity=scenario==1;
			s.wrongAsset=scenario==2; s.changeSession=scenario==3;
			assertThrows(IOException.class,()->execute(s)); assertEquals(1,s.uploads); assertFalse(s.running); noStartupPackets(s);
		}
	}
	@Test void simulatorIgnoringStoppedFlagIsReportedAsBarrierViolationNotSilentlyStoppedAfterUpload() throws Exception {
		Service s=fixture(); s.startDespiteFalse=true;
		String error=assertThrows(IOException.class,()->execute(s)).getMessage();
		assertTrue(error.contains("startup barrier violated")); assertTrue(error.contains("RUNNING - barrier violated"));
		assertEquals(1,s.callbacks); noStartupPackets(s);
	}
	@Test void runningRootControllerBlocksEvenWhenReplacementTargetIsAlreadyStopped() throws Exception {
		Service s=fixture(); s.items.add(item(InventoryHandoffTest.OFFER,"LSHUD",ROOT)); s.otherRunning=true;
		var error=assertThrows(IOException.class,()->execute(s));
		assertTrue(recovery(error).errorMessage().contains("Startup barrier requires only root capture helper running"));
		assertEquals(0,s.uploads); noStartupPackets(s);
	}
	@Test void protectedSourceIsNotCompiledAndHiddenAssetReadbackIsExplicitlyNotCertified() throws Exception {
		Service s=fixture(); var old=s.items.get(0);
		s.items.set(0,new TaskInventory.Item(old.id(),old.parent(),old.asset(),old.creator(),old.owner(),old.group(),
			565248,565248,0,0,565248,false,10,10,0,0,0,old.name(),old.description(),old.creationDate()));
		assertThrows(IllegalArgumentException.class,()->execute(s)); assertEquals(0,s.uploads);
		assertThrows(IllegalArgumentException.class,()->s.uploadScript(ROOT,ITEM,SOURCE,false,true,true)); assertEquals(0,s.uploads);
		s.items.set(0,old); s.hiddenAsset=true;
		s.items.set(1,item(InventoryHandoffTest.FOLDER,"JSLPrimCapture","00000000-0000-0000-0000-000000000000"));
		var result=Layout.JSON.fromJson(execute(s),Prims.StoppedUploadRecovery.class);
		assertFalse(result.assetReadbackVerified()); assertEquals("compiled-stopped-item-verified-asset-hidden",result.phase());
		assertFalse(result.identityLimitations().isEmpty()); assertFalse(s.running); noStartupPackets(s);
	}
	@Test void explicitExperienceAndOmittedExperienceBothRequireAndReadBackTheExactAssociation() throws Exception {
		for (boolean explicit:new boolean[]{false,true}) {
			Service s=fixture(); s.association=ExperienceTest.EXP;
			var result=Layout.JSON.fromJson(s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,
				explicit?ExperienceTest.EXP:null),Prims.StoppedUploadRecovery.class);
			assertEquals(new LLUUID(ExperienceTest.EXP),((LLSDUUID)s.request.get("experience")).toLLUUID());
			assertEquals(Reindex.id(ExperienceTest.EXP),result.experienceBefore());
			assertEquals(result.experienceRequested(),result.experienceObserved()); assertTrue(result.experienceVerified());
			assertEquals(3,s.metadataReads); assertEquals(1,s.uploads); noStartupPackets(s);
		}
	}
	@Test void explicitExperienceAssignmentOptInAllowsOnlyUndefinedPriorMetadataAndNeedsPositiveReadback() throws Exception {
		var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
		var body=new java.util.concurrent.atomic.AtomicReference<>("<llsd><undef/></llsd>");
		server.createContext("/metadata",exchange->{
			exchange.getRequestBody().readAllBytes(); byte[] bytes=body.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200,bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
		});
		server.start();
		try {
			String url="http://127.0.0.1:"+server.getAddress().getPort()+"/metadata";
			Service noConsent=fixture(); metadataEndpoint(noConsent,url);
			var refused=recovery(assertThrows(IOException.class,()->noConsent.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,
				true,true,ExperienceTest.EXP,false)));
			assertEquals("experience-preflight",refused.phase()); assertFalse(refused.confirmExperienceAssignment());
			assertEquals(0,noConsent.uploads); noStartupPackets(noConsent);

			Service unauthorized=fixture(); unauthorized.denyExperience=true; metadataEndpoint(unauthorized,url);
			var unauthorizedFailure=recovery(assertThrows(IOException.class,()->unauthorized.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,
				true,true,ExperienceTest.EXP,false,true)));
			assertEquals("experience-preflight",unauthorizedFailure.phase());
			assertEquals("metadata-response-missing",unauthorizedFailure.experienceBeforeObservation());
			assertEquals(0,unauthorized.uploads); noStartupPackets(unauthorized);

			Service accepted=fixture(); metadataEndpoint(accepted,url);
			accepted.uploadHook=()->body.set(new LLSD(ExperienceTest.association(ExperienceTest.EXP)).toXML()
				.replaceAll(">\\s+<","><"));
			var preview=accepted.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,false,true,ExperienceTest.EXP,false,true);
			assertTrue(preview.contains("confirmExperienceAssignment=true"));
			assertTrue(accepted.sent.isEmpty()); assertEquals(0,accepted.metadataReads);
			var result=Layout.JSON.fromJson(accepted.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,
				ExperienceTest.EXP,false,true),Prims.StoppedUploadRecovery.class);
			assertNull(result.experienceBefore());
			assertEquals("metadata-response-missing",result.experienceBeforeObservation());
			assertEquals(Reindex.id(ExperienceTest.EXP),result.experienceRequested());
			assertEquals(Reindex.id(ExperienceTest.EXP),result.experienceObserved());
			assertEquals("observed",result.experienceReadbackObservation());
			assertTrue(result.experienceVerified()); assertTrue(result.confirmExperienceAssignment());
			assertFalse(result.confirmUnbound()); assertEquals(new LLUUID(ExperienceTest.EXP),
				((LLSDUUID)accepted.request.get("experience")).toLLUUID());
			assertEquals(1,accepted.uploads); assertFalse(accepted.running); noStartupPackets(accepted);
		} finally { server.stop(0); }
	}
	@Test void explicitExperienceAssignmentStillRejectsOtherUnknownMetadataAndUnverifiedReadback() throws Exception {
		var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
		var body=new java.util.concurrent.atomic.AtomicReference<>("<llsd/>");
		server.createContext("/metadata",exchange->{
			exchange.getRequestBody().readAllBytes(); byte[] bytes=body.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200,bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
		});
		server.start();
		try {
			String url="http://127.0.0.1:"+server.getAddress().getPort()+"/metadata";
			for (String invalid:new String[]{"<llsd/>","<llsd><array/></llsd>","<llsd><undef/><undef/></llsd>",
					"<llsd><map><key>error</key><string>private</string></map></llsd>","<llsd><map>"}) {
				body.set(invalid);
				Service refused=fixture(); metadataEndpoint(refused,url);
				var failure=recovery(assertThrows(IOException.class,()->refused.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,
					true,true,ExperienceTest.EXP,false,true)));
				assertEquals("experience-preflight",failure.phase()); assertEquals(0,refused.uploads); noStartupPackets(refused);
			}
			for (String after:new String[]{"<llsd/>","<llsd><undef/></llsd>",
					new LLSD(ExperienceTest.association(ROOT)).toXML().replaceAll(">\\s+<","><")}) {
				body.set("<llsd><undef/></llsd>");
				Service refused=fixture(); metadataEndpoint(refused,url);
				refused.uploadHook=()->body.set(after);
				var failure=recovery(assertThrows(IOException.class,()->refused.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,
					true,true,ExperienceTest.EXP,false,true)));
				assertEquals("experience-readback",failure.phase()); assertFalse(failure.experienceVerified());
				assertTrue(failure.confirmExperienceAssignment()); assertEquals(1,refused.uploads); noStartupPackets(refused);
			}
		} finally { server.stop(0); }
	}
	@Test void unknownUnauthorizedOrIncorrectExperienceCannotBecomeAConfirmedCompile() throws Exception {
		for (int scenario=0;scenario<3;scenario++) {
			Service s=fixture(); s.association=ExperienceTest.EXP;
			s.missingExperience=scenario==0; s.denyExperience=scenario==1; s.wrongExperience=scenario==2;
			var error=assertThrows(Exception.class,()->s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,ExperienceTest.EXP));
			assertEquals(scenario==2?1:0,s.uploads); assertFalse(error.getMessage().contains(SOURCE));
			if (scenario==2) {
				assertTrue(error.getMessage().contains("experience-readback")); assertTrue(error.getMessage().contains("\"experienceVerified\": false"));
			}
			noStartupPackets(s);
		}
		Service s=fixture();
		assertTrue(s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,false,false,ExperienceTest.EXP).contains(ExperienceTest.EXP.toLowerCase(Locale.ROOT)));
		assertTrue(s.sent.isEmpty()); assertEquals(0,s.metadataReads);
	}
	static Prims.StoppedUploadRecovery recovery(Exception error) {
		String text=error.getMessage();
		return Layout.JSON.fromJson(text.substring(text.indexOf("Recovery=")+9),Prims.StoppedUploadRecovery.class);
	}
	@Test void explicitUnboundOptionSupportsRootLayoutAndReportsInferredVersusObservedReadback() throws Exception {
		for (boolean missing:new boolean[]{false,true}) {
			Service s=fixture(); s.missingExperience=missing;
			var result=Layout.JSON.fromJson(s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,null,true),Prims.StoppedUploadRecovery.class);
			assertEquals(new LLUUID(Experience.ZERO),((LLSDUUID)s.request.get("experience")).toLLUUID());
			assertEquals(Experience.ZERO,result.experienceRequested()); assertEquals(Experience.ZERO,result.experienceObserved());
			assertTrue(result.confirmUnbound()); assertEquals(!missing,result.experienceVerified());
			assertEquals(missing?"confirmed-unbound-metadata-field-missing":"observed",result.experienceReadbackObservation());
			assertEquals(missing?9:3,s.metadataReads); assertEquals(1,s.uploads);
			assertFalse(s.running); noStartupPackets(s);
		}
		Service s=fixture();
		assertTrue(s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,false,false,null,true).contains("confirmed-unbound-with-readback"));
		assertTrue(s.sent.isEmpty()); assertEquals(0,s.metadataReads);
		assertThrows(IllegalArgumentException.class,()->s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,ExperienceTest.EXP,true));
		assertEquals(0,s.uploads);
	}
	void metadataEndpoint(Service service,String url) throws Exception {
		service.metadataCaps=new CAPS(service.client.region.circuit(),"");
		var field=CAPS.class.getDeclaredField("capabilities"); field.setAccessible(true);
		var capabilities=new LLSDMap(); capabilities.put("GetMetadata",new LLSDString(url)); field.set(service.metadataCaps,capabilities);
	}
	@Test void confirmedUnboundRequiresCompleteUndefinedResponseAndStillChecksReadback() throws Exception {
		var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
		var body=new java.util.concurrent.atomic.AtomicReference<>("<llsd><undef/></llsd>");
		server.createContext("/metadata",exchange->{
			exchange.getRequestBody().readAllBytes(); byte[] bytes=body.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200,bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
		});
		server.start();
		try {
			String url="http://127.0.0.1:"+server.getAddress().getPort()+"/metadata";
			Service accepted=fixture(); metadataEndpoint(accepted,url);
			var result=Layout.JSON.fromJson(accepted.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,null,true),
				Prims.StoppedUploadRecovery.class);
			assertEquals("confirmed-unbound-metadata-undefined",result.experienceBeforeObservation());
			assertEquals("confirmed-unbound-metadata-undefined",result.experienceReadbackObservation());
			assertFalse(result.experienceVerified()); assertTrue(result.confirmUnbound());
			assertEquals(Experience.ZERO,result.experienceRequested()); assertEquals(new LLUUID(Experience.ZERO),
				((LLSDUUID)accepted.request.get("experience")).toLLUUID());
			assertEquals(1,accepted.uploads); assertFalse(accepted.running); noStartupPackets(accepted);
			Service noConsent=fixture(); metadataEndpoint(noConsent,url);
			var noConsentFailure=recovery(assertThrows(IOException.class,()->execute(noConsent)));
			assertEquals("experience-preflight",noConsentFailure.phase()); assertEquals(0,noConsent.uploads);
			for (String invalid:new String[]{"<llsd/>","<llsd><array/></llsd>","<llsd><undef/><undef/></llsd>",
					"<llsd><map><key>error</key><string>private</string></map></llsd>","<llsd><map>"}) {
				body.set(invalid); Service refused=fixture(); metadataEndpoint(refused,url);
				var failure=recovery(assertThrows(IOException.class,()->refused.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,null,true)));
				assertEquals("experience-preflight",failure.phase()); assertEquals(0,refused.uploads); noStartupPackets(refused);
			}
			body.set("<llsd><undef/></llsd>"); Service after=fixture(); metadataEndpoint(after,url);
			after.uploadHook=()->body.set("<llsd/>");
			var failure=recovery(assertThrows(IOException.class,()->after.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,null,true)));
			assertEquals("experience-readback",failure.phase()); assertNotNull(failure.compiledAsset());
			assertFalse(failure.experienceVerified()); assertEquals(1,after.uploads); noStartupPackets(after);
			body.set("<llsd><undef/></llsd>"); Service bound=fixture(); metadataEndpoint(bound,url);
			bound.uploadHook=()->body.set(new LLSD(ExperienceTest.association(ExperienceTest.EXP)).toXML().replaceAll(">\\s+<","><"));
			var boundFailure=recovery(assertThrows(IOException.class,()->bound.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,null,true)));
			assertEquals("experience-readback",boundFailure.phase()); assertFalse(boundFailure.experienceVerified());
			assertEquals(1,bound.uploads); noStartupPackets(bound);
		} finally { server.stop(0); }
	}
	@Test void undefinedWithSuppressedStreamErrorDoesNotAuthorizeUpload() throws Exception {
		var server=new java.net.ServerSocket(0,2,java.net.InetAddress.getByName("127.0.0.1"));
		server.setSoTimeout(5000);
		var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
		var handler=executor.submit(()->{
			for (int i=0;i<3;i++) {
				try (var socket=server.accept()) {
					socket.setSoTimeout(5000); var input=socket.getInputStream();
					var header=new java.io.ByteArrayOutputStream(); int b;
					while ((b=input.read())!=-1) {
						header.write(b);
						if (header.size()>16384) { throw new IOException("Oversized test request"); }
						if (header.toString(java.nio.charset.StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) { break; }
					}
					String headers=header.toString(java.nio.charset.StandardCharsets.ISO_8859_1);
					var length=java.util.regex.Pattern.compile("(?im)^Content-Length:\\s*(\\d+)\\s*$").matcher(headers);
					if (!length.find()) { throw new IOException("Missing test request length"); }
					if (input.readNBytes(Integer.parseInt(length.group(1))).length!=Integer.parseInt(length.group(1))) {
						throw new IOException("Incomplete test request");
					}
					String xml="<llsd><undef/></llsd>";
					String wire="HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"+
						Integer.toHexString(xml.length())+"\r\n"+xml+"\r\ninvalid\r\n";
					socket.getOutputStream().write(wire.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
					socket.getOutputStream().flush();
				}
			}
			return null;
		});
		try {
			Service service=fixture(); metadataEndpoint(service,"http://127.0.0.1:"+server.getLocalPort()+"/metadata");
			try (var trace=CAPS.traceMetadata()) {
				assertNull(service.metadataCaps.invokeCAPS("GetMetadata","",new LLSD(Experience.metadataRequest(ROOT,ITEM))));
				assertEquals(new CAPS.MetadataDiagnostics("complete","read-error-observed","undefined"),trace.snapshot());
			}
			var failure=recovery(assertThrows(IOException.class,()->service.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,null,true)));
			assertEquals("experience-preflight",failure.phase()); assertEquals(0,service.uploads); noStartupPackets(service);
			Service assignment=fixture(); metadataEndpoint(assignment,"http://127.0.0.1:"+server.getLocalPort()+"/metadata");
			var assignmentFailure=recovery(assertThrows(IOException.class,()->assignment.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,
				true,true,ExperienceTest.EXP,false,true)));
			assertEquals("experience-preflight",assignmentFailure.phase());
			assertTrue(assignmentFailure.confirmExperienceAssignment()); assertEquals(0,assignment.uploads);
			noStartupPackets(assignment);
			handler.get(5,java.util.concurrent.TimeUnit.SECONDS);
		} finally { server.close(); executor.shutdownNow(); }
	}
	@Test void emptyMapWithSuppressedStreamErrorDoesNotAuthorizeUnboundUpload() throws Exception {
		var server=new java.net.ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"));
		server.setSoTimeout(5000);
		var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
		var handler=executor.submit(()->{
			try (var socket=server.accept()) {
				socket.setSoTimeout(5000); var input=socket.getInputStream();
				var header=new java.io.ByteArrayOutputStream(); int b;
				while ((b=input.read())!=-1) {
					header.write(b);
					if (header.size()>16384) { throw new IOException("Oversized test request"); }
					if (header.toString(java.nio.charset.StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) { break; }
				}
				String headers=header.toString(java.nio.charset.StandardCharsets.ISO_8859_1);
				var length=java.util.regex.Pattern.compile("(?im)^Content-Length:\\s*(\\d+)\\s*$").matcher(headers);
				if (!length.find()) { throw new IOException("Missing test request length"); }
				int requestLength=Integer.parseInt(length.group(1));
				if (input.readNBytes(requestLength).length!=requestLength) { throw new IOException("Incomplete test request"); }
				String xml="<llsd><map/></llsd>";
				String wire="HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"+
					Integer.toHexString(xml.length())+"\r\n"+xml+"\r\ninvalid\r\n";
				socket.getOutputStream().write(wire.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
				socket.getOutputStream().flush();
			}
			return null;
		});
		try {
			Service service=fixture(); metadataEndpoint(service,"http://127.0.0.1:"+server.getLocalPort()+"/metadata");
			var failure=recovery(assertThrows(IOException.class,()->service.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,null,true)));
			assertEquals("experience-preflight",failure.phase()); assertEquals(0,service.uploads); noStartupPackets(service);
			handler.get(5,java.util.concurrent.TimeUnit.SECONDS);
		} finally { server.close(); executor.shutdownNow(); }
	}
	@Test void transientSuccessfulEmptyMetadataIsBoundedAndNeverInfersAnUnboundExperienceByDefault() throws Exception {
		Service s=fixture(); s.association=ExperienceTest.EXP;
		s.emptyMetadataAt.addAll(Set.of(1,2,4,5,7,8));
		var result=Layout.JSON.fromJson(execute(s),com.google.gson.JsonObject.class);
		assertTrue(result.get("experienceVerified").getAsBoolean()); assertEquals(9,s.metadataReads); assertEquals(1,s.uploads);
		assertEquals(6,result.getAsJsonObject("performance").getAsJsonObject("requests").get("experienceMetadataRetries").getAsInt());
		assertEquals(new LLUUID(ExperienceTest.EXP),((LLSDUUID)s.request.get("experience")).toLLUUID());
		Service missing=fixture(); missing.missingExperience=true;
		var error=assertThrows(IOException.class,()->execute(missing));
		assertEquals(3,missing.metadataReads); assertEquals(0,missing.uploads);
		assertTrue(recovery(error).errorMessage().contains("metadata-field-missing"));
		assertFalse(recovery(error).confirmUnbound()); assertNull(recovery(error).experienceRequested());
	}
	@Test void unboundModeCannotClearABoundScriptOrAcceptMalformedErrorOrMissingResponses() throws Exception {
		for (int scenario=0;scenario<7;scenario++) {
			Service s=fixture();
			if (scenario==0) { s.association=ExperienceTest.EXP; }
			if (scenario==1) { s.nullMetadataAt=1; }
			if (scenario==2) { var map=new LLSDMap(); map.put("error",new LLSDString("untrusted-error-config")); s.metadataReplies.add(map); }
			if (scenario==3) { var map=new LLSDMap(); map.put("experience",new LLSDString("untrusted-invalid-config")); s.metadataReplies.add(map); }
			if (scenario==4) { s.metadataReplies.add(CAPS.parseResponse("<llsd><map><key>experience</key><undef/></map></llsd>",true)); }
			if (scenario==5) { s.failMetadataAt=1; }
			if (scenario==6) { var map=new LLSDMap(); map.put("status",new LLSDString("untrusted-status-config")); s.metadataReplies.add(map); }
			var error=assertThrows(Exception.class,()->s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true,null,true));
			assertFalse(error.getMessage().contains("untrusted-")); assertFalse(error.getMessage().contains(SOURCE));
			assertEquals(0,s.uploads); assertEquals(1,s.metadataReads); noStartupPackets(s);
			assertNotNull(recovery(error).errorMessage());
		}
	}
	@Test void changedOrUnavailableAssociationBeforeAndAfterCompileRemainsARefusalNotAnUnboundFallback() throws Exception {
		for (int scenario=0;scenario<4;scenario++) {
			Service s=fixture(); s.association=ExperienceTest.EXP;
			s.metadataReplies.add(ExperienceTest.association(ExperienceTest.EXP));
			if (scenario<2) {
				if (scenario==0) { s.metadataReplies.add(ExperienceTest.association(Experience.ZERO)); }
				else { s.metadataReplies.add(new LLSDMap()); s.metadataReplies.add(new LLSDMap()); s.metadataReplies.add(new LLSDMap()); }
			} else {
				s.metadataReplies.add(ExperienceTest.association(ExperienceTest.EXP));
				if (scenario==2) { s.metadataReplies.add(ExperienceTest.association(Experience.ZERO)); }
				else { s.metadataReplies.add(new LLSDMap()); s.metadataReplies.add(new LLSDMap()); s.metadataReplies.add(new LLSDMap()); }
			}
			var error=assertThrows(IOException.class,()->execute(s)); var result=recovery(error);
			assertEquals(scenario<2?0:1,s.uploads); assertFalse(result.experienceVerified());
			assertFalse(result.confirmUnbound()); assertNotNull(result.errorMessage()); noStartupPackets(s);
		}
	}
}
