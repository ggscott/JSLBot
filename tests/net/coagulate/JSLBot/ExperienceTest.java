package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ExperienceTest {
	static final String ROOT=HudReadTest.ROOT,ORIGINAL=HelperInstallTest.SCRIPT,NEW=InventoryHandoffTest.OFFER;
	static final String EXP=InventoryHandoffTest.COPY,ASSET=InventoryHandoffTest.ITEM,NAME="JSLExpTest_State_01";
	static final String SOURCE="default { state_entry() { llOwnerSay(\"private-compile-test-literal\"); } }";
	static final String PRIVATE="private-description-configuration-literal";
	static LLSDMap list(String... ids) {
		LLSDMap result=new LLSDMap(); LLSDArray rows=new LLSDArray();
		for (String id:ids) { rows.add(new LLSDUUID(new LLUUID(id))); }
		result.put("experience_ids",rows); return result;
	}
	static LLSDMap association(String id) {
		LLSDMap result=new LLSDMap(); result.put("experience",new LLSDUUID(new LLUUID(id))); return result;
	}
	static LLSDMap info(String id) {
		LLSDMap result=new LLSDMap(),row=new LLSDMap(); LLSDArray rows=new LLSDArray();
		row.put("public_id",new LLSDUUID(new LLUUID(id))); row.put("name",new LLSDString("Public HUD Experience"));
		row.put("properties",new LLSDInteger(0)); row.put("private_id",new LLSDString(PRIVATE));
		row.put("description",new LLSDString(PRIVATE)); rows.add(row); result.put("experience_keys",rows); return result;
	}
	static TaskInventory.Item copy(TaskInventory.Item i,String asset,String description,int group) {
		return new TaskInventory.Item(i.id(),i.parent(),asset,i.creator(),i.owner(),i.group(),i.baseMask(),i.ownerMask(),
			group,i.everyoneMask(),i.nextOwnerMask(),i.groupOwned(),i.type(),i.inventoryType(),i.flags(),
			i.saleType(),i.salePrice(),i.name(),description,i.creationDate());
	}
	static class Service extends StoppedScriptUploadTest.Service {
		LLSDMap authorization=list(EXP);
		boolean missingMetadata,unbound,wrongAssociation,ambiguous,lostCreate,unsafePermissions,compileError,started,driftOriginal,hidden;
		boolean runningOriginal,startAfterCompile,changeSession,malformedCompileResponse;
		boolean requireReadContext;
		int batchedInventoryReads,forcedInventoryReads,operationEntries;
		final Set<Object> readContexts=Collections.newSetFromMap(new IdentityHashMap<>());
		int authorizationReads,withdrawAt,metadataReads,creates;
		Service(InventoryHandoffTest.Bot bot,Configuration config) { super(bot,config); }
		Object readContext() {
			try {
				var field=Prims.class.getDeclaredField("readOperation"); field.setAccessible(true);
				return ((ThreadLocal<?>)field.get(this)).get();
			} catch (ReflectiveOperationException e) { throw new AssertionError(e); }
		}
		Object contextField(Object context,String name) {
			try { var field=context.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(context); }
			catch (ReflectiveOperationException e) { throw new AssertionError(e); }
		}
		@Override protected <T> T operationReads(java.util.function.Supplier<T> action) {
			operationEntries++; return super.operationReads(action);
		}
		@Override public List<TaskInventory.Item> taskList(String selector) {
			if (requireReadContext) {
				Object context=readContext(); assertNotNull(context,"Entire Experience command must enter operationReads before any inventory read");
				assertEquals(ROOT.toLowerCase(Locale.ROOT),contextField(context,"mutableInventoryRoot"),"Changing root must never reuse inventory");
				readContexts.add(context);
				if (contextField(context,"batch")!=null) { batchedInventoryReads++; }
				if (Boolean.TRUE.equals(contextField(context,"forceInventory"))) {
					assertNotNull(contextField(context,"batch"),"Final inventory audit must also have fresh batched prim properties");
					forcedInventoryReads++;
				}
			}
			return super.taskList(selector);
		}
		@Override public boolean scriptRunning(String root,String item) {
			if (item.equalsIgnoreCase(InventoryHandoffTest.FOLDER)) { return true; }
			if (item.equalsIgnoreCase(ORIGINAL)) { return runningOriginal; }
			return item.equalsIgnoreCase(NEW)&&started;
		}
		@Override protected LLSDMap experienceRequest(Regional region,String capability,String suffix,LLSDMap body) {
			assertSame(client.region,region);
			if (capability.equals("GetCreatorExperiences")) {
				assertNull(body); assertEquals("",suffix); authorizationReads++;
				return withdrawAt>0&&authorizationReads>=withdrawAt?list():authorization;
			}
			if (capability.equals("GetExperienceInfo")) {
				assertNull(body); assertEquals("id/?page_size=1&public_id="+EXP.toLowerCase(Locale.ROOT),suffix); return info(EXP);
			}
			assertEquals("GetMetadata",capability); assertEquals("",suffix); metadataReads++;
			assertEquals(new LLUUID(ROOT),((LLSDUUID)body.get("object-id")).toLLUUID());
			assertEquals(1,((LLSDArray)body.get("fields")).get().size());
			assertEquals("experience",((LLSDArray)body.get("fields")).get().get(0).toString());
			String item=Experience.uuid(body.get("item-id"),false);
			assertTrue(item.equals(ORIGINAL.toLowerCase(Locale.ROOT))||item.equals(NEW.toLowerCase(Locale.ROOT)));
			return missingMetadata?new LLSDMap():association(unbound?Experience.ZERO:
				item.equals(NEW.toLowerCase(Locale.ROOT))&&wrongAssociation?ROOT:EXP);
		}
		@Override protected void send(Regional region,Message message) {
			if (!(message instanceof RezScript rez)) { super.send(region,message); return; }
			sent.add(message); creates++;
			assertEquals(0,rez.bupdateblock.venabled.value); assertEquals(42,rez.bupdateblock.vobjectlocalid.value);
			assertEquals(NAME,PrimTracking.string(rez.binventoryblock.vname.value));
			assertTrue(items.stream().anyMatch(i->i.id().equalsIgnoreCase(ORIGINAL)));
			if (lostCreate) { return; }
			var item=HelperInstallTest.script(NEW,NAME,0x7fffffff);
			items.add(copy(item,item.asset(),PrimTracking.string(rez.binventoryblock.vdescription.value),unsafePermissions?0x8000:0));
			if (ambiguous) { items.add(HelperInstallTest.script(ASSET,NAME,0x7fffffff)); }
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap body,byte[] bytes) throws IOException {
			uploads++; request=body;
			assertEquals(SOURCE,new String(bytes,java.nio.charset.StandardCharsets.UTF_8));
			assertEquals(ROOT.toLowerCase(Locale.ROOT),Experience.uuid(body.get("task_id"),false));
			assertEquals(NEW.toLowerCase(Locale.ROOT),Experience.uuid(body.get("item_id"),false));
			assertEquals(EXP.toLowerCase(Locale.ROOT),Experience.uuid(body.get("experience"),false));
			assertFalse(body.containsKey("experience_id"),"Official viewer uses experience, not experience_id");
			assertFalse(((LLSDBoolean)body.get("is_script_running")).get());
			assertEquals("mono",body.get("target").toString());
			if (compileError) { throw new IOException("compiler echoed "+SOURCE+" "+PRIVATE+" C:\\private\\built.lsl"); }
			if (malformedCompileResponse) { throw new AssertionError("LLSD parser echoed "+SOURCE+" "+PRIVATE); }
			for (int n=0;n<items.size();n++) {
				if (items.get(n).id().equalsIgnoreCase(NEW)) {
					items.set(n,copy(items.get(n),hidden?Experience.ZERO:ASSET,items.get(n).description(),0));
				}
			}
			if (driftOriginal) { items.set(0,copy(items.get(0),ASSET,PRIVATE,0)); }
			if (startAfterCompile) { started=true; }
			if (changeSession) { client.session=LLUUID.random(); }
			LLSDMap result=new LLSDMap(); result.put("compiled",new LLSDBoolean(true)); result.put("state",new LLSDString("complete"));
			result.put("new_asset",new LLSDUUID(new LLUUID(ASSET))); return result;
		}
	}
	Service fixture() throws Exception {
		LLCATruster.doNotUse(); Configuration config=HudReadTest.config(); config.put("refreshTimeoutMillis","30");
		var bot=new InventoryHandoffTest.Bot(config); var service=new Service(bot,config);
		service.root(ROOT,42,0,HudReadTest.WEARER,null);
		service.items.add(copy(HelperInstallTest.script(ORIGINAL,"HUD",565248),Experience.ZERO,PRIVATE,0));
		service.items.add(HelperInstallTest.script(InventoryHandoffTest.FOLDER,"JSLPrimCapture",0x7fffffff));
		return service;
	}
	String execute(Service s) throws IOException { return s.createExperienceTest(ROOT,ORIGINAL,EXP,NAME,SOURCE,true,true); }
	void noOriginalWrites(Service s) {
		assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset||
			p instanceof RemoveTaskInventory||p instanceof UpdateTaskInventory||p instanceof ObjectPosition));
		assertTrue(s.creates<=1); assertTrue(s.uploads<=1);
	}
	@Test void metadataAndCompileListMatchViewerAndDoNotExposePrivateFields() throws Exception {
		Service s=fixture(); var p=s.experiencePreflight(ROOT,ORIGINAL);
		assertEquals("reference-authorized",p.status()); assertTrue(p.authorized()); assertEquals("Public HUD Experience",p.associatedName());
		assertFalse(Layout.JSON.toJson(p).contains(PRIVATE)); assertEquals(0,s.creates); assertEquals(0,s.uploads); noOriginalWrites(s);
		s.authorization=list(); assertEquals("no-authorized-experiences",s.experiencePreflight(ROOT,ORIGINAL).status());
		s.authorization=new LLSDMap(); assertThrows(IOException.class,()->s.experiencePreflight(ROOT,ORIGINAL));
		s.authorization=list(EXP); s.missingMetadata=true; assertThrows(IOException.class,()->s.experiencePreflight(ROOT,ORIGINAL));
		s.missingMetadata=false; s.unbound=true;
		assertEquals("reference-unbound",s.experiencePreflight(ROOT,ORIGINAL).status()); assertThrows(IOException.class,()->execute(s));
	}
	@Test void previewNoConfirmationWrongExperienceCollisionAndRunningOriginalNeverCreate() throws Exception {
		Service s=fixture();
		assertTrue(s.createExperienceTest(ROOT,ORIGINAL,EXP,NAME,null,false,false).contains("preview-new-private-stopped-test"));
		assertThrows(IOException.class,()->s.createExperienceTest(ROOT,ORIGINAL,EXP,NAME,SOURCE,true,false));
		assertThrows(IOException.class,()->s.createExperienceTest(ROOT,ORIGINAL,Experience.ZERO,NAME,SOURCE,true,true));
		assertThrows(IOException.class,()->s.createExperienceTest(ROOT,ORIGINAL,ROOT,NAME,SOURCE,true,true));
		assertThrows(IOException.class,()->s.createExperienceTest(ROOT,ORIGINAL,EXP,"HUD",SOURCE,true,true));
		s.runningOriginal=true; assertThrows(IOException.class,()->execute(s)); s.runningOriginal=false;
		s.root(ROOT,42,38,HudReadTest.WEARER,null); assertThrows(IOException.class,()->execute(s));
		s.root(ROOT,42,0,HudReadTest.WEARER,null);
		s.items.add(HelperInstallTest.script(NEW,NAME,0x7fffffff)); assertThrows(IOException.class,()->execute(s));
		assertEquals(0,s.creates); assertEquals(0,s.uploads);
	}
	@Test void newPrivateStoppedTestHasIndependentAssociationExactItemAndStateReadbacksWithoutChangingOriginals() throws Exception {
		Service s=fixture(); var originals=List.copyOf(s.items);
		var result=Layout.JSON.fromJson(execute(s),Prims.ExperienceTestResult.class);
		assertTrue(result.complete()); assertTrue(result.stopped()); assertTrue(result.assetReadbackVerified());
		assertEquals(NEW.toLowerCase(Locale.ROOT),result.item()); assertEquals(EXP.toLowerCase(Locale.ROOT),result.experienceId());
		assertEquals(originals,s.items.subList(0,2)); assertEquals(1,s.creates); assertEquals(1,s.uploads);
		assertTrue(s.metadataReads>=5); assertTrue(s.authorizationReads>=4); noOriginalWrites(s);
		assertFalse(Layout.JSON.toJson(result).contains(PRIVATE)); assertFalse(Layout.JSON.toJson(result).contains("sha256"));
		assertThrows(IOException.class,()->execute(s)); assertEquals(1,s.creates,"No repeat create under an existing test name");
	}
	@Test void previewAndExecutionUseSeparateWholeOperationContextsWithBatchedReadsAndFullFinalAudit() throws Exception {
		Service s=fixture(); s.requireReadContext=true;
		assertTrue(s.createExperienceTest(ROOT,ORIGINAL,EXP,NAME,null,false,false).contains("preview-new-private-stopped-test"));
		assertNull(s.readContext()); assertEquals(0,s.forcedInventoryReads); assertEquals(1,s.operationEntries);
		var result=Layout.JSON.fromJson(execute(s),Prims.ExperienceTestResult.class);
		assertTrue(result.complete()); assertTrue(s.batchedInventoryReads>0); assertTrue(s.forcedInventoryReads>0);
		assertEquals(2,s.operationEntries); assertEquals(2,s.readContexts.size(),"No cross-command inventory-success context");
		assertNull(s.readContext()); noOriginalWrites(s);
	}
	@Test void failedCompilationClearsReadContextWithoutRetryOrStateChanges() throws Exception {
		Service s=fixture(); s.requireReadContext=true; s.compileError=true;
		assertThrows(IOException.class,()->execute(s));
		assertEquals(1,s.operationEntries); assertTrue(s.batchedInventoryReads>0); assertNull(s.readContext());
		assertEquals(1,s.creates); assertEquals(1,s.uploads); noOriginalWrites(s);
	}
	@Test void ambiguousLostCreationAndNonPrivateObservedPermissionsNeverUploadOrRetry() throws Exception {
		for (int scenario=0;scenario<3;scenario++) {
			Service s=fixture(); s.ambiguous=scenario==0; s.lostCreate=scenario==1; s.unsafePermissions=scenario==2;
			assertThrows(IOException.class,()->execute(s)); assertEquals(1,s.creates); assertEquals(0,s.uploads); noOriginalWrites(s);
		}
	}
	@Test void compileErrorAssociationMismatchOriginalDriftAndAuthorizationWithdrawalFailClosedPrivately() throws Exception {
		for (int scenario=0;scenario<5;scenario++) {
			Service s=fixture(); s.compileError=scenario==0; s.wrongAssociation=scenario==1; s.driftOriginal=scenario==2;
			s.withdrawAt=scenario==3?3:0;
			s.malformedCompileResponse=scenario==4;
			IOException error=assertThrows(IOException.class,()->execute(s));
			assertFalse(error.getMessage().contains(SOURCE)); assertFalse(error.getMessage().contains(PRIVATE));
			assertFalse(error.getMessage().contains("C:\\private")); assertFalse(error.getMessage().contains(ScriptMigration.hash(PRIVATE.getBytes())));
			assertNull(error.getCause()); assertEquals(1,s.creates); assertEquals(scenario==3?0:1,s.uploads); noOriginalWrites(s);
		}
	}
	@Test void hiddenAssetIsExplicitWhileIndependentAssociationAndStoppedItemRemainRequired() throws Exception {
		Service s=fixture(); s.hidden=true;
		var result=Layout.JSON.fromJson(execute(s),Prims.ExperienceTestResult.class);
		assertTrue(result.complete()); assertTrue(result.stopped()); assertFalse(result.assetReadbackVerified()); noOriginalWrites(s);
	}
	@Test void simulatorStartingDespiteFalseAndSessionChangesCannotReportSuccess() throws Exception {
		Service s=fixture(); s.startAfterCompile=true;
		String failure=assertThrows(IOException.class,()->execute(s)).getMessage();
		assertTrue(failure.contains("STARTUP_BARRIER_VIOLATION")); assertTrue(failure.contains("callbacks may have executed"));
		noOriginalWrites(s);
		Service changed=fixture(); changed.changeSession=true;
		assertThrows(IOException.class,()->execute(changed)); noOriginalWrites(s);
	}
	@Test void protocolParsersRejectMissingMalformedZeroAndWrongIdsButAcceptExplicitEmptyAndUnbound() {
		assertEquals(Set.of(),Experience.authorizedIds(list()));
		assertEquals(Experience.ZERO,Experience.association(association(Experience.ZERO)));
		assertThrows(RuntimeException.class,()->Experience.authorizedIds(new LLSDMap()));
		assertThrows(RuntimeException.class,()->Experience.authorizedIds(list(Experience.ZERO)));
		assertThrows(RuntimeException.class,()->Experience.authorizedIds(list(EXP,EXP)));
		assertThrows(RuntimeException.class,()->Experience.association(new LLSDMap()));
		LLSDMap invalid=new LLSDMap(); invalid.put("experience",new LLSDBoolean(false));
		assertThrows(RuntimeException.class,()->Experience.association(invalid));
		assertThrows(RuntimeException.class,()->Experience.publicInfo(info(ROOT),EXP));
		assertFalse(Layout.JSON.toJson(Experience.publicInfo(info(EXP),EXP)).contains(PRIVATE));
	}
	@Test void privateCommandParametersAndInvalidPrivateInputsNeverReachLogOrFailureText() throws Exception {
		String command="  PRIMEXPERIENCETESTCREATE root "+ROOT+" file \"C:\\private\\built.lsl\" name "+NAME;
		assertEquals("primExperienceTestCreate [private parameters omitted]",Prims.commandLogText(command));
		assertEquals("primRead target "+ROOT,Prims.commandLogText("primRead target "+ROOT));
		IOException error=assertThrows(IOException.class,()->fixture().createExperienceTest("C:\\private\\built.lsl",ORIGINAL,EXP,NAME,SOURCE,true,true));
		assertFalse(error.getMessage().contains("C:\\private")); assertFalse(error.getMessage().contains(SOURCE));
	}
	@Test void experienceInfoCapabilityNormalizesBothViewerEndpointFormsAndUsesGet() throws Exception {
		Service s=fixture();
		var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
		var request=new java.util.concurrent.atomic.AtomicReference<String>();
		server.createContext("/experience/id/",exchange->{
			assertEquals("GET",exchange.getRequestMethod()); assertEquals(0,exchange.getRequestBody().readAllBytes().length);
			request.set(exchange.getRequestURI().toString());
			byte[] bytes=new LLSD(info(EXP)).toXML().replaceAll(">\\s+<","><").getBytes(java.nio.charset.StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200,bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
		});
		server.start();
		try {
			CAPS caps=new CAPS(s.client.region.circuit(),""); var field=CAPS.class.getDeclaredField("capabilities"); field.setAccessible(true);
			String endpoint="http://127.0.0.1:"+server.getAddress().getPort()+"/experience";
			for (String url:List.of(endpoint,endpoint+"/")) {
				LLSDMap capabilities=new LLSDMap(); capabilities.put("GetExperienceInfo",new LLSDString(url)); field.set(caps,capabilities);
				String suffix="id/?page_size=1&public_id="+EXP;
				assertEquals(EXP.toLowerCase(Locale.ROOT),Experience.publicInfo(caps.invokeCAPS("GetExperienceInfo",suffix,null),EXP).id());
				assertEquals("/experience/"+suffix,request.get());
			}
		} finally { server.stop(0); }
	}
}
