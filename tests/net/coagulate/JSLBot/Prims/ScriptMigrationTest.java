package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.Packets.Packet;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ScriptMigrationTest {
	static String id(int i) { return String.format("abcdefab-0000-0000-0000-%012d",i); }
	static TaskInventory.Item item(String uuid,String parent,String name,int mask,String description) {
		return new TaskInventory.Item(uuid,parent,"00000000-0000-0000-0000-000000000000",id(1),id(1),id(1),mask,mask,0,0,mask,false,
			10,10,0,0,0,name,description,1);
	}
	static TaskInventory.Item copy(TaskInventory.Item i,String uuid,String parent,String name,String description,int mask) {
		return new TaskInventory.Item(uuid,parent,i.asset(),i.creator(),i.owner(),i.group(),mask,mask,
			i.groupMask(),i.everyoneMask(),i.nextOwnerMask(),i.groupOwned(),i.type(),i.inventoryType(),
			i.flags(),i.saleType(),i.salePrice(),name,description,i.creationDate());
	}
	static TaskInventory.Item privacy(TaskInventory.Item i,int profile) {
		return new TaskInventory.Item(i.id(),i.parent(),i.asset(),i.creator(),profile==8?id(99):i.owner(),i.group(),
			profile==10?0:i.baseMask(),i.ownerMask(),profile==0?0x8000:profile==6?-1:0,profile==1?0x8000:0,
			switch (profile) { case 2->0x82000; case 3->0x88000; case 4->0x84000; case 5->1; case 11->0; default->0x80000; },
			profile==9,i.type(),i.inventoryType(),i.flags(),profile==7?1:0,profile==12?10:profile==13?-1:0,
			i.name(),i.description(),i.creationDate());
	}
	static class Sim implements ScriptMigration.Backend {
		Map<String,TaskInventory.Item> scope=new TreeMap<>(),original;
		List<TaskInventory.Item> folder=new ArrayList<>();
		List<ScriptMigration.Recovery> journal=new ArrayList<>();
		List<String> events=new ArrayList<>();
		int copies,stages,compiles,removes,renames,scopeReads,geometryReads,expectedCount=2,failGeometryAt;
		boolean noCopy,lostBackup,ambiguousBackup,changedPermissions,compileFail,lostStage,removeLost,renameLost,scopeDrift,journalFail;
		boolean backupAssetDrift,geometryDrift,driftDuringCompile,driftDuringRename,failFinalScope;
		String driftScript,experience=id(50),originalUiExperience;
		int uiAssociationReads; boolean changeUiExperienceBeforeRemoval;
		int initialPrivacy=-1,privacyDrift;
		TaskInventory.Item asset(TaskInventory.Item i,String asset) {
			return new TaskInventory.Item(i.id(),i.parent(),asset,i.creator(),i.owner(),i.group(),i.baseMask(),i.ownerMask(),
				i.groupMask(),i.everyoneMask(),i.nextOwnerMask(),i.groupOwned(),i.type(),i.inventoryType(),i.flags(),
				i.saleType(),i.salePrice(),i.name(),i.description(),i.creationDate());
		}
		Sim() {
			scope.put(key(id(1001)),item(id(1001),id(1),"HUD",565248,"configuration-secret"));
			scope.put(key(id(1002)),item(id(1002),id(1),"LSHUD_State",565248,"configuration-secret"));
			scope.put(key(id(1003)),item(id(1003),id(1),"JSLPrimCapture",2147483647,""));
			scope.put(key(id(1004)),item(id(1004),id(1),"Attacher",565248,""));
			scope.put(key(id(1005)),item(id(1005),id(1),"UI",565248,""));
			scope.put(id(2)+":"+id(1006),item(id(1006),id(2),"child unchanged",565248,""));
			original=new TreeMap<>(scope);
		}
		String key(String item) { return id(1)+":"+Reindex.id(item); }
		public String agent() { return id(1); }
		public Map<String,TaskInventory.Item> scope() {
			scopeReads++;
			if (noCopy) {
				TaskInventory.Item old=scope.get(key(id(1001)));
				scope.put(key(old.id()),ScriptMigrationTest.copy(old,old.id(),old.parent(),old.name(),old.description(),0x82000));
			}
			return new TreeMap<>(scope);
		}
		public Map<String,TaskInventory.Item> finalScope() {
			if (failFinalScope) { throw new IllegalStateException("Final startup barrier changed"); }
			return scope();
		}
		public void geometry() {
			geometryReads++; events.add("geometry-unchanged");
			if (geometryDrift||geometryReads==failGeometryAt) { throw new IllegalStateException("Geometry changed"); }
		}
		public void createFolder(String parent,String folder,String name) { events.add("create-folder"); }
		public List<TaskInventory.Item> folder(String id) { return List.copyOf(folder); }
		public void copy(String original,String folderId) {
			events.add("copy"); copies++;
			TaskInventory.Item old=scope.get(key(original)); assertEquals(0,stages); assertEquals(0,removes);
			if (lostBackup) { return; }
			TaskInventory.Item b=ScriptMigrationTest.copy(old,id(7000+copies),folderId,old.name(),old.description(),changedPermissions?0xe000:old.ownerMask());
			if (backupAssetDrift) { b=asset(b,id(17000+copies)); }
			folder.add(b);
			if (ambiguousBackup) { folder.add(ScriptMigrationTest.copy(old,id(8000+copies),folderId,old.name(),old.description(),old.ownerMask())); }
		}
		public TaskInventory.Item stage(String name) throws IOException {
			events.add("stage-stopped"); assertEquals(expectedCount,copies); assertEquals(0,removes); stages++;
			TaskInventory.Item staged=privacy(item(id(9000+stages),id(1),name,0xe000,"staging"),initialPrivacy);
			scope.put(key(staged.id()),staged);
			if (lostStage) { throw new IOException("stage response lost"); }
			return staged;
		}
		public String compile(String item,byte[] source) throws IOException {
			events.add("compile-stopped"); compiles++; assertEquals(0,removes);
			if (driftDuringCompile) { geometryDrift=true; }
			if (backupAssetDrift) { folder.set(0,asset(folder.get(0),id(19000))); }
			if (compileFail) { throw new IOException("private-source-text configuration-secret"); }
			if (privacyDrift==1) { scope.put(key(item),privacy(scope.get(key(item)),0)); }
			if (scopeDrift) {
				TaskInventory.Item helper=scope.get(key(id(1003)));
				scope.put(key(helper.id()),ScriptMigrationTest.copy(helper,helper.id(),helper.parent(),"changed helper","",helper.ownerMask()));
			}
			if (driftScript!=null) {
				TaskInventory.Item changed=scope.get(key(driftScript));
				scope.put(key(changed.id()),ScriptMigrationTest.copy(changed,changed.id(),changed.parent(),changed.name(),"drift",changed.ownerMask()));
			}
			return id(11000+compiles);
		}
		public String association(String item) {
			if (item.equalsIgnoreCase(id(1005))) {
				uiAssociationReads++;
				if (originalUiExperience!=null&&(!changeUiExperienceBeforeRemoval||uiAssociationReads>1)) { return originalUiExperience; }
			}
			return experience;
		}
		public TaskInventory.Item nextOwner(TaskInventory.Item item,String asset,int bits) {
			events.add("replacement-permissions");
			scope.put(key(item.id()),new TaskInventory.Item(item.id(),item.parent(),item.asset(),item.creator(),item.owner(),item.group(),
				item.baseMask(),item.ownerMask(),item.groupMask(),item.everyoneMask(),item.nextOwnerMask()|bits,item.groupOwned(),
				item.type(),item.inventoryType(),item.flags(),item.saleType(),item.salePrice(),item.name(),item.description(),item.creationDate()));
			return scope.get(key(item.id()));
		}
		public void remove(String item) {
			events.add("remove-backed-original"); assertEquals(expectedCount,copies); assertEquals(expectedCount,compiles); removes++;
			if (!removeLost) { scope.remove(key(item)); }
		}
		public void rename(TaskInventory.Item staged,String asset,String name,String description) {
			events.add("install-stopped"); renames++;
			if (!renameLost) { scope.put(key(staged.id()),ScriptMigrationTest.copy(staged,staged.id(),staged.parent(),name,description,staged.ownerMask())); }
			if (driftDuringRename) { geometryDrift=true; }
			if (privacyDrift==2) { scope.put(key(staged.id()),privacy(scope.get(key(staged.id())),2)); }
		}
		public void journal(ScriptMigration.Recovery state,boolean create) throws IOException {
			if (journalFail) { throw new IOException("journal inaccessible"); }
			journal.add(state);
		}
	}
	ScriptMigration.Plan plan() {
		String hash=ScriptMigration.hash("approved source".getBytes(StandardCharsets.UTF_8));
		return new ScriptMigration.Plan(id(1),ScriptMigration.hash("measured baseline".getBytes(StandardCharsets.UTF_8)),
			List.of(new ScriptMigration.Entry("HUD",id(1001),hash),new ScriptMigration.Entry("LSHUD_State",id(1002),hash)),id(50),0);
	}
	ScriptMigration.Recovery run(Sim sim) throws Exception {
		var plan=plan(); byte[] source="approved source".getBytes(StandardCharsets.UTF_8);
		return ScriptMigration.run(plan,id(3),ScriptMigration.previewHash(plan,id(3)),
			Map.of(id(1001),source,id(1002),source),sim,10);
	}
	@Test void circuitAckWithoutInventoryIsUnknownAndCannotAuthorizeASecondCopy() {
		for (boolean socketSuccess:new boolean[]{true,false}) {
			Sim sim=new Sim() {
				final Packet.Transmission trace=new Packet.Transmission();
				@Override public void copy(String original,String folder,java.util.function.Consumer<Packet.Transmission> observer) {
					observer.accept(trace);
					if (socketSuccess) { trace.succeeded(); } else { trace.failed(new IOException()); }
					lostBackup=true; copy(original,folder);
				}
				@Override public List<TaskInventory.Item> folder(String folder) {
					if (copies>0&&socketSuccess) { trace.acknowledged(); }
					return super.folder(folder);
				}
			};
			IOException failure=assertThrows(IOException.class,()->run(sim));
			var result=sim.journal.get(sim.journal.size()-1).copyOutcomes();
			assertEquals(List.of(new TaskCopy.Outcome(id(1001),socketSuccess,socketSuccess,false,null,true)),result);
			var pending=sim.journal.get(sim.journal.size()-2).copyOutcomes().get(0);
			assertFalse(pending.circuitAckObserved()); assertTrue(pending.outcomeUnknown());
			assertTrue(failure.getMessage().contains("\"outcomeUnknown\": true"));
			assertEquals(1,sim.copies); assertEquals(0,sim.stages); assertEquals(0,sim.removes);
		}
	}
	@Test void copyProtectedOriginalsCompileAllStagesThenInstallStoppedAndPreserveEveryUnmentionedItem() throws Exception {
		Sim sim=new Sim(); var result=run(sim);
		assertTrue(result.complete()); assertEquals(2,sim.copies); assertEquals(2,sim.compiles); assertEquals(2,sim.removes);
		assertEquals(6,sim.geometryReads,"Two-script batch formerly required eight complete captures");
		assertEquals(18,sim.scopeReads,"Previously 22: reuse the same freshly verified copy/install scope, never across a mutation");
		assertTrue(sim.events.lastIndexOf("compile-stopped")<sim.events.indexOf("remove-backed-original"));
		for (var c:result.replacements()) {
			assertEquals(565248,c.backup().ownerMask()); assertTrue(c.installed()); assertTrue((c.staged().ownerMask()&0x4000)!=0);
			assertFalse(c.assetReadbackVerified(),"Hidden task asset IDs cannot independently verify the compiled asset");
			assertFalse(sim.scope.containsKey(sim.key(c.original())));
		}
		for (String unchanged:List.of(sim.key(id(1003)),sim.key(id(1004)),sim.key(id(1005)),id(2)+":"+id(1006))) {
			assertEquals(sim.original.get(unchanged),sim.scope.get(unchanged));
		}
		String json=Layout.JSON.toJson(result);
		assertFalse(json.contains("configuration-secret")); assertFalse(json.contains("approved source"));
		assertFalse(result.limitations().isEmpty(),"Zero asset identities must be explicitly unknown");
	}
	@Test void singleScriptUsesFourCompleteGeometryChecksInsteadOfFive() throws Exception {
		Sim sim=new Sim(); sim.expectedCount=1;
		var two=plan(); var one=new ScriptMigration.Plan(two.root(),two.baselineSha256(),List.of(two.entries().get(0)),two.experience(),0);
		byte[] source="approved source".getBytes(StandardCharsets.UTF_8);
		assertTrue(ScriptMigration.run(one,id(3),ScriptMigration.previewHash(one,id(3)),
			Map.of(id(1001),source),sim,10).complete());
		assertEquals(4,sim.geometryReads); assertEquals(1,sim.removes);
	}
	@Test void geometryDriftDuringStagingStopsBeforeRemovalAndKeepsBackupsAndJournal() {
		Sim sim=new Sim(); sim.driftDuringCompile=true;
		assertThrows(IOException.class,()->run(sim));
		assertEquals(2,sim.compiles); assertEquals(0,sim.removes); assertEquals(2,sim.geometryReads);
		assertEquals(2,sim.folder.size()); assertTrue(sim.scope.keySet().containsAll(sim.original.keySet()));
		assertFalse(sim.journal.get(sim.journal.size()-1).complete());
	}
	@Test void geometryDriftAfterAnInstallStopsBeforeTheNextRemoval() {
		Sim sim=new Sim(); sim.driftDuringRename=true;
		assertThrows(IOException.class,()->run(sim));
		assertEquals(1,sim.removes); assertEquals(1,sim.renames); assertEquals(3,sim.geometryReads);
		assertTrue(sim.scope.containsKey(sim.key(id(1002)))); assertEquals(2,sim.folder.size());
		assertFalse(sim.journal.get(sim.journal.size()-1).complete());
	}
	@Test void finalStartupBarrierFailureCannotReportCompletion() {
		Sim sim=new Sim(); sim.failFinalScope=true;
		assertThrows(IOException.class,()->run(sim));
		assertEquals(2,sim.removes); assertEquals(2,sim.renames); assertEquals(2,sim.folder.size());
		assertFalse(sim.journal.get(sim.journal.size()-1).complete());
	}
	@Test void finalLayoutFailureCannotReportCompletion() {
		Sim sim=new Sim(); sim.failGeometryAt=6;
		assertThrows(IOException.class,()->run(sim));
		assertEquals(6,sim.geometryReads); assertEquals(2,sim.removes); assertEquals(2,sim.folder.size());
		assertFalse(sim.journal.get(sim.journal.size()-1).complete());
	}
	@Test void noCopyOrWrongPreviewCannotCreateFolderOrMutateAnyTaskItem() {
		Sim sim=new Sim(); sim.noCopy=true;
		assertThrows(IllegalArgumentException.class,()->run(sim)); assertTrue(sim.events.isEmpty());
		assertThrows(IllegalArgumentException.class,()->ScriptMigration.run(plan(),id(3),"bad",Map.of(),sim,10));
	}
	@Test void lostAmbiguousOrPermissionChangingBackupBlocksStagingAndAllRemovals() {
		for (int n=0;n<3;n++) {
			Sim sim=new Sim(); sim.lostBackup=n==0; sim.ambiguousBackup=n==1; sim.changedPermissions=n==2;
			assertThrows(IOException.class,()->run(sim)); assertEquals(0,sim.stages); assertEquals(0,sim.removes);
			assertEquals(sim.original,sim.scope); assertFalse(sim.journal.get(sim.journal.size()-1).complete());
		}
	}
	@Test void compileFailureKeepsOriginalsAndDoesNotLeakCompilerSourceOrConfiguration() {
		Sim sim=new Sim(); sim.compileFail=true;
		String error=assertThrows(IOException.class,()->run(sim)).getMessage();
		assertEquals(0,sim.removes); assertEquals(2,sim.folder.size()); assertEquals(1,sim.stages);
		assertTrue(sim.scope.keySet().containsAll(sim.original.keySet()));
		assertFalse(error.contains("private-source-text")); assertFalse(error.contains("configuration-secret"));
		assertNull(assertThrows(IOException.class,()->{ throw new IOException(error); }).getCause());
	}
	@Test void failuresBetweenCreateRemoveAndRenameKeepKnownBackupsAndNeverRetryOrRollback() {
		for (int n=0;n<3;n++) {
			Sim sim=new Sim(); sim.lostStage=n==0; sim.removeLost=n==1; sim.renameLost=n==2;
			assertThrows(IOException.class,()->run(sim)); assertEquals(2,sim.folder.size());
			assertTrue(sim.stages<=2); assertTrue(sim.removes<=1); assertTrue(sim.renames<=1);
			assertFalse(sim.journal.get(sim.journal.size()-1).complete());
		}
	}
	@Test void unexpectedHelperChangeAndPersistenceFailureCannotProceedToRemoval() {
		Sim sim=new Sim(); sim.scopeDrift=true;
		assertThrows(IOException.class,()->run(sim)); assertEquals(0,sim.removes);
		Sim persistence=new Sim(); persistence.journalFail=true;
		assertThrows(IOException.class,()->run(persistence)); assertTrue(persistence.events.equals(List.of("geometry-unchanged")));
	}
	@Test void helperAndDuplicateNamesOrIdsAreNotValidReplacementTargets() {
		assertThrows(IllegalArgumentException.class,()->new ScriptMigration.Plan(id(1),plan().baselineSha256(),
			List.of(new ScriptMigration.Entry("JSLPrimCapture",id(1003),plan().entries().get(0).sha256())),id(50),0));
		assertThrows(IllegalArgumentException.class,()->new ScriptMigration.Plan(id(1),plan().baselineSha256(),
			List.of(plan().entries().get(0),plan().entries().get(0)),id(50),0));
		assertThrows(IllegalArgumentException.class,()->new ScriptMigration.Plan(id(1),plan().baselineSha256(),
			List.of(new ScriptMigration.Entry("UI",id(1005),plan().entries().get(0).sha256()),
				new ScriptMigration.Entry("Attacher",id(1005),plan().entries().get(0).sha256())),id(50),0));
		assertThrows(IllegalArgumentException.class,()->new ScriptMigration.Plan(id(1),plan().baselineSha256(),
			List.of(new ScriptMigration.Entry("UI",id(1005),plan().entries().get(0).sha256()),
				new ScriptMigration.Entry("UI",id(1099),plan().entries().get(0).sha256())),id(50),0));
	}
	@Test void allElevenRootRuntimeNamesCanBeSelectedTogether() {
		var entries=new ArrayList<ScriptMigration.Entry>(); int index=0;
		for (String name:List.of("HUD","UI","Attacher","LSHUD_Avatar","LSHUD_FX","LSHUD_Inventory",
			"LSHUD_Layout","LSHUD_Materia","LSHUD_State","LSHUD_Stats","LSHUD_Zone")) {
			entries.add(new ScriptMigration.Entry(name,id(2000+index++),plan().entries().get(0).sha256()));
		}
		assertEquals(11,runtimePlan(entries,0,id(50)).entries().size());
	}
	ScriptMigration.Plan runtimePlan(List<ScriptMigration.Entry> entries,int bits,String experience) {
		return new ScriptMigration.Plan(id(1),plan().baselineSha256(),entries,experience,bits);
	}
	ScriptMigration.Recovery runRuntime(Sim sim,ScriptMigration.Plan plan) throws Exception {
		byte[] source="approved source".getBytes(StandardCharsets.UTF_8);
		Map<String,byte[]> sources=new HashMap<>();
		for (var entry:plan.entries()) { sources.put(entry.item(),source); }
		return ScriptMigration.run(plan,id(3),ScriptMigration.previewHash(plan,id(3)),sources,sim,10);
	}
	@Test void uiAndAttacherUseTheFullBackupExperienceAndPermissionWorkflow() throws Exception {
		String exp="c5f90542-f7e7-11ef-a331-0242ac110005",hash=plan().entries().get(0).sha256();
		for (boolean both:new boolean[]{false,true}) {
			Sim sim=new Sim(); sim.expectedCount=both?2:1; sim.experience=exp;
			var entries=new ArrayList<ScriptMigration.Entry>();
			entries.add(new ScriptMigration.Entry("UI",id(1005),hash));
			if (both) { entries.add(new ScriptMigration.Entry("Attacher",id(1004),hash)); }
			var result=runRuntime(sim,runtimePlan(entries,0xe000,exp));
			assertTrue(result.complete()); assertEquals(sim.expectedCount,sim.copies); assertEquals(sim.expectedCount,sim.compiles);
			assertEquals(sim.expectedCount,sim.removes); assertEquals(sim.expectedCount,sim.renames);
			assertEquals(2,sim.uiAssociationReads);
			assertTrue(result.replacements().stream().allMatch(r->r.compiledExperienceVerified()&&r.installedExperienceVerified()&&
				r.nextOwnerAfter()!=null&&(r.nextOwnerAfter()&0xe000)==0xe000));
			assertEquals(sim.original.get(sim.key(id(1003))),sim.scope.get(sim.key(id(1003))));
			assertEquals(sim.original.get(id(2)+":"+id(1006)),sim.scope.get(id(2)+":"+id(1006)));
			if (!both) { assertEquals(sim.original.get(sim.key(id(1004))),sim.scope.get(sim.key(id(1004)))); }
		}
	}
	@Test void childItemsAndMismatchedParentCannotMasqueradeAsRootUi() {
		String hash=plan().entries().get(0).sha256();
		var childPlan=runtimePlan(List.of(new ScriptMigration.Entry("UI",id(1006),hash)),0,id(50));
		for (boolean forgedRootKey:new boolean[]{false,true}) {
			Sim sim=new Sim();
			if (forgedRootKey) { sim.scope.put(sim.key(id(1006)),item(id(1006),id(2),"UI",565248,"")); }
			assertThrows(IllegalStateException.class,()->runRuntime(sim,childPlan));
			assertTrue(sim.events.isEmpty());
		}
	}
	@Test void selectedAndUnselectedUiOrAttacherDriftStopsBeforeRemoval() {
		String hash=plan().entries().get(0).sha256();
		for (String[] scenario:List.of(new String[]{"UI",id(1005),id(1005)},
			new String[]{"UI",id(1005),id(1004)},new String[]{"Attacher",id(1004),id(1005)})) {
			var selected=runtimePlan(List.of(new ScriptMigration.Entry(scenario[0],scenario[1],hash)),0,id(50));
			Sim sim=new Sim(); sim.expectedCount=1; sim.driftScript=scenario[2];
			assertThrows(IOException.class,()->runRuntime(sim,selected));
			assertEquals(0,sim.removes); assertEquals(1,sim.folder.size());
			assertFalse(sim.journal.get(sim.journal.size()-1).complete());
		}
	}
	@Test void originalUiExperienceMustMatchBeforeWritesAndAgainBeforeRemoval() {
		String hash=plan().entries().get(0).sha256();
		var ui=runtimePlan(List.of(new ScriptMigration.Entry("UI",id(1005),hash)),0,id(50));
		for (String other:List.of(id(51),Experience.ZERO)) {
			Sim mismatch=new Sim(); mismatch.expectedCount=1; mismatch.originalUiExperience=other;
			assertThrows(IllegalStateException.class,()->runRuntime(mismatch,ui)); assertTrue(mismatch.events.isEmpty());
		}
		Sim drift=new Sim(); drift.expectedCount=1;
		drift.originalUiExperience=id(51); drift.changeUiExperienceBeforeRemoval=true;
		assertThrows(IOException.class,()->runRuntime(drift,ui)); assertEquals(0,drift.removes); assertEquals(1,drift.folder.size());
	}
	@Test void rootNameCollisionBlocksBeforeMutationButMatchingChildNameHasAnIndependentNamespace() throws Exception {
		Sim collision=new Sim(); collision.scope.put(collision.key(id(1099)),item(id(1099),id(1),"HUD",565248,""));
		assertThrows(IllegalArgumentException.class,()->run(collision)); assertTrue(collision.events.isEmpty());
		Sim child=new Sim(); var old=child.scope.get(id(2)+":"+id(1006));
		child.scope.put(id(2)+":"+id(1006),copy(old,old.id(),old.parent(),"HUD",old.description(),old.ownerMask()));
		assertTrue(run(child).complete()); assertEquals("HUD",child.scope.get(id(2)+":"+id(1006)).name());
	}
	@Test void visibleBackupAssetChangeAfterCompilationBlocksEveryOriginalRemoval() {
		Sim sim=new Sim(); sim.backupAssetDrift=true;
		assertThrows(IOException.class,()->run(sim)); assertEquals(2,sim.compiles); assertEquals(0,sim.removes);
		assertTrue(sim.scope.keySet().containsAll(sim.original.keySet()));
	}
	@Test void broadUnknownUnownedOrForSaleInitialStageNeverReceivesSourceAndLeavesVerifiedBackups() {
		for (int profile:new int[]{0,1,2,3,4,5,6,7,8,9,10,13}) {
			Sim sim=new Sim(); sim.initialPrivacy=profile;
			assertThrows(IOException.class,()->run(sim)); assertEquals(0,sim.compiles); assertEquals(0,sim.removes);
			assertEquals(2,sim.folder.size()); assertEquals(1,sim.stages);
			assertEquals(sim.original,sim.scope.entrySet().stream().filter(e->sim.original.containsKey(e.getKey()))
				.collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,Map.Entry::getValue)));
			assertFalse(sim.journal.get(sim.journal.size()-1).complete());
		}
	}
	@Test void privateNormalizationAcceptsAbsentNextOwnerMoveAndInactiveSalePriceWithoutRewritingOldMasks() throws Exception {
		for (int profile:new int[]{-1,11,12}) {
			Sim sim=new Sim(); sim.initialPrivacy=profile; assertTrue(run(sim).complete());
			assertEquals(565248,sim.folder.get(0).ownerMask()); assertEquals(565248,sim.folder.get(0).nextOwnerMask());
		}
	}
	@Test void permissionDriftAfterCompileOrInstallStopsBeforeAnyNextMutationAndRetainsRecovery() {
		for (int phase:new int[]{1,2}) {
			Sim sim=new Sim(); sim.privacyDrift=phase;
			assertThrows(IOException.class,()->run(sim));
			assertEquals(phase==1?0:1,sim.removes); assertEquals(phase==1?0:1,sim.renames);
			assertFalse(sim.journal.get(sim.journal.size()-1).complete()); assertEquals(2,sim.folder.size());
		}
	}
}
