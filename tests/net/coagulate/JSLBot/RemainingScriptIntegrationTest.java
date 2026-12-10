package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RemainingScriptIntegrationTest {
	static final String ROOT=HudReadTest.ROOT,CHILD=InventoryHandoffTest.COPY,ORIGINAL=InventoryHandoffTest.ITEM;
	static final String FOLDER=InventoryHandoffTest.FOLDER,EXP=ExperienceTest.EXP;
	static final byte[] SOURCE="default { state_entry() { } }".getBytes(StandardCharsets.UTF_8);
	@TempDir Path files;
	static TaskInventory.Item copy(TaskInventory.Item i,String id,String parent,String name,String description,String asset,int next) {
		return new TaskInventory.Item(id,parent,asset,i.creator(),i.owner(),i.group(),i.baseMask(),i.ownerMask(),i.groupMask(),
			i.everyoneMask(),next,i.groupOwned(),i.type(),i.inventoryType(),i.flags(),i.saleType(),i.salePrice(),name,description,i.creationDate());
	}
	static class Folder extends InventoryHandoffTest.FakeInventory {
		final List<TaskInventory.Item> backups=new ArrayList<>();
		Folder(JSLBot bot,Configuration config) { super(bot,config); }
		@Override public List<TaskInventory.Item> refreshPrimFolderItems(LLUUID id) {
			requireOwnedFolder(id); return List.copyOf(backups);
		}
	}
	static class Service extends HelperInstallTest.Service {
		final Folder folder; final String target; final int targetLocal; final String experience;
		int reads,authorizations,associations,stageAssociations,childParent=42,metadataMode,stageMetadataMode=-1,finalStageMetadataMode=-1,ownerMask=0xe000;
		boolean missingMetadata,failAuthorization,foreignTarget,mutateDuringMetadata;
		CAPS metadataCaps;
		LLSDMap authorization=ExperienceTest.list(EXP);
		final List<String> operations=new ArrayList<>();
		Service(InventoryHandoffTest.Bot bot,Configuration config,Folder folder,boolean child,boolean bound) {
			super(bot,config); this.folder=folder; target=child?CHILD:ROOT; targetLocal=child?43:42;
			experience=bound?EXP:Experience.ZERO; update(42,0,ROOT); if (child) { update(43,42,CHILD); }
			String name=child?"Floating text":"UI";
			var original=HelperInstallTest.script(ORIGINAL,name,0x8e000);
			items.add(copy(original,ORIGINAL,target,name,"private original description",Experience.ZERO,original.nextOwnerMask()));
		}
		void update(int local,int parent,String id) {
			client.region.getObject(local).requested=true;
			var data=new ObjectUpdate_bObjectData(); data.vid=new U32(local); data.vfullid=new LLUUID(id);
			data.vpcode=new U8(9); data.vparentid=new U32(parent); data.vownerid=new LLUUID(HudReadTest.WEARER);
			data.vscale=new LLVector3(1,1,1); data.vobjectdata.value=new byte[60];
			var packet=new ObjectUpdate(); packet.bobjectdata=List.of(data);
			objects().objectUpdateUDPImmediate(new UDPEvent(client,client.region,packet,"ObjectUpdate"));
		}
		@Override public List<TaskInventory.Item> taskList(String prim) {
			assertEquals(target.toLowerCase(Locale.ROOT),prim.toLowerCase(Locale.ROOT)); reads++; return List.copyOf(items);
		}
		@Override protected LLSDMap experienceRequest(Regional region,String capability,String suffix,LLSDMap body) throws IOException {
			if (capability.equals("GetCreatorExperiences")) {
				authorizations++; if (failAuthorization) { throw new IOException("private authorization error"); } return authorization;
			}
			assertEquals("GetMetadata",capability); associations++;
			if (metadataCaps!=null) { return metadataCaps.invokeCAPS("GetMetadata","",new LLSD(body)); }
			assertEquals(new LLUUID(target),((LLSDUUID)body.get("object-id")).toLLUUID());
			assertEquals(1,((LLSDArray)body.get("fields")).get().size());
			assertEquals("experience",((LLSDArray)body.get("fields")).get().get(0).toString());
			String id=Experience.uuid(body.get("item-id"),false);
			assertTrue(items.stream().anyMatch(i->i.id().equalsIgnoreCase(id)));
			if (mutateDuringMetadata) {
				var old=items.get(0); items.set(0,copy(old,old.id(),old.parent(),"changed",old.description(),old.asset(),old.nextOwnerMask()));
			}
			boolean stage=!id.equalsIgnoreCase(ORIGINAL);
			int mode=stage&&stageMetadataMode>=0?stageMetadataMode:metadataMode;
			if (stage&&++stageAssociations>1&&finalStageMetadataMode>=0) { mode=finalStageMetadataMode; }
			if (mode==1||missingMetadata) { return new LLSDMap(); }
			if (mode==2) { LLSDMap invalid=new LLSDMap(); invalid.put("experience",new LLSDBoolean(false)); return invalid; }
			if (mode==3) { LLSDMap error=new LLSDMap(); error.put("error",new LLSDString("private error detail")); return error; }
			if (mode==4) { return null; }
			if (mode==5) { throw new IOException("private network error"); }
			if (mode==6) { LLSDMap invalid=new LLSDMap(); invalid.put("experience",new LLSDString("not-a-uuid")); return invalid; }
			if (mode==7) { return ExperienceTest.association(EXP); }
			return ExperienceTest.association(experience);
		}
		@Override protected void send(Regional region,Message packet) {
			if (packet instanceof RequestMultipleObjects refresh) {
				sent.add(packet);
				for (var requested:refresh.bobjectdata) {
					int local=requested.vid.value; assertTrue(local==42||local==targetLocal);
					update(local,local==42?0:childParent,local==42?ROOT:CHILD);
				}
			} else if (packet instanceof ObjectSelect select) {
				sent.add(packet);
				for (var entry:select.bobjectdata) {
					var object=region.getObject(entry.vobjectlocalid.value);
					var properties=new ObjectProperties_bObjectData(); properties.vobjectid=object.fullid;
					properties.vownerid=new LLUUID(foreignTarget&&object.id.value==targetLocal?HudReadTest.OWNER:HudReadTest.WEARER);
					properties.vbasemask=new U32(0xe000);
					properties.vownermask=new U32(ownerMask); properties.vnextownermask=new U32(0xe000);
					var response=new ObjectProperties(); response.bobjectdata=List.of(properties);
					objects().objectPropertiesUDPImmediate(new UDPEvent(client,region,response,"ObjectProperties"));
				}
			} else if (packet instanceof MoveTaskInventory move) {
				sent.add(packet); operations.add("copy"); assertEquals(targetLocal,move.binventorydata.vlocalid.value);
				assertEquals(new LLUUID(ORIGINAL),move.binventorydata.vitemid);
				TaskInventory.Item old=items.get(0);
				folder.backups.add(copy(old,UUID.randomUUID().toString(),FOLDER,old.name(),old.description(),old.asset(),old.nextOwnerMask()));
			} else if (packet instanceof RezScript rez) {
				sent.add(packet); operations.add("create"); assertEquals(targetLocal,rez.bupdateblock.vobjectlocalid.value);
				assertEquals(0,rez.bupdateblock.venabled.value); assertEquals(1,folder.backups.size());
				var item=HelperInstallTest.script(UUID.randomUUID().toString(),PrimTracking.string(rez.binventoryblock.vname.value),0xe000);
				items.add(copy(item,item.id(),target,item.name(),PrimTracking.string(rez.binventoryblock.vdescription.value),item.asset(),item.nextOwnerMask()));
			} else if (packet instanceof RemoveTaskInventory remove) {
				sent.add(packet); operations.add("remove"); assertEquals(targetLocal,remove.binventorydata.vlocalid.value);
				assertEquals(new LLUUID(ORIGINAL),remove.binventorydata.vitemid); assertEquals(1,folder.backups.size());
				assertTrue(items.removeIf(i->new LLUUID(i.id()).equals(remove.binventorydata.vitemid)));
			} else if (packet instanceof UpdateTaskInventory update) {
				sent.add(packet); operations.add("install"); assertEquals(targetLocal,update.bupdatedata.vlocalid.value);
				assertEquals(new LLUUID(),update.binventorydata.vtransactionid);
				TaskInventory.Item old=items.get(0); assertEquals(new LLUUID(old.id()),update.binventorydata.vitemid);
				String name=PrimTracking.string(update.binventorydata.vname.value),description=PrimTracking.string(update.binventorydata.vdescription.value);
				var installed=copy(old,old.id(),old.parent(),name,description,old.asset(),update.binventorydata.vnextownermask.value);
				assertEquals(0xe000,installed.nextOwnerMask()&0xe000); assertEquals(PrimPackets.crc(installed),update.binventorydata.vcrc.value);
				items.set(0,installed);
			} else { super.send(region,packet); }
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap request,byte[] source) {
			operations.add("compile"); assertEquals(new LLUUID(target),((LLSDUUID)request.get("task_id")).toLLUUID());
			assertFalse(((LLSDBoolean)request.get("is_script_running")).get()); assertArrayEquals(SOURCE,source);
			if (experience.equals(Experience.ZERO)) { assertFalse(request.containsKey("experience")); }
			else { assertEquals(new LLUUID(EXP),((LLSDUUID)request.get("experience")).toLLUUID()); }
			String id=((LLSDUUID)request.get("item_id")).toLLUUID().toUUIDString();
			int index=0; while (!items.get(index).id().equalsIgnoreCase(id)) { index++; }
			var old=items.get(index); String asset=UUID.randomUUID().toString();
			items.set(index,copy(old,old.id(),old.parent(),old.name(),old.description(),asset,old.nextOwnerMask()));
			LLSDMap reply=new LLSDMap(); reply.put("state",new LLSDString("complete")); reply.put("compiled",new LLSDBoolean(true));
			reply.put("new_asset",new LLSDUUID(new LLUUID(asset))); return reply;
		}
	}
	Service fixture(boolean child,boolean bound) throws Exception {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); config.put("refreshTimeoutMillis","30");
		var bot=new InventoryHandoffTest.Bot(config); var folder=new Folder(bot,config); bot.inventory=folder;
		return new Service(bot,config,folder,child,bound);
	}
	RemainingScriptMigration.Plan plan(boolean child) {
		return new RemainingScriptMigration.Plan(ROOT,child?CHILD:ROOT,ORIGINAL,child?"Floating text":"UI",ScriptMigration.hash(SOURCE),FOLDER);
	}
	RemainingScriptMigration.Plan confirmedChild() {
		return new RemainingScriptMigration.Plan(ROOT,CHILD,ORIGINAL,"Floating text",ScriptMigration.hash(SOURCE),FOLDER,true);
	}
	@Test void confirmedMissingChildMetadataCompilesUnboundAndVerifiesEachAcceptedReadback() throws Exception {
		for (int originalMode:new int[]{1,4}) {
			for (int stageMode:new int[]{0,1,4}) {
				Service s=fixture(true,false); s.metadataMode=originalMode; s.stageMetadataMode=stageMode;
				var preview=Layout.JSON.fromJson(s.migrateRemainingScript(confirmedChild(),SOURCE,false,false,false,null,null),RemainingScriptMigration.Preview.class);
				assertTrue(preview.confirmUnbound()); assertEquals(Experience.ZERO,preview.experience());
				assertEquals(originalMode==1?"metadata-field-missing":"metadata-response-missing",preview.observation());
				var result=Layout.JSON.fromJson(s.migrateRemainingScript(confirmedChild(),SOURCE,true,true,true,preview.previewHash(),
					files.resolve("child-"+originalMode+"-"+stageMode+".jsonl")),RemainingScriptMigration.Recovery.class);
				assertTrue(result.complete()); assertEquals(preview.observation(),result.observation()); assertTrue(result.confirmUnbound());
				assertEquals(List.of("copy","create","compile","remove","install"),s.operations);
				assertEquals(CHILD.toLowerCase(Locale.ROOT),s.items.get(0).parent().toLowerCase(Locale.ROOT));
				assertEquals("Floating text",s.items.get(0).name()); assertEquals(0xe000,s.items.get(0).nextOwnerMask()&0xe000);
				assertEquals(0,s.authorizations);
			}
		}
	}
	@Test void missingObservationRequiresOptInAndPreviewBindsFlagAndCategory() throws Exception {
		assertThrows(IllegalArgumentException.class,()->new RemainingScriptMigration.Plan(ROOT,ROOT,ORIGINAL,"UI",ScriptMigration.hash(SOURCE),FOLDER,true));
		for (int mode:new int[]{1,4}) {
			Service s=fixture(true,false); s.metadataMode=mode;
			assertThrows(Exception.class,()->s.migrateRemainingScript(plan(true),SOURCE,false,false,false,null,null));
			var preview=Layout.JSON.fromJson(s.migrateRemainingScript(confirmedChild(),SOURCE,false,false,false,null,null),RemainingScriptMigration.Preview.class);
			assertThrows(Exception.class,()->s.migrateRemainingScript(plan(true),SOURCE,true,true,true,preview.previewHash(),files.resolve("flag-"+mode)));
			s.metadataMode=mode==1?4:1;
			assertThrows(Exception.class,()->s.migrateRemainingScript(confirmedChild(),SOURCE,true,true,true,preview.previewHash(),files.resolve("category-"+mode)));
			assertTrue(s.operations.isEmpty());
		}
		Service s=fixture(true,false);
		var preview=Layout.JSON.fromJson(s.migrateRemainingScript(confirmedChild(),SOURCE,false,false,false,null,null),RemainingScriptMigration.Preview.class);
		assertThrows(Exception.class,()->s.migrateRemainingScript(plan(true),SOURCE,true,true,true,preview.previewHash(),files.resolve("flag-explicit")));
		assertTrue(s.operations.isEmpty());
	}
	@Test void optedInInvalidErrorAndFailedObservationsStillStopBeforeMutation() throws Exception {
		for (int mode:new int[]{2,3,5,6}) {
			Service s=fixture(true,false); s.metadataMode=mode;
			var failure=assertThrows(Exception.class,()->s.migrateRemainingScript(confirmedChild(),SOURCE,false,false,false,null,null));
			assertTrue(failure.getMessage().contains("EXPERIENCE_OBSERVATION_UNKNOWN")); assertTrue(s.operations.isEmpty());
		}
	}
	@Test void confirmationDoesNotStripAnObservedBoundExperience() throws Exception {
		Service s=fixture(true,true);
		var preview=Layout.JSON.fromJson(s.migrateRemainingScript(confirmedChild(),SOURCE,false,false,false,null,null),RemainingScriptMigration.Preview.class);
		assertEquals("observed",preview.observation()); assertEquals(EXP.toLowerCase(Locale.ROOT),preview.experience());
		var result=Layout.JSON.fromJson(s.migrateRemainingScript(confirmedChild(),SOURCE,true,true,true,preview.previewHash(),
			files.resolve("bound-child.jsonl")),RemainingScriptMigration.Recovery.class);
		assertTrue(result.complete()); assertEquals(EXP.toLowerCase(Locale.ROOT),result.experience()); assertEquals(3,s.authorizations);
	}
	@Test void unboundCompileMismatchOrUnknownStopsWithJournalBeforeOriginalRemoval() throws Exception {
		for (int mode:new int[]{2,3,5,6,7}) {
			Service s=fixture(true,false); s.metadataMode=4; s.stageMetadataMode=mode;
			var preview=Layout.JSON.fromJson(s.migrateRemainingScript(confirmedChild(),SOURCE,false,false,false,null,null),RemainingScriptMigration.Preview.class);
			var failure=assertThrows(IOException.class,()->s.migrateRemainingScript(confirmedChild(),SOURCE,true,true,true,preview.previewHash(),
				files.resolve("failed-"+mode+".jsonl")));
			assertTrue(failure.getMessage().contains("experience-readback"),failure.getMessage());
			assertTrue(failure.getMessage().contains(mode==7?"EXPERIENCE_MISMATCH":"EXPERIENCE_OBSERVATION_UNKNOWN"));
			assertEquals(List.of("copy","create","compile"),s.operations);
			assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(ORIGINAL)));
			assertFalse(failure.getMessage().contains("private"));
			assertTrue(java.nio.file.Files.readString(files.resolve("failed-"+mode+".jsonl")).contains("experience-readback"));
		}
	}
	@Test void unboundPostRenameReadbackRejectsNewBoundAssociation() throws Exception {
		Service s=fixture(true,false); s.metadataMode=4; s.stageMetadataMode=1; s.finalStageMetadataMode=7;
		var preview=Layout.JSON.fromJson(s.migrateRemainingScript(confirmedChild(),SOURCE,false,false,false,null,null),RemainingScriptMigration.Preview.class);
		var failure=assertThrows(IOException.class,()->s.migrateRemainingScript(confirmedChild(),SOURCE,true,true,true,preview.previewHash(),
			files.resolve("post-rename.jsonl")));
		assertTrue(failure.getMessage().contains("final-readback")); assertTrue(failure.getMessage().contains("EXPERIENCE_MISMATCH"));
		assertEquals(List.of("copy","create","compile","remove","install"),s.operations); assertEquals(1,s.folder.backups.size());
	}
	@Test void metadataParserDistinguishesSuccessfulMissingFromInvalidLlsd() throws Exception {
		assertEquals("metadata-response-missing",Experience.observeMetadata(CAPS.parseResponse("<llsd><undef/></llsd>",true)).category());
		assertEquals("metadata-response-missing",Experience.observeMetadata(CAPS.parseResponse("<llsd/>",true)).category());
		assertEquals("metadata-field-missing",Experience.observeMetadata(CAPS.parseResponse("<llsd><map/></llsd>",true)).category());
		assertEquals("metadata-field-invalid",Experience.observeMetadata(CAPS.parseResponse("<llsd><map><key>experience</key><undef/></map></llsd>",true)).category());
		assertEquals("metadata-field-invalid",Experience.observeMetadata(CAPS.parseResponse("<llsd><map><key>experience</key><uuid/></map></llsd>",true)).category());
		assertEquals("metadata-error",Experience.observeMetadata(CAPS.parseResponse("<llsd><map><key>error</key><undef/></map></llsd>",true)).category());
		assertEquals("metadata-field-invalid",Experience.observeMetadata(CAPS.parseResponse("<llsd><map><string>wrong</string><string>value</string></map></llsd>",true)).category());
		assertThrows(IOException.class,()->CAPS.parseResponse("<llsd><undef/><undef/></llsd>",true));
		assertThrows(RuntimeException.class,()->CAPS.parseResponse("<llsd><map>",true));
	}
	@Test void inspectReportsSafeTransportAndParserDiagnostics() throws Exception {
		Service s=fixture(true,false);
		var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
		var body=new java.util.concurrent.atomic.AtomicReference<>("<llsd/>");
		var code=new java.util.concurrent.atomic.AtomicInteger(200);
		server.createContext("/metadata",exchange->{
			exchange.getRequestBody().readAllBytes();
			byte[] bytes=body.get().getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(code.get(),bytes.length==0?-1:bytes.length);
			if (bytes.length>0) { exchange.getResponseBody().write(bytes); }
			exchange.close();
		});
		server.start();
		try {
			s.metadataCaps=new CAPS(s.client.region.circuit(),"");
			var field=CAPS.class.getDeclaredField("capabilities"); field.setAccessible(true);
			var capabilities=new LLSDMap();
			capabilities.put("GetMetadata",new LLSDString("http://127.0.0.1:"+server.getAddress().getPort()+"/metadata"));
			field.set(s.metadataCaps,capabilities);
			for (String[] scenario:new String[][]{
				{"<llsd/>","metadata-response-missing","complete","no-values"},
				{"<llsd><undef/></llsd>","metadata-response-missing","complete","undefined"},
				{"<llsd><map/></llsd>","metadata-field-missing","complete","map"},
				{"<llsd><undef/><undef/></llsd>","metadata-request-failed","parsing-response","multiple-values"},
				{"","metadata-request-failed","reading-response","not-parsed"}}) {
				body.set(scenario[0]);
				var result=s.experienceTargetPreflight(ROOT,CHILD,ORIGINAL,"Floating text");
				assertEquals(scenario[1],result.observation());
				assertEquals(new CAPS.MetadataDiagnostics(scenario[2],"no-read-error-observed",scenario[3]),result.metadataDiagnostics());
				assertEquals("unknown",result.status()); assertTrue(s.operations.isEmpty());
			}
			code.set(503); body.set("<llsd><map><key>error</key><string>private-response</string></map></llsd>");
			var failed=s.experienceTargetPreflight(ROOT,CHILD,ORIGINAL,"Floating text");
			assertEquals("metadata-request-failed",failed.observation());
			assertEquals(new CAPS.MetadataDiagnostics("opening-response","not-read","not-parsed"),failed.metadataDiagnostics());
			assertFalse(Layout.JSON.toJson(failed.metadataDiagnostics()).contains("private-response"));
			code.set(200); body.set("<llsd>&private-entity;</llsd>");
			var stderr=new java.io.ByteArrayOutputStream(); var previous=System.err;
			try {
				System.setErr(new java.io.PrintStream(stderr));
				var malformed=s.experienceTargetPreflight(ROOT,CHILD,ORIGINAL,"Floating text");
				assertEquals("metadata-request-failed",malformed.observation());
				assertEquals(new CAPS.MetadataDiagnostics("parsing-response","no-read-error-observed","not-parsed"),
					malformed.metadataDiagnostics());
				assertFalse(Layout.JSON.toJson(malformed.metadataDiagnostics()).contains("private-entity"));
			} finally { System.setErr(previous); }
			assertFalse(stderr.toString(StandardCharsets.UTF_8).contains("private-entity"));
		} finally { server.stop(0); }
	}
	@Test void metadataDiagnosticsExposeScannerSuppressedReadFailureWithoutChangingReturn() throws Exception {
		byte[] prefix="<llsd/>".getBytes(StandardCharsets.UTF_8);
		var stream=new java.io.InputStream() {
			int index;
			@Override public int read() throws IOException {
				if (index<prefix.length) { return prefix[index++]; }
				throw new IOException("private stream detail");
			}
		};
		try (var trace=CAPS.traceMetadata(); var scanner=new Scanner(stream).useDelimiter("\\A")) {
			String read=CAPS.readResponse(scanner,trace);
			assertNull(CAPS.parseResponse(read,true));
			assertEquals("read-error-observed",trace.snapshot().streamRead());
			assertEquals("no-values",trace.snapshot().llsdShape());
			assertFalse(Layout.JSON.toJson(trace.snapshot()).contains("private"));
		}
	}
	@Test void productionPacketsTargetOnlyTheExactPrimAndPreserveBoundOrUnboundExperience() throws Exception {
		for (boolean child:new boolean[]{false,true}) {
			Service s=fixture(child,!child); var plan=plan(child);
			var preview=Layout.JSON.fromJson(s.migrateRemainingScript(plan,SOURCE,false,false,false,null,null),RemainingScriptMigration.Preview.class);
			s.sent.clear(); s.reads=0;
			var result=Layout.JSON.fromJson(s.migrateRemainingScript(plan,SOURCE,true,true,true,preview.previewHash(),
				files.resolve(child?"child.jsonl":"root.jsonl")),RemainingScriptMigration.Recovery.class);
			assertTrue(result.complete()); assertEquals(child?Experience.ZERO:EXP.toLowerCase(Locale.ROOT),result.experience());
			assertEquals(List.of("copy","create","compile","remove","install"),s.operations);
			assertEquals(7,s.reads); assertEquals(5,s.sent.stream().filter(p->p instanceof GetScriptRunning).count());
			assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset||p instanceof ObjectLink||
				p instanceof MultipleObjectUpdate||p instanceof ObjectAdd));
			assertEquals(child?0:3,s.authorizations); assertEquals(5,s.associations);
		}
	}
	@Test void missingExperienceObservationOrForeignChildNeverMutates() throws Exception {
		Service s=fixture(true,false); s.missingMetadata=true;
		assertThrows(Exception.class,()->s.migrateRemainingScript(plan(true),SOURCE,false,false,false,null,null));
		assertTrue(s.operations.isEmpty());
		Service wrongParent=fixture(true,false); wrongParent.childParent=99;
		assertThrows(Exception.class,()->wrongParent.migrateRemainingScript(plan(true),SOURCE,false,false,false,null,null));
		assertTrue(wrongParent.operations.isEmpty());
	}
	@Test void readOnlyPreflightTargetsExactRootOrChildEvenWithoutModify() throws Exception {
		for (boolean child:new boolean[]{false,true}) {
			Service s=fixture(child,!child); s.ownerMask=0;
			var result=s.experienceTargetPreflight(ROOT,child?CHILD:ROOT,ORIGINAL,child?"Floating text":"UI");
			assertEquals(child?Experience.ZERO:EXP.toLowerCase(Locale.ROOT),result.associatedExperience());
			assertEquals(child?"unbound":"bound",result.status()); assertEquals("observed",result.observation());
			assertEquals("observed",result.authorizationStatus()); assertEquals(List.of(EXP.toLowerCase(Locale.ROOT)),result.authorizedExperiences());
			assertEquals(1,s.associations); assertEquals(2,s.reads); assertTrue(s.operations.isEmpty());
			assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof GetScriptRunning||
				p instanceof ScriptReset||p instanceof MoveTaskInventory||p instanceof RezScript||p instanceof UpdateTaskInventory||
				p instanceof RemoveTaskInventory));
			assertFalse(Layout.JSON.toJson(result).contains("private original description"));
		}
		Service child=fixture(true,true);
		var command=Layout.JSON.fromJson(child.primExperienceInspectCommand(null,ROOT,CHILD,ORIGINAL,"Floating text"),Experience.TargetPreflight.class);
		assertEquals("bound",command.status()); assertEquals(EXP.toLowerCase(Locale.ROOT),command.associatedExperience());
	}
	@Test void missingMalformedErrorAndFailedChildMetadataStayUnknown() throws Exception {
		String[] reasons={"metadata-field-missing","metadata-field-invalid","metadata-error",
			"metadata-response-missing","metadata-request-failed","metadata-field-invalid"};
		for (int mode=1;mode<=reasons.length;mode++) {
			Service s=fixture(true,false); s.metadataMode=mode;
			var result=s.experienceTargetPreflight(ROOT,CHILD,ORIGINAL,"Floating text");
			assertNull(result.associatedExperience()); assertEquals("unknown",result.status());
			assertEquals(reasons[mode-1],result.observation()); assertEquals("observed",result.authorizationStatus());
			assertEquals(List.of(EXP.toLowerCase(Locale.ROOT)),result.authorizedExperiences());
			String json=Layout.JSON.toJson(result);
			assertFalse(json.contains(Experience.ZERO)); assertFalse(json.contains("private error"));
			assertEquals(1,s.associations); assertTrue(s.operations.isEmpty());
		}
	}
	@Test void unknownAuthorizationIsNotReportedAsAnEmptyAuthorizedList() throws Exception {
		Service s=fixture(true,true); s.authorization=ExperienceTest.list();
		var empty=s.experienceTargetPreflight(ROOT,CHILD,ORIGINAL,"Floating text");
		assertEquals("observed",empty.authorizationStatus()); assertTrue(empty.authorizedExperiences().isEmpty());
		s.authorization=new LLSDMap();
		var malformed=s.experienceTargetPreflight(ROOT,CHILD,ORIGINAL,"Floating text");
		assertEquals("bound",malformed.status()); assertEquals("unknown",malformed.authorizationStatus());
		assertNull(malformed.authorizedExperiences());
		s.failAuthorization=true;
		var failed=s.experienceTargetPreflight(ROOT,CHILD,ORIGINAL,"Floating text");
		assertEquals("unknown",failed.authorizationStatus()); assertNull(failed.authorizedExperiences());
	}
	@Test void preflightRejectsWrongIdentityNameOrMembershipBeforeMetadataAndDetectsDrift() throws Exception {
		for (int scenario=0;scenario<4;scenario++) {
			Service s=fixture(true,true); if (scenario==0) { s.childParent=99; } if (scenario==1) { s.foreignTarget=true; }
			String item=scenario==2?FOLDER:ORIGINAL,name=scenario==3?"Other":"Floating text";
			assertThrows(IOException.class,()->s.experienceTargetPreflight(ROOT,CHILD,item,name));
			assertEquals(0,s.associations); assertTrue(s.operations.isEmpty());
		}
		Service changed=fixture(true,true); changed.mutateDuringMetadata=true;
		assertThrows(IOException.class,()->changed.experienceTargetPreflight(ROOT,CHILD,ORIGINAL,"Floating text"));
		assertEquals(1,changed.associations); assertTrue(changed.operations.isEmpty());
	}
}
