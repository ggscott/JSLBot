package net.coagulate.JSLBot.Prims;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Staged, stopped replacements; source bytes stay outside every journal record. */
public final class ScriptMigration {
	private ScriptMigration() {}
	public record Entry(String name,String item,String sha256) {}
	public record Plan(String root,String baselineSha256,List<Entry> entries,String experience,int nextOwnerBits) {
		public Plan {
			root=Reindex.id(root); Objects.requireNonNull(entries); entries=List.copyOf(entries);
			experience=Reindex.id(experience);
			if (experience.equals(Experience.ZERO)) { throw new IllegalArgumentException("Explicit nonzero Experience required"); }
			if ((nextOwnerBits&~0xe000)!=0) { throw new IllegalArgumentException("Only next-owner Modify/Copy/Transfer bits supported"); }
			hashText(baselineSha256); Set<String> ids=new HashSet<>(),names=new HashSet<>();
			Set<String> allowed=Set.of("HUD","UI","Attacher","LSHUD_Avatar","LSHUD_FX","LSHUD_Inventory","LSHUD_Layout",
				"LSHUD_Materia","LSHUD_State","LSHUD_Stats","LSHUD_Zone");
			if (entries.isEmpty()||entries.size()>allowed.size()) { throw new IllegalArgumentException("Choose reviewed root runtime scripts"); }
			for (Entry e:entries) {
				Reindex.id(e.item()); hashText(e.sha256());
				if (!allowed.contains(e.name())||!ids.add(Reindex.id(e.item()))||!names.add(e.name())) {
					throw new IllegalArgumentException("Unsupported or duplicate root runtime script; helper and child items cannot be replaced");
				}
			}
		}
	}
	public record Identity(String id,String parent,String name,String owner,String creator,String group,int baseMask,int ownerMask,
	                       int groupMask,int everyoneMask,int nextOwnerMask,boolean groupOwned,int type,int inventoryType,
	                       int flags,int saleType,int salePrice,int creationDate,String descriptionSha256) {}
	public record Replacement(String original,String name,String sourceSha256,Identity backup,String backupAsset,Identity staged,
	                          String compiledAsset,boolean assetReadbackVerified,boolean installed,
	                          boolean compiledExperienceVerified,boolean installedExperienceVerified,
	                          Integer nextOwnerBefore,Integer nextOwnerAfter) {}
	public record CompilationObservation(String item,String phase,String compiledAsset,boolean assetReadbackVerified,
	                                     String runningState,Identity observed,String errorCode) {}
	public static final class CompilationFailure extends java.io.IOException {
		private final CompilationObservation observation;
		public CompilationFailure(CompilationObservation observation) {
			super("Stopped compilation/readback failed"); this.observation=observation;
		}
	}
	public record Performance(long elapsedMillis,Map<String,Long> stageElapsedMillis,long scopeMillis,
	                          long captureMillis,Map<String,Long> requests,List<String> escalations) {}
	public record PrimFingerprint(long crc,short inventorySerial,String stateHash,String propertiesHash,
	                              PrimTracking.ExtraParams extraParams) {}
	public record Fingerprint(int schemaVersion,String buildRevision,String parentRevision,String status,String root,
	                          List<WarmEdits.Binding> bindings,Map<String,PrimFingerprint> prims,String scriptIdentityHash,String evidenceLimit) {}
	public record Recovery(String phase,String root,String baselineSha256,String previewHash,String backupFolder,
	                       Map<String,Identity> originalItems,List<Replacement> replacements,boolean complete,
	                       List<String> limitations,String errorCode,List<Identity> unverifiedCandidates,
	                       CompilationObservation compilationFailure,String experience,int nextOwnerBits,Performance performance,
	                       Fingerprint fingerprint,List<TaskCopy.Outcome> copyOutcomes) {
		public Recovery(String phase,String root,String baselineSha256,String previewHash,String backupFolder,
		                Map<String,Identity> originalItems,List<Replacement> replacements,boolean complete,
		                List<String> limitations,String errorCode,List<Identity> unverifiedCandidates,
		                CompilationObservation compilationFailure,String experience,int nextOwnerBits,Performance performance,
		                Fingerprint fingerprint) {
			this(phase,root,baselineSha256,previewHash,backupFolder,originalItems,replacements,complete,limitations,
				errorCode,unverifiedCandidates,compilationFailure,experience,nextOwnerBits,performance,fingerprint,null);
		}
		public Recovery(String phase,String root,String baselineSha256,String previewHash,String backupFolder,
		                Map<String,Identity> originalItems,List<Replacement> replacements,boolean complete,
		                List<String> limitations,String errorCode,List<Identity> unverifiedCandidates,
		                CompilationObservation compilationFailure,String experience,int nextOwnerBits) {
			this(phase,root,baselineSha256,previewHash,backupFolder,originalItems,replacements,complete,limitations,
				errorCode,unverifiedCandidates,compilationFailure,experience,nextOwnerBits,null,null);
		}
	}
	public static final class ObservationFailure extends IllegalStateException {
		private final List<Identity> candidates;
		public ObservationFailure(String message,List<TaskInventory.Item> observed) {
			super(message); candidates=observed.stream().map(ScriptMigration::identity).toList();
		}
		public List<String> candidateIds() { return candidates.stream().map(Identity::id).toList(); }
	}
	public interface Backend extends TaskCopy.Sender {
		String agent();
		Map<String,TaskInventory.Item> scope() throws Exception;
		default Map<String,TaskInventory.Item> finalScope() throws Exception { return scope(); }
		void geometry() throws Exception;
		void createFolder(String parent,String folder,String name) throws Exception;
		List<TaskInventory.Item> folder(String folder) throws Exception;
		TaskInventory.Item stage(String name) throws Exception;
		String compile(String item,byte[] source) throws Exception;
		default String compile(String item,byte[] source,Map<String,TaskInventory.Item> verifiedScope) throws Exception {
			return compile(item,source);
		}
		String association(String item) throws Exception;
		void remove(String item) throws Exception;
		void rename(TaskInventory.Item item,String compiledAsset,String name,String description) throws Exception;
		TaskInventory.Item nextOwner(TaskInventory.Item item,String compiledAsset,int bits) throws Exception;
		void journal(Recovery state,boolean create) throws Exception;
	}
	public static String hash(byte[] bytes) {
		try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
		catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
	}
	private static void hashText(String hash) { if (hash==null||!hash.matches("[0-9a-f]{64}")) { throw new IllegalArgumentException("SHA256 required"); } }
	public static String previewHash(Plan plan,String parent) {
		StringBuilder text=new StringBuilder(plan.root()).append('|').append(plan.baselineSha256()).append('|').append(Reindex.id(parent))
			.append('|').append(plan.experience()).append('|').append(plan.nextOwnerBits());
		for (Entry e:plan.entries()) { text.append('|').append(e.name()).append('|').append(Reindex.id(e.item())).append('|').append(e.sha256()); }
		return hash(text.toString().getBytes(StandardCharsets.UTF_8));
	}
	public static Identity identity(TaskInventory.Item i) {
		return new Identity(Reindex.id(i.id()),Reindex.id(i.parent()),i.name(),Reindex.id(i.owner()),Reindex.id(i.creator()),Reindex.id(i.group()),i.baseMask(),i.ownerMask(),i.groupMask(),
			i.everyoneMask(),i.nextOwnerMask(),i.groupOwned(),i.type(),i.inventoryType(),i.flags(),i.saleType(),i.salePrice(),i.creationDate(),
			hash(i.description().getBytes(StandardCharsets.UTF_8)));
	}
	public static boolean sameItem(TaskInventory.Item a,TaskInventory.Item b) {
		return a.id().equalsIgnoreCase(b.id())&&a.parent().equalsIgnoreCase(b.parent())&&sameProperties(a,b)&&a.creationDate()==b.creationDate();
	}
	public static boolean sameProperties(TaskInventory.Item a,TaskInventory.Item b) {
		return a.owner().equalsIgnoreCase(b.owner())&&a.creator().equalsIgnoreCase(b.creator())&&a.group().equalsIgnoreCase(b.group())&&
			a.name().equals(b.name())&&a.description().equals(b.description())&&a.baseMask()==b.baseMask()&&a.ownerMask()==b.ownerMask()&&
			a.groupMask()==b.groupMask()&&a.everyoneMask()==b.everyoneMask()&&a.nextOwnerMask()==b.nextOwnerMask()&&
			a.groupOwned()==b.groupOwned()&&a.type()==b.type()&&a.inventoryType()==b.inventoryType()&&a.flags()==b.flags()&&
			a.saleType()==b.saleType()&&a.salePrice()==b.salePrice();
	}
	private static boolean visibleAsset(String a) { return a!=null&&!a.equals("00000000-0000-0000-0000-000000000000"); }
	public static void requirePrivateItem(TaskInventory.Item item,String agent) {
		String owner=Reindex.id(agent);
		if (owner.equals("00000000-0000-0000-0000-000000000000")||!item.script()||
		    !item.owner().equalsIgnoreCase(owner)||item.groupOwned()||(item.baseMask()&item.ownerMask()&0x4000)==0||
		    item.groupMask()!=0||item.everyoneMask()!=0||(item.nextOwnerMask()&~0x80000)!=0||
		    item.saleType()!=0||item.salePrice()<0) {
			throw new ObservationFailure("Migration item private permissions/ownership/no-sale not verified",List.of(item));
		}
	}
	private static boolean compatibleAsset(String a,String b) { return !visibleAsset(a)||!visibleAsset(b)||a.equalsIgnoreCase(b); }
	private static TaskInventory.Item item(Map<String,TaskInventory.Item> scope,String root,String id) {
		TaskInventory.Item value=scope.get(Reindex.id(root)+":"+Reindex.id(id));
		if (value==null||!value.script()||!value.id().equalsIgnoreCase(id)||!value.parent().equalsIgnoreCase(root)) {
			throw new IllegalStateException("Exact root task script unavailable");
		}
		return value;
	}
	private static void preserveUiExperience(Plan plan,Entry entry,Backend backend) throws Exception {
		if (entry.name().equals("UI")&&!plan.experience().equals(Reindex.id(backend.association(entry.item())))) {
			throw new IllegalStateException("Original UI Experience differs from the selected Experience");
		}
	}
	public static Recovery run(Plan plan,String parent,String expectedPreview,Map<String,byte[]> sources,Backend backend,long timeoutMillis) throws Exception {
		String digest=previewHash(plan,parent);
		if (!digest.equals(expectedPreview)) { throw new IllegalArgumentException("Reviewed previewHash mismatch"); }
		for (Entry e:plan.entries()) {
			if (!e.sha256().equals(hash(Objects.requireNonNull(sources.get(Reindex.id(e.item())))))) { throw new IllegalArgumentException("Reviewed source hash mismatch"); }
		}
		Map<String,TaskInventory.Item> before=backend.scope(),expected=new TreeMap<>(before);
		for (Entry e:plan.entries()) {
			TaskInventory.Item old=item(before,plan.root(),e.item());
			if (!old.name().equals(e.name())||!old.owner().equalsIgnoreCase(backend.agent())||old.groupOwned()||
			    (old.baseMask()&old.ownerMask()&0x8000)==0||
			    before.entrySet().stream().filter(i->i.getKey().startsWith(plan.root()+":")&&i.getValue().name().equals(e.name())).count()!=1) {
				throw new IllegalArgumentException("Fresh protected original/name/Copy binding unavailable");
			}
			PrimPackets.text(old.name()); PrimPackets.text(old.description());
			preserveUiExperience(plan,e,backend);
		}
		backend.geometry();
		String folder=UUID.randomUUID().toString(),phase="folder-create-pending";
		List<Replacement> changes=new ArrayList<>(); Map<String,Identity> originals=new TreeMap<>();
		before.forEach((key,value)->originals.put(key,identity(value)));
		List<TaskCopy> copies=new ArrayList<>();
		Progress progress=new Progress(backend,plan,digest,folder,originals,changes,copies);
		try {
			backend.journal(progress.state(phase,false,null),true);
			backend.createFolder(parent,folder,"JSLBot HUD backups "+folder);
			if (!backend.folder(folder).isEmpty()) { throw new IllegalStateException("New backup folder is not empty"); }
			for (Entry e:plan.entries()) {
				phase="backup-copy-pending:"+Reindex.id(e.item()); progress.save(phase);
				Map<String,TaskInventory.Item> copyScope=backend.scope();
				verifyScope(expected,copyScope); TaskInventory.Item old=item(copyScope,plan.root(),e.item());
				if ((old.baseMask()&old.ownerMask()&0x8000)==0) { throw new IllegalStateException("Copy permission changed before backup"); }
				Set<String> prior=new HashSet<>(); for (TaskInventory.Item b:backend.folder(folder)) { prior.add(Reindex.id(b.id())); }
				TaskCopy copy=new TaskCopy(e.item()); copies.add(copy);
				copy.send(backend,folder);
				progress.save(phase);
				TaskInventory.Item backup=null; long deadline=System.nanoTime()+timeoutMillis*1_000_000;
				while (backup==null) {
					List<TaskInventory.Item> found=backend.folder(folder);
					List<TaskInventory.Item> added=found.stream().filter(b->!prior.contains(Reindex.id(b.id()))).toList();
					if (found.size()>prior.size()+1||added.size()>1||!found.stream().map(b->Reindex.id(b.id())).toList().containsAll(prior)) {
						throw new ObservationFailure("Ambiguous backup binding",added);
					}
					if (added.size()==1) {
						TaskInventory.Item b=added.get(0);
						if (!b.parent().equalsIgnoreCase(folder)||b.id().equalsIgnoreCase(old.id())||!sameProperties(old,b)||!compatibleAsset(old.asset(),b.asset())) {
							throw new ObservationFailure("Backup permissions/identity not preserved",added);
						}
						backup=b; copy.observed(b.id());
					} else if (System.nanoTime()>=deadline) { throw new IllegalStateException("Backup unobserved; outcome unknown"); }
					else { Thread.sleep(100); }
				}
				verifyScope(expected,backend.scope());
				changes.add(new Replacement(Reindex.id(e.item()),e.name(),e.sha256(),identity(backup),
					visibleAsset(backup.asset())?Reindex.id(backup.asset()):null,null,null,false,false,false,false,null,null));
				phase="backup-verified:"+Reindex.id(e.item()); progress.save(phase);
			}
			// All backups finish before staging, and all compilations finish before any removal.
			for (int i=0;i<changes.size();i++) {
				Replacement c=changes.get(i); String stageName="!!migration_"+UUID.randomUUID().toString();
				phase="stage-create-pending:"+c.original()+":"+stageName; progress.save(phase);
				verifyScope(expected,backend.scope());
				TaskInventory.Item staged=backend.stage(stageName);
				String key=plan.root()+":"+Reindex.id(staged.id());
				if (expected.containsKey(key)||!staged.name().equals(stageName)||!staged.script()||
				    !staged.owner().equalsIgnoreCase(backend.agent())||staged.groupOwned()||
				    (staged.baseMask()&staged.ownerMask()&0x4000)==0) { throw new IllegalStateException("New stopped owned script binding failed"); }
				requirePrivateItem(staged,backend.agent());
				expected.put(key,staged); changes.set(i,new Replacement(c.original(),c.name(),c.sourceSha256(),c.backup(),c.backupAsset(),identity(staged),null,false,false,false,false,null,null));
				phase="compile-pending:"+c.original(); progress.save(phase);
				Map<String,TaskInventory.Item> compileScope=backend.scope();
				verifyScope(expected,compileScope);
				String asset=Reindex.id(backend.compile(staged.id(),sources.get(c.original()),compileScope));
				if (!visibleAsset(asset)) { throw new IllegalStateException("Missing simulator compiled asset acknowledgement"); }
				staged=item(backend.scope(),plan.root(),staged.id());
				requirePrivateItem(staged,backend.agent());
				if (!sameItem(expected.get(key),staged)||!compatibleAsset(asset,staged.asset())) { throw new IllegalStateException("Compiled item changed unexpectedly"); }
				changes.set(i,new Replacement(c.original(),c.name(),c.sourceSha256(),c.backup(),c.backupAsset(),identity(staged),
					asset,visibleAsset(staged.asset()),false,false,false,null,null));
				phase="compiled-experience-readback:"+c.original(); progress.save(phase);
				if (!plan.experience().equals(Reindex.id(backend.association(staged.id())))) { throw new IllegalStateException("Compiled Experience association mismatch"); }
				expected.put(key,staged); changes.set(i,new Replacement(c.original(),c.name(),c.sourceSha256(),c.backup(),c.backupAsset(),identity(staged),asset,visibleAsset(staged.asset()),false,true,false,null,null));
				phase="staged-compiled-stopped:"+c.original(); progress.save(phase);
			}
			// Stages remain stopped; the first removal is gated by a fresh full geometry check.
			for (int i=0;i<changes.size();i++) {
				Replacement c=changes.get(i); verifyBackups(changes,backend.folder(folder));
				verifyScope(expected,backend.scope()); backend.geometry();
				preserveUiExperience(plan,plan.entries().get(i),backend);
				phase="original-remove-pending:"+c.original(); progress.save(phase);
				backend.remove(c.original()); expected.remove(plan.root()+":"+c.original());
				verifyScope(expected,backend.scope());
				TaskInventory.Item old=item(before,plan.root(),c.original()),staged=item(expected,plan.root(),c.staged().id());
				if (expected.entrySet().stream().anyMatch(s->s.getKey().startsWith(plan.root()+":")&&s.getValue().name().equals(c.name()))) {
					throw new IllegalStateException("Exact replacement name collision");
				}
				phase="install-name-pending:"+c.original(); progress.save(phase);
				backend.rename(staged,c.compiledAsset(),old.name(),old.description());
				Map<String,TaskInventory.Item> installedScope=backend.scope();
				TaskInventory.Item installed=item(installedScope,plan.root(),staged.id());
				requirePrivateItem(installed,backend.agent());
				TaskInventory.Item intended=new TaskInventory.Item(staged.id(),staged.parent(),c.compiledAsset(),staged.creator(),staged.owner(),staged.group(),
					staged.baseMask(),staged.ownerMask(),staged.groupMask(),staged.everyoneMask(),staged.nextOwnerMask(),staged.groupOwned(),
					staged.type(),staged.inventoryType(),staged.flags(),staged.saleType(),staged.salePrice(),old.name(),old.description(),staged.creationDate());
				if (!sameItem(intended,installed)||!compatibleAsset(c.compiledAsset(),installed.asset())) { throw new IllegalStateException("Stopped installation identity mismatch"); }
				changes.set(i,new Replacement(c.original(),c.name(),c.sourceSha256(),c.backup(),c.backupAsset(),identity(installed),
					c.compiledAsset(),visibleAsset(installed.asset()),true,true,false,null,null));
				phase="installed-experience-readback:"+c.original(); progress.save(phase);
				if (!plan.experience().equals(Reindex.id(backend.association(installed.id())))) { throw new IllegalStateException("Installed Experience association mismatch"); }
				expected.put(plan.root()+":"+Reindex.id(installed.id()),installed);
				verifyScope(expected,installedScope); backend.geometry();
				changes.set(i,new Replacement(c.original(),c.name(),c.sourceSha256(),c.backup(),c.backupAsset(),identity(installed),c.compiledAsset(),visibleAsset(installed.asset()),true,true,true,null,null));
				phase="installed-stopped:"+c.original(); progress.save(phase);
				if (plan.nextOwnerBits()!=0) {
					int beforeMask=installed.nextOwnerMask();
					if ((installed.baseMask()&installed.ownerMask()&plan.nextOwnerBits())!=plan.nextOwnerBits()) {
						throw new ObservationFailure("Replacement base/owner permissions cannot grant requested next-owner bits",List.of(installed));
					}
					phase="replacement-next-owner-pending:"+c.original(); progress.save(phase);
					TaskInventory.Item permissionItem=backend.nextOwner(installed,c.compiledAsset(),plan.nextOwnerBits());
					TaskInventory.Item intendedPermissions=new TaskInventory.Item(installed.id(),installed.parent(),installed.asset(),installed.creator(),
						installed.owner(),installed.group(),installed.baseMask(),installed.ownerMask(),installed.groupMask(),installed.everyoneMask(),
						beforeMask|plan.nextOwnerBits(),installed.groupOwned(),installed.type(),installed.inventoryType(),installed.flags(),installed.saleType(),
						installed.salePrice(),installed.name(),installed.description(),installed.creationDate());
					if (!sameItem(intendedPermissions,permissionItem)||!compatibleAsset(installed.asset(),permissionItem.asset())) {
						throw new ObservationFailure("Replacement next-owner readback did not match requested additive bits",List.of(permissionItem));
					}
					changes.set(i,new Replacement(c.original(),c.name(),c.sourceSha256(),c.backup(),c.backupAsset(),identity(permissionItem),
						c.compiledAsset(),visibleAsset(permissionItem.asset()),true,true,true,beforeMask,permissionItem.nextOwnerMask()));
					phase="replacement-next-owner-readback:"+c.original(); progress.save(phase);
					expected.put(plan.root()+":"+Reindex.id(permissionItem.id()),permissionItem);
					verifyScope(expected,backend.scope());
					phase="replacement-next-owner-verified:"+c.original(); progress.save(phase);
				}
			}
			verifyBackups(changes,backend.folder(folder)); verifyScope(expected,backend.finalScope()); backend.geometry();
			Recovery complete=progress.state("complete-all-runtime-scripts-remain-stopped",true,null);
			backend.journal(complete,false); return complete;
		} catch (Exception|AssertionError failure) {
			Recovery recovery=progress.state(phase,false,failure);
			try { backend.journal(recovery,false); }
			catch (Exception journalFailure) { throw new java.io.IOException("Migration persistence failed; recovery="+Layout.JSON.toJson(recovery)); }
			// Compiler exceptions may contain source lines or configuration literals: never propagate their text/cause.
			throw new java.io.IOException("Migration stopped; no automatic retry/resume/rollback. Recovery="+Layout.JSON.toJson(recovery));
		}
	}
	private static void verifyScope(Map<String,TaskInventory.Item> expected,Map<String,TaskInventory.Item> now) {
		if (!expected.keySet().equals(now.keySet())) { throw new IllegalStateException("Script membership drift"); }
		for (var e:expected.entrySet()) {
			if (!sameItem(e.getValue(),now.get(e.getKey()))||!compatibleAsset(e.getValue().asset(),now.get(e.getKey()).asset())) {
				throw new IllegalStateException("Script or helper identity drift");
			}
		}
	}
	private static void verifyBackups(List<Replacement> changes,List<TaskInventory.Item> found) {
		if (found.size()!=changes.size()) { throw new IllegalStateException("Backup folder membership changed"); }
		for (Replacement c:changes) {
			TaskInventory.Item b=found.stream().filter(i->i.id().equalsIgnoreCase(c.backup().id())).findFirst().orElseThrow();
			if (!identity(b).equals(c.backup())||!compatibleAsset(c.backupAsset(),b.asset())) { throw new IllegalStateException("Verified backup changed"); }
		}
	}
	private record Progress(Backend backend,Plan plan,String digest,String folder,Map<String,Identity> before,
	                        List<Replacement> changes,List<TaskCopy> copies) {
		void save(String phase) throws Exception { backend.journal(state(phase,false,null),false); }
		Recovery state(String phase,boolean complete,Throwable failure) {
			return new Recovery(phase,plan.root(),plan.baselineSha256(),digest,folder,Map.copyOf(before),List.copyOf(changes),complete,
				List.of("Hidden asset IDs are unknown. Backups bind the explicit Copy request to one exclusive-folder arrival and unchanged original.",
					"Compiled assets bind targeted simulator CAPS acknowledgements to exact new task items; hidden task asset equality is not proof.",
					"Only metadata/script-state readbacks and no module writes certify helper/unchanged items; unknown source identity is not independently proved.",
					"All runtime scripts must remain stopped; a lost reply or startup-barrier violation makes state unknown and requires operator readback.",
					"No original/backup/helper permission edits, automatic start/retry/rollback or source/configuration text logging."),
				failure==null?null:failure.getClass().getSimpleName(),
				failure instanceof ObservationFailure observed?observed.candidates:List.of(),
				failure instanceof CompilationFailure compiled?compiled.observation:null,
				plan.experience(),plan.nextOwnerBits(),null,null,copies.stream().map(TaskCopy::snapshot).toList());
		}
	}
}
