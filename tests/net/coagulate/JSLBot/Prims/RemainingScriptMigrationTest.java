package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.Packets.Packet;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RemainingScriptMigrationTest {
	static String id(int n) { return String.format("abcdefab-0000-0000-0000-%012d",n); }
	static final byte[] SOURCE="private source sentinel".getBytes(StandardCharsets.UTF_8);
	static final String HASH=ScriptMigration.hash(SOURCE),ROOT=id(1),CHILD=id(2),ITEM=id(3),FOLDER=id(4),EXP=id(5),AGENT=id(6);
	static TaskInventory.Item item(String id,String parent,String name,int mask,String description) {
		return new TaskInventory.Item(id,parent,Experience.ZERO,id(7),AGENT,Experience.ZERO,mask,mask,0,0,0x80000,false,
			10,10,0,0,0,name,description,1);
	}
	static TaskInventory.Item copy(TaskInventory.Item i,String id,String parent,String name,String description,String asset,int next) {
		return new TaskInventory.Item(id,parent,asset,i.creator(),i.owner(),i.group(),i.baseMask(),i.ownerMask(),i.groupMask(),
			i.everyoneMask(),next,i.groupOwned(),i.type(),i.inventoryType(),i.flags(),i.saleType(),i.salePrice(),name,description,i.creationDate());
	}
	static class Sim implements RemainingScriptMigration.Backend {
		final List<TaskInventory.Item> target=new ArrayList<>(),folder=new ArrayList<>();
		final List<String> events=new ArrayList<>(); final List<RemainingScriptMigration.Recovery> journal=new ArrayList<>();
		final String targetId;
		String originalExperience=EXP,compiledExperience; boolean unknownOriginal,deny,wrongAssociation,missingBackup,extraBackup;
		boolean capped,runningOriginal,runningStage,finalRunning,compileFails,loseVerifiedBackup;
		int targetReads,folderReads,authReads,compiles,originalAssociationReads,changeOriginalAt,denyAt;
		Sim(String prim,String name) {
			targetId=prim; target.add(item(ITEM,prim,name,0x8e000,"secret description"));
		}
		public String agent() { return AGENT; }
		public void prepare() {}
		public List<TaskInventory.Item> targetItems() { targetReads++; return List.copyOf(target); }
		public List<TaskInventory.Item> folderItems(String f) {
			assertEquals(FOLDER,f); folderReads++;
			if (loseVerifiedBackup&&folderReads==4) { folder.clear(); }
			return List.copyOf(folder);
		}
		public boolean running(String item) {
			return item.equals(ITEM)?runningOriginal:runningStage||(finalRunning&&events.contains("install"));
		}
		public Experience.MetadataObservation association(String item) {
			if (item.equals(ITEM)) {
				if (unknownOriginal) { throw new RemainingScriptMigration.Failure("EXPERIENCE_OBSERVATION_UNKNOWN"); }
				if (++originalAssociationReads==changeOriginalAt) { return new Experience.MetadataObservation(id(99),"observed"); }
				return new Experience.MetadataObservation(originalExperience,"observed");
			}
			return new Experience.MetadataObservation(wrongAssociation?id(99):compiledExperience,"observed");
		}
		public void authorize(String exp) {
			authReads++; if (deny||authReads==denyAt) { throw new RemainingScriptMigration.Failure("EXPERIENCE_AUTHORIZATION_UNKNOWN_OR_DENIED"); }
		}
		public void copy(String item,String f) {
			events.add("copy"); if (missingBackup) { return; }
			var old=target.stream().filter(i->i.id().equals(item)).findFirst().orElseThrow();
			folder.add(RemainingScriptMigrationTest.copy(old,id(21),f,old.name(),old.description(),old.asset(),old.nextOwnerMask()));
			if (extraBackup) { folder.add(RemainingScriptMigrationTest.copy(old,id(22),f,old.name(),old.description(),old.asset(),old.nextOwnerMask())); }
		}
		public void create(String name) {
			events.add("create"); var i=item(id(30),targetId,name,0xe000,"JSLBot stopped migration staging");
			target.add(new TaskInventory.Item(i.id(),i.parent(),i.asset(),AGENT,AGENT,i.group(),i.baseMask(),i.ownerMask(),
				i.groupMask(),i.everyoneMask(),i.nextOwnerMask(),false,10,10,0,0,0,name,i.description(),i.creationDate()));
		}
		public String compile(String id,byte[] source,String exp) throws IOException {
			events.add("compile"); compiles++; assertArrayEquals(SOURCE,source);
			if (compileFails) { throw new IOException("compiler echoed private source sentinel"); }
			compiledExperience=exp; int index=index(id); var old=target.get(index);
			target.set(index,RemainingScriptMigrationTest.copy(old,old.id(),old.parent(),old.name(),old.description(),id(40),old.nextOwnerMask())); return id(40);
		}
		public void remove(String id) { events.add("remove"); assertTrue(target.removeIf(i->i.id().equals(id))); }
		public void install(TaskInventory.Item i,String asset,String name,String desc) {
			events.add("install"); target.set(index(i.id()),RemainingScriptMigrationTest.copy(i,i.id(),i.parent(),name,desc,asset,
				i.nextOwnerMask()|(capped?0:RemainingScriptMigration.RECIPIENT_BITS)));
		}
		public void journal(RemainingScriptMigration.Recovery state,boolean create) { journal.add(state); }
		int index(String id) { for (int n=0;n<target.size();n++) { if (target.get(n).id().equals(id)) { return n; } } throw new AssertionError(); }
	}
	RemainingScriptMigration.Plan plan(String target,String name) { return new RemainingScriptMigration.Plan(ROOT,target,ITEM,name,HASH,FOLDER); }
	RemainingScriptMigration.Recovery run(RemainingScriptMigration.Plan plan,Sim sim) throws Exception {
		String hash=RemainingScriptMigration.preview(plan,SOURCE,sim).previewHash();
		sim.events.clear(); return RemainingScriptMigration.run(plan,SOURCE,hash,sim,1);
	}
	@Test void boundRootAndUnboundChildAreBackedUpAndReplacedWithOriginalExperience() throws Exception {
		for (boolean child:new boolean[]{false,true}) {
			var plan=plan(child?CHILD:ROOT,child?"Floating text":"UI"); var sim=new Sim(plan.target(),plan.name());
			if (child) { sim.originalExperience=Experience.ZERO; }
			var result=run(plan,sim);
			assertTrue(result.complete()); assertEquals(sim.originalExperience,result.experience()); assertEquals(sim.originalExperience,sim.compiledExperience);
			assertEquals(List.of("copy","create","compile","remove","install"),sim.events);
			assertEquals(child?0:3,sim.authReads); assertEquals(4,sim.folderReads);
			assertEquals(0xe000,result.observedNextOwnerMask()&0xe000); assertEquals(0,result.missingNextOwnerBits());
			assertEquals(plan.name(),sim.target.get(0).name()); assertEquals(plan.target(),sim.target.get(0).parent());
			assertEquals(1,sim.folder.size()); assertFalse(Layout.JSON.toJson(result).contains("secret description"));
			assertFalse(Layout.JSON.toJson(sim.journal).contains("private source sentinel"));
		}
	}
	@Test void verifiedInventoryDoesNotRequireAnAckAndAckDoesNotProveReceipt() throws Exception {
		for (boolean ack:new boolean[]{false,true}) {
			var sim=new Sim(CHILD,"Floating text") {
				@Override public void copy(String original,String folder,java.util.function.Consumer<Packet.Transmission> observer) {
					var trace=new Packet.Transmission(); observer.accept(trace); trace.succeeded();
					if (ack) { trace.acknowledged(); }
					missingBackup=ack; copy(original,folder);
				}
			};
			var plan=plan(CHILD,"Floating text");
			if (ack) {
				assertThrows(IOException.class,()->run(plan,sim));
				assertEquals(List.of("copy"),sim.events);
			} else { assertTrue(run(plan,sim).complete()); }
			var last=sim.journal.get(sim.journal.size()-1);
			assertEquals(new TaskCopy.Outcome(ITEM,true,ack,!ack,ack?null:id(21),ack),last.copyOutcome());
			assertEquals(last.copyOutcome().inventoryItem(),last.backup());
		}
	}
	@Test void namesTargetsAndCopyRightsAreStrictlyScoped() {
		assertThrows(IllegalArgumentException.class,()->plan(ROOT,"HUD"));
		assertThrows(IllegalArgumentException.class,()->plan(ROOT,"Floating text"));
		assertThrows(IllegalArgumentException.class,()->plan(CHILD,"UI"));
		var plan=plan(ROOT,"Attacher"); var sim=new Sim(ROOT,"Attacher");
		sim.target.set(0,item(ITEM,ROOT,"Attacher",0x84000,"secret description"));
		assertThrows(Exception.class,()->RemainingScriptMigration.preview(plan,SOURCE,sim)); assertTrue(sim.events.isEmpty());
		sim.target.set(0,item(ITEM,ROOT,"Attacher",0x8e000,"a".repeat(255)));
		assertThrows(Exception.class,()->RemainingScriptMigration.preview(plan,SOURCE,sim)); assertTrue(sim.events.isEmpty());
	}
	@Test void unknownExperienceDeniedAuthorizationOrRunningOriginalNeverMutate() {
		for (int scenario=0;scenario<3;scenario++) {
			var plan=plan(ROOT,"UI"); var sim=new Sim(ROOT,"UI");
			sim.unknownOriginal=scenario==0; sim.deny=scenario==1; sim.runningOriginal=scenario==2;
			assertThrows(Exception.class,()->RemainingScriptMigration.preview(plan,SOURCE,sim)); assertTrue(sim.events.isEmpty());
		}
	}
	@Test void lostOrAmbiguousBackupNeverCreatesOrRemovesAnything() {
		for (boolean ambiguous:new boolean[]{false,true}) {
			var plan=plan(ROOT,"UI"); var sim=new Sim(ROOT,"UI"); sim.missingBackup=!ambiguous; sim.extraBackup=ambiguous;
			var error=assertThrows(Exception.class,()->run(plan,sim)); assertEquals(List.of("copy"),sim.events);
			assertEquals(ITEM,sim.target.get(0).id()); assertFalse(error.getMessage().contains("secret description"));
		}
	}
	@Test void compilationExperienceAndStoppedFailuresLeaveOriginalAndReportRecovery() {
		for (int scenario=0;scenario<3;scenario++) {
			var plan=plan(ROOT,"UI"); var sim=new Sim(ROOT,"UI");
			sim.compileFails=scenario==0; sim.wrongAssociation=scenario==1; sim.runningStage=scenario==2;
			var error=assertThrows(Exception.class,()->run(plan,sim)); assertFalse(error.getMessage().contains("private source sentinel"));
			assertFalse(sim.events.contains("remove")); assertEquals(ITEM,sim.target.get(0).id());
			assertFalse(sim.journal.get(sim.journal.size()-1).complete());
		}
	}
	@Test void lostBackupChangedOriginalExperienceOrWithdrawnAuthorizationStopsBeforeRemoval() {
		for (int scenario=0;scenario<3;scenario++) {
			var plan=plan(ROOT,"UI"); var sim=new Sim(ROOT,"UI");
			sim.loseVerifiedBackup=scenario==0; sim.changeOriginalAt=scenario==1?3:0; sim.denyAt=scenario==2?3:0;
			assertThrows(Exception.class,()->run(plan,sim));
			assertFalse(sim.events.contains("remove")); assertTrue(sim.target.stream().anyMatch(i->i.id().equals(ITEM)));
			assertEquals(1,sim.events.stream().filter("copy"::equals).count());
		}
	}
	@Test void cappedPermissionsAndRunningFinalStateAreNotReportedAsSuccess() {
		for (boolean cap:new boolean[]{false,true}) {
			var plan=plan(CHILD,"Floating text"); var sim=new Sim(CHILD,"Floating text"); sim.capped=cap; sim.finalRunning=!cap;
			assertThrows(Exception.class,()->run(plan,sim)); var recovery=sim.journal.get(sim.journal.size()-1);
			assertFalse(recovery.complete()); assertEquals(cap?"NEXT_OWNER_BITS_NOT_READ_BACK":"STAGE_RUNNING_CALLBACKS_MAY_HAVE_EXECUTED",recovery.errorCode());
			if (cap) { assertEquals(0xe000,recovery.missingNextOwnerBits()); }
		}
	}
	@Test void sourceAndPreviewMismatchesNeverMutate() throws Exception {
		var plan=plan(ROOT,"UI"); var sim=new Sim(ROOT,"UI"); var preview=RemainingScriptMigration.preview(plan,SOURCE,sim);
		assertEquals(HASH,new RemainingScriptMigration.Plan(ROOT,ROOT,ITEM,"UI",HASH.toUpperCase(Locale.ROOT),FOLDER).sourceSha256());
		assertThrows(Exception.class,()->RemainingScriptMigration.run(plan,"wrong".getBytes(StandardCharsets.UTF_8),preview.previewHash(),sim,1));
		sim.originalExperience=Experience.ZERO;
		assertThrows(Exception.class,()->RemainingScriptMigration.run(plan,SOURCE,preview.previewHash(),sim,1)); assertTrue(sim.events.isEmpty());
	}
}
