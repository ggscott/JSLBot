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
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ScriptMigrationIntegrationTest {
	@TempDir Path files;
	static final String ROOT=HudReadTest.ROOT,HUD=HelperInstallTest.SCRIPT,STATE=InventoryHandoffTest.ITEM;
	static final String HELPER=InventoryHandoffTest.FOLDER,CHILD=InventoryHandoffTest.COPY;
	static final String EXPERIENCE=ExperienceTest.EXP;
	static final String SOURCE="default { state_entry() { } }",DESCRIPTION="configuration-literal-not-for-logs";
	static TaskInventory.Item copy(TaskInventory.Item i,String id,String parent,String name,String desc,String asset) {
		return new TaskInventory.Item(id,parent,asset,i.creator(),i.owner(),i.group(),i.baseMask(),i.ownerMask(),
			i.groupMask(),i.everyoneMask(),i.nextOwnerMask(),i.groupOwned(),i.type(),i.inventoryType(),
			i.flags(),i.saleType(),i.salePrice(),name,desc,i.creationDate());
	}
	static class Folder extends InventoryHandoffTest.FakeInventory {
		String folder,name; boolean created; final List<TaskInventory.Item> backups=new ArrayList<>();
		Folder(JSLBot bot,Configuration config) { super(bot,config); }
		@Override public void requireOwnedFolder(LLUUID id) {
			assertTrue(id.equals(new LLUUID(InventoryHandoffTest.FOLDER))||created&&id.equals(new LLUUID(folder)));
		}
		@Override public boolean verifyNewPrimFolder(LLUUID parent,LLUUID id,String name) {
			assertEquals(new LLUUID(InventoryHandoffTest.FOLDER),parent);
			return created&&id.equals(new LLUUID(folder))&&name.equals(this.name);
		}
		@Override public List<TaskInventory.Item> refreshPrimFolderItems(LLUUID id) {
			requireOwnedFolder(id); return List.copyOf(backups);
		}
	}
	static class Service extends StoppedScriptUploadTest.Service {
		final Folder folder; final List<TaskInventory.Item> children=new ArrayList<>();
		final List<String> events=new ArrayList<>(); int compilations,captures; boolean failSecondCompile,lostCopy,driftHelper,startStage;
		String runningItem,expectedSource=SOURCE;
		int permissionDrift;
		int stagedStateReads;
		int associations,authorizationReads,withdrawAt,failCaptureAt;
		int rootReads,childReads;
		boolean fast,delayReadbacks,violateStartupAfterLastInstall,driftAfterCompileScope;
		boolean fingerprinted;
		byte[] childExtras=new byte[0];
		boolean observeCapture,loseProperties;
		String hoverText;
		int expectedBackups=2;
		final Map<Integer,Float> positions=new HashMap<>();
		List<TaskInventory.Item> delayed;
		boolean wrongCompiledExperience,wrongInstalledExperience,wrongOriginalUi,wrongInstalledUi,denyAuthorization,capNextOwner,missingAssociation,unboundAssociation;
		TaskInventory.Item broaden(TaskInventory.Item item,boolean nextOwner) {
			return new TaskInventory.Item(item.id(),item.parent(),item.asset(),item.creator(),item.owner(),item.group(),
				item.baseMask(),item.ownerMask(),nextOwner?0:0x8000,item.everyoneMask(),nextOwner?0x82000:item.nextOwnerMask(),
				item.groupOwned(),item.type(),item.inventoryType(),item.flags(),item.saleType(),item.salePrice(),
				item.name(),item.description(),item.creationDate());
		}
		Layout.Snapshot baseline;
		Service(InventoryHandoffTest.Bot bot,Configuration config,Folder folder) { super(bot,config); this.folder=folder; }
		String migrateScripts(Prims.ScriptManifest m,String parent,boolean execute,boolean confirm,String hash,Path journal) throws Exception {
			return migrateScripts(m,parent,execute,confirm,hash,journal,EXPERIENCE,0,false);
		}
		@Override protected LLSDMap experienceRequest(Regional region,String capability,String suffix,LLSDMap body) {
			if (capability.equals("GetCreatorExperiences")) {
				authorizationReads++; return denyAuthorization||withdrawAt>0&&authorizationReads>=withdrawAt?ExperienceTest.list():ExperienceTest.list(EXPERIENCE);
			}
			assertEquals("GetMetadata",capability); associations++;
			String id=Experience.uuid(body.get("item-id"),false);
			TaskInventory.Item item=items.stream().filter(i->i.id().equalsIgnoreCase(id)).findFirst().orElseThrow();
			boolean installed=!item.name().startsWith("!!migration_");
			if (missingAssociation) { return new LLSDMap(); }
			if (item.name().equals("UI")&&(item.id().equalsIgnoreCase(InventoryHandoffTest.OFFER)?wrongOriginalUi:wrongInstalledUi)) {
				return ExperienceTest.association(ROOT);
			}
			return ExperienceTest.association(unboundAssociation?Experience.ZERO:
				(installed&&wrongInstalledExperience||!installed&&wrongCompiledExperience)?ROOT:EXPERIENCE);
		}
		@Override public Capture.Meta probeHelper(String root) { return new Capture.Meta(ROOT,HudReadTest.WEARER,0,fingerprinted?baseline.primCount():2); }
		@Override protected List<WarmEdits.Binding> migrationBindings(String root) {
			return fingerprinted?baseline.prims().stream().map(p->new WarmEdits.Binding(p.uuid(),p.faceCount())).toList():super.migrationBindings(root);
		}
		@Override public Layout.Snapshot captureHUD(String selector,String runtime) {
			captures++;
			if (captures==failCaptureAt) { throw new IllegalStateException("Synthetic layout drift"); }
			if (violateStartupAfterLastInstall&&captures==5) {
				runningItem=items.stream().filter(item->item.name().equals("HUD")).findFirst().orElseThrow().id();
			}
			if (observeCapture) {
				var prims=new ArrayList<Layout.Prim>();
				for (Layout.Prim prim:baseline.prims()) {
					primReadCommand(new CommandEvent(client,client.region,"primRead",Map.of(),null),prim.uuid());
					var object=client.region.getObject(new LLUUID(prim.uuid())); var state=object.primState;
					prims.add(new Layout.Prim(prim.link(),prim.uuid(),Integer.toUnsignedLong(object.id.value),
						object.fullProperties.name(),object.fullProperties.description(),state.position(),state.rotation(),state.scale(),
						state.shape(),prim.faceCount(),new TextureEntry(Base64.getDecoder().decode(state.textureEntry())).faces(prim.faceCount()),
						hoverText!=null&&prim.link()==1?new Layout.Text(hoverText,new Layout.Vec(1,1,1),1):state.text(),
						state.textureEntry(),state.mediaUrl()));
				}
				return new Layout.Snapshot(1,ROOT.toLowerCase(Locale.ROOT),null,0,client.region.handle(),runtime,
					System.currentTimeMillis(),prims.size(),prims);
			}
			return baseline;
		}
		@Override public List<TaskInventory.Item> taskList(String selector) {
			if (selector.equalsIgnoreCase(ROOT)) { rootReads++; } else { childReads++; }
			if (selector.equalsIgnoreCase(ROOT)&&delayed!=null) {
				List<TaskInventory.Item> value=delayed; delayed=null; return value;
			}
			return selector.equalsIgnoreCase(ROOT)?List.copyOf(items):
				fingerprinted&&!selector.equalsIgnoreCase(CHILD)?List.of():List.copyOf(children);
		}
		@Override public boolean scriptRunning(String target,String id) {
			for (int i=0;i<items.size();i++) {
				var item=items.get(i);
				if (item.id().equalsIgnoreCase(id)&&item.name().startsWith("!!migration_")) {
					if (++stagedStateReads==2&&permissionDrift==4) { items.set(i,broaden(item,false)); }
				}
			}
			return id.equalsIgnoreCase(HELPER)||id.equalsIgnoreCase(runningItem);
		}
		@Override protected Map<String,Boolean> scriptRunningBatch(Map<String,TaskInventory.Item> scripts) {
			Map<String,Boolean> states=super.scriptRunningBatch(scripts);
			if (driftAfterCompileScope&&events.contains("stage")&&!events.contains("compile")) {
				driftAfterCompileScope=false;
				int index=0;
				while (!items.get(index).id().equalsIgnoreCase(HELPER)) { index++; }
				var helper=items.get(index);
				items.set(index,copy(helper,helper.id(),helper.parent(),helper.name(),"changed helper",helper.asset()));
			}
			return states;
		}
		@Override protected void send(Regional region,Message packet) {
			if (loseProperties&&packet instanceof ObjectSelect) { sent.add(packet); return; }
			if (packet instanceof RequestMultipleObjects refresh) {
				sent.add(packet); var reply=new ObjectUpdate(); reply.bobjectdata=new ArrayList<>();
				for (var requested:refresh.bobjectdata) {
					var object=region.getObject(requested.vid.value); var data=new ObjectUpdate_bObjectData();
					data.vid=object.id; data.vfullid=object.fullid; data.vpcode=new U8(9);
					if (fingerprinted) { data.vcrc=new U32(1000+object.id.value); }
					data.vparentid=new U32(object.primState.parentId()); data.vownerid=object.updateOwner;
					if (object.id.value==43) { data.vextraparams.value=childExtras; }
					if (observeCapture) { data.vtextureentry.value=new byte[47]; }
					if (hoverText!=null&&object.id.value==42) {
						data.vtext=new Variable1(hoverText); Arrays.fill(data.vtextcolor.values,0,3,(byte)255);
					}
					data.vscale=new LLVector3(1,1,1);
					data.vobjectdata.value=java.nio.ByteBuffer.allocate(60).order(java.nio.ByteOrder.LITTLE_ENDIAN)
						.putFloat(positions.getOrDefault(object.id.value,0f)).array();
					reply.bobjectdata.add(data);
				}
				objects().objectUpdateUDPImmediate(new UDPEvent(client,region,reply,"ObjectUpdate"));
			} else if (packet instanceof CreateInventoryFolder create) {
				sent.add(packet); events.add("folder");
				folder.folder=create.bfolderdata.vfolderid.toUUIDString();
				folder.name=PrimTracking.string(create.bfolderdata.vname.value); folder.created=true;
			} else if (packet instanceof MoveTaskInventory move) {
				sent.add(packet); events.add("copy");
				assertEquals(42,move.binventorydata.vlocalid.value); assertEquals(new LLUUID(folder.folder),move.bagentdata.vfolderid);
				var original=items.stream().filter(i->new LLUUID(i.id()).equals(move.binventorydata.vitemid)).findFirst().orElseThrow();
				assertTrue((original.baseMask()&original.ownerMask()&0x8000)!=0);
				if (!lostCopy) { folder.backups.add(copy(original,UUID.randomUUID().toString(),folder.folder,original.name(),original.description(),original.asset())); }
			} else if (packet instanceof RezScript rez) {
				sent.add(packet); events.add("stage");
				if (fast&&delayReadbacks) { delayed=List.copyOf(items); }
				assertEquals(expectedBackups,folder.backups.size(),"Every protected original must be backed up first");
				assertEquals(0,rez.bupdateblock.venabled.value,"Never run default script state_entry");
				assertEquals(42,rez.bupdateblock.vobjectlocalid.value);
				var created=HelperInstallTest.script(UUID.randomUUID().toString(),PrimTracking.string(rez.binventoryblock.vname.value),0xe000);
				if (fast) { created=copy(created,created.id(),created.parent(),created.name(),PrimTracking.string(rez.binventoryblock.vdescription.value),created.asset()); }
				items.add(permissionDrift==1?broaden(created,false):created);
			} else if (packet instanceof RemoveTaskInventory remove) {
				sent.add(packet); events.add("remove");
				if (!fast) { assertEquals(expectedBackups,compilations,"Every source must compile before any removal"); }
				if (fast&&delayReadbacks) { delayed=List.copyOf(items); }
				assertTrue(items.removeIf(i->new LLUUID(i.id()).equals(remove.binventorydata.vitemid)));
			} else if (packet instanceof UpdateTaskInventory update) {
				sent.add(packet);
				assertEquals(new LLUUID(),update.binventorydata.vtransactionid,"Existing-item metadata rename, not an asset/start operation");
				int index=-1;
				for (int n=0;n<items.size();n++) { if (new LLUUID(items.get(n).id()).equals(update.binventorydata.vitemid)) { index=n; } }
				assertTrue(index>=0);
				var old=items.get(index);
				String name=PrimTracking.string(update.binventorydata.vname.value),desc=PrimTracking.string(update.binventorydata.vdescription.value);
				if (old.name().equals(name)) {
					events.add("permissions");
					assertTrue(Set.of("HUD","LSHUD_State","UI","Attacher").contains(name));
					assertFalse(old.id().equalsIgnoreCase(HUD)||old.id().equalsIgnoreCase(STATE));
					int next=capNextOwner?old.nextOwnerMask():update.binventorydata.vnextownermask.value;
					items.set(index,new TaskInventory.Item(old.id(),old.parent(),old.asset(),old.creator(),old.owner(),old.group(),
						old.baseMask(),old.ownerMask(),old.groupMask(),old.everyoneMask(),next,old.groupOwned(),
						old.type(),old.inventoryType(),old.flags(),old.saleType(),old.salePrice(),name,desc,old.creationDate()));
					assertEquals(update.binventorydata.vcrc.value,PrimPackets.crc(new TaskInventory.Item(old.id(),old.parent(),old.asset(),
						old.creator(),old.owner(),old.group(),old.baseMask(),old.ownerMask(),old.groupMask(),old.everyoneMask(),
						update.binventorydata.vnextownermask.value,old.groupOwned(),old.type(),old.inventoryType(),old.flags(),
						old.saleType(),old.salePrice(),name,desc,old.creationDate())));
					return;
				}
				events.add("rename");
				assertTrue(items.stream().noneMatch(i->i.name().equals(name)),"Old exact name must be removed before binding");
				if (fast&&delayReadbacks) { delayed=List.copyOf(items); }
				if (fast) {
					int next=capNextOwner?old.nextOwnerMask():update.binventorydata.vnextownermask.value;
					items.set(index,new TaskInventory.Item(old.id(),old.parent(),old.asset(),old.creator(),old.owner(),old.group(),
						old.baseMask(),old.ownerMask(),old.groupMask(),old.everyoneMask(),next,old.groupOwned(),
						old.type(),old.inventoryType(),old.flags(),old.saleType(),old.salePrice(),name,desc,old.creationDate()));
				} else { items.set(index,copy(old,old.id(),old.parent(),name,desc,old.asset())); }
				if (!capNextOwner) { assertEquals(PrimPackets.crc(items.get(index)),update.binventorydata.vcrc.value); }
				if (permissionDrift==3) { items.set(index,broaden(items.get(index),true)); }
			} else { super.send(region,packet); }
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap body,byte[] source) throws IOException {
			compilations++; events.add("compile");
			assertFalse(((LLSDBoolean)body.get("is_script_running")).get());
			assertEquals(new LLUUID(EXPERIENCE),((LLSDUUID)body.get("experience")).toLLUUID());
			assertFalse(body.containsKey("experience_id"));
			assertEquals(new LLUUID(ROOT),((LLSDUUID)body.get("task_id")).toLLUUID());
			if (!fast) {
				assertTrue(items.stream().anyMatch(i->i.name().equals("HUD")));
				assertTrue(items.stream().anyMatch(i->i.name().equals("LSHUD_State")));
			}
			String id=((LLSDUUID)body.get("item_id")).toLLUUID().toUUIDString();
			int index=-1;
			for (int n=0;n<items.size();n++) { if (items.get(n).id().equalsIgnoreCase(id)) { index=n; } }
			assertTrue(index>=0); var stage=items.get(index);
			assertTrue(stage.name().startsWith("!!migration_")); assertEquals(expectedSource,new String(source,java.nio.charset.StandardCharsets.UTF_8));
			if (failSecondCompile&&compilations==2) { throw new IOException("compiler echoed "+DESCRIPTION+" "+SOURCE); }
			String asset=UUID.randomUUID().toString();
			items.set(index,copy(stage,stage.id(),stage.parent(),stage.name(),stage.description(),asset));
			if (permissionDrift==2) { items.set(index,broaden(items.get(index),false)); }
			if (startStage) { runningItem=stage.id(); }
			if (driftHelper) {
				var helper=items.get(2); items.set(2,copy(helper,helper.id(),helper.parent(),helper.name(),"helper drift",helper.asset()));
			}
			LLSDMap result=new LLSDMap(); result.put("state",new LLSDString("complete"));
			result.put("compiled",new LLSDBoolean(true)); result.put("new_asset",new LLSDUUID(new LLUUID(asset))); return result;
		}
	}
	Service fixture() throws Exception {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); config.put("refreshTimeoutMillis","30");
		var bot=new InventoryHandoffTest.Bot(config); var folder=new Folder(bot,config); bot.inventory=folder;
		var s=new Service(bot,config,folder); s.root(ROOT,42,0,HudReadTest.WEARER,null);
		s.items.add(copy(HelperInstallTest.script(HUD,"HUD",565248),HUD,ROOT,"HUD",DESCRIPTION,InventoryHandoffTest.HIDDEN_ASSET));
		s.items.add(HelperInstallTest.script(STATE,"LSHUD_State",565248));
		s.items.add(HelperInstallTest.script(HELPER,"JSLPrimCapture",0x7fffffff));
		s.items.add(HelperInstallTest.script(InventoryHandoffTest.OFFER,"UI",565248));
		s.items.add(HelperInstallTest.script(HudReadTest.OWNER,"Attacher",565248));
		var child=new ObjectUpdate_bObjectData(); child.vid=new U32(43); child.vfullid=new LLUUID(CHILD);
		child.vparentid=new U32(42); child.vpcode=new U8(9); child.vscale=new LLVector3(1,1,1);
		child.vownerid=new LLUUID(HudReadTest.WEARER); child.vobjectdata.value=new byte[60];
		bot.region.getObject(43).requested=true; var update=new ObjectUpdate(); update.bobjectdata=List.of(child);
		s.objects().objectUpdateUDPImmediate(new UDPEvent(bot,bot.region,update,"ObjectUpdate"));
		s.children.add(copy(HelperInstallTest.script(UUID.randomUUID().toString(),"ChildRuntime",565248),
			UUID.randomUUID().toString(),CHILD,"ChildRuntime","",InventoryHandoffTest.HIDDEN_ASSET));
		var faces=new ArrayList<Layout.Face>();
		for (int i=0;i<6;i++) { faces.add(new Layout.Face(i,InventoryHandoffTest.HIDDEN_ASSET,new Layout.Vec(1,1,1),1.,0.,false,1.,1.,0.,0.,0.)); }
		var prims=new ArrayList<Layout.Prim>();
		for (int link=1;link<=2;link++) {
			String uuid=(link==1?ROOT:CHILD).toLowerCase(Locale.ROOT);
			prims.add(new Layout.Prim(link,uuid,41+link,"prim","",new Layout.Vec(0,0,0),new Layout.Rotation(0,0,0,1),
				new Layout.Vec(1,1,1),PrimPackets.boxShape(),6,faces,new Layout.Text("",new Layout.Vec(1,1,1),0),"",""));
		}
		s.baseline=new Layout.Snapshot(1,ROOT.toLowerCase(Locale.ROOT),null,0,1,"reindexed-awaiting-script-migration",0,2,prims); return s;
	}
	void eightyTwoPrims(Service s) {
		var prims=new ArrayList<>(s.baseline.prims());
		for (int local=44;local<124;local++) {
			String uuid=String.format("abcde123-0000-0000-0000-%012d",local);
			var data=new ObjectUpdate_bObjectData(); data.vid=new U32(local); data.vfullid=new LLUUID(uuid);
			data.vparentid=new U32(42); data.vpcode=new U8(9); data.vscale=new LLVector3(1,1,1);
			data.vownerid=new LLUUID(HudReadTest.WEARER); data.vobjectdata.value=new byte[60];
			s.client.region.getObject(local).requested=true;
			var packet=new ObjectUpdate(); packet.bobjectdata=List.of(data);
			s.objects().objectUpdateUDPImmediate(new UDPEvent(s.client,s.client.region,packet,"ObjectUpdate"));
			var p=prims.get(1);
			prims.add(new Layout.Prim(prims.size()+1,uuid,local,p.name(),p.description(),p.position(),p.rotation(),
				p.scale(),p.shape(),p.faceCount(),p.faces(),p.text(),p.textureEntry(),p.mediaUrl()));
		}
		s.baseline=new Layout.Snapshot(1,ROOT.toLowerCase(Locale.ROOT),null,0,1,"reindexed-awaiting-script-migration",0,82,prims);
	}
	Prims.ScriptManifest manifest(Service s) throws Exception {
		Path baseline=files.resolve("measured.json"),source=files.resolve("built.lsl");
		Files.writeString(baseline,Layout.JSON.toJson(s.baseline)); Files.writeString(source,SOURCE);
		String hash=ScriptMigration.hash(Files.readAllBytes(source));
		return new Prims.ScriptManifest(1,ROOT,baseline.toString(),ScriptMigration.hash(Files.readAllBytes(baseline)),
			List.of(new Prims.ScriptSource("HUD",HUD,source.toString(),hash),new Prims.ScriptSource("LSHUD_State",STATE,source.toString(),hash)));
	}
	Prims.ScriptManifest uiManifest(Service s) throws Exception {
		var base=manifest(s); var source=base.scripts().get(0);
		return new Prims.ScriptManifest(base.version(),base.root(),base.baseline(),base.baselineSha256(),List.of(
			new Prims.ScriptSource("UI",InventoryHandoffTest.OFFER,source.file(),source.sha256()),
			new Prims.ScriptSource("Attacher",HudReadTest.OWNER,source.file(),source.sha256())));
	}
	String digest(Service s,Prims.ScriptManifest m) throws Exception {
		return digest(s,m,0);
	}
	String digest(Service s,Prims.ScriptManifest m,int nextOwnerBits) throws Exception {
		String preview=s.migrateScripts(m,InventoryHandoffTest.FOLDER,false,false,null,null,EXPERIENCE,nextOwnerBits,false);
		assertTrue(s.events.isEmpty(),"Preview sends no inventory/script mutations");
		return Layout.JSON.fromJson(preview,com.google.gson.JsonObject.class).get("previewHash").getAsString();
	}
	@Test void stagedHudItemUsesReviewedWrapperEvenWhenInventoryNameDiffersFromIncludedFile() throws Exception {
		Service s=fixture(); s.expectedBackups=1;
		var manifest=manifest(s); var hud=manifest.scripts().get(0);
		String editor="#include \"GPHUD/LSL/LSHUD.lsl\"";
		s.expectedSource=FirestormScript.pack(editor,SOURCE); Path upload=Path.of(hud.file());
		Files.writeString(upload,s.expectedSource);
		assertThrows(IllegalArgumentException.class,()->digest(s,manifest),"Expansion-only hash cannot authorize the combined upload");
		var entry=new Prims.ScriptSource("HUD",hud.item(),hud.file(),ScriptMigration.hash(Files.readAllBytes(upload)));
		var reviewed=new Prims.ScriptManifest(1,ROOT,manifest.baseline(),manifest.baselineSha256(),List.of(entry));
		String preview=digest(s,reviewed); Path journal=files.resolve("paired.jsonl");
		Files.writeString(upload,FirestormScript.pack(editor+"\n",SOURCE));
		assertThrows(IllegalArgumentException.class,()->s.migrateScripts(reviewed,InventoryHandoffTest.FOLDER,true,true,preview,journal));
		assertTrue(s.events.isEmpty(),"Changing only the wrapper must fail before staging");
		Files.writeString(upload,s.expectedSource);
		assertTrue(Layout.parse(s.migrateScripts(reviewed,InventoryHandoffTest.FOLDER,true,true,preview,journal),ScriptMigration.Recovery.class).complete());
		assertEquals(1,s.compilations); assertFalse(Files.readString(journal).contains(editor));
	}
	Prims.ScriptManifest capturedManifest(Service s) throws Exception {
		s.fingerprinted=true; s.observeCapture=true; s.expectedBackups=1; s.hoverText="Stopped HUD status";
		s.childExtras=MigrationFingerprintTest.extra(0x20,1);
		var input=manifest(s); Path path=files.resolve("captured-"+UUID.randomUUID()+".json");
		var event=new CommandEvent(s.client,s.client.region,"hudCapture",Map.of(),null); event.localConsole(true);
		String receipt=s.hudCaptureCommand(event,
			ROOT,path.toString(),"reindexed-awaiting-script-migration");
		String hash=ScriptMigration.hash(Files.readAllBytes(path));
		assertTrue(receipt.contains("sha256="+hash)); assertTrue(receipt.contains("registered-same-process-not-cold-trusted"),receipt);
		return new Prims.ScriptManifest(1,ROOT,path.toString(),hash,List.of(input.scripts().get(0)));
	}
	@Test void fileBackedHudCaptureIsReusedByAColdSingleScriptMigrationAndSubsequentWarmMigration() throws Exception {
		var s=fixture(); eightyTwoPrims(s); var manifest=capturedManifest(s);
		assertEquals(1,s.captures); assertTrue(s.events.isEmpty(),"Capture never mutates inventory or scripts");
		var first=Layout.parse(s.migrateScripts(manifest,InventoryHandoffTest.FOLDER,true,true,digest(s,manifest,0xe000),
			files.resolve("captured-first.jsonl"),EXPERIENCE,0xe000,true),ScriptMigration.Recovery.class);
		assertTrue(first.complete()); assertEquals(1,s.captures,"Do not capture again merely to validate the capture file");
		assertEquals(1L,first.performance().requests().get("cachedCaptureReuses"));
		assertEquals(1L,first.performance().requests().get("deepScopeReads"),"Capture does not certify scripts stopped");
		assertEquals(81,s.childReads); assertEquals(82,first.fingerprint().prims().size());
		assertFalse(first.performance().requests().containsKey("fullCaptures"));
		assertEquals(manifest.baselineSha256(),first.baselineSha256());
		assertEquals(0xe000,first.replacements().get(0).nextOwnerAfter()&0xe000);
		System.out.println("Synthetic captured 82-prim single-script migration: "+first.performance().requests());
		s.folder.backups.clear(); s.folder.created=false; s.events.clear(); s.compilations=0; s.childReads=0;
		var source=manifest.scripts().get(0);
		var current=new Prims.ScriptSource("HUD",s.items.stream().filter(i->i.name().equals("HUD")).findFirst().orElseThrow().id(),
			source.file(),source.sha256());
		var warm=new Prims.ScriptManifest(1,ROOT,manifest.baseline(),manifest.baselineSha256(),List.of(current));
		var next=Layout.parse(s.migrateScripts(warm,InventoryHandoffTest.FOLDER,true,true,digest(s,warm,0xe000),
			files.resolve("captured-warm.jsonl"),EXPERIENCE,0xe000,true),ScriptMigration.Recovery.class);
		assertTrue(next.complete()); assertEquals(1,s.captures); assertEquals(0,s.childReads);
		assertFalse(next.performance().requests().containsKey("deepScopeReads"));
		assertFalse(next.performance().requests().containsKey("fullCaptures"));
		assertEquals(2L,next.performance().requests().get("fingerprintBoundaryReads"));
		assertTrue(next.performance().requests().get("cachedGeometryChecks")>0);
		System.out.println("Synthetic warm 82-prim single-script migration: "+next.performance().requests());
		assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset));
	}
	@Test void changedCaptureFileBytesRequireOneDeepCaptureEvenWhenTheParsedLayoutIsUnchanged() throws Exception {
		var s=fixture(); var original=capturedManifest(s);
		Files.writeString(Path.of(original.baseline()),"\n",StandardOpenOption.APPEND);
		var changed=new Prims.ScriptManifest(1,ROOT,original.baseline(),ScriptMigration.hash(Files.readAllBytes(Path.of(original.baseline()))),
			original.scripts());
		var result=Layout.parse(s.migrateScripts(changed,InventoryHandoffTest.FOLDER,true,true,digest(s,changed),
			files.resolve("changed-file.jsonl")),ScriptMigration.Recovery.class);
		assertTrue(result.complete()); assertEquals(2,s.captures);
		assertEquals(1L,result.performance().requests().get("fullCaptures"));
		assertEquals(1L,result.performance().requests().get("captureCacheEscalations"));
		assertTrue(result.performance().escalations().contains("captured-baseline-baseline-sha256-mismatch"));
	}
	@Test void capturedGeometryOrExtraParameterDriftCannotAuthorizeSingleScriptMutation() throws Exception {
		for (boolean geometry:new boolean[]{true,false}) {
			var s=fixture(); var manifest=capturedManifest(s);
			if (geometry) { s.positions.put(43,1f); } else { s.childExtras=MigrationFingerprintTest.extra(0x20,2); }
			String hash=digest(s,manifest);
			assertThrows(IllegalStateException.class,()->s.migrateScripts(manifest,InventoryHandoffTest.FOLDER,true,true,hash,
				files.resolve("capture-drift-"+geometry+".jsonl")));
			assertTrue(s.events.isEmpty(),"Drift must refuse before any backup/stage/compile/remove");
			assertEquals(0,s.compilations);
		}
	}
	@Test void capturedBaselinesAreNotTrustedAfterLoginChangeOrLostBoundaryReplies() throws Exception {
		var s=fixture(); var manifest=capturedManifest(s); s.client.session=LLUUID.random();
		var result=Layout.parse(s.migrateScripts(manifest,InventoryHandoffTest.FOLDER,true,true,digest(s,manifest),
			files.resolve("new-login.jsonl")),ScriptMigration.Recovery.class);
		assertEquals(2,s.captures); assertEquals(1L,result.performance().requests().get("fullCaptures"));
		assertTrue(result.performance().escalations().contains("captured-baseline-connection-or-login-changed"));
		s=fixture(); manifest=capturedManifest(s); s.loseProperties=true;
		var lost=s; var input=manifest; String hash=digest(s,manifest);
		assertThrows(IllegalStateException.class,()->lost.migrateScripts(input,InventoryHandoffTest.FOLDER,true,true,hash,
			files.resolve("lost-boundary.jsonl")));
		assertTrue(s.events.isEmpty()); assertEquals(0,s.compilations);
	}
	Path fastBackups(Service s,Prims.ScriptManifest m,String suffix) throws Exception {
		Path prior=files.resolve("prior-"+suffix+".jsonl"); s.failSecondCompile=true;
		assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,digest(s,m),prior));
		s.items.removeIf(i->i.name().startsWith("!!migration_"));
		s.failSecondCompile=false; s.fast=true; s.compilations=0; s.rootReads=0; s.childReads=0; s.associations=0;
		s.authorizationReads=0; s.events.clear(); s.sent.clear(); return prior;
	}
	String fastPreview(Service s,Prims.ScriptManifest m,Path prior,int bits) throws Exception {
		String preview=s.migrateScriptsFast(m,s.folder.folder,prior,false,false,null,null,EXPERIENCE,bits,false);
		assertFalse(preview.contains(SOURCE)); assertFalse(preview.contains(DESCRIPTION));
		return Layout.JSON.fromJson(preview,com.google.gson.JsonObject.class).get("previewHash").getAsString();
	}
	@Test void fastMigrationUsesOnlyRootReadsAndInstallsEachBeforeTheNextCompile() throws Exception {
		var s=fixture(); var m=manifest(s); Path prior=fastBackups(s,m,"success");
		var children=List.copyOf(s.children); int captures=s.captures; String hash=fastPreview(s,m,prior,0xe000);
		s.rootReads=0; s.childReads=0; s.events.clear();
		Path journal=files.resolve("fast-success.jsonl");
		String json=s.migrateScriptsFast(m,s.folder.folder,prior,true,true,hash,journal,EXPERIENCE,0xe000,true);
		var result=Layout.JSON.fromJson(json,FastScriptMigration.Recovery.class);
		assertTrue(result.complete()); assertEquals(2,result.installed().size()); assertEquals(12,s.rootReads);
		assertEquals(0,s.childReads); assertEquals(captures,s.captures); assertEquals(children,s.children);
		assertEquals(List.of("stage","compile","remove","rename","stage","compile","remove","rename"),s.events);
		assertEquals(2,s.associations); assertTrue(s.authorizationReads>=3);
		assertTrue(result.installed().stream().allMatch(i->(i.nextOwnerMask()&0xe000)==0xe000));
		assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset||p instanceof ObjectLink||
			p instanceof MoveTaskInventory||p instanceof CreateInventoryFolder));
		assertFalse(json.contains(SOURCE)); assertFalse(Files.readString(journal).contains(DESCRIPTION));
	}
	@Test void uiAndAttacherCanUseTheFastPathWithPriorBackupsAndPreservedUiExperience() throws Exception {
		var s=fixture(); var m=uiManifest(s); Path prior=fastBackups(s,m,"ui-attacher");
		String hash=fastPreview(s,m,prior,0xe000);
		var result=Layout.parse(s.migrateScriptsFast(m,s.folder.folder,prior,true,true,hash,
			files.resolve("fast-ui.jsonl"),EXPERIENCE,0xe000,true),FastScriptMigration.Recovery.class);
		assertTrue(result.complete()); assertEquals(List.of("UI","Attacher"),result.installed().stream().map(FastScriptMigration.Installed::name).toList());
		assertTrue(result.installed().stream().allMatch(i->(i.nextOwnerMask()&0xe000)==0xe000));
		assertEquals(5,s.associations,"Original UI is checked twice and installed UI once in addition to compiled stages");
	}
	@Test void fastUiExperienceMismatchAbortsWithoutRetry() throws Exception {
		for (boolean installed:new boolean[]{false,true}) {
			var s=fixture(); var m=uiManifest(s); Path prior=fastBackups(s,m,"ui-mismatch-"+installed);
			String hash=fastPreview(s,m,prior,0); s.wrongOriginalUi=!installed; s.wrongInstalledUi=installed;
			Path journal=files.resolve("fast-ui-mismatch-"+installed+".jsonl");
			assertThrows(Exception.class,()->s.migrateScriptsFast(m,s.folder.folder,prior,true,true,hash,journal,EXPERIENCE,0,false));
			assertEquals(installed?1:0,s.events.stream().filter("remove"::equals).count());
			assertEquals(installed?1:0,s.events.stream().filter("stage"::equals).count());
			assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(HudReadTest.OWNER)));
			if (installed) {
				var lines=Files.readAllLines(journal);
				var last=Layout.parse(lines.get(lines.size()-1),FastScriptMigration.Recovery.class);
				assertFalse(last.complete()); assertNotNull(last.stagedItem());
			}
		}
	}
	@Test void fastMigrationStopsOnAssociationOrCappedPermissionsWithoutRetry() throws Exception {
		for (boolean cap:new boolean[]{false,true}) {
			var s=fixture(); var m=manifest(s); Path prior=fastBackups(s,m,"failure-"+cap);
			String hash=fastPreview(s,m,prior,0xe000); s.events.clear();
			s.wrongCompiledExperience=!cap; s.capNextOwner=cap;
			Path journal=files.resolve("fast-failure-"+cap+".jsonl");
			var error=assertThrows(Exception.class,()->s.migrateScriptsFast(m,s.folder.folder,prior,true,true,hash,journal,EXPERIENCE,0xe000,true));
			assertFalse(error.getMessage().contains(SOURCE)); assertFalse(error.getMessage().contains(DESCRIPTION));
			assertEquals(1,s.events.stream().filter("stage"::equals).count());
			assertEquals(cap?1:0,s.events.stream().filter("remove"::equals).count());
			assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(STATE)));
			String last=Files.readAllLines(journal).get(Files.readAllLines(journal).size()-1);
			assertTrue(last.contains(cap?"install-pending":"experience-readback"));
			if (cap) {
				var recovery=Layout.JSON.fromJson(last,FastScriptMigration.Recovery.class);
				assertEquals("NEXT_OWNER_BITS_NOT_READ_BACK",recovery.errorCode());
				assertEquals(0xe000,recovery.missingNextOwnerBits());
			}
		}
	}
	@Test void fastStartupViolationStopsBeforeOriginalRemovalAndReportsPossibleCallbacks() throws Exception {
		var s=fixture(); var m=manifest(s); Path prior=fastBackups(s,m,"running");
		String hash=fastPreview(s,m,prior,0); s.startStage=true;
		Path journal=files.resolve("fast-running.jsonl");
		var error=assertThrows(Exception.class,()->s.migrateScriptsFast(m,s.folder.folder,prior,true,true,hash,journal,EXPERIENCE,0,false));
		assertTrue(error.getMessage().contains("STAGE_RUNNING_CALLBACKS_MAY_HAVE_EXECUTED"));
		assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(HUD)));
		assertFalse(s.events.contains("remove"));
	}
	@Test void fastModeRetriesOnlyStaleReadbacksNotMutations() throws Exception {
		var s=fixture(); var m=manifest(s); Path prior=fastBackups(s,m,"delayed");
		String hash=fastPreview(s,m,prior,0); s.delayReadbacks=true; s.rootReads=0; s.events.clear();
		var result=Layout.JSON.fromJson(s.migrateScriptsFast(m,s.folder.folder,prior,true,true,hash,
			files.resolve("delayed.jsonl"),EXPERIENCE,0,false),FastScriptMigration.Recovery.class);
		assertTrue(result.complete()); assertEquals(18,s.rootReads);
		assertEquals(List.of("stage","compile","remove","rename","stage","compile","remove","rename"),s.events);
	}
	@Test void fastPreviewRejectsChangedOrUnboundBackups() throws Exception {
		var s=fixture(); var m=manifest(s); Path prior=fastBackups(s,m,"backup");
		s.folder.backups.remove(0);
		assertThrows(Exception.class,()->fastPreview(s,m,prior,0));
		assertTrue(s.events.isEmpty());
	}
	@Test void fastGuardsRejectMissingConfirmationAndUnauthorizedOrNonprivateStages() throws Exception {
		for (boolean withdrawn:new boolean[]{false,true}) {
			var s=fixture(); var m=manifest(s); Path prior=fastBackups(s,m,"guard-"+withdrawn);
			String hash=fastPreview(s,m,prior,0xe000); s.events.clear();
			assertThrows(Exception.class,()->s.migrateScriptsFast(m,s.folder.folder,prior,true,true,hash,
				files.resolve("unconfirmed-"+withdrawn+".jsonl"),EXPERIENCE,0xe000,false));
			assertTrue(s.events.isEmpty());
			s.authorizationReads=0; s.withdrawAt=withdrawn?2:0; s.permissionDrift=withdrawn?0:1;
			Path journal=files.resolve("guard-"+withdrawn+".jsonl");
			assertThrows(Exception.class,()->s.migrateScriptsFast(m,s.folder.folder,prior,true,true,hash,journal,EXPERIENCE,0xe000,true));
			assertEquals(List.of("stage"),s.events);
			assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(HUD)));
			assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(STATE)));
			assertFalse(Files.readString(journal).contains(SOURCE));
		}
	}
	@Test void fastPartialFailureCanResumeOnlyRemainingOriginalAfterInspection() throws Exception {
		var s=fixture(); var m=manifest(s); Path prior=fastBackups(s,m,"partial");
		String hash=fastPreview(s,m,prior,0); s.failSecondCompile=true;
		Path journal=files.resolve("partial.jsonl");
		assertThrows(Exception.class,()->s.migrateScriptsFast(m,s.folder.folder,prior,true,true,hash,journal,EXPERIENCE,0,false));
		assertFalse(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(HUD)));
		assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(STATE)));
		assertEquals(2,s.events.stream().filter("stage"::equals).count());
		s.items.removeIf(i->i.name().startsWith("!!migration_")); s.failSecondCompile=false; s.compilations=0; s.events.clear();
		var remaining=new Prims.ScriptManifest(m.version(),m.root(),m.baseline(),m.baselineSha256(),List.of(m.scripts().get(1)));
		String remainingHash=fastPreview(s,remaining,prior,0);
		var result=Layout.JSON.fromJson(s.migrateScriptsFast(remaining,s.folder.folder,prior,true,true,remainingHash,
			files.resolve("remaining.jsonl"),EXPERIENCE,0,false),FastScriptMigration.Recovery.class);
		assertTrue(result.complete()); assertEquals(1,result.installed().size()); assertEquals("LSHUD_State",result.installed().get(0).name());
		assertEquals(List.of("stage","compile","remove","rename"),s.events);
	}
	@Test void actualBackendCopiesProtectedItemsCompilesEveryNewItemAndRenamesWithoutStartingOrChangingUnmentionedScripts() throws Exception {
		var s=fixture(); var unchanged=List.copyOf(s.items.subList(2,s.items.size())); var children=List.copyOf(s.children);
		var m=manifest(s); Path journal=files.resolve("success.jsonl");
		String json=s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,digest(s,m),journal);
		var result=Layout.parse(json,ScriptMigration.Recovery.class);
		var legacy=Layout.JSON.fromJson(json,com.google.gson.JsonObject.class); legacy.remove("performance");
		legacy.remove("copyOutcomes");
		assertNull(Layout.parse(Layout.JSON.toJson(legacy),ScriptMigration.Recovery.class).performance());
		assertTrue(result.complete()); assertEquals(2,result.replacements().size()); assertEquals(unchanged,s.items.subList(0,3));
		assertEquals(2,result.copyOutcomes().size());
		for (int i=0;i<2;i++) {
			var copy=result.copyOutcomes().get(i);
			assertEquals(result.replacements().get(i).backup().id(),copy.inventoryItem());
			assertTrue(copy.inventoryObserved()); assertFalse(copy.outcomeUnknown());
			assertNull(copy.submitted()); assertNull(copy.circuitAckObserved());
		}
		assertTrue(result.replacements().stream().allMatch(ScriptMigration.Replacement::assetReadbackVerified));
		assertEquals(children,s.children); assertEquals(2,s.folder.backups.size());
		assertEquals(6,s.captures,"Two-script batch formerly required eight complete captures");
		assertNotNull(result.performance());
		assertEquals(6L,result.performance().requests().get("fullCaptures"));
		assertEquals(22L,result.performance().requests().get("scopeReads"),
			"Reuse the outer verified scope instead of two redundant nested scope reads");
		assertTrue(result.performance().stageElapsedMillis().containsKey("preflight"));
		assertEquals(List.of("folder","copy","copy","stage","compile","stage","compile","remove","rename","remove","rename"),s.events);
		assertTrue(s.items.stream().anyMatch(i->i.name().equals("HUD")&&i.description().equals(DESCRIPTION)&&!i.id().equalsIgnoreCase(HUD)));
		assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset||p instanceof ObjectAdd||
			p instanceof MultipleObjectUpdate||p instanceof ObjectLink));
		assertFalse(Files.readString(journal).contains(DESCRIPTION)); assertFalse(Layout.JSON.toJson(result).contains(SOURCE));
	}
	@Test void warmEightyTwoPrimMigrationReusesValidatedGeometryAndPersistsTheNewFingerprintWithoutAClosingFullWalk() throws Exception {
		var s=fixture(); s.fingerprinted=true; s.childExtras=MigrationFingerprintTest.extra(0x20,1);
		eightyTwoPrims(s);
		var m=manifest(s); Path firstJournal=files.resolve("fingerprint-first.jsonl");
		var first=Layout.parse(s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,digest(s,m),firstJournal),ScriptMigration.Recovery.class);
		assertTrue(first.complete()); assertEquals(1,s.captures,"Only cold registration needs a full geometry capture");
		assertEquals(1L,first.performance().requests().get("deepScopeReads"));
		assertEquals(81,s.childReads); assertEquals(82,first.fingerprint().prims().size());
		assertEquals(List.of(0x20),first.fingerprint().prims().get(CHILD.toLowerCase(Locale.ROOT)).extraParams().types());
		s.folder.backups.clear(); s.folder.created=false; s.events.clear(); s.compilations=0; s.rootReads=0; s.childReads=0;
		var replacements=m.scripts().stream().map(source->new Prims.ScriptSource(source.name(),
			s.items.stream().filter(i->i.name().equals(source.name())).findFirst().orElseThrow().id(),source.file(),source.sha256())).toList();
		var warm=new Prims.ScriptManifest(m.version(),m.root(),m.baseline(),m.baselineSha256(),replacements);
		Path journal=files.resolve("fingerprint-warm.jsonl");
		var result=Layout.parse(s.migrateScripts(warm,InventoryHandoffTest.FOLDER,true,true,digest(s,warm),journal),ScriptMigration.Recovery.class);
		assertTrue(result.complete()); assertEquals(1,s.captures); assertEquals(0,s.childReads);
		assertFalse(result.performance().requests().containsKey("fullCaptures"));
		assertFalse(result.performance().requests().containsKey("deepScopeReads"));
		assertEquals(2L,result.performance().requests().get("fingerprintBoundaryReads"));
		assertEquals(6L,result.performance().requests().get("cachedGeometryChecks"));
		assertNotEquals(first.fingerprint().buildRevision(),result.fingerprint().buildRevision());
		var lines=Files.readAllLines(journal);
		var persisted=Layout.parse(lines.get(lines.size()-1),ScriptMigration.Recovery.class);
		assertEquals(result.fingerprint(),persisted.fingerprint());
		assertFalse(Files.readString(journal).contains(DESCRIPTION)); assertFalse(Files.readString(journal).contains(SOURCE));
		assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset));
		var changedSources=warm.scripts().stream().map(source->new Prims.ScriptSource(source.name(),
			s.items.stream().filter(i->i.name().equals(source.name())).findFirst().orElseThrow().id(),source.file(),source.sha256())).toList();
		var changed=new Prims.ScriptManifest(warm.version(),warm.root(),warm.baseline(),warm.baselineSha256(),changedSources);
		s.childExtras=MigrationFingerprintTest.extra(0x20,2); s.events.clear();
		String hash=digest(s,changed);
		var failure=assertThrows(IllegalStateException.class,()->s.migrateScripts(changed,InventoryHandoffTest.FOLDER,
			true,true,hash,files.resolve("changed-extras.jsonl")));
		assertTrue(failure.getMessage().contains("Extra parameters differ after deep read"));
		assertTrue(s.events.isEmpty(),"A matching measured layout must not silently rebaseline arbitrary ExtraParams drift");
	}
	@Test void actualBackendReplacesUiAndAttacherWithBackupsAndVerifiedExperience() throws Exception {
		var s=fixture(); var originalHelper=s.items.get(2); var m=uiManifest(s);
		String preview=s.migrateScripts(m,InventoryHandoffTest.FOLDER,false,false,null,null,EXPERIENCE,0xe000,false);
		String hash=Layout.JSON.fromJson(preview,com.google.gson.JsonObject.class).get("previewHash").getAsString();
		var result=Layout.parse(s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,hash,
			files.resolve("ui-attacher.jsonl"),EXPERIENCE,0xe000,true),ScriptMigration.Recovery.class);
		assertTrue(result.complete()); assertEquals(List.of("UI","Attacher"),result.replacements().stream().map(ScriptMigration.Replacement::name).toList());
		assertEquals(2,s.folder.backups.size()); assertEquals(originalHelper,s.items.stream().filter(i->i.id().equalsIgnoreCase(HELPER)).findFirst().orElseThrow());
		assertTrue(result.replacements().stream().allMatch(r->r.compiledExperienceVerified()&&r.installedExperienceVerified()&&
			r.nextOwnerAfter()!=null&&(r.nextOwnerAfter()&0xe000)==0xe000));
		assertEquals(6,s.associations); assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset));
	}
	@Test void actualUiAssociationFailuresStopAtTheirRespectiveMutationBoundaries() throws Exception {
		for (int scenario=0;scenario<3;scenario++) {
			var s=fixture(); var m=uiManifest(s); String hash=digest(s,m);
			s.wrongOriginalUi=scenario==0; s.wrongCompiledExperience=scenario==1; s.wrongInstalledUi=scenario==2;
			Path journal=files.resolve("ui-association-"+scenario+".jsonl");
			assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,hash,journal));
			assertEquals(scenario==0?0:2,s.folder.backups.size());
			assertEquals(scenario==2?1:0,s.events.stream().filter("remove"::equals).count());
			assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(HudReadTest.OWNER)));
			if (scenario==0) { assertTrue(s.events.isEmpty()); assertFalse(Files.exists(journal)); }
			else {
				var lines=Files.readAllLines(journal);
				var last=Layout.parse(lines.get(lines.size()-1),ScriptMigration.Recovery.class);
				assertFalse(last.complete()); assertEquals(2,last.replacements().size());
			}
		}
	}
	@Test void stagingLayoutDriftStopsBeforeAnyOriginalRemovalWithBothBackupsRecoverable() throws Exception {
		var s=fixture(); s.failCaptureAt=2; var m=manifest(s); Path journal=files.resolve("staging-layout-drift.jsonl");
		assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,digest(s,m),journal));
		assertEquals(2,s.compilations); assertEquals(2,s.captures); assertFalse(s.events.contains("remove"));
		assertEquals(2,s.folder.backups.size()); assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(HUD)));
		assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(STATE)));
		var lines=Files.readAllLines(journal);
		var last=Layout.JSON.fromJson(lines.get(lines.size()-1),ScriptMigration.Recovery.class);
		assertFalse(last.complete()); assertEquals(2,last.replacements().size());
		assertEquals(2L,last.performance().requests().get("fullCaptures"));
		assertTrue(last.replacements().stream().allMatch(item->item.staged()!=null&&item.compiledExperienceVerified()));
	}
	@Test void finalLayoutAndStartupFailuresRemainIncompleteAfterBothInstallations() throws Exception {
		for (boolean startup:new boolean[]{false,true}) {
			var s=fixture(); s.failCaptureAt=startup?0:6; s.violateStartupAfterLastInstall=startup;
			var m=manifest(s); Path journal=files.resolve("final-barrier-"+startup+".jsonl");
			assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,digest(s,m),journal));
			assertEquals(2,s.events.stream().filter("remove"::equals).count());
			assertEquals(2,s.events.stream().filter("rename"::equals).count()); assertEquals(2,s.folder.backups.size());
			var lines=Files.readAllLines(journal);
			var last=Layout.JSON.fromJson(lines.get(lines.size()-1),ScriptMigration.Recovery.class);
			assertFalse(last.complete()); assertEquals(2,last.replacements().size());
			assertEquals(startup?5:6,s.captures);
		}
	}
	@Test void secondCompileFailureOrHelperDriftKeepsOriginalsAndBackupsAndLeaksNoCompilerText() throws Exception {
		for (boolean drift:new boolean[]{false,true}) {
			var s=fixture(); s.failSecondCompile=!drift; s.driftHelper=drift; var m=manifest(s);
			Path journal=files.resolve("failure-"+drift+".jsonl");
			var error=assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,digest(s,m),journal));
			assertFalse(s.events.contains("remove")); assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(HUD)));
			assertEquals(2,s.folder.backups.size()); assertFalse(error.getMessage().contains(SOURCE)); assertNull(error.getCause());
			assertFalse(Files.readString(journal).contains(DESCRIPTION));
		}
	}
	@Test void driftAfterVerifiedCompileScopeStopsBeforeUploadAndPreservesBackups() throws Exception {
		var s=fixture(); s.driftAfterCompileScope=true; var m=manifest(s); Path journal=files.resolve("presend-drift.jsonl");
		assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,digest(s,m),journal));
		assertEquals(0,s.compilations); assertFalse(s.events.contains("remove")); assertEquals(2,s.folder.backups.size());
		var lines=Files.readAllLines(journal);
		var recovery=Layout.parse(lines.get(lines.size()-1),ScriptMigration.Recovery.class);
		assertFalse(recovery.complete()); assertNotNull(recovery.compilationFailure());
		assertEquals("upload-pending",recovery.compilationFailure().phase());
		assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(HUD)));
	}
	@Test void lostCopyResponseCannotStageCompileRemoveOrRetry() throws Exception {
		var s=fixture(); s.lostCopy=true; var m=manifest(s);
		var error=assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,digest(s,m),files.resolve("lost.jsonl")));
		assertEquals(List.of("folder","copy"),s.events); assertTrue(error.getMessage().contains("backup-copy-pending"));
		assertTrue(error.getMessage().contains(s.folder.folder.toLowerCase(Locale.ROOT)));
	}
	@Test void simulatorStartupViolationReportsAcknowledgedAssetAndRunningItemWithoutRemovingOriginalsOrSilentlyStopping() throws Exception {
		var s=fixture(); s.startStage=true; var m=manifest(s); Path journal=files.resolve("barrier.jsonl");
		assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,digest(s,m),journal));
		var lines=Files.readAllLines(journal);
		var recovery=Layout.JSON.fromJson(lines.get(lines.size()-1),ScriptMigration.Recovery.class);
		assertFalse(recovery.complete()); assertNotNull(recovery.compilationFailure().compiledAsset());
		assertTrue(recovery.compilationFailure().runningState().startsWith("RUNNING"));
		assertFalse(s.events.contains("remove")); assertEquals(2,s.folder.backups.size());
		assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset));
	}
	@Test void initialBroadPermissionAndCompileInstallDriftNeverCauseAutomaticPermissionRepairOrRetry() throws Exception {
		for (int phase:new int[]{1,2,3,4}) {
			var s=fixture(); s.permissionDrift=phase; var old=List.copyOf(s.items); var m=manifest(s);
			Path journal=files.resolve("permissions-"+phase+".jsonl");
			assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,digest(s,m),journal));
			assertEquals(phase==1||phase==4?0:phase==2?1:2,s.compilations);
			assertEquals(phase==3?1:0,s.events.stream().filter(e->e.equals("remove")).count());
			assertEquals(2,s.folder.backups.size());
			assertEquals(old.subList(2,5),s.items.stream().filter(i->old.subList(2,5).contains(i)).toList());
			assertTrue(s.sent.stream().filter(p->p instanceof UpdateTaskInventory).allMatch(p->
				PrimTracking.string(((UpdateTaskInventory)p).binventorydata.vname.value).equals("HUD")));
			assertFalse(Files.readString(journal).contains(DESCRIPTION));
			assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset));
		}
	}
	@Test void authorizedExperienceAndOptInPermissionsAreBoundToPreviewAndOnlyNewlyInstalledItems() throws Exception {
		var s=fixture(); var before=List.copyOf(s.items); var children=List.copyOf(s.children); var m=manifest(s);
		String preview=s.migrateScripts(m,InventoryHandoffTest.FOLDER,false,false,null,null,EXPERIENCE,0xe000,false);
		String hash=Layout.JSON.fromJson(preview,com.google.gson.JsonObject.class).get("previewHash").getAsString();
		assertNotEquals(digest(s,m),hash);
		assertThrows(IllegalArgumentException.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,hash,
			files.resolve("missing-confirm.jsonl"),EXPERIENCE,0xe000,false));
		assertTrue(s.events.isEmpty());
		var result=Layout.JSON.fromJson(s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,hash,
			files.resolve("public.jsonl"),EXPERIENCE,0xe000,true),ScriptMigration.Recovery.class);
		assertTrue(result.complete()); assertEquals(EXPERIENCE.toLowerCase(Locale.ROOT),result.experience());
		assertEquals(0xe000,result.nextOwnerBits()); assertTrue(s.authorizationReads>=3); assertEquals(4,s.associations);
		for (var replacement:result.replacements()) {
			assertTrue(replacement.compiledExperienceVerified()); assertTrue(replacement.installedExperienceVerified());
			assertEquals(0x80000,replacement.nextOwnerBefore()); assertEquals(0x8e000,replacement.nextOwnerAfter());
		}
		assertEquals(2,s.events.stream().filter("permissions"::equals).count());
		assertEquals(before.subList(2,5),s.items.subList(0,3)); assertEquals(children,s.children);
		assertEquals(before.get(0).nextOwnerMask(),s.folder.backups.get(0).nextOwnerMask());
		assertEquals(before.get(1).nextOwnerMask(),s.folder.backups.get(1).nextOwnerMask());
		assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset));
		assertFalse(Files.readString(files.resolve("public.jsonl")).contains(DESCRIPTION));
	}
	@Test void missingAuthorizationOrMismatchedAssociationStopsBeforeFurtherDestructiveSteps() throws Exception {
		for (int scenario=0;scenario<3;scenario++) {
			var s=fixture(); s.denyAuthorization=scenario==0; s.wrongCompiledExperience=scenario==1; s.wrongInstalledExperience=scenario==2;
			var m=manifest(s); Path journal=files.resolve("association-"+scenario+".jsonl");
			String hash=digest(s,m);
			assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,hash,journal));
			if (scenario==0) { assertTrue(s.events.isEmpty()); assertFalse(Files.exists(journal)); }
			else {
				assertEquals(scenario==1?0:1,s.events.stream().filter("remove"::equals).count());
				assertFalse(s.events.contains("permissions"));
				var lines=Files.readAllLines(journal);
				var last=Layout.JSON.fromJson(lines.get(lines.size()-1),ScriptMigration.Recovery.class);
				assertFalse(last.complete()); assertTrue(last.phase().contains("experience-readback"));
			}
		}
	}
	@Test void cappedReplacementPermissionsLeaveJournalWithObservedItemAndNeverRetryOrAlterOtherItems() throws Exception {
		var s=fixture(); s.capNextOwner=true; var m=manifest(s);
		var p=Layout.JSON.fromJson(s.migrateScripts(m,InventoryHandoffTest.FOLDER,false,false,null,null,EXPERIENCE,0xe000,false),com.google.gson.JsonObject.class);
		Path journal=files.resolve("capped.jsonl");
		assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,p.get("previewHash").getAsString(),journal,EXPERIENCE,0xe000,true));
		assertEquals(1,s.events.stream().filter("permissions"::equals).count());
		assertEquals(1,s.events.stream().filter("remove"::equals).count());
		var lines=Files.readAllLines(journal);
		var last=Layout.JSON.fromJson(lines.get(lines.size()-1),ScriptMigration.Recovery.class);
		assertFalse(last.complete()); assertTrue(last.phase().contains("replacement-next-owner-pending"));
		assertEquals(1,last.unverifiedCandidates().size()); assertEquals(0x80000,last.unverifiedCandidates().get(0).nextOwnerMask());
		assertEquals(2,s.folder.backups.size()); assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(STATE)));
	}
	@Test void authorizationWithdrawalAndMissingOrUnboundMetadataCannotRemoveOriginals() throws Exception {
		for (int scenario=0;scenario<3;scenario++) {
			var s=fixture(); s.withdrawAt=scenario==0?3:0; s.missingAssociation=scenario==1; s.unboundAssociation=scenario==2;
			var m=manifest(s); Path journal=files.resolve("invalid-experience-"+scenario+".jsonl");
			String hash=digest(s,m);
			assertThrows(Exception.class,()->s.migrateScripts(m,InventoryHandoffTest.FOLDER,true,true,hash,journal));
			assertEquals(1,s.compilations);
			assertFalse(s.events.contains("remove")); assertFalse(s.events.contains("permissions"));
			var lines=Files.readAllLines(journal);
			var last=Layout.JSON.fromJson(lines.get(lines.size()-1),ScriptMigration.Recovery.class);
			assertFalse(last.complete()); assertEquals(2,s.folder.backups.size());
			assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(HUD)));
			assertTrue(s.items.stream().anyMatch(i->i.id().equalsIgnoreCase(STATE)));
			if (scenario!=0) { assertNotNull(last.replacements().get(0).compiledAsset()); }
		}
	}
}
