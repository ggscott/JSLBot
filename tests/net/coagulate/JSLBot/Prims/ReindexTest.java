package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.*;
import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.Packets.Types.LLUUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

class ReindexTest {
	@TempDir Path directory;
	static String id(int i) { return String.format("abcdefab-0000-0000-0000-%012d",i); }
	static Layout.Prim prim(int link,String uuid,Layout.Vec position,String name,String description,Layout.Vec scale,List<Layout.Face> faces) {
		return new Layout.Prim(link,uuid,link,name,description,position,new Layout.Rotation(0,0,0,1),scale,
			PrimPackets.boxShape(),6,faces,new Layout.Text("",new Layout.Vec(1,1,1),1),null,"");
	}
	static List<Layout.Face> faces() {
		List<Layout.Face> result=new ArrayList<>();
		for (int i=0;i<6;i++) { result.add(new Layout.Face(i,id(1),new Layout.Vec(1,1,1),1.0,0.0,false,1.0,1.0,0.0,0.0,0.0)); }
		return result;
	}
	static Layout.Document additions() {
		List<Layout.Edit> edits=new ArrayList<>();
		for (int i=79;i<=82;i++) {
			edits.add(new Layout.Edit("add",i,null,"!!equipment"+i,"HUD_EQUIP_"+i,new Layout.Vec(.02,.5-(i-79)*.1,-.191),
				new Layout.Rotation(0,0,0,1),new Layout.Vec(.01,.036,.036),null,
				List.of(new Layout.Face(4,id(9000+i),new Layout.Vec(.35,.35,.35),1.0,0.0,true,1.0,1.0,0.0,0.0,0.0)),null));
		}
		return new Layout.Document(1,id(1),edits);
	}
	static Configuration config() {
		LLCATruster.doNotUse(); Configuration config=new TransientConfiguration();
		config.put("firstname","Offline"); config.put("lastname","ReindexTest"); config.put("handlers","Prims"); return config;
	}
	static class Sim extends Prims {
		final List<Layout.Prim> scene=new ArrayList<>();
		final Map<String,Layout.Prim> unlinked=new HashMap<>();
		final Map<String,List<TaskInventory.Item>> inventory=new HashMap<>();
		final Map<String,Boolean> running=new HashMap<>();
		final List<String> stopped=new ArrayList<>();
		final List<Integer> configuredLinks=new ArrayList<>();
		int rezzes,links,captures,inventoryReads,stateReads,targetReads;
		final List<Integer> additionInventoryReads=new ArrayList<>(),additionStateReads=new ArrayList<>();
		int beforeAdditionInventories,beforeAdditionStates;
		boolean failRezAfterId,failLinkAfterInsertion,mutateOld,restartRuntime,readonly,wrongAppearance,
			failStop,unexpectedNewScripts,helperAssetDrift,uppercaseAssets,finalDrift,failTargetAfterRead,restartBeforeLink,lateUnexpected;
		Sim() { this(config()); }
		Sim(Configuration config) {
			super(new JSLBot(config) {
				@Override public LLUUID getSession() { return new LLUUID(id(7000)); }
			},config);
			for (int i=1;i<=78;i++) {
				scene.add(prim(i,id(i),i==1?new Layout.Vec(100,100,1000):new Layout.Vec(.01,i*.001,-i*.001),
					"prim"+i,i==26?"opaque HP saved state:123|456":"state"+i,new Layout.Vec(.01,.04,.01),faces()));
			}
			inventory.put(id(1),List.of(item(5001,"JSLPrimCapture"),item(5002,"LSHUD_Layout")));
			inventory.put(id(2),List.of(item(5003,"JSLPrimCapture")));
			inventory.put(id(3),List.of(item(5004,"LSHUD_FX")));
			running.put(key(id(1),id(5001)),true); running.put(key(id(1),id(5002)),true);
			running.put(key(id(2),id(5003)),true); running.put(key(id(3),id(5004)),false);
		}
		static TaskInventory.Item item(int n,String name) {
			return item(n,name,id(n+1000));
		}
		static TaskInventory.Item item(int n,String name,String asset) {
			return new TaskInventory.Item(id(n),id(1),asset,id(1),id(1),id(1),
				0xe000,0xe000,0,0,0xe000,false,10,10,0,0,0,name,"",1);
		}
		static String key(String p,String s) { return Reindex.id(p)+":"+Reindex.id(s); }
		Layout.Snapshot snapshot() { return new Layout.Snapshot(1,id(1),null,0,1,"post-timers",1,scene.size(),scene); }
		@Override public Layout.Snapshot captureHUD(String root,String state) {
			captures++;
			if (finalDrift&&captures==7) {
				Layout.Prim old=scene.get(scene.size()-1);
				scene.set(scene.size()-1,prim(old.link(),old.uuid(),old.position(),old.name(),"late changed state",old.scale(),old.faces()));
			}
			return snapshot();
		}
		@Override protected <T> T operationReads(java.util.function.Supplier<T> action) { return action.get(); }
		@Override protected <T> T batchedReads(Layout.Snapshot snapshot,boolean captured,java.util.function.Supplier<T> action) { return action.get(); }
		@Override protected void checkReindexEditable(Layout.Snapshot snapshot) {
			if (readonly) { throw new IllegalStateException("Missing fresh ownership/Modify"); }
		}
		@Override protected void checkUnlinkedReindexAdditions(Layout.Snapshot snapshot,List<Layout.Change> changes) {
			for (Layout.Prim existing:unlinked.values()) {
				if (changes.stream().anyMatch(c->Objects.equals(c.edit().name(),existing.name())||
					Objects.equals(c.edit().description(),existing.description()))) {
					throw new IllegalStateException("Existing unlinked prim; explicit verified cleanup required: "+existing.uuid());
				}
			}
		}
		@Override public List<TaskInventory.Item> taskList(String uuid) {
			inventoryReads++;
			if (captures>=2&&uuid.equalsIgnoreCase(id(1))&&(helperAssetDrift||uppercaseAssets)) {
				return List.of(item(5001,"JSLPrimCapture",helperAssetDrift?id(9999):id(6001).toUpperCase(Locale.ROOT)),
					item(5002,"LSHUD_Layout",uppercaseAssets?id(6002).toUpperCase(Locale.ROOT):id(6002)));
			}
			return inventory.getOrDefault(Reindex.id(uuid),List.of());
		}
		@Override public boolean scriptRunning(String uuid,String item) { stateReads++; return running.getOrDefault(key(uuid,item),false); }
		@Override public String setScriptRunning(String uuid,String item,boolean state,boolean execute) {
			assertFalse(state,"Reindex must never resume a script");
			assertNotEquals(key(id(1),id(5001)),key(uuid,item),"Root helper must never be stopped");
			if (failStop) { throw new IllegalStateException("Script stop confirmation timed out"); }
			stopped.add(key(uuid,item)); running.put(key(uuid,item),state); return "verified stopped";
		}
		@Override protected RezResult rezReindexPrim(Layout.Edit e,Consumer<String> identified) {
			beforeAdditionInventories=inventoryReads; beforeAdditionStates=stateReads;
			String uuid=id(1000+ ++rezzes);
			unlinked.put(uuid,prim(1,uuid,e.position(),e.name(),e.description(),e.scale(),faces()));
			identified.accept(uuid);
			if (unexpectedNewScripts) {
				inventory.put(uuid,List.of(item(5101,"unexpected1"),item(5102,"unexpected2")));
				running.put(key(uuid,id(5101)),true); running.put(key(uuid,id(5102)),true);
			}
			if (failRezAfterId) { throw new IllegalStateException("Rez labelling/readback failed after UUID identification"); }
			if (restartBeforeLink) { running.put(key(id(1),id(5002)),true); }
			if (lateUnexpected) {
				inventory.put(id(4),List.of(item(5103,"external runtime")));
				running.put(key(id(4),id(5103)),true);
			}
			return new RezResult(false,uuid,"created");
		}
		@Override protected void linkReindexPrim(String root,String uuid) {
			assertTrue(running.entrySet().stream().filter(e->!e.getKey().equals(key(id(1),id(5001)))).noneMatch(Map.Entry::getValue));
			links++; Layout.Prim p=unlinked.remove(uuid),r=scene.get(0);
			Layout.Vec local=new Layout.Vec(p.position().x()-r.position().x(),p.position().y()-r.position().y(),p.position().z()-r.position().z());
			// Real insertion-at-2 semantics: every old child (and earlier addition) shifts.
			scene.add(1,prim(2,p.uuid(),local,p.name(),p.description(),p.scale(),p.faces()));
			for (int i=0;i<scene.size();i++) {
				Layout.Prim old=scene.get(i);
				scene.set(i,prim(i+1,old.uuid(),old.position(),old.name(),old.description(),old.scale(),old.faces()));
			}
			if (mutateOld) {
				Layout.Prim old=scene.get(scene.size()-1);
				scene.set(scene.size()-1,prim(old.link(),old.uuid(),old.position(),old.name(),"changed saved state",old.scale(),old.faces()));
			}
			if (restartRuntime) { running.put(key(id(1),id(5002)),true); }
			if (failLinkAfterInsertion) { throw new IllegalStateException("Link ACK lost after simulator insertion"); }
		}
		@Override protected void configureReindexPrim(String uuid,Layout.Edit e,Layout.Snapshot snapshot) {
			Layout.Prim p=Reindex.index(snapshot).get(uuid); configuredLinks.add(p.link());
			List<Layout.Face> updated=new ArrayList<>(p.faces());
			if (!wrongAppearance) {
				for (Layout.Face f: e.faces()) { updated.set(f.face(),f); }
			}
			scene.set(p.link()-1,prim(p.link(),uuid,e.position(),e.name(),e.description(),e.scale(),updated));
		}
		@Override protected Layout.Prim readConfiguredReindexPrim(String uuid,Layout.Edit edit,Layout.Snapshot snapshot) {
			targetReads++;
			if (failTargetAfterRead) { throw new IllegalStateException("Target readback lost after configuration"); }
			additionInventoryReads.add(inventoryReads-beforeAdditionInventories);
			additionStateReads.add(stateReads-beforeAdditionStates);
			return Reindex.index(snapshot()).get(uuid);
		}
	}
	Prims.Options execute(Path file) { return new Prims.Options(true,true,false,true,true,file); }
	Reindex.Recovery last(Path file) throws Exception {
		List<String> lines=Files.readAllLines(file); return Layout.JSON.fromJson(lines.get(lines.size()-1),Reindex.Recovery.class);
	}
	@Test void fourInsertionsPreserveUuidStateBindObservedLinksAndKeepEveryRuntimeScriptStopped() throws Exception {
		Sim sim=new Sim(); Layout.Snapshot before=sim.snapshot(); Path file=directory.resolve("migration.jsonl");
		var result=sim.apply(before,additions(),execute(file));
		assertEquals(82,result.snapshot().primCount()); assertEquals(4,sim.links); assertEquals(4,sim.rezzes);
		assertEquals(List.of(2,2,2,2),sim.configuredLinks);
		assertEquals(3,result.migration().scriptsToMigrate().size());
		assertEquals(2,sim.stopped.size()); assertTrue(sim.scriptRunning(id(1),id(5001)));
		assertTrue(sim.stopped.contains(Sim.key(id(2),id(5003))),"Child script named like helper must still be stopped");
		Reindex.verify(before,result.snapshot(),result.migration().created().values());
		for (var binding: result.migration().bindings()) {
			if (binding.planLink()!=null) { assertEquals(84-binding.planLink(),binding.observedLink()); }
			else { assertEquals(binding.beforeLink()==1?1:binding.beforeLink()+4,binding.observedLink()); }
		}
		assertTrue(last(file).complete()); assertEquals("reindexed-awaiting-script-migration",last(file).lastAuthenticatedSnapshot().runtimeState());
		assertTrue(Files.readAllLines(file).stream().anyMatch(line->line.contains("rez-identified-plan:79")));
		assertEquals(7,sim.captures,"initial, post-stop, four post-link, final; no post-configure whole captures");
		assertEquals(4,sim.targetReads);
		assertEquals(List.of(79,80,81,82),sim.additionInventoryReads,"One version-checked metadata scan plus new-prim inventory per addition, not seven scans");
		assertEquals(List.of(8,8,8,8),sim.additionStateReads,"Two fresh state gates for three runtimes plus helper, not seven");
	}
	@Test void defaultGuardAndExplicitPreviewRemainOfflineAndRejectMixedPlansAndMissingConfirmations() throws Exception {
		Sim sim=new Sim(); var before=sim.snapshot();
		assertFalse(sim.apply(before,additions(),Prims.Options.preview()).executionBlockers().isEmpty());
		var preview=sim.apply(before,additions(),new Prims.Options(false,false,false,false,true,null));
		assertTrue(preview.executionBlockers().isEmpty()); assertTrue(preview.migration().runtimeMigrationRequired());
		assertEquals(0,sim.captures); assertEquals(0,sim.rezzes);
		assertThrows(IllegalArgumentException.class,()->sim.apply(before,additions(),new Prims.Options(true,true,false,true,true,null)));
		assertThrows(IllegalArgumentException.class,()->sim.apply(before,additions(),new Prims.Options(true,false,false,true,true,directory.resolve("no.jsonl"))));
		var edits=new ArrayList<>(additions().edits());
		edits.add(new Layout.Edit("update",5,id(5),"prim5",null,null,null,null,null,null,null));
		assertThrows(IllegalArgumentException.class,()->sim.apply(before,new Layout.Document(1,id(1),edits),
			new Prims.Options(false,false,false,false,true,null)));
		assertEquals(0,sim.captures);
	}
	@Test void emptyAndDottedEquipmentNamesValidatePreviewAndSurviveInsertionWithOtherUnnamedPrims() throws Exception {
		Sim sim=new Sim(); var old=sim.scene.get(10);
		sim.scene.set(10,prim(old.link(),old.uuid(),old.position(),"",old.description(),old.scale(),old.faces()));
		var before=sim.snapshot();
		var names=List.of("","Equipment.menu Weapon","Equipment.menu Armor","Equipment.menu Accessory");
		var edits=new ArrayList<Layout.Edit>();
		for (int i=0;i<4;i++) {
			var e=additions().edits().get(i);
			edits.add(new Layout.Edit(e.action(),e.link(),e.uuid(),names.get(i),e.description(),e.position(),
				e.rotation(),e.scale(),e.shape(),e.faces(),e.text()));
		}
		var layout=Layout.parse(Layout.JSON.toJson(new Layout.Document(1,before.root(),edits)),Layout.Document.class);
		assertEquals(4,Reindex.plan(before,layout).size());
		var preview=sim.apply(before,layout,new Prims.Options(false,false,false,false,true,null));
		assertTrue(preview.executionBlockers().isEmpty()); assertEquals(0,sim.captures);
		var result=sim.apply(before,layout,execute(directory.resolve("approved-names.jsonl")));
		Reindex.verify(before,result.snapshot(),result.migration().created().values());
		for (int i=0;i<4;i++) {
			int plan=79+i;
			var binding=result.migration().bindings().stream().filter(b->Objects.equals(b.planLink(),plan)).findFirst().orElseThrow();
			assertEquals(names.get(i),binding.name());
		}
		assertTrue(sim.scriptRunning(id(1),id(5001)));
		assertTrue(sim.running.entrySet().stream().filter(e->!e.getKey().equals(Sim.key(id(1),id(5001)))).noneMatch(Map.Entry::getValue));
	}
	@Test void identifiedButUnlinkedRezFailureIsJournalledWithoutRetryOrResume() throws Exception {
		Sim sim=new Sim(); sim.failRezAfterId=true; Path file=directory.resolve("rez-failed.jsonl");
		assertThrows(IllegalStateException.class,()->sim.apply(sim.snapshot(),additions(),execute(file)));
		assertEquals(1,sim.rezzes); assertEquals(0,sim.links); assertEquals(id(1001),last(file).created().get(79));
		assertFalse(last(file).complete()); assertEquals(78,last(file).lastAuthenticatedSnapshot().primCount());
		assertEquals(2,sim.stopped.size());
	}
	@Test void newRunCannotSilentlyCreateAnotherCopyWhileTheIdentifiedLeftoverRemains() throws Exception {
		Sim sim=new Sim(); sim.failRezAfterId=true; var before=sim.snapshot();
		assertThrows(IllegalStateException.class,()->sim.apply(before,additions(),execute(directory.resolve("first-failed.jsonl"))));
		sim.failRezAfterId=false; int stopped=sim.stopped.size(); Path retry=directory.resolve("retry-blocked.jsonl");
		assertThrows(IllegalStateException.class,()->sim.apply(before,additions(),execute(retry)));
		assertEquals(1,sim.rezzes); assertEquals(0,sim.links); assertEquals(stopped,sim.stopped.size());
		assertEquals("prepared-no-mutations",last(retry).phase()); assertTrue(last(retry).created().isEmpty());
		assertTrue(sim.unlinked.containsKey(id(1001)),"The module neither adopts nor deletes the leftover");
	}
	@Test void linkTimeoutRetainsPendingUuidAndLastAuthenticatedMapNotAClaimedFinalMap() throws Exception {
		Sim sim=new Sim(); sim.failLinkAfterInsertion=true; Path file=directory.resolve("link-failed.jsonl");
		assertThrows(IllegalStateException.class,()->sim.apply(sim.snapshot(),additions(),execute(file)));
		assertEquals(79,sim.scene.size()); assertEquals(78,last(file).lastAuthenticatedSnapshot().primCount());
		assertEquals(1,last(file).created().size()); assertTrue(last(file).phase().startsWith("link-pending"));
		assertEquals(1,sim.links); assertEquals(2,sim.stopped.size());
	}
	@Test void existingOpaqueSavedStateOrWrongNewAppearanceStopsFurtherAdditions() throws Exception {
		for (boolean oldState: List.of(true,false)) {
			Sim sim=new Sim(); sim.mutateOld=oldState; sim.wrongAppearance=!oldState;
			Path file=directory.resolve("changed-"+oldState+".jsonl");
			assertThrows(IllegalStateException.class,()->sim.apply(sim.snapshot(),additions(),execute(file)));
			assertEquals(1,sim.rezzes); assertEquals(1,sim.links); assertFalse(last(file).complete());
		}
	}
	@Test void externallyRestartedRuntimeScriptIsStoppedAgainAndMigrationAborts() throws Exception {
		Sim sim=new Sim(); sim.restartRuntime=true; Path file=directory.resolve("restart.jsonl");
		assertThrows(IllegalStateException.class,()->sim.apply(sim.snapshot(),additions(),execute(file)));
		assertFalse(sim.scriptRunning(id(1),id(5002))); assertEquals(1,sim.links); assertFalse(last(file).complete());
	}
	@Test void knownRestartOrUnexpectedExistingPrimScriptBlocksLinkEvenAfterRez() throws Exception {
		for (boolean known:List.of(true,false)) {
			Sim sim=new Sim(); sim.restartBeforeLink=known; sim.lateUnexpected=!known;
			Path file=directory.resolve("before-link-"+known+".jsonl");
			assertThrows(IllegalStateException.class,()->sim.apply(sim.snapshot(),additions(),execute(file)));
			assertEquals(1,sim.rezzes); assertEquals(0,sim.links); assertFalse(last(file).complete());
			assertFalse(sim.scriptRunning(known?id(1):id(4),known?id(5002):id(5103)));
		}
	}
	@Test void targetFailureRetainsOnlyActualLastCaptureAndFinalCaptureRejectsLateOldStateDrift() throws Exception {
		Sim failed=new Sim(); failed.failTargetAfterRead=true;
		Path failure=directory.resolve("configured-failure.jsonl");
		assertThrows(IllegalStateException.class,()->failed.apply(failed.snapshot(),additions(),execute(failure)));
		assertEquals(3,failed.captures); assertEquals(1,failed.links); assertFalse(last(failure).complete());
		Layout.Prim recorded=Reindex.index(last(failure).lastAuthenticatedSnapshot()).get(id(1001));
		assertEquals(faces(),recorded.faces(),"Last authenticated capture is before configuration, not a composite");
		assertNotEquals(recorded.faces(),failed.scene.get(1).faces());
		Sim finalDrift=new Sim(); finalDrift.finalDrift=true;
		Path drift=directory.resolve("final-drift.jsonl");
		assertThrows(IllegalStateException.class,()->finalDrift.apply(finalDrift.snapshot(),additions(),execute(drift)));
		assertEquals(4,finalDrift.links); assertEquals(7,finalDrift.captures); assertFalse(last(drift).complete());
		assertEquals("final-capture-and-script-verification",last(drift).phase());
	}
	@Test void missingModifyWornBaselineAndExistingJournalFailBeforeAnyRez() throws Exception {
		Sim sim=new Sim(); sim.readonly=true;
		assertThrows(IllegalStateException.class,()->sim.apply(sim.snapshot(),additions(),execute(directory.resolve("readonly.jsonl"))));
		assertEquals(0,sim.rezzes); assertTrue(sim.stopped.isEmpty());
		var before=sim.snapshot();
		var worn=new Layout.Snapshot(1,before.root(),id(7000),38,1,"worn",1,78,before.prims());
		assertThrows(IllegalArgumentException.class,()->Reindex.plan(worn,additions()));
		Path existing=directory.resolve("existing.jsonl"); Files.writeString(existing,"preserve");
		assertThrows(IllegalArgumentException.class,()->sim.apply(before,additions(),execute(existing)));
		assertEquals("preserve",Files.readString(existing));
	}
	@Test void rootAndPrimUuidCaseIsIgnoredButDuplicateCaseAliasesAndUnexpectedMembersAreRejected() {
		Sim sim=new Sim(); var before=sim.snapshot();
		List<Layout.Prim> upper=before.prims().stream().map(p->prim(p.link(),p.uuid().toUpperCase(Locale.ROOT),p.position(),
			p.name(),p.description(),p.scale(),p.faces())).toList();
		var uppercase=new Layout.Snapshot(1,before.root().toUpperCase(Locale.ROOT),null,0,1,"case",1,78,upper);
		Reindex.verify(uppercase,before,List.of());
		assertEquals(4,Reindex.plan(uppercase,additions()).size());
		var duplicate=new Layout.Snapshot(1,id(1),null,0,1,"bad",1,2,List.of(before.byLink(1),
			prim(2,id(1).toUpperCase(Locale.ROOT),new Layout.Vec(0,0,0),"duplicate","",new Layout.Vec(1,1,1),faces())));
		assertThrows(IllegalArgumentException.class,()->Reindex.index(duplicate));
		assertThrows(IllegalStateException.class,()->Reindex.verify(before,before,List.of(id(1001))));
	}
	@Test void stopTimeoutAndHelperAssetDriftBlockBeforeRezWithoutTouchingHelper() throws Exception {
		for (boolean timeout: List.of(true,false)) {
			Sim sim=new Sim(); sim.failStop=timeout; sim.helperAssetDrift=!timeout;
			Path file=directory.resolve("script-failure-"+timeout+".jsonl");
			assertThrows(IllegalStateException.class,()->sim.apply(sim.snapshot(),additions(),execute(file)));
			assertEquals(0,sim.rezzes); assertFalse(last(file).complete()); assertTrue(sim.scriptRunning(id(1),id(5001)));
		}
	}
	@Test void unexpectedNewScriptsAreAllRecordedAndStoppedBeforeLinking() throws Exception {
		Sim sim=new Sim(); sim.unexpectedNewScripts=true; Path file=directory.resolve("unexpected.jsonl");
		assertThrows(IllegalStateException.class,()->sim.apply(sim.snapshot(),additions(),execute(file)));
		assertEquals(0,sim.links); assertEquals(5,last(file).scriptsToMigrate().size());
		assertFalse(sim.scriptRunning(id(1001),id(5101))); assertFalse(sim.scriptRunning(id(1001),id(5102)));
	}
	@Test void scriptAssetUuidCaseChangesAreNotMistakenForAssetReplacement() {
		Sim sim=new Sim(); sim.uppercaseAssets=true;
		assertTrue(sim.apply(sim.snapshot(),additions(),execute(directory.resolve("asset-case.jsonl"))).migration().complete());
	}
}
