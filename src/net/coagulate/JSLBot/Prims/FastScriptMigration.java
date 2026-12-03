package net.coagulate.JSLBot.Prims;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Root-only, one-at-a-time replacement using an earlier verified backup journal. */
public final class FastScriptMigration {
	private FastScriptMigration() {}
	public record Installed(String original,String item,String name,String asset,int nextOwnerMask,boolean assetReadbackVerified) {}
	public record Recovery(String phase,String root,String backupFolder,String previewHash,String experience,int nextOwnerBits,
	                       String original,String stageName,String stagedItem,String compiledAsset,List<Installed> installed,
	                       Integer observedNextOwnerMask,Integer missingNextOwnerBits,boolean complete,String errorCode,String limitations) {}
	private static final class Failure extends IllegalStateException {
		Failure(String code) { super(code); }
	}
	public interface Backend {
		String agent();
		void prepare() throws Exception;
		List<TaskInventory.Item> rootItems() throws Exception;
		List<TaskInventory.Item> backupItems(String folder) throws Exception;
		void create(String name) throws Exception;
		boolean running(String item) throws Exception;
		String compile(String item,byte[] source,String experience) throws Exception;
		String association(String item) throws Exception;
		void remove(String item) throws Exception;
		void install(TaskInventory.Item item,String asset,String name,String description,int bits) throws Exception;
		void journal(Recovery state,boolean create) throws Exception;
	}
	public static String previewHash(ScriptMigration.Plan plan,String folder,String priorJournalHash) {
		if (priorJournalHash==null||!priorJournalHash.matches("[0-9a-f]{64}")) { throw new IllegalArgumentException("Prior journal SHA256 required"); }
		return ScriptMigration.hash(("fast-root-v1|"+ScriptMigration.previewHash(plan,folder)+"|"+priorJournalHash).getBytes(StandardCharsets.UTF_8));
	}
	private static boolean known(String asset) { return asset!=null&&!asset.equals(Experience.ZERO); }
	private static boolean compatible(String a,String b) { return !known(a)||!known(b)||a.equalsIgnoreCase(b); }
	private static TaskInventory.Item exact(List<TaskInventory.Item> items,String id) {
		List<TaskInventory.Item> found=items.stream().filter(i->i.id().equalsIgnoreCase(id)).toList();
		if (found.size()!=1) { throw new IllegalStateException("Exact root item unavailable or ambiguous"); }
		return found.get(0);
	}
	private static TaskInventory.Item original(List<TaskInventory.Item> items,ScriptMigration.Entry entry,String root,String agent) {
		TaskInventory.Item old=exact(items,entry.item());
		if (!old.script()||!old.parent().equalsIgnoreCase(root)||!old.owner().equalsIgnoreCase(agent)||old.groupOwned()||
		    !old.name().equals(entry.name())||items.stream().filter(i->i.name().equals(entry.name())).count()!=1) {
			throw new IllegalStateException("Exact unique owned original unavailable");
		}
		return old;
	}
	private static void preserveUiExperience(ScriptMigration.Plan plan,ScriptMigration.Entry entry,Backend backend) throws Exception {
		if (entry.name().equals("UI")&&!plan.experience().equals(Reindex.id(backend.association(entry.item())))) {
			throw new IllegalStateException("Original UI Experience differs from the selected Experience");
		}
	}
	public static void validateBackups(ScriptMigration.Plan plan,String folder,ScriptMigration.Recovery prior,
	                                    List<TaskInventory.Item> root,List<TaskInventory.Item> backups,String agent) {
		if (prior==null||prior.root()==null||prior.backupFolder()==null||prior.originalItems()==null||prior.replacements()==null||
		    !prior.root().equalsIgnoreCase(plan.root())||!prior.backupFolder().equalsIgnoreCase(folder)) {
			throw new IllegalArgumentException("Prior backup journal root/folder unavailable or changed");
		}
		Set<String> used=new HashSet<>();
		for (ScriptMigration.Entry entry:plan.entries()) {
			TaskInventory.Item old=original(root,entry,plan.root(),agent);
			ScriptMigration.Identity previous=prior.originalItems().get(plan.root()+":"+Reindex.id(entry.item()));
			if (!ScriptMigration.identity(old).equals(previous)) { throw new IllegalStateException("Original differs from backup journal"); }
			List<ScriptMigration.Replacement> matches=prior.replacements().stream().filter(r->r.original().equalsIgnoreCase(entry.item())&&
				r.name().equals(entry.name())&&r.backup()!=null).toList();
			if (matches.size()!=1) { throw new IllegalStateException("Prior verified backup binding missing or ambiguous"); }
			ScriptMigration.Replacement saved=matches.get(0);
			TaskInventory.Item backup=exact(backups,saved.backup().id());
			if (!used.add(Reindex.id(backup.id()))||!backup.parent().equalsIgnoreCase(folder)||
			    !ScriptMigration.identity(backup).equals(saved.backup())||!ScriptMigration.sameProperties(old,backup)||
			    !compatible(saved.backupAsset(),backup.asset())||!compatible(old.asset(),backup.asset())) {
				throw new IllegalStateException("Fresh backup does not match the journaled original");
			}
		}
	}
	private static TaskInventory.Item renamed(TaskInventory.Item stage,String asset,TaskInventory.Item old,int bits) {
		return new TaskInventory.Item(stage.id(),stage.parent(),asset,stage.creator(),stage.owner(),stage.group(),
			stage.baseMask(),stage.ownerMask(),stage.groupMask(),stage.everyoneMask(),stage.nextOwnerMask()|bits,stage.groupOwned(),
			stage.type(),stage.inventoryType(),stage.flags(),stage.saleType(),stage.salePrice(),old.name(),old.description(),stage.creationDate());
	}
	private static List<TaskInventory.Item> awaitRead(Backend backend,long timeoutMillis,
	                                                  java.util.function.Predicate<List<TaskInventory.Item>> ready) throws Exception {
		long deadline=System.nanoTime()+timeoutMillis*1_000_000;
		while (true) {
			List<TaskInventory.Item> items=backend.rootItems();
			if (ready.test(items)) { return items; }
			if (System.nanoTime()>=deadline) { throw new Failure("READBACK_TIMEOUT_OUTCOME_UNKNOWN"); }
			Thread.sleep(100);
		}
	}
	public static Recovery run(ScriptMigration.Plan plan,String folder,String journalHash,String expectedPreview,
	                           ScriptMigration.Recovery prior,Map<String,byte[]> sources,Backend backend,long timeoutMillis) throws Exception {
		folder=Reindex.id(folder); String digest=previewHash(plan,folder,journalHash);
		if (!digest.equals(expectedPreview)) { throw new IllegalArgumentException("Fast preview hash mismatch"); }
		for (var entry:plan.entries()) {
			byte[] source=Objects.requireNonNull(sources.get(Reindex.id(entry.item())));
			if (!entry.sha256().equals(ScriptMigration.hash(source))) { throw new IllegalArgumentException("Source hash mismatch"); }
		}
		backend.prepare(); List<TaskInventory.Item> current=backend.rootItems();
		validateBackups(plan,folder,prior,current,backend.backupItems(folder),backend.agent());
		for (var entry:plan.entries()) { preserveUiExperience(plan,entry,backend); }
		List<Installed> installed=new ArrayList<>(); Map<String,TaskInventory.Item> verified=new HashMap<>();
		String phase="start",original=null,stageName=null,staged=null,asset=null; Integer observedNext=null;
		try {
			backend.journal(state(phase,plan,folder,digest,null,null,null,null,installed,null,false,null),true);
			for (var entry:plan.entries()) {
				backend.prepare(); current=backend.rootItems(); TaskInventory.Item old=original(current,entry,plan.root(),backend.agent());
				if (!ScriptMigration.identity(old).equals(prior.originalItems().get(plan.root()+":"+Reindex.id(entry.item())))) {
					throw new IllegalStateException("Original changed since backup verification");
				}
				original=Reindex.id(old.id()); staged=null; asset=null; observedNext=null; stageName="!!migration_"+UUID.randomUUID();
				final String createdName=stageName,originalId=original;
				if (current.stream().anyMatch(i->i.name().equals(createdName))) { throw new IllegalStateException("Stage name collision"); }
				Set<String> before=new HashSet<>(); for (var item:current) { before.add(Reindex.id(item.id())); }
				phase="stage-create-pending"; backend.journal(state(phase,plan,folder,digest,original,stageName,null,null,installed,null,false,null),false);
				backend.create(stageName);
				current=awaitRead(backend,timeoutMillis,items->{
					long count=items.stream().filter(i->i.name().equals(createdName)).count();
					if (count>1) { throw new Failure("AMBIGUOUS_NEW_STAGE"); }
					return count==1;
				});
				List<TaskInventory.Item> candidates=current.stream().filter(i->i.name().equals(createdName)).toList();
				if (candidates.size()!=1) { throw new IllegalStateException("Stage create outcome unknown"); }
				TaskInventory.Item stage=candidates.get(0); staged=Reindex.id(stage.id());
				if (before.contains(staged)||!stage.parent().equalsIgnoreCase(plan.root())||!stage.creator().equalsIgnoreCase(backend.agent())||
				    !stage.description().equals("JSLBot stopped migration staging")) {
					throw new IllegalStateException("New stage identity unknown");
				}
				ScriptMigration.requirePrivateItem(stage,backend.agent());
				if (backend.running(staged)) { throw new Failure("STAGE_RUNNING_CALLBACKS_MAY_HAVE_EXECUTED"); }
				phase="compile-pending"; backend.journal(state(phase,plan,folder,digest,original,stageName,staged,null,installed,null,false,null),false);
				asset=Reindex.id(backend.compile(staged,sources.get(original),plan.experience()));
				if (!known(asset)) { throw new IllegalStateException("Compiler asset acknowledgement missing"); }
				phase="experience-readback"; backend.journal(state(phase,plan,folder,digest,original,stageName,staged,asset,installed,null,false,null),false);
				long associationDeadline=System.nanoTime()+timeoutMillis*1_000_000;
				while (true) {
					String associated=Reindex.id(backend.association(staged));
					if (plan.experience().equals(associated)) { break; }
					if (!associated.equals(Experience.ZERO)) { throw new Failure("COMPILED_EXPERIENCE_MISMATCH"); }
					if (System.nanoTime()>=associationDeadline) { throw new Failure("COMPILED_EXPERIENCE_UNBOUND_OR_UNKNOWN"); }
					Thread.sleep(100);
				}
				final String createdId=staged,compiledAsset=asset;
				current=awaitRead(backend,timeoutMillis,items->{
					TaskInventory.Item candidate=exact(items,createdId);
					if (compatible(compiledAsset,candidate.asset())) { return true; }
					if (known(stage.asset())&&stage.asset().equalsIgnoreCase(candidate.asset())) { return false; }
					throw new Failure("COMPILED_ASSET_READBACK_CONFLICT");
				});
				TaskInventory.Item compiled=exact(current,staged);
				ScriptMigration.requirePrivateItem(compiled,backend.agent());
				if (backend.running(staged)) { throw new Failure("STAGE_RUNNING_CALLBACKS_MAY_HAVE_EXECUTED"); }
				TaskInventory.Item liveOriginal=original(current,entry,plan.root(),backend.agent());
				if (!ScriptMigration.sameItem(stage,compiled)||!compatible(asset,compiled.asset())||
				    !ScriptMigration.sameItem(old,liveOriginal)||!compatible(old.asset(),liveOriginal.asset())) {
					throw new IllegalStateException("Compiled stage or original changed");
				}
				if ((compiled.baseMask()&compiled.ownerMask()&plan.nextOwnerBits())!=plan.nextOwnerBits()) {
					throw new IllegalStateException("Stage cannot grant requested next-owner bits");
				}
				preserveUiExperience(plan,entry,backend);
				phase="original-remove-pending"; backend.journal(state(phase,plan,folder,digest,original,stageName,staged,asset,installed,null,false,null),false);
				backend.remove(original);
				current=awaitRead(backend,timeoutMillis,items->{
					TaskInventory.Item candidate=exact(items,createdId);
					if (!ScriptMigration.sameItem(compiled,candidate)||!compatible(compiledAsset,candidate.asset())) { throw new Failure("STAGE_CHANGED_DURING_REMOVAL"); }
					List<TaskInventory.Item> oldItems=items.stream().filter(i->i.id().equalsIgnoreCase(originalId)).toList();
					if (oldItems.isEmpty()) { return true; }
					if (oldItems.size()!=1||!ScriptMigration.sameItem(old,oldItems.get(0))||!compatible(old.asset(),oldItems.get(0).asset())) {
						throw new Failure("ORIGINAL_CHANGED_DURING_REMOVAL");
					}
					return false;
				});
				if (current.stream().anyMatch(i->i.id().equalsIgnoreCase(originalId)||i.name().equals(old.name()))||
				    !ScriptMigration.sameItem(compiled,exact(current,staged))) { throw new IllegalStateException("Removal or stage readback unknown"); }
				phase="install-pending"; backend.journal(state(phase,plan,folder,digest,original,stageName,staged,asset,installed,null,false,null),false);
				backend.install(compiled,asset,old.name(),old.description(),plan.nextOwnerBits());
				TaskInventory.Item expected=renamed(compiled,asset,old,plan.nextOwnerBits());
				current=awaitRead(backend,timeoutMillis,items->{
					TaskInventory.Item candidate=exact(items,createdId);
					if (ScriptMigration.sameItem(compiled,candidate)) { return false; }
					return true;
				});
				TaskInventory.Item result=exact(current,staged);
				observedNext=result.nextOwnerMask();
				if ((observedNext&plan.nextOwnerBits())!=plan.nextOwnerBits()) { throw new Failure("NEXT_OWNER_BITS_NOT_READ_BACK"); }
				if (!ScriptMigration.sameItem(expected,result)||!compatible(asset,result.asset())||
				    current.stream().filter(i->i.name().equals(old.name())).count()!=1) { throw new IllegalStateException("Install/permission readback unknown"); }
				if (entry.name().equals("UI")&&!plan.experience().equals(Reindex.id(backend.association(staged)))) {
					throw new IllegalStateException("Installed UI Experience mismatch");
				}
				installed.add(new Installed(original,staged,old.name(),asset,result.nextOwnerMask(),known(result.asset())));
				verified.put(staged,result);
				phase="installed"; backend.journal(state(phase,plan,folder,digest,original,stageName,staged,asset,installed,observedNext,false,null),false);
			}
			current=backend.rootItems();
			for (Installed i:installed) {
				TaskInventory.Item item=exact(current,i.item());
				if (!ScriptMigration.sameItem(verified.get(i.item()),item)||!compatible(i.asset(),item.asset())||
				    current.stream().filter(v->v.name().equals(i.name())).count()!=1) { throw new IllegalStateException("Final root readback changed"); }
			}
			Recovery result=state("complete",plan,folder,digest,null,null,null,null,installed,null,true,null);
			backend.journal(result,false); return result;
		} catch (Exception|AssertionError failure) {
			String code=failure instanceof Failure?failure.getMessage():failure.getClass().getSimpleName();
			Recovery recovery=state(phase,plan,folder,digest,original,stageName,staged,asset,installed,observedNext,false,code);
			try { backend.journal(recovery,false); }
			catch (Exception persistence) { throw new IOException("Fast migration journal failed; inspect root; no automatic retry. "+Layout.JSON.toJson(recovery)); }
			throw new IOException("Fast migration stopped; inspect exact root and journal before recovery; no automatic retry. "+Layout.JSON.toJson(recovery));
		}
	}
	private static Recovery state(String phase,ScriptMigration.Plan plan,String folder,String hash,String original,String stageName,
	                              String staged,String asset,List<Installed> installed,Integer observedNext,boolean complete,String error) {
		return new Recovery(phase,plan.root(),folder,hash,plan.experience(),plan.nextOwnerBits(),original,stageName,staged,asset,List.copyOf(installed),
			observedNext,observedNext==null?null:plan.nextOwnerBits()&~observedNext,complete,error,
			"Root-only checks; other prims and runtime scripts are not audited. Hidden assets do not prove source equivalence; compiled asset relies on CAPS acknowledgement when readback is hidden.");
	}
}
