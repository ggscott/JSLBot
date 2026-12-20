package net.coagulate.JSLBot.Prims;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Predicate;

/** One explicitly selected remaining HUD script; never modifies an original's permissions. */
public final class RemainingScriptMigration {
	private RemainingScriptMigration() {}
	public static final int RECIPIENT_BITS=0xe000;
	public record Plan(String root,String target,String item,String name,String sourceSha256,String backupFolder,boolean confirmUnbound) {
		public Plan(String root,String target,String item,String name,String sourceSha256,String backupFolder) {
			this(root,target,item,name,sourceSha256,backupFolder,false);
		}
		public Plan {
			root=Reindex.id(root); target=Reindex.id(target); item=Reindex.id(item); backupFolder=Reindex.id(backupFolder);
			if (root.equals(Experience.ZERO)||target.equals(Experience.ZERO)||item.equals(Experience.ZERO)||backupFolder.equals(Experience.ZERO)||
			    sourceSha256==null||!sourceSha256.matches("(?i)[0-9a-f]{64}")) { throw new IllegalArgumentException("Exact nonzero IDs and source SHA256 required"); }
			sourceSha256=sourceSha256.toLowerCase(Locale.ROOT);
			if (root.equals(target)?!Set.of("UI","Attacher").contains(name):!"Floating text".equals(name)) {
				throw new IllegalArgumentException("Only root UI/Attacher or child Floating text is supported");
			}
			if (confirmUnbound&&root.equals(target)) {
				throw new IllegalArgumentException("Unbound inference is limited to child Floating text scripts");
			}
		}
	}
	public record Preview(String previewHash,String root,String target,String original,String name,String experience,String observation,
	                      boolean confirmUnbound,String backupFolder,
	                      String warning) {}
	public record Recovery(String phase,String root,String target,String original,String name,String experience,String observation,
	                       boolean confirmUnbound,String backupFolder,
	                       String backup,String stageName,String stagedItem,String compiledAsset,Integer observedNextOwnerMask,
	                       Integer missingNextOwnerBits,boolean complete,String errorCode,String limitations,TaskCopy.Outcome copyOutcome) {
		public Recovery(String phase,String root,String target,String original,String name,String experience,String observation,
		                boolean confirmUnbound,String backupFolder,String backup,String stageName,String stagedItem,String compiledAsset,
		                Integer observedNextOwnerMask,Integer missingNextOwnerBits,boolean complete,String errorCode,String limitations) {
			this(phase,root,target,original,name,experience,observation,confirmUnbound,backupFolder,backup,stageName,stagedItem,
				compiledAsset,observedNextOwnerMask,missingNextOwnerBits,complete,errorCode,limitations,null);
		}
	}
	public interface Backend extends TaskCopy.Sender {
		String agent();
		void prepare() throws Exception;
		List<TaskInventory.Item> targetItems() throws Exception;
		List<TaskInventory.Item> folderItems(String folder) throws Exception;
		boolean running(String item) throws Exception;
		Experience.MetadataObservation association(String item) throws Exception;
		void authorize(String experience) throws Exception;
		void create(String name) throws Exception;
		String compile(String item,byte[] source,String experience) throws Exception;
		void remove(String item) throws Exception;
		void install(TaskInventory.Item item,String asset,String name,String description) throws Exception;
		void journal(Recovery state,boolean create) throws Exception;
	}
	private record Inspection(TaskInventory.Item original,String experience,String observation,List<TaskInventory.Item> backups,String digest) {}
	public static final class Failure extends IllegalStateException { public Failure(String code) { super(code); } }
	public static String safeError(Throwable failure) {
		return failure instanceof Failure?failure.getMessage():failure.getClass().getSimpleName();
	}
	private static String id(String value) { return Reindex.id(value); }
	private static boolean known(String asset) { return asset!=null&&!asset.equals(Experience.ZERO); }
	private static boolean compatible(String a,String b) { return !known(a)||!known(b)||a.equalsIgnoreCase(b); }
	private static TaskInventory.Item exact(List<TaskInventory.Item> items,String id) {
		List<TaskInventory.Item> matches=items.stream().filter(i->i.id().equalsIgnoreCase(id)).toList();
		if (matches.size()!=1) { throw new Failure("EXACT_ITEM_UNAVAILABLE_OR_AMBIGUOUS"); }
		return matches.get(0);
	}
	private static TaskInventory.Item original(Plan plan,List<TaskInventory.Item> items,String agent) {
		TaskInventory.Item old=exact(items,plan.item());
		if (!old.script()||!old.parent().equalsIgnoreCase(plan.target())||!old.owner().equalsIgnoreCase(agent)||old.groupOwned()||
		    !old.name().equals(plan.name())||items.stream().filter(i->i.name().equals(plan.name())).count()!=1||
		    (old.baseMask()&old.ownerMask()&0x8000)==0) {
			throw new Failure("ORIGINAL_IDENTITY_NAME_OWNERSHIP_OR_COPY_UNAVAILABLE");
		}
		return old;
	}
	private static String digest(Plan plan,TaskInventory.Item original,String experience,String observation) {
		String binding="remaining-script-v2|"+plan.root()+"|"+plan.target()+"|"+plan.item()+"|"+plan.name()+"|"+
			plan.sourceSha256()+"|"+plan.backupFolder()+"|"+experience+"|"+observation+"|"+plan.confirmUnbound()+"|"+
			Layout.JSON.toJson(ScriptMigration.identity(original));
		return ScriptMigration.hash(binding.getBytes(StandardCharsets.UTF_8));
	}
	private static String experience(Experience.MetadataObservation observation,boolean confirmUnbound) {
		if (observation!=null&&"observed".equals(observation.category())&&observation.experience()!=null) {
			try { return id(observation.experience()); }
			catch (RuntimeException failure) { throw new Failure("EXPERIENCE_OBSERVATION_UNKNOWN"); }
		}
		if (observation!=null&&confirmUnbound&&("metadata-response-missing".equals(observation.category())||
		    "metadata-field-missing".equals(observation.category()))) { return Experience.ZERO; }
		throw new Failure("EXPERIENCE_OBSERVATION_UNKNOWN");
	}
	private static Inspection inspect(Plan plan,byte[] source,Backend backend) throws Exception {
		if (!plan.sourceSha256().equals(ScriptMigration.hash(source))) { throw new IllegalArgumentException("Reviewed source SHA256 mismatch"); }
		backend.prepare();
		TaskInventory.Item original=original(plan,backend.targetItems(),backend.agent());
		PrimPackets.text(original.name()); PrimPackets.text(original.description());
		if (backend.running(original.id())) { throw new Failure("ORIGINAL_SCRIPT_RUNNING"); }
		Experience.MetadataObservation observation=backend.association(original.id());
		String experience=experience(observation,plan.confirmUnbound());
		if (!experience.equals(Experience.ZERO)) { backend.authorize(experience); }
		List<TaskInventory.Item> backups=backend.folderItems(plan.backupFolder());
		return new Inspection(original,experience,observation.category(),List.copyOf(backups),digest(plan,original,experience,observation.category()));
	}
	public static Preview preview(Plan plan,byte[] source,Backend backend) throws Exception {
		Inspection inspection=inspect(plan,source,backend);
		return new Preview(inspection.digest(),plan.root(),plan.target(),plan.item(),plan.name(),inspection.experience(),inspection.observation(),
			plan.confirmUnbound(),plan.backupFolder(),
			"Only this prim/item is checked. Hidden asset IDs do not independently prove source equivalence; avoid concurrent edits.");
	}
	private static List<TaskInventory.Item> await(Backend backend,boolean folder,String folderId,long timeoutMillis,
	                                               Predicate<List<TaskInventory.Item>> ready) throws Exception {
		long deadline=System.nanoTime()+timeoutMillis*1_000_000;
		while (true) {
			List<TaskInventory.Item> items=folder?backend.folderItems(folderId):backend.targetItems();
			if (ready.test(items)) { return items; }
			if (System.nanoTime()>=deadline) { throw new Failure("READBACK_TIMEOUT_OUTCOME_UNKNOWN"); }
			Thread.sleep(100);
		}
	}
	private static TaskInventory.Item renamed(TaskInventory.Item item,String asset,TaskInventory.Item old) {
		return new TaskInventory.Item(item.id(),item.parent(),asset,item.creator(),item.owner(),item.group(),
			item.baseMask(),item.ownerMask(),item.groupMask(),item.everyoneMask(),item.nextOwnerMask()|RECIPIENT_BITS,item.groupOwned(),
			item.type(),item.inventoryType(),item.flags(),item.saleType(),item.salePrice(),old.name(),old.description(),item.creationDate());
	}
	public static Recovery run(Plan plan,byte[] source,String expectedPreview,Backend backend,long timeoutMillis) throws Exception {
		Inspection inspected=inspect(plan,source,backend);
		if (!inspected.digest().equals(expectedPreview)) { throw new IllegalArgumentException("Reviewed preview mismatch"); }
		TaskInventory.Item old=inspected.original(); String exp=inspected.experience(),observation=inspected.observation(),
			phase="start",stageName=null,stage=null,asset=null;
		TaskCopy backup=null;
		Integer observedNext=null;
		try {
			backend.journal(state(plan,exp,observation,phase,null,null,null,null,null,false,null),true);
			Set<String> before=new HashSet<>(); for (var item:inspected.backups()) {
				if (!before.add(id(item.id()))) { throw new Failure("DUPLICATE_BACKUP_FOLDER_ITEM"); }
			}
			phase="backup-copy-pending"; backend.journal(state(plan,exp,observation,phase,null,null,null,null,null,false,null),false);
			backup=new TaskCopy(plan.item());
			backup.send(backend,plan.backupFolder());
			backend.journal(state(plan,exp,observation,phase,backup,null,null,null,null,false,null),false);
			List<TaskInventory.Item> after=await(backend,true,plan.backupFolder(),timeoutMillis,items->{
				Set<String> ids=new HashSet<>(); for (var item:items) { if (!ids.add(id(item.id()))) { throw new Failure("AMBIGUOUS_BACKUP"); } }
				if (!ids.containsAll(before)||ids.size()>before.size()+1) { throw new Failure("AMBIGUOUS_BACKUP_ARRIVAL"); }
				return ids.size()==before.size()+1;
			});
			TaskInventory.Item saved=after.stream().filter(i->!before.contains(id(i.id()))).findFirst().orElseThrow();
			if (!saved.parent().equalsIgnoreCase(plan.backupFolder())||saved.id().equalsIgnoreCase(old.id())||
			    !ScriptMigration.sameProperties(old,saved)||!compatible(old.asset(),saved.asset())) {
				throw new Failure("BACKUP_METADATA_OR_ASSET_MISMATCH");
			}
			backup.observed(saved.id());
			phase="backup-verified"; backend.journal(state(plan,exp,observation,phase,backup,null,null,null,null,false,null),false);
			List<TaskInventory.Item> current=backend.targetItems();
			if (!ScriptMigration.sameItem(old,original(plan,current,backend.agent()))||
			    !compatible(old.asset(),exact(current,plan.item()).asset())) { throw new Failure("ORIGINAL_CHANGED_AFTER_BACKUP"); }
			Set<String> prior=new HashSet<>(); for (var item:current) { prior.add(id(item.id())); }
			stageName="!!migration_"+UUID.randomUUID(); final String name=stageName;
			if (current.stream().anyMatch(i->i.name().equals(name))) { throw new Failure("STAGING_NAME_COLLISION"); }
			phase="stage-create-pending"; backend.journal(state(plan,exp,observation,phase,backup,stageName,null,null,null,false,null),false);
			backend.create(stageName);
			current=await(backend,false,null,timeoutMillis,items->{
				long count=items.stream().filter(i->i.name().equals(name)).count();
				if (count>1) { throw new Failure("AMBIGUOUS_NEW_STAGE"); }
				return count==1;
			});
			TaskInventory.Item staged=current.stream().filter(i->i.name().equals(name)).findFirst().orElseThrow(); stage=id(staged.id());
			if (prior.contains(stage)||!staged.parent().equalsIgnoreCase(plan.target())||!staged.creator().equalsIgnoreCase(backend.agent())||
			    !staged.description().equals("JSLBot stopped migration staging")) { throw new Failure("NEW_STAGE_IDENTITY_UNKNOWN"); }
			ScriptMigration.requirePrivateItem(staged,backend.agent());
			if (backend.running(stage)) { throw new Failure("STAGE_RUNNING_CALLBACKS_MAY_HAVE_EXECUTED"); }
			if ((staged.baseMask()&staged.ownerMask()&RECIPIENT_BITS)!=RECIPIENT_BITS) { throw new Failure("STAGE_RECIPIENT_BITS_UNAVAILABLE"); }
			phase="compile-pending"; backend.journal(state(plan,exp,observation,phase,backup,stageName,stage,null,null,false,null),false);
			if (!exp.equals(Experience.ZERO)) { backend.authorize(exp); }
			asset=id(backend.compile(stage,source,exp));
			if (!known(asset)) { throw new Failure("COMPILED_ASSET_UNKNOWN"); }
			phase="experience-readback"; backend.journal(state(plan,exp,observation,phase,backup,stageName,stage,asset,null,false,null),false);
			verifyAssociation(backend,stage,exp,plan.confirmUnbound(),timeoutMillis);
			final String stageId=stage,compiledAsset=asset;
			current=await(backend,false,null,timeoutMillis,items->{
				TaskInventory.Item candidate=exact(items,stageId);
				if (compatible(compiledAsset,candidate.asset())) { return true; }
				if (known(staged.asset())&&staged.asset().equalsIgnoreCase(candidate.asset())) { return false; }
				throw new Failure("COMPILED_ASSET_READBACK_CONFLICT");
			});
			TaskInventory.Item compiled=exact(current,stage);
			ScriptMigration.requirePrivateItem(compiled,backend.agent());
			if (backend.running(stage)) { throw new Failure("STAGE_RUNNING_CALLBACKS_MAY_HAVE_EXECUTED"); }
			TaskInventory.Item live=original(plan,current,backend.agent());
			if (!ScriptMigration.sameItem(staged,compiled)||!ScriptMigration.sameItem(old,live)||!compatible(old.asset(),live.asset())) {
				throw new Failure("COMPILED_STAGE_OR_ORIGINAL_CHANGED");
			}
			if (backend.running(plan.item())) { throw new Failure("ORIGINAL_RUNNING_OR_EXPERIENCE_CHANGED"); }
			Experience.MetadataObservation liveAssociation=backend.association(plan.item());
			if (!experience(liveAssociation,plan.confirmUnbound()).equals(exp)||!liveAssociation.category().equals(observation)) {
				throw new Failure("ORIGINAL_RUNNING_OR_EXPERIENCE_CHANGED");
			}
			TaskInventory.Item backupAgain=exact(backend.folderItems(plan.backupFolder()),backup.inventoryItem());
			if (!ScriptMigration.identity(saved).equals(ScriptMigration.identity(backupAgain))||!compatible(saved.asset(),backupAgain.asset())) {
				throw new Failure("VERIFIED_BACKUP_CHANGED");
			}
			phase="original-remove-pending"; backend.journal(state(plan,exp,observation,phase,backup,stageName,stage,asset,null,false,null),false);
			backend.remove(plan.item());
			current=await(backend,false,null,timeoutMillis,items->{
				TaskInventory.Item candidate=exact(items,stageId);
				if (!ScriptMigration.sameItem(compiled,candidate)||!compatible(compiledAsset,candidate.asset())) { throw new Failure("STAGE_CHANGED_DURING_REMOVAL"); }
				List<TaskInventory.Item> originals=items.stream().filter(i->i.id().equalsIgnoreCase(plan.item())).toList();
				if (originals.isEmpty()) { return true; }
				if (originals.size()!=1||!ScriptMigration.sameItem(old,originals.get(0))||!compatible(old.asset(),originals.get(0).asset())) {
					throw new Failure("ORIGINAL_CHANGED_DURING_REMOVAL");
				}
				return false;
			});
			if (current.stream().anyMatch(i->i.name().equals(plan.name()))) { throw new Failure("OLD_NAME_STILL_PRESENT"); }
			phase="install-pending"; backend.journal(state(plan,exp,observation,phase,backup,stageName,stage,asset,null,false,null),false);
			backend.install(compiled,asset,old.name(),old.description());
			TaskInventory.Item expected=renamed(compiled,asset,old);
			current=await(backend,false,null,timeoutMillis,items->!ScriptMigration.sameItem(compiled,exact(items,stageId)));
			TaskInventory.Item installed=exact(current,stage); observedNext=installed.nextOwnerMask();
			if ((observedNext&RECIPIENT_BITS)!=RECIPIENT_BITS) { throw new Failure("NEXT_OWNER_BITS_NOT_READ_BACK"); }
			if (!ScriptMigration.sameItem(expected,installed)||!compatible(asset,installed.asset())||
			    (installed.baseMask()&installed.ownerMask()&RECIPIENT_BITS)!=RECIPIENT_BITS||
			    current.stream().filter(i->i.name().equals(plan.name())).count()!=1) { throw new Failure("INSTALLED_ITEM_READBACK_MISMATCH"); }
			phase="final-readback"; backend.journal(state(plan,exp,observation,phase,backup,stageName,stage,asset,observedNext,false,null),false);
			verifyAssociation(backend,stage,exp,plan.confirmUnbound(),timeoutMillis);
			if (backend.running(stage)) { throw new Failure("STAGE_RUNNING_CALLBACKS_MAY_HAVE_EXECUTED"); }
			List<TaskInventory.Item> finalItems=backend.targetItems(); TaskInventory.Item finalItem=exact(finalItems,stage);
			if (!ScriptMigration.sameItem(installed,finalItem)||!compatible(asset,finalItem.asset())||
			    finalItems.stream().filter(i->i.name().equals(plan.name())).count()!=1) { throw new Failure("FINAL_ITEM_CHANGED"); }
			Recovery result=state(plan,exp,observation,"complete",backup,stageName,stage,asset,observedNext,true,null);
			backend.journal(result,false); return result;
		} catch (Exception|AssertionError failure) {
			String code=safeError(failure);
			Recovery recovery=state(plan,exp,observation,phase,backup,stageName,stage,asset,observedNext,false,code);
			try { backend.journal(recovery,false); }
			catch (Exception persistence) { throw new IOException("Remaining migration journal failed; inspect target, never retry blindly. "+Layout.JSON.toJson(recovery)); }
			throw new IOException("Remaining migration stopped; inspect target and journal, never retry blindly. "+Layout.JSON.toJson(recovery));
		}
	}
	private static void verifyAssociation(Backend backend,String item,String expected,boolean confirmUnbound,long timeoutMillis) throws Exception {
		long deadline=System.nanoTime()+timeoutMillis*1_000_000;
		while (true) {
			String value=experience(backend.association(item),confirmUnbound&&expected.equals(Experience.ZERO));
			if (value.equals(expected)) { return; }
			if (!value.equals(Experience.ZERO)||expected.equals(Experience.ZERO)) { throw new Failure("EXPERIENCE_MISMATCH"); }
			if (System.nanoTime()>=deadline) { throw new Failure("EXPERIENCE_UNBOUND_OR_UNKNOWN"); }
			Thread.sleep(100);
		}
	}
	private static Recovery state(Plan plan,String exp,String observation,String phase,TaskCopy backup,String stageName,String stage,String asset,
	                              Integer next,boolean complete,String error) {
		return new Recovery(phase,plan.root(),plan.target(),plan.item(),plan.name(),exp,observation,plan.confirmUnbound(),plan.backupFolder(),
			backup==null?null:backup.inventoryItem(),stageName,stage,asset,
			next,next==null?null:RECIPIENT_BITS&~next,complete,error,
			"Only the selected prim/item is checked; hidden assets rely on metadata/CAPS acknowledgements. No recipient object permission or delivery is implied.",
			backup==null?null:backup.snapshot());
	}
}
