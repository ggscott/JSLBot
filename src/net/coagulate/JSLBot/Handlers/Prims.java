package net.coagulate.JSLBot.Handlers;

import net.coagulate.JSLBot.*;
import net.coagulate.JSLBot.JSLBot.CmdHelp;
import net.coagulate.JSLBot.JSLBot.Param;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Packet;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;

import java.nio.file.*;
import java.io.IOException;
import java.util.*;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.concurrent.ThreadLocalRandom;
import java.nio.charset.StandardCharsets;
import net.coagulate.JSLBot.LLSD.*;

/** Local Java API and command adapter for measured, explicitly authorized prim work. */
public class Prims extends Handler {
	private record CaptureRequest(Regional region,Capture capture) {}
	private final Map<String,CaptureRequest> captures=new ConcurrentHashMap<>();
	private record BindingRequest(Regional region,BindingProbe probe) {}
	private final Map<String,BindingRequest> bindingRequests=new ConcurrentHashMap<>();
	private record BuildRecord(int schemaVersion,String registrationId,long buildRevision,String owner,String sourceItem,
	                           String validation,List<Integer> noExtraParameterLinks,Layout.Snapshot snapshot) {}
	private static final class WarmBuild {
		final Connection connection;
		final Path journal;
		final int rootLocal;
		BuildRecord record;
		String journalHash;
		WarmBuild(Connection connection,Path journal,int rootLocal,BuildRecord record) {
			this.connection=connection; this.journal=journal; this.rootLocal=rootLocal; this.record=record;
		}
	}
	private final Map<String,WarmBuild> warmBuilds=new ConcurrentHashMap<>();
	private record ListenerWindow(Connection connection,Capture trace,long expires) {}
	private final Map<String,ListenerWindow> listenerWindows=new ConcurrentHashMap<>();
	private final Object sendLock=new Object();
	private final ThreadLocal<Consumer<Packet.Transmission>> sendObserver=new ThreadLocal<>();
	private record FreshPrim(ObjectData object,String uuid,int local,long prim,long properties) {
		FreshPrim(ObjectData object) {
			this(object,object.fullid.toUUIDString(),object.id.value,object.completePrimRevision,object.fullPropertiesRevision);
		}
		void check(Connection connection) {
			if (object.id.value!=local||object.fullid==null||!object.fullid.toUUIDString().equals(uuid)||
			    connection.region().getObject(local)!=object||connection.region().getObject(new LLUUID(uuid))!=object||
			    object.primState==null||!object.primState.uuid().equals(uuid)||object.fullProperties==null||
			    object.completePrimRevision<prim||object.fullPropertiesRevision<properties) {
				throw new StoppedGuardFailure("Batched read target identity/freshness changed: "+uuid+" local:"+Integer.toUnsignedString(local));
			}
		}
	}
	private record ReadBatch(Connection connection,Map<String,FreshPrim> prims) {}
	private record InventoryRead(FreshPrim prim,short serial,List<TaskInventory.Item> items) {}
	private record MigrationPrim(FreshPrim identity,int crc,Short serial,PrimTracking.State state,ObjectData.Properties properties,
	                             PrimTracking.ExtraParams extraParams,PrimTracking.RotationEncoding rotationEncoding) {}
	private static final class MigrationCache {
		final Connection connection;
		final String root;
		final Map<String,MigrationPrim> prims;
		List<WarmEdits.Binding> bindings;
		Map<String,TaskInventory.Item> otherRootItems=Map.of();
		Map<String,TaskInventory.Item> otherTaskItems=Map.of();
		Map<String,TaskInventory.Item> scripts;
		Layout.Snapshot baseline;
		String baselineSha256;
		String revision=UUID.randomUUID().toString();
		String parentRevision;
		MigrationCache(Connection connection,String root,Map<String,MigrationPrim> prims,Map<String,TaskInventory.Item> scripts) {
			this.connection=connection; this.root=root; this.prims=Map.copyOf(prims); this.scripts=Map.copyOf(scripts);
		}
	}
	private final Map<String,MigrationCache> migrationCaches=new ConcurrentHashMap<>();
	private record MeasuredCapture(String sha256,Layout.Snapshot snapshot,MigrationCache fingerprint) {}
	private final Map<String,MeasuredCapture> measuredCaptures=new ConcurrentHashMap<>();
	private static final class MigrationMetrics {
		final long start=System.nanoTime();
		long phaseStart=start,scopeNanos,captureNanos;
		String phase="preflight";
		final Map<String,Long> phases=new TreeMap<>(),counts=new TreeMap<>();
		final List<String> escalations=new ArrayList<>();
		void count(String name) { counts.merge(name,1L,Long::sum); }
		void phase(String next) {
			long now=System.nanoTime(); phases.merge(phase,now-phaseStart,Long::sum);
			phase=next.split(":",2)[0]; phaseStart=now;
		}
		Map<String,Object> snapshot() {
			long now=System.nanoTime();
			Map<String,Long> elapsed=new TreeMap<>(phases);
			elapsed.merge(phase,now-phaseStart,Long::sum);
			elapsed.replaceAll((key,value)->value/1_000_000);
			return Map.of("elapsedMillis",(now-start)/1_000_000,"stageElapsedMillis",elapsed,
				"scopeMillis",scopeNanos/1_000_000,"captureMillis",captureNanos/1_000_000,
				"requests",new TreeMap<>(counts),"escalations",List.copyOf(escalations));
		}
	}
	private static final class ReadOperation {
		final Connection connection;
		final Map<String,InventoryRead> inventories=new HashMap<>();
		ReadBatch batch,capturedBatch;
		Layout.Snapshot captured;
		String mutableInventoryRoot;
		MigrationMetrics metrics;
		boolean forceInventory;
		boolean scopedMigration,boundary;
		MigrationCache migration;
		MigrationCache coldRegistration;
		boolean stoppedInPlace,uploadAttempted,coldRevalidated;
		Map<String,TaskInventory.Item> otherRootItems=Map.of();
		Map<String,TaskInventory.Item> otherTaskItems=Map.of();
		final Set<String> inventoryAnomalies=new HashSet<>();
		ReadOperation(Connection connection) { this.connection=connection; }
	}
	private final ThreadLocal<ReadOperation> readOperation=new ThreadLocal<>();
	private void countMigration(String name) {
		ReadOperation operation=readOperation.get();
		if (operation!=null&&operation.metrics!=null) { operation.metrics.count(name); }
	}
	private final long spacingMillis;
	private final long captureTimeoutMillis;
	private final long refreshTimeoutMillis,helperTimeoutMillis,discoveryTimeoutMillis;
	private final long handoffTimeoutMillis;
	private final InventoryHandoff.Offers inventoryOffers=new InventoryHandoff.Offers();
	private volatile long loginStarted;
	private final Set<String> manualSelections=ConcurrentHashMap.newKeySet();
	private final Object selectionLock=new Object();
	private final java.util.concurrent.ThreadPoolExecutor commandWorker=new java.util.concurrent.ThreadPoolExecutor(
		1,1,0,java.util.concurrent.TimeUnit.MILLISECONDS,new java.util.concurrent.ArrayBlockingQueue<>(8),
		job->{ Thread thread=new Thread(job,"Prim command worker"); thread.setDaemon(true); return thread; });
	private long nextSend;
	private static final class TaskRequest {
		final Connection connection;
		final ObjectData object;
		final String uuid;
		final int local;
		volatile boolean requested;
		volatile boolean received;
		volatile String filename;
		volatile boolean ambiguous;
		volatile boolean invalid;
		short serial;
		TaskRequest(Connection connection,ObjectData object) {
			this.connection=connection; this.object=object; uuid=object.fullid.toUUIDString(); local=object.id.value;
		}
		boolean sameIdentity() {
			return object.id.value==local&&object.fullid!=null&&object.fullid.toUUIDString().equals(uuid)&&
				connection.region().getObject(new LLUUID(uuid))==object&&connection.region().getObject(local)==object;
		}
		String target() { return uuid+" local:"+Integer.toUnsignedString(local); }
		synchronized void receive(String name,short version) {
			if (received) {
				if (!filename.equals(name)||serial!=version) { ambiguous=true; }
			} else { filename=name; serial=version; received=true; }
		}
	}
	private record Download(Regional region,TaskInventory.Transfer transfer) {}
	private static final class ScriptReply {
		final Connection connection;
		final FreshPrim prim;
		volatile boolean requested;
		volatile long requestedAt,receivedAt;
		volatile Boolean running;
		volatile boolean conflicting;
		ScriptReply(Connection connection,ObjectData object) { this.connection=connection; prim=new FreshPrim(object); }
		synchronized void receive(boolean value) {
			if (running!=null&&running!=value) { conflicting=true; }
			else {
				if (running==null) { receivedAt=System.nanoTime(); }
				running=value;
			}
		}
		void check(Connection connection) {
			prim.check(connection);
			if (conflicting) { throw new IllegalStateException("Conflicting script running replies; state is unknown"); }
		}
	}
	private final Map<String,TaskRequest> taskRequests=new ConcurrentHashMap<>();
	private final Map<Long,Download> downloads=new ConcurrentHashMap<>();
	private final Map<String,ScriptReply> scriptReplies=new ConcurrentHashMap<>();
	private static final class TextReply {
		final String root;
		final Regional region;
		volatile String result;
		TextReply(String root,Regional region) { this.root=root; this.region=region; }
	}
	private final Map<String,TextReply> textReplies=new ConcurrentHashMap<>();
	private final ThreadLocal<String> operationSession=new ThreadLocal<>();
	// Only validation may emit packets; the post-pacing final check must be read-free.
	private record SendGuard(Connection connection,Runnable validation,Runnable finalCheck) {}
	private final ThreadLocal<SendGuard> beforeSend=new ThreadLocal<>();
	private static final class RezGroupRequest {
		final Connection connection;
		volatile String group;
		RezGroupRequest(Connection connection) { this.connection=connection; }
	}
	private volatile RezGroupRequest rezGroupRequest;
	public record Options(boolean execute,boolean confirmTopology,boolean confirmDelete,boolean pauseScripts,
	                      boolean allowReindex,Path migrationFile) {
		public Options(boolean execute,boolean confirmTopology,boolean confirmDelete,boolean pauseScripts) {
			this(execute,confirmTopology,confirmDelete,pauseScripts,false,null);
		}
		public static Options preview() { return new Options(false,false,false,false); }
	}
	public record ApplyResult(boolean preview,List<Layout.Change> changes,Layout.Snapshot snapshot,
	                          List<String> requiredConfirmations,List<String> executionBlockers,Reindex.Recovery migration) {
		public ApplyResult(boolean preview,List<Layout.Change> changes,Layout.Snapshot snapshot,
		                   List<String> requiredConfirmations,List<String> executionBlockers) {
			this(preview,changes,snapshot,requiredConfirmations,executionBlockers,null);
		}
		public ApplyResult(boolean preview,List<Layout.Change> changes,Layout.Snapshot snapshot,List<String> requiredConfirmations) {
			this(preview,changes,snapshot,requiredConfirmations,List.of());
		}
	}
	public record BatchReceipt(String status,int baseVersion,String baseRoot,long baseCapturedAt,String validation,
	                           String reason,List<Layout.Change> changes,List<Integer> targetsVerified,
	                           String readback,String runtimeWarning,Layout.Snapshot snapshot) {}
	public record RezResult(boolean preview,String uuid,String result) {}
	private record Paused(String prim,String item) {}
	public Prims(JSLBot bot,Configuration config) {
		super(bot,config);
		spacingMillis=Long.parseLong(config.get("spacingMillis","200"));
		if (spacingMillis<100||spacingMillis>10000) { throw new IllegalArgumentException("Prim pacing must be 100..10000 ms"); }
		captureTimeoutMillis=Long.parseLong(config.get("captureTimeoutMillis","180000"));
		if (captureTimeoutMillis<1000||captureTimeoutMillis>900000) {
			throw new IllegalArgumentException("Capture timeout must be 1000..900000 ms");
		}
		refreshTimeoutMillis=timeout(config,"refreshTimeoutMillis",15000,10,60000);
		helperTimeoutMillis=timeout(config,"helperTimeoutMillis",15000,10,60000);
		discoveryTimeoutMillis=timeout(config,"discoveryTimeoutMillis",10000,500,30000);
		handoffTimeoutMillis=timeout(config,"handoffTimeoutMillis",15000,10,120000);
	}
	private static long timeout(Configuration config,String key,long defaultValue,long min,long max) {
		long value=Long.parseLong(config.get(key,Long.toString(defaultValue)));
		if (value<min||value>max) { throw new IllegalArgumentException(key+" must be "+min+".."+max+" ms"); }
		return value;
	}
	@Override public void loggedIn() { loginStarted=System.nanoTime(); manualSelections.clear(); inventoryOffers.clear(); listenerWindows.clear(); warmBuilds.clear(); migrationCaches.clear(); measuredCaptures.clear(); }
	@Override public void maintenance() {
		if (bot.quitting()) {
			int cancelled=commandWorker.shutdownNow().size();
			if (cancelled>0) { log.warning("Shutdown cancelled "+cancelled+" queued prim commands"); }
		}
	}
	public static boolean needsWorker(String method) {
		return !Set.of("primFindCommand","hudDiffCommand","hudCheckCommand","inventoryOffersCommand").contains(method);
	}
	public static String commandLogText(String message) {
		String keyword=message.stripLeading().split("\\s+",2)[0];
		if (keyword.equalsIgnoreCase("primExperienceTestCreate")) { return "primExperienceTestCreate [private parameters omitted]"; }
		if (keyword.equalsIgnoreCase("primRuntimeScriptCreate")) { return "primRuntimeScriptCreate [private parameters omitted]"; }
		if (keyword.equalsIgnoreCase("hudScriptMigrate")) { return "hudScriptMigrate [private parameters omitted]"; }
		if (keyword.equalsIgnoreCase("hudScriptMigrateFast")) { return "hudScriptMigrateFast [private parameters omitted]"; }
		if (keyword.equalsIgnoreCase("hudRemainingScriptMigrate")) { return "hudRemainingScriptMigrate [private parameters omitted]"; }
		return message;
	}
	public String submitCommand(CommandEvent event,java.util.function.Supplier<String> action,java.util.function.Consumer<String> reply) {
		String id=UUID.randomUUID().toString().substring(0,8);
		LLUUID session=bot.getSession();
		if (bot.quitting()) { throw new IllegalStateException("Bot is stopping; prim command not submitted"); }
		try { commandWorker.execute(()->{
			String result;
			try {
				if (bot.quitting()) { throw new IllegalStateException("Bot is stopping"); }
				if (session!=null&&(!session.equals(bot.getSession())||event.region()!=bot.getRegional())) {
					throw new IllegalStateException("Connection changed before queued prim command");
				}
				result=action.get();
			} catch (RuntimeException e) {
				log.log(java.util.logging.Level.SEVERE,"Prim command "+id+" failed",e);
				result="Prim command failed: "+e.getMessage();
			}
			try { reply.accept("["+id+"] "+result); }
			catch (RuntimeException e) { log.log(java.util.logging.Level.SEVERE,"Cannot deliver prim command "+id+" result",e); }
		}); } catch (java.util.concurrent.RejectedExecutionException e) {
			throw new IllegalStateException("Prim command worker stopped or queue full (8 pending); command not submitted",e);
		}
		return "Queued prim command "+id+"; result follows";
	}
	private void safeWaitThread() {
		Thread current=Thread.currentThread();
		if (current==bot||current instanceof Circuit||current instanceof EventQueue||current instanceof CAPS) {
			throw new IllegalStateException("Blocking prim work must run on the prim command worker or a separate API thread");
		}
	}
	public ObjectData resolve(Regional region,String selector) {
		Objects.requireNonNull(selector,"Supply a prim selector");
		List<ObjectData> matches=new ArrayList<>();
		for (int id: region.getObjects()) {
			ObjectData p=region.getObject(id);
			if (p.fullid==null||p.agent) { continue; }
			if (selector.equalsIgnoreCase(p.fullid.toUUIDString())||
			    selector.equals("local:"+Integer.toUnsignedString(id))||
			    selector.equals("name:"+p.name)) { matches.add(p); }
		}
		if (matches.size()!=1) {
			throw new IllegalArgumentException("Selector matched "+matches.size()+" prims; use exact name:, local:, or UUID");
		}
		return matches.get(0);
	}
	public List<Map<String,Object>> discoverHUDs() {
		safeWaitThread();
		Regional region=bot.getRegional();
		if (region==null) { throw new IllegalStateException("Bot is not connected; wait for normal login and auto-attachment"); }
		long deadline=System.nanoTime()+discoveryTimeoutMillis*1_000_000,changed=System.nanoTime();
		List<Map<String,Object>> previous=List.of();
		while (true) {
			if (bot.getRegional()!=region) { throw new IllegalStateException("Region changed during HUD discovery"); }
			List<Map<String,Object>> current=observedHUDs(region);
			if (!current.equals(previous)) { previous=current; changed=System.nanoTime(); }
			long now=System.nanoTime();
			boolean startup=loginStarted!=0&&now-loginStarted<discoveryTimeoutMillis*1_000_000;
			if (now>=deadline||!startup&&!current.isEmpty()&&now-changed>=750_000_000) {
				if (region.getObject(bot.getUUID())==null) { throw new IllegalStateException("Bot avatar update unavailable after bounded HUD discovery"); }
				return current;
			}
			sleep(50);
		}
	}
	private List<Map<String,Object>> observedHUDs(Regional region) {
		ObjectData avatar=region.getObject(bot.getUUID());
		if (avatar==null) { return List.of(); }
		List<Map<String,Object>> result=new ArrayList<>();
		for (int id: region.getObjects()) {
			ObjectData p=region.getObject(id);
			PrimTracking.State s=p.primState;
			if (s==null||s.parentId()!=avatar.id.value) { continue; }
			int point=attachmentPoint(s.attachmentState());
			if (point>=31&&point<=38) {
				Map<String,Object> row=new LinkedHashMap<>();
				row.put("uuid",s.uuid()); row.put("localId",Integer.toUnsignedLong(id));
				row.put("name",p.name==null?"<unknown; refresh properties>":p.name); row.put("attachmentPoint",point);
				result.add(Map.copyOf(row));
			}
		}
		result.sort(Comparator.comparing(row->row.get("uuid").toString()));
		return List.copyOf(result);
	}
	public Layout.Snapshot captureHUD(String selector,String runtimeState) {
		safeWaitThread();
		Regional region=bot.getRegional();
		String session=bot.getSession().toUUIDString();
		if (selector==null) {
			List<Map<String,Object>> huds=discoverHUDs();
			if (huds.size()!=1) { throw new IllegalArgumentException("Found "+huds.size()+" worn HUDs; choose a UUID from hudDiscover"); }
			selector=huds.get(0).get("uuid").toString();
		}
		ObjectData root=resolve(region,selector);
		refresh(region,List.of(root));
		ObjectData avatar=region.getObject(bot.getUUID());
		boolean attached=root.primState.parentId()!=0;
		if (attached&&(avatar==null||root.primState.parentId()!=avatar.id.value)) {
			throw new IllegalArgumentException("Only the bot avatar's own attachment is available for HUD interrogation");
		}
		if (!root.fullProperties.owner().equalsIgnoreCase(bot.getUUID().toUUIDString())) {
			throw new IllegalStateException("Fresh prim and ObjectProperties read completed for "+root.fullid.toUUIDString()+
				"; owner="+root.fullProperties.owner()+", wearer="+(attached?bot.getUUID().toUUIDString():"none")+
				". Full HUD capture requires an explicitly installed helper on a bot-owned editable working copy; "+
				"the live HUD was not changed and no task inventory/scripts were requested");
		}
		String rootId=Layout.uuid(root.fullid.toUUIDString()),token=UUID.randomUUID().toString();
		Capture capture=new Capture(rootId,token);
		attachListenerTrace(rootId,capture);
		CaptureRequest pending=new CaptureRequest(region,capture);
		if (captures.putIfAbsent(rootId,pending)!=null) { throw new IllegalStateException("Capture already in progress"); }
		try {
			ScriptDialogReply request=PrimPackets.helperRequest(identity(),"JSLPRIM|"+token+"|capture|"+rootId);
			send(region,request);
			capture.awaitMetadata(helperTimeoutMillis);
			List<Capture.Probe> probes=capture.await(captureTimeoutMillis);
			Capture.Meta meta=capture.metadata();
			if (!meta.wearer().equalsIgnoreCase(bot.getUUID().toUUIDString())) {
				throw new IllegalStateException("Capture helper is not bound to the bot account");
			}
			List<ObjectData> objects=new ArrayList<>();
			for (Capture.Probe p: probes) { objects.add(resolve(region,p.uuid())); }
			refresh(region,objects);
			List<Layout.Prim> prims=new ArrayList<>();
			for (int i=0;i<probes.size();i++) {
				Capture.Probe p=probes.get(i); ObjectData object=objects.get(i); PrimTracking.State s=object.primState;
				if (s==null) { throw new IllegalStateException("Unknown complete state for "+p.uuid()+": "+object.primError); }
				if (i>0&&s.parentId()!=root.id.value) { throw new IllegalStateException("Linkset changed during capture"); }
				prims.add(new Layout.Prim(p.link(),p.uuid(),Integer.toUnsignedLong(object.id.value),p.name(),p.description(),
				          p.position(),p.rotation(),p.scale(),s.shape(),p.faceCount(),p.faces(),p.text(),s.textureEntry(),s.mediaUrl()));
			}
			Set<String> observed=new HashSet<>(Set.of(rootId));
			for (int id: region.getObjects()) {
				ObjectData child=region.getObject(id);
				if (child.fullid!=null&&child.parentid!=null&&child.parentid.value==root.id.value) { observed.add(Layout.uuid(child.fullid.toUUIDString())); }
			}
			Set<String> measured=new HashSet<>();
			for (Capture.Probe p: probes) { measured.add(p.uuid()); }
			if (!observed.equals(measured)||root.primState.parentId()!=(attached?avatar.id.value:0)||
			    meta.attachmentPoint()!=(attached?attachmentPoint(root.primState.attachmentState()):0)) {
				throw new IllegalStateException("Linkset membership/attachment state changed or is incomplete; recapture after updates settle");
			}
			if (bot.getRegional()!=region||!session.equals(bot.getSession().toUUIDString())||
			    resolve(region,rootId)!=root) { throw new IllegalStateException("Connection/identity changed during capture"); }
			Layout.Snapshot snapshot=new Layout.Snapshot(1,rootId,attached?meta.wearer():null,meta.attachmentPoint(),region.handle(),
			                           Objects.requireNonNullElse(runtimeState,"expanded"),System.currentTimeMillis(),prims.size(),prims);
			ReadOperation operation=readOperation.get();
			if (operation!=null) {
				connected(operation.connection);
				operation.captured=snapshot; operation.capturedBatch=readBatch(operation.connection,objects);
			}
			return snapshot;
		} finally { captures.remove(rootId,pending); }
	}
	private record Connection(Regional region,String agent,String session) {
		PrimPackets.Identity identity() { return new PrimPackets.Identity(agent,session); }
	}
	private Connection connection() {
		safeWaitThread();
		if (bot.getRegional()==null||bot.getSession()==null||bot.getUUID()==null) { throw new IllegalStateException("Bot is not connected"); }
		return new Connection(bot.getRegional(),InventoryHandoff.id(bot.getUUID().toUUIDString()),InventoryHandoff.id(bot.getSession().toUUIDString()));
	}
	private void connected(Connection connection) {
		if (bot.quitting()||bot.getRegional()!=connection.region()||bot.getSession()==null||bot.getUUID()==null||
		    !connection.session().equalsIgnoreCase(bot.getSession().toUUIDString())||
		    !connection.agent().equalsIgnoreCase(bot.getUUID().toUUIDString())) { throw new StoppedGuardFailure("Connection changed during inventory/attachment operation"); }
	}
	private ReadBatch readBatch(Connection connection,List<ObjectData> objects) {
		Map<String,FreshPrim> prims=new HashMap<>();
		for (ObjectData object:objects) { prims.put(Reindex.id(object.fullid.toUUIDString()),new FreshPrim(object)); }
		return new ReadBatch(connection,Map.copyOf(prims));
	}
	protected <T> T operationReads(java.util.function.Supplier<T> action) {
		if (readOperation.get()!=null) { return action.get(); }
		readOperation.set(new ReadOperation(connection()));
		try { return action.get(); }
		finally { readOperation.remove(); }
	}
	protected <T> T batchedReads(Layout.Snapshot snapshot,boolean captured,java.util.function.Supplier<T> action) {
		Connection connection=connection();
		return batchedReads(connection,snapshot.prims().stream().map(p->resolve(connection.region(),p.uuid())).toList(),
			captured&&readOperation.get()!=null&&readOperation.get().captured==snapshot?readOperation.get().capturedBatch:null,action);
	}
	private <T> T batchedReads(Connection connection,List<ObjectData> objects,ReadBatch captured,java.util.function.Supplier<T> action) {
		ReadOperation operation=readOperation.get();
		if (operation==null) { return action.get(); }
		connected(operation.connection);
		ReadBatch previous=operation.batch;
		if (captured==null) { refresh(connection.region(),objects); }
		operation.batch=captured==null?readBatch(connection,objects):captured;
		try { return action.get(); }
		finally { operation.batch=previous; }
	}
	private void refreshForRead(Connection connection,ObjectData object) {
		ReadOperation operation=readOperation.get();
		FreshPrim fresh=operation==null||operation.batch==null?null:operation.batch.prims().get(Reindex.id(object.fullid.toUUIDString()));
		if (fresh==null) { refresh(connection.region(),List.of(object)); return; }
		connected(operation.connection); connected(operation.batch.connection()); fresh.check(connection);
	}
	private List<TaskInventory.Item> rememberInventory(TaskRequest request,List<TaskInventory.Item> items) {
		ReadOperation operation=readOperation.get();
		if (operation!=null) {
			Short serial=request.object.fullProperties.inventorySerial();
			if (serial!=null&&serial==request.serial) {
				operation.inventories.put(Reindex.id(request.uuid),new InventoryRead(new FreshPrim(request.object),serial,List.copyOf(items)));
				operation.inventoryAnomalies.remove(Reindex.id(request.uuid));
			} else {
				operation.inventories.remove(Reindex.id(request.uuid));
				operation.inventoryAnomalies.add(Reindex.id(request.uuid));
			}
		}
		return items;
	}
	private Inventory inventory() { return (Inventory)bot.getHandler("Inventory"); }
	private void guardedSend(Connection connection,Message message,Runnable validation) {
		guardedSend(connection,message,validation,()->connected(connection));
	}
	private void guardedSend(Connection connection,Message message,Runnable validation,Runnable finalCheck) {
		boolean migrationWrite=message instanceof RemoveTaskInventory||message instanceof UpdateTaskInventory||
			message instanceof RezScript||message instanceof MoveTaskInventory;
		SendGuard previous=beforeSend.get(),guard=new SendGuard(connection,()->{
			validation.run(); if (migrationWrite) { checkMigrationBeforeWrite(); }
		},()->{
			finalCheck.run(); if (migrationWrite) { checkMigrationBeforeWrite(); }
		});
		try {
			validateSend(guard);
			beforeSend.set(guard);
			send(connection.region(),message);
		} finally { if (previous==null) { beforeSend.remove(); } else { beforeSend.set(previous); } }
	}
	private void moveTaskInventory(Connection connection,U32 local,String item,String folder,Runnable guard,
	                               Consumer<Packet.Transmission> observer) {
		MoveTaskInventory packet=new MoveTaskInventory(bot); packet.bagentdata.vfolderid=new LLUUID(folder);
		packet.binventorydata.vlocalid=local; packet.binventorydata.vitemid=new LLUUID(item);
		var previous=sendObserver.get();
		sendObserver.set(observer);
		try { guardedSend(connection,packet,guard); }
		finally { if (previous==null) { sendObserver.remove(); } else { sendObserver.set(previous); } }
	}
	private void validateSend(SendGuard guard) {
		SendGuard previous=beforeSend.get();
		var observer=sendObserver.get();
		beforeSend.remove(); sendObserver.remove();
		try { connected(guard.connection()); guard.validation().run(); connected(guard.connection()); }
		finally {
			if (previous==null) { beforeSend.remove(); } else { beforeSend.set(previous); }
			if (observer==null) { sendObserver.remove(); } else { sendObserver.set(observer); }
		}
	}
	public void improvedInstantMessageUDPImmediate(UDPEvent event) {
		ImprovedInstantMessage message=(ImprovedInstantMessage)event.body();
		int dialog=message.bmessageblock.vdialog.value&255;
		if (dialog!=4&&dialog!=9) { return; }
		try {
			if (event.region()!=bot.getRegional()) { throw new IllegalStateException("Offer arrived on an inactive circuit"); }
			inventoryOffers.receive(message,bot.getUUID().toUUIDString(),bot.getSession().toUUIDString(),event.region(),System.currentTimeMillis());
		} catch (IllegalArgumentException|IllegalStateException e) {
			log.log(java.util.logging.Level.WARNING,"Inventory offer not retained or accepted: "+e.getMessage(),e);
		}
	}
	public List<InventoryHandoff.Offer> pendingInventoryOffers() { return inventoryOffers.list(); }
	public TaskInventory.Item inventoryObject(String item) throws IOException {
		Connection connection=connection();
		TaskInventory.Item result=inventory().refreshPrimItem(new LLUUID(InventoryHandoff.id(item)));
		connected(connection); InventoryHandoff.editableObject(result,connection.agent()); return result;
	}
	public TaskInventory.Item inspectInventory(String item) throws IOException {
		Connection connection=connection();
		TaskInventory.Item result=inventory().refreshPrimItem(new LLUUID(InventoryHandoff.id(item)));
		connected(connection);
		if (!result.owner().equalsIgnoreCase(connection.agent())) { throw new IOException("Inventory inspection requires same-agent ownership"); }
		return result;
	}
	public record CheckedInventoryOffer(String status,String item,String recipient,String owner,String folder,String name,
	                                    int type,int inventoryType,InventoryHandoff.RecipientRights rights,boolean eligible,
	                                    String offerTransaction,String detail) {}
	private static CheckedInventoryOffer checkedOfferResult(String status,TaskInventory.Item item,String recipient,
	                                                       InventoryHandoff.RecipientRights rights,String transaction,String detail) {
		return new CheckedInventoryOffer(status,item.id(),recipient,item.owner(),item.parent(),item.name(),item.type(),item.inventoryType(),
			rights,rights.eligible()&&!status.equals("rejected"),transaction,detail+" Inventory-item rights are not in-world prim editing rights; take-copy, "+
			"source prim/sender masks and packet submission do not prove recipient acceptance, delivery or editable contents.");
	}
	public synchronized String sendInventoryChecked(String item,String recipient,int expected,boolean execute,boolean confirmSend) throws IOException {
		return sendInventoryChecked(item,recipient,expected,execute,confirmSend,ignored->{});
	}
	private String sendInventoryChecked(String item,String recipient,int expected,boolean execute,boolean confirmSend,
	                                    java.util.function.Consumer<String> beforeSubmit) throws IOException {
		String uuid=InventoryHandoff.id(item),target=InventoryHandoff.id(recipient); Connection connection=connection();
		if (execute) { require(confirmSend,"confirmSend"); }
		if (expected==0||(expected&~0xe000)!=0||target.equals(connection.agent())) {
			throw new IllegalArgumentException("Explicit other recipient UUID and nonempty Modify/Copy/Transfer expected bits required");
		}
		TaskInventory.Item before=inventory().refreshOfferItem(new LLUUID(uuid)); connected(connection);
		InventoryHandoff.RecipientRights rights=InventoryHandoff.recipientRights(before,uuid,connection.agent(),target,expected);
		if (!rights.eligible()||!execute) {
			return Layout.JSON.toJson(checkedOfferResult(rights.eligible()?"preview":"rejected",before,target,rights,null,
				rights.eligible()?"Fresh inventory metadata satisfies the requested gate; no offer sent.":
					"Requested recipient bits or sender Copy/Transfer prerequisites missing; no offer sent."));
		}
		TaskInventory.Item fresh=inventory().refreshOfferItem(new LLUUID(uuid)); connected(connection);
		rights=InventoryHandoff.recipientRights(fresh,uuid,connection.agent(),target,expected);
		if (!rights.eligible()||!sameScriptItem(before,fresh)||!sameAsset(before.asset(),fresh.asset())) {
			return Layout.JSON.toJson(checkedOfferResult("rejected",fresh,target,rights,null,
				"Fresh inventory permissions or exact item metadata changed before submission; no offer sent."));
		}
		ImprovedInstantMessage packet=InventoryHandoff.offer(connection.identity(),uuid,target,fresh.type(),fresh.name(),bot.getUsername());
		beforeSubmit.accept(packet.bmessageblock.vid.toUUIDString());
		guardedSend(connection,packet,()->{
			connected(connection);
			try {
				TaskInventory.Item cached=inventory().checkedOfferItem(new LLUUID(uuid));
				InventoryHandoff.RecipientRights current=InventoryHandoff.recipientRights(cached,uuid,connection.agent(),target,expected);
				if (!current.eligible()||!sameScriptItem(fresh,cached)||!sameAsset(fresh.asset(),cached.asset())) {
					throw new IllegalStateException("Checked offer rejected before submission: "+
						Layout.JSON.toJson(checkedOfferResult("rejected",cached,target,current,null,"Inventory evidence changed; no offer sent.")));
				}
			} catch (IOException failure) { throw new IllegalStateException("Checked offer inventory metadata unknown before submission; no offer sent"); }
		});
		return Layout.JSON.toJson(checkedOfferResult("offer-submitted-recipient-unverified",fresh,target,rights,
			packet.bmessageblock.vid.toUUIDString(),"Checked offer submitted once; actual recipient permissions and contained content editability remain unverified."));
	}
	public synchronized String acceptInventory(String offer,String item,String folder,boolean execute,boolean confirmAccept) throws IOException {
		Connection connection=connection();
		String itemId=InventoryHandoff.id(item);
		String folderId=folder==null?inventory().folderForType(6).toUUIDString():InventoryHandoff.id(folder);
		inventory().requireOwnedFolder(new LLUUID(folderId));
		InventoryHandoff.Offer selected=inventoryOffers.selected(offer,itemId,connection.session(),connection.region(),System.currentTimeMillis());
		if (!execute) { return "Preview: accept "+Layout.JSON.toJson(selected)+" into folder "+folderId+"; no attachment will be made"; }
		require(confirmAccept,"confirmAccept"); connected(connection);
		inventoryOffers.submit(offer,itemId,connection.session(),connection.region(),System.currentTimeMillis());
		try {
			ImprovedInstantMessage response=InventoryHandoff.accept(connection.identity(),selected,folderId);
			response.bmessageblock.vfromagentname=PrimPackets.text(bot.getUsername());
			guardedSend(connection,response,()->connected(connection));
			long deadline=System.nanoTime()+handoffTimeoutMillis*1_000_000;
			while (true) {
				connected(connection);
				if (System.nanoTime()>=deadline) { throw new IOException("Delivery not confirmed within handoff timeout"); }
				try {
					TaskInventory.Item delivered=inventory().refreshPrimItem(new LLUUID(itemId));
					connected(connection);
					if (!delivered.parent().equalsIgnoreCase(folderId)) {
						if (System.nanoTime()>=deadline) { throw new IOException("Delivery folder not confirmed"); }
					} else {
						InventoryHandoff.editableObject(delivered,connection.agent());
						inventoryOffers.finish(offer,"delivered","Fresh inventory response confirms owned editable object; not attached");
						return Layout.JSON.toJson(delivered);
					}
				} catch (Inventory.ItemUnavailableException e) {
					if (System.nanoTime()>=deadline) { throw e; }
				}
				sleep(250);
			}
		} catch (IOException|RuntimeException e) {
			try { inventoryOffers.finish(offer,"delivery-unverified",e.getMessage()); }
			catch (IllegalStateException tracking) { e.addSuppressed(tracking); }
			throw new IOException("Acceptance submitted or attempted for offer "+offer+", item "+itemId+", folder "+folderId+
				"; delivery/editability unverified. Do not accept again blindly; inspect inventoryItem and request a new editable copy if needed. "+e.getMessage(),e);
		}
	}
	private ObjectData wearer(Connection connection) {
		connected(connection);
		ObjectData avatar=connection.region().getObject(new LLUUID(connection.agent()));
		if (avatar==null) { throw new IllegalStateException("Bot avatar unavailable; wait for login/auto-attachment updates"); }
		return avatar;
	}
	private List<ObjectData> attachmentRoots(Connection connection) {
		return attachmentRoots(connection,false);
	}
	private List<ObjectData> attachmentRoots(Connection connection,boolean requireComplete) {
		ObjectData avatar=wearer(connection);
		if (requireComplete&&!avatar.agent) { throw new IllegalStateException("Bot avatar identity unverified"); }
		return scanAttachmentRoots(connection.region(),avatar,requireComplete).roots();
	}
	private record AttachmentScan(List<ObjectData> roots,int unresolved) {}
	private AttachmentScan scanAttachmentRoots(Regional region,ObjectData avatar,boolean requireComplete) {
		List<ObjectData> roots=new ArrayList<>();
		int unresolved=0;
		for (int id:region.getObjects()) {
			ObjectData object=region.findObject(id);
			if (object==null||object.agent) { continue; }
			if (requireComplete&&(object.parentid==null||object.parentid.value==avatar.id.value&&(object.fullid==null||object.primState==null))) {
				throw new IllegalStateException("Attachment tracking incomplete; cannot verify item is unworn");
			}
			if (object.parentid==null||object.parentid.value==avatar.id.value&&object.fullid==null) { unresolved++; }
			if (object.fullid!=null&&object.parentid!=null&&object.parentid.value==avatar.id.value) { roots.add(object); }
		}
		return new AttachmentScan(roots,unresolved);
	}
	// Viewer avatar_lad.xml, in simulator attachment-point order (not wire State nibble order).
	private static final List<String> POINT_NAMES=List.of("Unknown","Chest","Skull","Left Shoulder","Right Shoulder",
		"Left Hand","Right Hand","Left Foot","Right Foot","Spine","Pelvis","Mouth","Chin","Left Ear","Right Ear",
		"Left Eyeball","Right Eyeball","Nose","R Upper Arm","R Forearm","L Upper Arm","L Forearm","Right Hip",
		"R Upper Leg","R Lower Leg","Left Hip","L Upper Leg","L Lower Leg","Stomach","Left Pec","Right Pec",
		"HUD Center 2","HUD Top Right","HUD Top","HUD Top Left","HUD Center","HUD Bottom Left","HUD Bottom",
		"HUD Bottom Right","Neck","Avatar Center","Left Ring Finger","Right Ring Finger","Tail Base","Tail Tip",
		"Left Wing","Right Wing","Jaw","Alt Left Ear","Alt Right Ear","Alt Left Eye","Alt Right Eye","Tongue",
		"Groin","Left Hind Foot","Right Hind Foot");
	private record WornRoot(String rootUuid,long localId,long parentId,Integer attachmentPoint,String pointName,
	                        String name,String attachmentItemId,boolean geometryFresh,boolean propertiesFresh,List<String> issues) {}
	private record WornObservation(String scope,long observedAtMillis,boolean complete,List<String> issues,List<WornRoot> roots) {}

	@CmdHelp(description="Inspect observed worn body and HUD attachment roots (read-only, local console)")
	public String attachmentsCommand(CommandEvent event) {
		if (!event.localConsole()) { throw new IllegalArgumentException("Attachment inspection requires the local console"); }
		return Layout.JSON.toJsonTree(observeWornRoots(connection())).toString();
	}
	private WornObservation observeWornRoots(Connection connection) {
		Regional region=connection.region();
		ObjectData avatar=wearer(connection);
		if (!avatar.agent) { throw new IllegalStateException("Bot avatar identity unverified; cannot inspect worn roots"); }
		List<ObjectData> roots=attachmentRoots(connection);
		Map<Integer,RefreshTarget> before=new LinkedHashMap<>();
		for (ObjectData root:roots) {
			before.put(root.id.value,new RefreshTarget(root,root.fullid.toUUIDString(),root.id.value,
				root.completePrimRevision,root.fullPropertiesRevision,null,0,0));
		}
		List<String> issues=new ArrayList<>();
		if (!roots.isEmpty()) {
			try { refreshTargets(region,List.copyOf(before.values())); }
			catch (IncompleteRefresh timeout) {
				issues.add("Bounded refresh incomplete; see per-root freshness");
				if (timeout.getSuppressed().length>0) { issues.add("Temporary selection cleanup failed; see local log"); }
			}
		}
		if (wearer(connection)!=avatar||!avatar.agent) { throw new IllegalStateException("Bot avatar changed during attachment inspection"); }
		AttachmentScan scan=scanAttachmentRoots(region,avatar,false);
		List<ObjectData> current=scan.roots();
		if (scan.unresolved()>0) { issues.add("Unknown parentage or missing root UUID for "+scan.unresolved()+" tracked object(s)"); }
		if (current.isEmpty()) { issues.add("No worn roots observed; this does not prove an empty outfit"); }
		if (!new HashSet<>(roots).equals(new HashSet<>(current))) { issues.add("Worn membership changed during refresh"); }
		List<WornRoot> rows=new ArrayList<>();
		for (ObjectData object:current) {
			String uuid=object.fullid.toUUIDString();
			if (region.findObject(object.id.value)!=object||object.agent||object.parentid==null||object.parentid.value!=avatar.id.value) {
				issues.add("Root membership changed during readback: "+uuid);
				continue;
			}
			RefreshTarget old=before.get(object.id.value);
			boolean same=old!=null&&old.object()==object&&old.sameIdentity();
			boolean freshState=same&&!old.primStale();
			var state=object.primState;
			boolean geometry=freshState&&state!=null&&state.uuid().equalsIgnoreCase(uuid)&&
				state.localId()==old.local()&&state.parentId()==avatar.id.value;
			boolean properties=same&&!old.propertiesStale();
			var props=object.fullProperties;
			List<String> missing=new ArrayList<>();
			Integer point=geometry?attachmentPoint(state.attachmentState()):null;
			String pointName=point!=null&&point>0&&point<POINT_NAMES.size()?POINT_NAMES.get(point):null;
			String name=properties?props.name():null;
			String item=geometry?object.attachmentItemId:null;
			if (!geometry) { missing.add("No fresh matching root geometry"); }
			else if (pointName==null) { missing.add("Unrecognized attachment point"); }
			if (name==null||name.isBlank()) { name=null; missing.add("Object name unavailable"); }
			if (item==null||item.equalsIgnoreCase(uuid)) {
				item=null;
				missing.add("No verified inventory mapping (AttachItemID missing or not distinct from root)");
			}
			rows.add(new WornRoot(uuid,Integer.toUnsignedLong(object.id.value),Integer.toUnsignedLong(avatar.id.value),
				point,pointName,name,item,geometry,properties,missing));
		}
		connected(connection);
		rows.sort(Comparator.comparing(WornRoot::attachmentPoint,Comparator.nullsLast(Integer::compare)).thenComparing(WornRoot::localId));
		return new WornObservation("observed direct roots in current circuit",System.currentTimeMillis(),
			issues.isEmpty()&&rows.stream().allMatch(row->row.issues().isEmpty()),issues,rows);
	}
	private record OutfitMatch(String link,String target,String linkName,String targetName,String resolution,
	                          boolean duplicateCofLinks,String wear,List<String> matchingRoots) {}
	@CmdHelp(description="Compare fresh Current Outfit object links with observed attachment item IDs (local console)")
	public String outfitInspectCommand(CommandEvent event) throws IOException {
		if (!event.localConsole()) { throw new IllegalArgumentException("Outfit inspection requires the local console"); }
		Connection connection=connection();
		var outfit=inventory().readCurrentOutfit(()->connected(connection));
		connected(connection);
		WornObservation worn=observeWornRoots(connection);
		Map<String,List<String>> matches=new HashMap<>();
		for (WornRoot root:worn.roots()) {
			if (root.attachmentItemId()!=null) {
				matches.computeIfAbsent(root.attachmentItemId().toUpperCase(Locale.ROOT),k->new ArrayList<>()).add(root.rootUuid());
			}
		}
		Map<String,Integer> links=new HashMap<>();
		for (var entry:outfit.entries()) { if (entry.link()!=null) { links.merge(entry.target(),1,Integer::sum); } }
		List<OutfitMatch> rows=new ArrayList<>();
		for (var entry:outfit.entries()) {
			boolean resolved=entry.resolution().equals("resolved")||entry.resolution().equals("direct-object");
			List<String> roots=resolved?matches.getOrDefault(entry.target(),List.of()):List.of();
			String wear=!resolved?"unknown":roots.isEmpty()?"no-observed-match":roots.size()>1?"ambiguous-multiple-roots":"matched";
			rows.add(new OutfitMatch(entry.link(),entry.target(),entry.linkName(),entry.targetName(),entry.resolution(),
				links.getOrDefault(entry.target(),0)>1,wear,roots));
		}
		connected(connection);
		Map<String,Object> report=new LinkedHashMap<>();
		report.put("folder",outfit.folder()); report.put("folderVersion",outfit.version()); report.put("cofObservedAtMillis",outfit.observedAtMillis());
		report.put("rootsObservedAtMillis",worn.observedAtMillis()); report.put("observedRoots",worn.roots().size());
		report.put("unmappedRoots",worn.roots().stream().filter(r->r.attachmentItemId()==null).count());
		report.put("staleGeometryRoots",worn.roots().stream().filter(r->!r.geometryFresh()).count());
		report.put("rootIssues",worn.issues()); report.put("objectLinks",rows);
		return Layout.JSON.toJsonTree(report).toString();
	}
	private Map<String,Integer> attachmentMap(Connection connection) {
		Map<String,Integer> result=new LinkedHashMap<>();
		for (ObjectData root: attachmentRoots(connection)) {
			if (root.primState==null) { throw new IllegalStateException("Attachment geometry unknown: "+root.fullid.toUUIDString()); }
			result.put(root.fullid.toUUIDString(),attachmentPoint(root.primState.attachmentState()));
		}
		return result;
	}
	private void preserveAttachments(Connection connection,Map<String,Integer> before,String excluded) {
		Map<String,Integer> after=attachmentMap(connection);
		for (var entry: before.entrySet()) {
			if (!entry.getKey().equals(excluded)&&!Objects.equals(after.get(entry.getKey()),entry.getValue())) {
				throw new IllegalStateException("Previously worn attachment missing/moved: "+entry.getKey()+" at point "+entry.getValue()+
					"; current attachments="+Layout.JSON.toJson(after)+". No automatic rollback; ask the owner to reissue foreign/temporary HUDs");
			}
		}
	}
	public void agentDataUpdateUDPImmediate(UDPEvent event) {
		RezGroupRequest request=rezGroupRequest;
		AgentDataUpdate message=(AgentDataUpdate)event.body();
		if (request!=null&&event.region()==request.connection.region()&&bot.getSession()!=null&&
		    request.connection.session().equalsIgnoreCase(bot.getSession().toUUIDString())&&
		    request.connection.agent().equalsIgnoreCase(message.bagentdata.vagentid.toUUIDString())) {
			request.group=message.bagentdata.vactivegroupid.toUUIDString();
		}
	}
	private String rezGroup(Connection connection) {
		RezGroupRequest request=new RezGroupRequest(connection); rezGroupRequest=request;
		try {
			AgentDataUpdateRequest packet=new AgentDataUpdateRequest();
			packet.bagentdata.vagentid=new LLUUID(connection.agent()); packet.bagentdata.vsessionid=new LLUUID(connection.session());
			guardedSend(connection,packet,()->connected(connection));
			await(()->{ connected(connection); return request.group!=null; },refreshTimeoutMillis,"Fresh active group unavailable; no rez sent");
			return request.group;
		} finally { rezGroupRequest=null; }
	}
	private List<ObjectData> rezAvatarChain(Connection connection) {
		return rezGeometryChain(connection,wearer(connection));
	}
	private List<ObjectData> rezGeometryChain(Connection connection,ObjectData start) {
		List<ObjectData> chain=new ArrayList<>(); ObjectData node=start;
		Set<Integer> seen=new HashSet<>();
		while (true) {
			if (chain.size()>=16||!seen.add(node.id.value)||node.fullid==null) {
				throw new IllegalStateException("Object parent geometry unavailable or cyclic; no rez sent");
			}
			ObjectData target=node; String uuid=node.fullid.toUUIDString(); long revision=node.completePrimRevision;
			RequestMultipleObjects packet=new RequestMultipleObjects(bot);
			var data=new RequestMultipleObjects_bObjectData(); data.vid=node.id; data.vcachemisstype=new U8(0);
			packet.bobjectdata=List.of(data);
			guardedSend(connection,packet,()->connected(connection));
			await(()->{
				connected(connection);
				if (target.fullid==null||!uuid.equals(target.fullid.toUUIDString())||connection.region().getObject(new LLUUID(uuid))!=target) {
					throw new IllegalStateException("Object/parent identity changed; no rez sent");
				}
				return target.primState!=null&&target.completePrimRevision>revision;
			},refreshTimeoutMillis,"Fresh object/parent geometry unavailable: "+uuid+"; no rez sent");
			chain.add(node);
			if (node.primState.parentId()==0) { return chain; }
			int parent=node.primState.parentId();
			if (!connection.region().getObjects().contains(parent)) { throw new IllegalStateException("Object parent not cached; no rez sent"); }
			node=connection.region().getObject(parent);
		}
	}
	private void requireUnworn(Connection connection,String item) {
		requireUnworn(attachmentRoots(connection),item);
	}
	private void requireUnworn(List<ObjectData> roots,String item) {
		for (ObjectData root:roots) {
			// Viewer root-equals-item temporary-attachment sentinels are known mappings, not missing ones.
			if (root.attachmentItemId==null) {
				throw new IllegalStateException("Attachment inventory mapping unavailable: "+root.fullid.toUUIDString()+"; cannot verify source is unworn");
			}
			if (item.equalsIgnoreCase(root.attachmentItemId)) {
				throw new IllegalArgumentException("Inventory item "+item+" is currently worn; no change sent");
			}
		}
	}

	/** Move one exact inventory item to Trash. Never purge, detach, or resubmit a move. */
	public synchronized String deleteInventory(String item,boolean execute,boolean confirmDelete) throws IOException {
		LLUUID id=new LLUUID(InventoryHandoff.id(item));
		if (execute) { require(confirmDelete,"confirmDelete"); }
		Connection connection=connection();
		Inventory inventory=inventory();
		Inventory.InventoryItem source=inventory.refreshInventoryItem(id);
		connected(connection);
		source.requireTrashEligible();
		LLUUID trash=inventory.trashDestination(source);
		Runnable check=()->{
			if (!trash.equals(inventory.trashDestination(source))) { throw new IllegalStateException("System Trash folder changed"); }
			if (source.type==6) { requireUnworn(attachmentRoots(connection,true),item); }
		};
		check.run(); connected(connection);
		String selection="item "+id.toUUIDString()+" ("+source.name+") from "+source.parent.toUUIDString()+" to Trash "+trash.toUUIDString();
		if (!execute) { return "Preview: move "+selection+"; no move sent"; }

		MoveInventoryItem packet=new MoveInventoryItem(bot);
		packet.bagentdata.vstamp.value=1;
		var data=new MoveInventoryItem_bInventoryData();
		data.vitemid=id; data.vfolderid=trash; packet.binventorydata=List.of(data); // Empty NewName preserves the name.
		try {
			guardedSend(connection,packet,check,check);
			long deadline=System.nanoTime()+handoffTimeoutMillis*1_000_000;
			do {
				connected(connection);
				Inventory.InventoryItem found=inventory.refreshInventoryItem(id);
				connected(connection);
				if (System.nanoTime()>=deadline) { break; }
				found.requireTrashEligible();
				if (found.type!=source.type||found.invtype!=source.invtype) { throw new IOException("Item type changed"); }
				if (trash.equals(found.parent)) { return "Confirmed: moved "+selection; }
				if (!source.parent.equals(found.parent)) { throw new IOException("Item is in an unexpected folder"); }
				long remaining=deadline-System.nanoTime();
				if (remaining>0) { sleep(Math.min(250,(remaining+999_999)/1_000_000)); }
			} while (System.nanoTime()<deadline);
			throw new IOException("Timed out waiting for Trash parent readback");
		} catch (IOException|RuntimeException failure) {
			throw new IOException("Move to Trash unverified for "+selection+"; inspect inventoryInspect before repeating. "+failure.getMessage(),failure);
		}
	}
	private Set<String> rezMembers(Connection connection,ObjectData root,Set<Integer> oldLocals,Set<String> oldUUIDs) {
		Set<String> result=new TreeSet<>(); result.add(root.fullid.toUUIDString());
		for (int local:connection.region().getObjects()) {
			ObjectData child=connection.region().getObject(local); var state=child.primState;
			if (state!=null&&state.parentId()==root.id.value&&state.pcode()==9) {
				if (child.fullid==null||oldLocals.contains(local)||oldUUIDs.contains(child.fullid.toUUIDString())) {
					throw new IllegalStateException("Linkset contains an existing/unknown prim; no cleanup performed");
				}
				result.add(child.fullid.toUUIDString());
			}
		}
		return result;
	}
	public synchronized String rezInventory(String item,Layout.Vec position,int expectedLinks,boolean execute,boolean confirmRez) throws IOException {
		return rezInventory(item,position,expectedLinks,null,execute,confirmRez);
	}
	public synchronized String rezInventory(String item,Layout.Vec position,int expectedLinks,String surface,boolean execute,boolean confirmRez) throws IOException {
		if (expectedLinks<1||expectedLinks>256) { throw new IllegalArgumentException("Specify expectedLinks 1..256 from a verified source linkset"); }
		Connection connection=connection(); TaskInventory.Item source=inventoryObject(item);
		InventoryRez.copyableObject(source,connection.agent());
		List<ObjectData> attachments=attachmentRoots(connection);
		if (!attachments.isEmpty()) { refresh(connection.region(),attachments); }
		Map<String,Integer> before=attachmentMap(connection); requireUnworn(connection,source.id());
		List<ObjectData> chain=rezAvatarChain(connection);
		List<PrimTracking.State> poses=chain.stream().map(p->p.primState).toList();
		Layout.Vec avatar=InventoryRez.worldPosition(poses);
		List<ObjectData> surfaceChain=surface==null?List.of():
			rezGeometryChain(connection,resolve(connection.region(),InventoryHandoff.id(surface)));
		List<PrimTracking.State> surfacePoses=surfaceChain.stream().map(p->p.primState).toList();
		InventoryRez.Ray ray=surface==null?InventoryRez.ray(avatar,position):
			InventoryRez.surfaceRay(avatar,position,surfacePoses,surfaceChain.get(0).noExtraParams);
		String group=rezGroup(connection);
		RezObject packet=InventoryRez.packet(connection.identity(),source,group,ray);
		if (!execute) { return "Preview: copy-only inventory rez item "+source.id()+", expectedLinks "+expectedLinks+
			", activeGroup "+group+", "+(surface==null?"ground":"verified box surface")+" ray "+Layout.JSON.toJson(ray)+
			"; preserves attachments, no RezObject sent. Existing object scripts may run on rez"; }
		require(confirmRez,"confirmRez");
		if (!source.equals(inventoryObject(source.id()))) { throw new IllegalStateException("Inventory metadata changed during preflight; no rez sent"); }
		Set<Integer> oldLocals=Set.copyOf(connection.region().getObjects());
		Set<String> oldUUIDs=new HashSet<>();
		for (int local:oldLocals) {
			ObjectData object=connection.region().getObject(local);
			if (object.fullid!=null) { oldUUIDs.add(object.fullid.toUUIDString()); }
		}
		Map<String,Integer> observed=new LinkedHashMap<>();
		boolean[] attempted={false};
		try {
			guardedSend(connection,packet,()->{
				connected(connection); requireUnworn(connection,source.id());
				if (!attachmentMap(connection).equals(before)) { throw new IllegalStateException("Attachments changed before send; no rez sent"); }
				for (int i=0;i<chain.size();i++) {
					ObjectData node=chain.get(i);
					if (node.primState==null||node.fullid==null||!node.primState.uuid().equals(poses.get(i).uuid())||
					    !node.fullid.toUUIDString().equals(poses.get(i).uuid())||connection.region().getObject(node.fullid)!=node) {
						throw new IllegalStateException("Avatar/seat geometry changed before send; no rez sent");
					}
				}
				if (InventoryRez.distance(avatar,InventoryRez.worldPosition(chain.stream().map(p->p.primState).toList()))>.5) {
					throw new IllegalStateException("Avatar moved during preflight; no rez sent");
				}
				if (surface!=null) {
					for (int i=0;i<surfaceChain.size();i++) {
						ObjectData node=surfaceChain.get(i); var old=surfacePoses.get(i); var now=node.primState;
						if (now==null||node.fullid==null||!old.uuid().equals(node.fullid.toUUIDString())||
						    connection.region().getObject(node.fullid)!=node||!old.uuid().equals(now.uuid())||old.localId()!=now.localId()||
						    old.parentId()!=now.parentId()||!old.position().equals(now.position())||!old.rotation().equals(now.rotation())||
						    !old.scale().equals(now.scale())||!old.shape().equals(now.shape())) {
							throw new IllegalStateException("Surface/parent identity or geometry changed before send; no rez sent");
						}
					}
					if (!ray.equals(InventoryRez.surfaceRay(avatar,position,surfaceChain.stream().map(p->p.primState).toList(),
						surfaceChain.get(0).noExtraParams))) {
						throw new IllegalStateException("Surface contact changed before send; no rez sent");
					}
				}
				attempted[0]=true;
			});
			long deadline=System.nanoTime()+handoffTimeoutMillis*1_000_000;
			ObjectData verified=null; Set<String> stable=Set.of(); long quiet=System.nanoTime();
			while (true) {
				connected(connection);
				if (!attachmentMap(connection).equals(before)) { throw new IllegalStateException("Attachments changed during rez readback"); }
				observeRezRoots(connection,oldLocals,oldUUIDs,ray,observed);
				if (verified==null&&observed.size()==1) {
					var entry=observed.entrySet().iterator().next();
					verified=connection.region().getObject(entry.getValue());
					refresh(connection.region(),List.of(verified)); connected(connection);
				}
				if (verified!=null) {
					String uuid=observed.keySet().iterator().next();
					verifyRezRoot(connection,verified,uuid,source.name(),ray);
					Set<String> members=rezMembers(connection,verified,oldLocals,oldUUIDs);
					if (!members.equals(stable)) { stable=members; quiet=System.nanoTime(); }
					if (stable.size()>expectedLinks) { throw new IllegalStateException("Observed "+stable.size()+" links, expected "+expectedLinks); }
					if (stable.size()==expectedLinks&&System.nanoTime()-quiet>=750_000_000L) {
						if (!source.equals(inventoryObject(source.id()))) { throw new IllegalStateException("Source inventory changed after rez"); }
						connected(connection);
						observeRezRoots(connection,oldLocals,oldUUIDs,ray,observed);
						verifyRezRoot(connection,verified,uuid,source.name(),ray);
						if (!attachmentMap(connection).equals(before)||!rezMembers(connection,verified,oldLocals,oldUUIDs).equals(stable)) {
							throw new IllegalStateException("Attachments/linkset changed during final inventory read");
						}
						var state=verified.primState; var properties=verified.fullProperties;
						return "Inventory rez verified: source item "+source.id()+", NEW root "+state.uuid()+
							", local "+Integer.toUnsignedString(state.localId())+", owner "+properties.owner()+
							", ownerMask "+Integer.toUnsignedLong(properties.ownerMask())+", parentId 0, attachmentState 0, links "+stable.size()+
							"; copied source retained, previous attachments preserved; scripts were not installed/changed";
					}
				}
				if (System.nanoTime()>=deadline) { throw new IllegalStateException("Rez readback timed out; observed links "+stable.size()+", expected "+expectedLinks); }
				sleep(25);
			}
		} catch (IOException|RuntimeException e) {
			throw new IOException("Inventory rez "+(attempted[0]?"submitted or attempted":"not submitted")+" for source item "+source.id()+", ray "+Layout.JSON.toJson(ray)+
				"; observed NEW roots (UUID:local)="+Layout.JSON.toJson(observed)+
				(attempted[0]?". A copy may exist; do not retry blindly. ":". No RezObject submitted. ")+
				"No automatic detach, delete, move, upload or script edit. "+e.getMessage(),e);
		}
	}
	private void observeRezRoots(Connection connection,Set<Integer> oldLocals,Set<String> oldUUIDs,InventoryRez.Ray ray,Map<String,Integer> observed) {
		for (int local:connection.region().getObjects()) {
			ObjectData object=connection.region().getObject(local); var state=object.primState;
			if (!oldLocals.contains(local)&&state!=null&&state.pcode()==9&&state.parentId()==0&&state.attachmentState()==0&&
			    (state.flags()&2)!=0&&!oldUUIDs.contains(state.uuid())&&InventoryRez.distance(state.position(),ray.contact())<=5) {
				observed.put(state.uuid(),local);
			}
		}
		if (observed.size()>1) { throw new IllegalStateException("Ambiguous newly selected roots near the rez ray"); }
	}
	private void verifyRezRoot(Connection connection,ObjectData root,String uuid,String name,InventoryRez.Ray ray) {
		var state=root.primState; var properties=root.fullProperties;
		if (state==null||properties==null||root.fullid==null||!uuid.equals(state.uuid())||
		    !uuid.equals(root.fullid.toUUIDString())||connection.region().getObject(root.fullid)!=root||
		    state.localId()!=root.id.value||state.parentId()!=0||state.pcode()!=9||state.attachmentState()!=0||
		    !properties.owner().equalsIgnoreCase(connection.agent())||(properties.ownerMask()&0x4000)==0||
		    !properties.name().equals(name)||InventoryRez.distance(state.position(),ray.contact())>5) {
			throw new IllegalStateException("New root identity, standalone geometry, source name, owner or Modify did not verify");
		}
	}
	public synchronized String attachInventory(String item,int point,boolean execute,boolean confirmAttach,boolean allowNoCopy) throws IOException {
		Connection connection=connection();
		TaskInventory.Item object=inventoryObject(item);
		InventoryHandoff.attach(connection.identity(),object,point); // Validate the exact requested wire point.
		List<ObjectData> roots=attachmentRoots(connection);
		if (!roots.isEmpty()) { refresh(connection.region(),roots); }
		Map<String,Integer> before=attachmentMap(connection);
		if (before.containsValue(point)) { throw new IllegalArgumentException("Attachment point "+point+" is occupied: "+Layout.JSON.toJson(before)+
			"; verify a working copy first, then use a separately confirmed primDetach. No replacement was sent"); }
		if (roots.stream().anyMatch(r->object.id().equalsIgnoreCase(r.attachmentItemId))) { throw new IllegalArgumentException("Selected inventory item is already worn"); }
		if (!execute) { return "Preview: attach owned editable item "+object.id()+" at vacant point "+point+"; preserve "+Layout.JSON.toJson(before); }
		require(confirmAttach,"confirmAttach");
		if ((object.ownerMask()&object.baseMask()&0x8000)==0) { require(allowNoCopy,"allowNoCopy"); }
		connected(connection);
		boolean submitted=false;
		try {
			submitted=true;
			guardedSend(connection,InventoryHandoff.attach(connection.identity(),object,point),()->{
				connected(connection); preserveAttachments(connection,before,null);
				if (attachmentMap(connection).containsValue(point)||attachmentRoots(connection).stream().anyMatch(r->object.id().equalsIgnoreCase(r.attachmentItemId))) {
					throw new IllegalStateException("Point/item became occupied before send; no attachment sent");
				}
			});
			long deadline=System.nanoTime()+handoffTimeoutMillis*1_000_000;
			while (true) {
				connected(connection); preserveAttachments(connection,before,null);
				List<ObjectData> matches=attachmentRoots(connection).stream().filter(r->object.id().equalsIgnoreCase(r.attachmentItemId)&&
					r.primState!=null&&attachmentPoint(r.primState.attachmentState())==point&&!before.containsKey(r.fullid.toUUIDString())).toList();
				if (matches.size()>1) { throw new IllegalStateException("Ambiguous attachment result for inventory item "+object.id()); }
				if (matches.size()==1) {
					ObjectData root=matches.get(0); String uuid=root.fullid.toUUIDString();
					refresh(connection.region(),List.of(root)); connected(connection);
					if (root.primState.parentId()!=wearer(connection).id.value||attachmentPoint(root.primState.attachmentState())!=point||
					    !object.id().equalsIgnoreCase(root.attachmentItemId)||!root.fullProperties.owner().equalsIgnoreCase(connection.agent())||
					    (root.fullProperties.ownerMask()&0x4000)==0) { throw new IllegalStateException("Attached copy identity/ownership/permissions did not verify"); }
					preserveAttachments(connection,before,null);
					if (attachmentRoots(connection).stream().filter(r->r.primState!=null&&attachmentPoint(r.primState.attachmentState())==point).count()!=1) {
						throw new IllegalStateException("Requested point became occupied during attachment; no attachment was automatically removed");
					}
					return "Attachment verified: inventory item "+object.id()+", root "+uuid+", point "+point+
						"; previous attachments preserved. Recovery inventory item="+object.id();
				}
				if (System.nanoTime()>=deadline) { throw new IllegalStateException("AttachItemID/point result unavailable; observed "+Layout.JSON.toJson(attachmentMap(connection))); }
				sleep(50);
			}
		} catch (RuntimeException e) {
			throw new IllegalStateException("Attach "+(submitted?"submitted or attempted":"not submitted")+" for item "+object.id()+" point "+point+
				". No automatic detach/retry. Inspect hudDiscover/primRead and inventoryItem; preserved-before="+Layout.JSON.toJson(before)+". "+e.getMessage(),e);
		}
	}
	public synchronized String detachAttachment(String selector,String replacement,boolean execute,boolean confirmDetach,boolean confirmForeignDetach) throws IOException {
		Connection connection=connection();
		TaskInventory.Item copy=inventoryObject(replacement);
		ObjectData target=resolve(connection.region(),selector);
		refresh(connection.region(),List.of(target));
		if (target.primState.parentId()!=wearer(connection).id.value) { throw new IllegalArgumentException("Detach only a specifically selected root worn by the bot"); }
		String uuid=target.fullid.toUUIDString(),originalItem=target.attachmentItemId;
		boolean inventoryBacked=originalItem!=null&&!originalItem.equalsIgnoreCase(uuid);
		int local=target.id.value;
		String owner=target.fullProperties.owner();
		int point=attachmentPoint(target.primState.attachmentState());
		if (point<31||point>38) { throw new IllegalArgumentException("This interface detaches only specifically selected HUD roots at points 31..38"); }
		boolean foreign=!target.fullProperties.owner().equalsIgnoreCase(connection.agent());
		String recovery="replacement item="+copy.id()+", previous root="+uuid+", point="+point+", original inventory item="+(inventoryBacked?originalItem:"none")+
			(inventoryBacked?"":"; temporary/unmapped attachment; not returned to inventory")+
			(foreign?"; foreign/temporary attachment may disappear without a bot inventory copy; owner must reissue it":"; no automatic reattach");
		if (!execute) { return "Preview: detach "+uuid+" ("+target.fullProperties.name()+"); "+recovery; }
		require(confirmDetach,"confirmDetach");
		if (foreign) { require(confirmForeignDetach,"confirmForeignDetach"); }
		Map<String,Integer> before=attachmentMap(connection);
		connected(connection);
		try {
			guardedSend(connection,InventoryHandoff.detach(connection.identity(),local),()->{
				connected(connection);
				if (connection.region().getObject(new LLUUID(uuid))!=target||target.id.value!=local||
				    !target.fullid.toUUIDString().equals(uuid)||target.primState==null||
				    target.primState.parentId()!=wearer(connection).id.value||
				    attachmentPoint(target.primState.attachmentState())!=point||!target.fullProperties.owner().equals(owner)) {
					throw new IllegalStateException("Selected worn attachment changed before send; no detach sent");
				}
				preserveAttachments(connection,before,null);
			});
			long deadline=System.nanoTime()+handoffTimeoutMillis*1_000_000;
			while (true) {
				connected(connection); preserveAttachments(connection,before,uuid);
				ObjectData current=connection.region().getObject(new LLUUID(uuid));
				if (current==null||current.primState!=null&&current.primState.parentId()!=wearer(connection).id.value) { break; }
				if (System.nanoTime()>=deadline) { throw new IllegalStateException("Detach not observed; target may still be worn"); }
				sleep(50);
			}
			if (!foreign&&inventoryBacked) {
				inventory().refreshPrimItem(new LLUUID(originalItem)); connected(connection);
			}
			return "Detachment verified; no new item attached. "+recovery;
		} catch (IOException|RuntimeException e) {
			throw new IOException("Detach submitted or attempted; no attach/retry/rollback was sent. "+recovery+". "+e.getMessage(),e);
		}
	}
	@CmdHelp(description="List received inventory offers; never auto-accept")
	public String inventoryOffersCommand(CommandEvent event) { return Layout.JSON.toJson(pendingInventoryOffers()); }
	@CmdHelp(description="Preview or explicitly accept one selected agent object offer; verify delivery, never attach")
	public String inventoryAcceptCommand(CommandEvent event,@Param(name="offer",description="Offer transaction UUID") String offer,
		@Param(name="item",description="Exact offered item UUID") String item,@Param(name="folder",description="Owned Objects/custom folder UUID; default Objects") String folder,
		@Param(name="execute",description="Explicit true; default preview") String execute,
		@Param(name="confirmAccept",description="Explicit acceptance confirmation") String confirm) throws IOException {
		return acceptInventory(offer,item,folder,flag(execute),flag(confirm));
	}
	@CmdHelp(description="Preview or confirm moving one exact owned inventory item to Trash (never permanent)")
	public String inventoryDeleteCommand(CommandEvent event,@Param(name="item",description="Exact bot-owned inventory item UUID") String item,
		@Param(name="execute",description="Explicit true; default preview") String execute,
		@Param(name="confirmDelete",description="Explicit true to move the item to Trash") String confirm) throws IOException {
		return deleteInventory(item,flag(execute),flag(confirm));
	}
	@CmdHelp(description="Refresh and inspect one owned editable inventory object")
	public String inventoryItemCommand(CommandEvent event,@Param(name="item",description="Inventory item UUID") String item) throws IOException {
		return Layout.JSON.toJson(inventoryObject(item));
	}
	@CmdHelp(description="Fresh same-agent item metadata only; no Modify/Copy requirement, asset/source fetch, or mutation")
	public String inventoryInspectCommand(CommandEvent event,@Param(name="item",description="Exact agent inventory item UUID; links are not followed") String item) throws IOException {
		TaskInventory.Item data=inspectInventory(item); Map<String,Object> result=new LinkedHashMap<>();
		result.put("item",data.id()); result.put("folder",data.parent()); result.put("asset",data.asset());
		result.put("type",data.type()); result.put("inventoryType",data.inventoryType());
		result.put("name",data.name()); result.put("description",data.description());
		result.put("baseMask",Integer.toUnsignedLong(data.baseMask())); result.put("ownerMask",Integer.toUnsignedLong(data.ownerMask()));
		result.put("nextOwnerMask",Integer.toUnsignedLong(data.nextOwnerMask())); result.put("everyoneMask",Integer.toUnsignedLong(data.everyoneMask()));
		result.put("groupMask",Integer.toUnsignedLong(data.groupMask())); result.put("flags",Integer.toUnsignedLong(data.flags()));
		result.put("creationDate",data.creationDate()); result.put("creator",data.creator()); result.put("owner",data.owner());
		result.put("group",data.group()); result.put("groupOwned",data.groupOwned()); result.put("saleType",data.saleType()); result.put("salePrice",data.salePrice());
		return Layout.JSON.toJson(result);
	}
	@CmdHelp(description="Opt-in fresh inventory-object recipient permission gate; preview by default, no permission changes or content fetches")
	public String inventorySendCheckedCommand(CommandEvent event,
		@Param(name="item",description="Exact owned agent inventory object UUID, not a link or prim UUID") String item,
		@Param(name="target",description="Explicit other recipient avatar UUID") String target,
		@Param(name="permissions",description="Required recipient bits: comma-separated modify,copy,transfer") String permissions,
		@Param(name="execute",description="Explicit true to submit offer; default read-only preview") String execute,
		@Param(name="confirmSend",description="Explicit true checked offer confirmation") String confirm) throws IOException {
		return sendInventoryChecked(item,target,InventoryHandoff.recipientBits(permissions),flag(execute),flag(confirm));
	}
	@CmdHelp(description="Preview or confirm one copy-only rez from unworn agent inventory; no automatic retry")
	public String inventoryRezCommand(CommandEvent event,
		@Param(name="item",description="Unworn bot-owned Copy+Modify object inventory UUID") String item,
		@Param(name="expectedLinks",description="Required expected prim count 1..256, e.g. 78 for the measured HUD") String count,
		@Param(name="surface",description="Optional exact existing box-platform prim UUID; never an attachment") String surface,
		@Param(name="x",description="Optional region contact X on surface, otherwise ground-ray end X; supply all x/y/z or omit all") String x,
		@Param(name="y",description="Optional region contact/ground-ray end Y") String y,
		@Param(name="z",description="Optional region surface-top/ground-ray end Z, not root center") String z,
		@Param(name="execute",description="Explicit true; default preview") String execute,
		@Param(name="confirmRez",description="Explicit true rez confirmation") String confirm) throws IOException {
		if (count==null) { throw new IllegalArgumentException("expectedLinks is required; inventory metadata does not contain link count"); }
		if ((x!=null||y!=null||z!=null)&&(x==null||y==null||z==null)) { throw new IllegalArgumentException("Supply all x/y/z or omit all"); }
		Layout.Vec position=x==null?null:new Layout.Vec(Double.parseDouble(x),Double.parseDouble(y),Double.parseDouble(z));
		return rezInventory(item,position,Integer.parseInt(count),surface,flag(execute),flag(confirm));
	}
	@CmdHelp(description="Attach a delivered owned editable object to a vacant HUD point; never replace")
	public String primAttachCommand(CommandEvent event,@Param(name="item",description="Inventory item UUID") String item,
		@Param(name="point",description="Explicit HUD point 31..38") String point,@Param(name="execute",description="Explicit true; default preview") String execute,
		@Param(name="confirmAttach",description="Explicit attachment confirmation") String confirm,
		@Param(name="allowNoCopy",description="Explicit confirmation for a no-copy item") String noCopy) throws IOException {
		return attachInventory(item,Integer.parseInt(point),flag(execute),flag(confirm),flag(noCopy));
	}
	@CmdHelp(description="Detach one selected worn root after verifying an editable inventory replacement; never attach automatically")
	public String primDetachCommand(CommandEvent event,@Param(name="target",description="Exact UUID/local:id/name: selector of worn root") String target,
		@Param(name="replacement",description="Owned editable inventory copy UUID, verified before detaching") String replacement,
		@Param(name="execute",description="Explicit true; default preview") String execute,@Param(name="confirmDetach",description="Explicit detach confirmation") String confirm,
		@Param(name="confirmForeignDetach",description="Additional confirmation: foreign/temp HUD may not return to bot inventory") String foreign) throws IOException {
		return detachAttachment(target,replacement,flag(execute),flag(confirm),flag(foreign));
	}
	private static int attachmentPoint(int state) { return ((state&0xf0)>>4)|((state&15)<<4); }
	public void chatFromSimulatorUDPImmediate(UDPEvent event) {
		ChatFromSimulator data=(ChatFromSimulator)event.body();
		String message=PrimTracking.string(data.bchatdata.vmessage.value);
		helperChat(event.region(),data.bchatdata.vsourceid.toUUIDString(),message,data.bchatdata.vchattype.value&255,false);
	}
	public void chatFromSimulatorXMLImmediate(XMLEvent event) throws IOException {
		if (!(event.body() instanceof LLSDMap body)||!(body.get("ChatData") instanceof LLSDArray blocks)||
		    blocks.get().size()!=1||!(blocks.get().get(0) instanceof LLSDMap chat)||
		    !(chat.get("Message") instanceof LLSDString message)||!(chat.get("ChatType") instanceof LLSDInteger type)||
		    type.get()<0||type.get()>255) {
			throw new IOException("Invalid EventQueue ChatFromSimulator ChatData/Message/ChatType");
		}
		helperChat(event.region(),Inventory.primUUID(chat,"SourceID"),message.toString(),type.get(),true);
	}
	private void helperChat(Regional region,String source,String message,int type,boolean xml) {
		observePrimChat(region,source,message,type);
		if (message.startsWith("JSLBIND|")) {
			for (BindingRequest pending:bindingRequests.values()) {
				pending.probe().receive(source,message,pending.region()==region,type);
			}
			return;
		}
		if (message.startsWith("JSLPRIMDIAG|")) {
			ListenerWindow window=listenerWindow(Layout.uuid(source));
			if (window!=null) { window.trace().receiveListenerSummary(source,message,window.connection().region()==region,type); }
		}
		if (message.startsWith("JSLPRIMWRITE|")) {
			String[] fields=message.split("\\|",3);
			TextReply pending=fields.length==3?textReplies.get(fields[1]):null;
			if (pending!=null&&pending.region==region&&pending.root.equalsIgnoreCase(source)) {
				pending.result=fields[2];
			}
			return;
		}
		for (CaptureRequest pending: captures.values()) {
			pending.capture.receiveChat(source,message,pending.region==region,xml,type);
		}
	}
	private record PrimChat(ObjectData object,String source,int type,String text,boolean truncated,long time) {}
	private final Deque<PrimChat> recentPrimChat=new ArrayDeque<>();
	private final Object primChatLock=new Object();
	private Connection primChatConnection;
	protected long primChatNow() { return System.nanoTime(); }
	private void resetPrimChatConnection() {
		if (bot.quitting()||bot.getRegional()==null||bot.getSession()==null||bot.getUUID()==null) {
			recentPrimChat.clear(); primChatConnection=null; return;
		}
		Connection current=new Connection(bot.getRegional(),bot.getUUID().toUUIDString(),bot.getSession().toUUIDString());
		if (!current.equals(primChatConnection)) { recentPrimChat.clear(); primChatConnection=current; }
		long now=primChatNow();
		recentPrimChat.removeIf(entry->now-entry.time()>60_000_000_000L);
	}
	private void observePrimChat(Regional region,String source,String message,int type) {
		synchronized(primChatLock) {
			resetPrimChatConnection();
			if (primChatConnection==null||region!=primChatConnection.region()||(type!=8&&type!=6)) { return; }
			ObjectData object=region.getObject(new LLUUID(source));
			if (object==null||object.fullProperties==null||
			    !object.fullProperties.owner().equalsIgnoreCase(primChatConnection.agent())) { return; }
			boolean truncated=message.length()>512;
			recentPrimChat.addLast(new PrimChat(object,source,type,truncated?message.substring(0,512):message,truncated,primChatNow()));
			while (recentPrimChat.size()>64) { recentPrimChat.removeFirst(); }
		}
	}
	@CmdHelp(description="Local-console-only bounded recent OwnerSay/debug for an exact owned prim and explicit prefix")
	public String primChatReadCommand(CommandEvent event,
		@Param(name="target",description="Exact currently bot-owned prim UUID") String target,
		@Param(name="prefix",description="Nonblank exact prefix, at most 64 characters") String prefix) {
		if (!event.localConsole()) { throw new IllegalArgumentException("primChatRead requires the local console"); }
		if (prefix==null||prefix.isBlank()||prefix.length()>64||prefix.indexOf('\0')>=0) {
			throw new IllegalArgumentException("Explicit nonblank prefix of at most 64 characters required");
		}
		Connection connection=connection();
		String uuid=Reindex.id(target); ObjectData object=resolve(connection.region(),uuid);
		refreshForRead(connection,object); connected(connection);
		if (object.fullProperties==null||!object.fullProperties.owner().equalsIgnoreCase(connection.agent())) {
			throw new IllegalArgumentException("primChatRead requires an exact bot-owned prim");
		}
		synchronized(primChatLock) {
			resetPrimChatConnection(); connected(connection);
			List<Map<String,Object>> messages=new ArrayList<>();
			for (PrimChat entry:recentPrimChat) {
				if (entry.object()==object&&entry.source().equalsIgnoreCase(uuid)&&entry.text().startsWith(prefix)) {
					messages.add(Map.of("type",entry.type()==8?"OwnerSay":"debug","text",entry.text(),
						"truncated",entry.truncated(),"ageMillis",(primChatNow()-entry.time())/1_000_000));
				}
			}
			if (messages.size()>8) { messages=new ArrayList<>(messages.subList(messages.size()-8,messages.size())); }
			return Layout.JSON.toJson(Map.of("target",uuid,"messages",messages,"maxAgeSeconds",60,"maxCount",8,
				"observation","recent-buffer-only-not-complete-history"));
		}
	}
	public List<TaskInventory.Item> taskList(String selector) {
		safeWaitThread();
		Connection connection=connection(); Regional region=connection.region(); ObjectData object=resolve(region,selector);
		refreshForRead(connection,object);
		connected(connection);
		requireAttachmentOwner(region,object);
		if (!object.fullProperties.owner().equalsIgnoreCase(bot.getUUID().toUUIDString())&&(object.primState.flags()&4)==0) {
			throw new IllegalArgumentException("Task inventory owner/Modify permission is missing or unknown");
		}
		ReadOperation operation=readOperation.get();
		InventoryRead cached=operation==null?null:operation.inventories.get(Reindex.id(object.fullid.toUUIDString()));
		if (operation!=null&&operation.batch!=null&&!operation.forceInventory&&cached!=null&&
		    !object.fullid.toUUIDString().equalsIgnoreCase(operation.mutableInventoryRoot)) {
			if (taskRequests.containsKey(object.fullid.toUUIDString())) { throw new IllegalStateException("Task inventory request already active"); }
			cached.prim().check(connection);
			Short serial=object.fullProperties.inventorySerial();
			if (serial!=null&&serial==cached.serial()) { return cached.items(); }
		}
		String uuid=object.fullid.toUUIDString(); TaskRequest pending=new TaskRequest(connection,object);
		if (taskRequests.size()>=32||taskRequests.putIfAbsent(uuid,pending)!=null) {
			throw new IllegalStateException("Task inventory request already active or limit reached");
		}
		try {
			requestTaskHeader(pending);
			requireTaskCurrent(pending);
			if (pending.filename.isEmpty()) { return rememberInventory(pending,List.of()); }
			long id=ThreadLocalRandom.current().nextLong();
			TaskInventory.Transfer transfer=new TaskInventory.Transfer(); Download download=new Download(region,transfer);
			if (downloads.putIfAbsent(id,download)!=null) { throw new IllegalStateException("Xfer ID collision; retry the read"); }
			try {
				RequestXfer xfer=new RequestXfer(); xfer.bxferid.vid.value=id;
				xfer.bxferid.vfilename=PrimPackets.text(pending.filename); xfer.bxferid.vfilepath=new U8(4);
				xfer.bxferid.vdeleteoncompletion=PrimPackets.bool(true); xfer.bxferid.vusebigpackets=PrimPackets.bool(false);
				xfer.bxferid.vvfiletype.value=-1;
				requireTaskCurrent(pending);
				countMigration("taskInventoryTransfers"); send(region,xfer);
				byte[] data=transfer.await(30000);
				requireTaskCurrent(pending);
				List<TaskInventory.Item> items=TaskInventory.parse(PrimTracking.string(data));
				requireTaskCurrent(pending);
				return rememberInventory(pending,items);
			} finally { downloads.remove(id,download); }
		} finally { taskRequests.remove(uuid,pending); }
	}
	private static final int TASK_HEADER_RETRIES=2;
	private void requireTaskCurrent(TaskRequest pending) {
		connected(pending.connection);
		if (!pending.sameIdentity()) { throw new IllegalStateException("Task inventory target identity changed: "+pending.target()); }
		if (pending.invalid) { throw new IllegalStateException("Invalid task inventory header: "+pending.target()); }
		if (pending.ambiguous) { throw new IllegalStateException("Conflicting task inventory headers: "+pending.target()); }
	}
	private void requestTaskHeader(TaskRequest pending) {
		long deadline=System.nanoTime()+(refreshTimeoutMillis+spacingMillis*(TASK_HEADER_RETRIES+2))*1_000_000;
		int sent=0;
		for (int round=0;round<=TASK_HEADER_RETRIES;round++) {
			requireTaskCurrent(pending);
			if (pending.received) { return; }
			if (System.nanoTime()>=deadline) { break; }
			synchronized(sendLock) {
				long left=nextSend-System.nanoTime();
				if (left>0) { sleep(Math.max(1,(left+999999)/1_000_000)); }
				requireTaskCurrent(pending);
				if (pending.received) { return; }
				if (System.nanoTime()>=deadline) { break; }
				RequestTaskInventory request=new RequestTaskInventory();
				request.bagentdata.vagentid=new LLUUID(pending.connection.agent());
				request.bagentdata.vsessionid=new LLUUID(pending.connection.session());
				request.binventorydata.vlocalid=new U32(pending.local);
				pending.requested=true;
				countMigration("taskInventoryHeaders"); send(pending.connection.region(),request); sent++;
			}
			long waitMillis=refreshTimeoutMillis/(TASK_HEADER_RETRIES+1)+
				(round==TASK_HEADER_RETRIES?refreshTimeoutMillis%(TASK_HEADER_RETRIES+1):0);
			long roundDeadline=Math.min(deadline,System.nanoTime()+waitMillis*1_000_000);
			while (!pending.received&&System.nanoTime()<roundDeadline) {
				requireTaskCurrent(pending);
				long remaining=(roundDeadline-System.nanoTime())/1_000_000;
				sleep(Math.max(1,Math.min(25,remaining)));
			}
		}
		requireTaskCurrent(pending);
		if (!pending.received) {
			throw new IllegalStateException("Task inventory reply timed out: "+pending.target()+"; retries: "+Math.max(0,sent-1));
		}
	}
	public void replyTaskInventoryUDPImmediate(UDPEvent event) {
		ReplyTaskInventory_bInventoryData data=((ReplyTaskInventory)event.body()).binventorydata;
		if (data.vtaskid==null) { return; }
		TaskRequest request=taskRequests.get(data.vtaskid.toUUIDString());
		if (request!=null&&request.requested&&request.connection.region()==event.region()&&bot.getRegional()==event.region()&&
		    bot.getSession()!=null&&request.connection.session().equalsIgnoreCase(bot.getSession().toUUIDString())&&
		    bot.getUUID()!=null&&request.connection.agent().equalsIgnoreCase(bot.getUUID().toUUIDString())&&request.sameIdentity()) {
			if (data.vfilename==null||data.vfilename.value==null||data.vserial==null) { request.invalid=true; return; }
			request.receive(PrimTracking.string(data.vfilename.value),data.vserial.value);
		}
	}
	public void sendXferPacketUDPImmediate(UDPEvent event) {
		SendXferPacket packet=(SendXferPacket)event.body(); Download download=downloads.get(packet.bxferid.vid.value);
		if (download==null||download.region!=event.region()) { return; }
		download.transfer.accept(packet.bxferid.vpacket.value,packet.bdatapacket.vdata.value);
		ConfirmXferPacket confirm=new ConfirmXferPacket(); confirm.bxferid.vid=packet.bxferid.vid;
		confirm.bxferid.vpacket=new U32(packet.bxferid.vpacket.value&0x7fffffff);
		event.region().circuit().send(confirm,true);
	}
	public void abortXferUDPImmediate(UDPEvent event) {
		AbortXfer packet=(AbortXfer)event.body(); Download download=downloads.get(packet.bxferid.vid.value);
		if (download!=null&&download.region==event.region()) { download.transfer.abort("Simulator rejected inventory Xfer "+packet.bxferid.vresult.value); }
	}
	public boolean scriptRunning(String selector,String item) {
		safeWaitThread();
		InventoryHandoff.id(item); Connection connection=connection();
		Regional region=connection.region(); ObjectData object=resolve(region,selector);
		refreshForRead(connection,object); requireAttachmentOwner(region,object);
		String key=object.fullid.toUUIDString()+":"+new LLUUID(item).toUUIDString(); ScriptReply pending=new ScriptReply(connection,object);
		if (scriptReplies.putIfAbsent(key,pending)!=null) { throw new IllegalStateException("Script query already active"); }
		try {
			GetScriptRunning request=new GetScriptRunning(); request.bscript.vobjectid=object.fullid; request.bscript.vitemid=new LLUUID(item);
			guardedSend(connection,request,()->{ connected(connection); pending.prim.check(connection); });
			await(()->{ connected(connection); pending.check(connection); return pending.running!=null; },refreshTimeoutMillis,
				"Script state unavailable for root="+object.fullid.toUUIDString()+", item="+item+
				"; no matching UDP/EventQueue ScriptRunningReply; running state is unknown, not assumed stopped");
			connected(connection); pending.check(connection);
			return pending.running;
		} finally { scriptReplies.remove(key,pending); }
	}
	private static final int SCRIPT_QUERY_WINDOW=8;
	protected final void scriptQuerySent(GetScriptRunning request) {
		ScriptReply pending=scriptReplies.get(request.bscript.vobjectid.toUUIDString()+":"+request.bscript.vitemid.toUUIDString());
		if (pending==null) { throw new IllegalStateException("Script query is no longer active"); }
		countMigration("scriptStateRequests");
		pending.requestedAt=System.nanoTime();
		pending.requested=true;
	}
	private void checkScriptWindow(Connection connection,List<Map.Entry<String,ScriptReply>> window) {
		connected(connection);
		long now=System.nanoTime();
		for (var query:window) {
			ScriptReply pending=query.getValue(); pending.check(connection);
			if (pending.requested) {
				long deadline=pending.requestedAt+refreshTimeoutMillis*1_000_000;
				if (pending.running==null?now>=deadline:pending.receivedAt>deadline) {
					throw new IllegalStateException("Script state unavailable or late; running state is unknown, not assumed stopped");
				}
			}
		}
	}
	protected Map<String,Boolean> scriptRunningBatch(Map<String,TaskInventory.Item> scripts) {
		safeWaitThread();
		Connection connection=connection();
		Map<String,ScriptReply> targets=new LinkedHashMap<>();
		for (var entry:scripts.entrySet()) {
			String[] ids=entry.getKey().split(":",-1);
			if (ids.length!=2||!ids[1].equalsIgnoreCase(entry.getValue().id())) {
				throw new IllegalArgumentException("Invalid script scope identity");
			}
			ObjectData object=resolve(connection.region(),ids[0]);
			refreshForRead(connection,object); requireAttachmentOwner(connection.region(),object);
			targets.put(entry.getKey(),new ScriptReply(connection,object));
		}
		Map<String,Boolean> states=new TreeMap<>();
		List<Map.Entry<String,ScriptReply>> queries=new ArrayList<>(targets.entrySet());
		for (int offset=0;offset<queries.size();offset+=SCRIPT_QUERY_WINDOW) {
			List<Map.Entry<String,ScriptReply>> window=queries.subList(offset,Math.min(offset+SCRIPT_QUERY_WINDOW,queries.size()));
			try {
				for (var query:window) {
					checkScriptWindow(connection,window);
					String[] ids=query.getKey().split(":",-1);
					String key=new LLUUID(ids[0]).toUUIDString()+":"+new LLUUID(ids[1]).toUUIDString();
					if (scriptReplies.putIfAbsent(key,query.getValue())!=null) {
						throw new IllegalStateException("Script query already active");
					}
					GetScriptRunning request=new GetScriptRunning();
					request.bscript.vobjectid=new LLUUID(ids[0]); request.bscript.vitemid=new LLUUID(ids[1]);
					guardedSend(connection,request,()->checkScriptWindow(connection,window),
						()->checkScriptWindow(connection,window));
				}
				while (true) {
					checkScriptWindow(connection,window);
					boolean complete=true;
					for (var query:window) {
						if (query.getValue().running==null) { complete=false; }
					}
					if (complete) { break; }
					sleep(1);
				}
				for (var query:window) { query.getValue().check(connection); states.put(query.getKey(),query.getValue().running); }
			} finally {
				for (var query:window) {
					String[] ids=query.getKey().split(":",-1);
					scriptReplies.remove(new LLUUID(ids[0]).toUUIDString()+":"+new LLUUID(ids[1]).toUUIDString(),query.getValue());
				}
			}
		}
		connected(connection);
		for (ScriptReply target:targets.values()) { target.check(connection); }
		connected(connection);
		return states;
	}
	public void scriptRunningReplyUDPImmediate(UDPEvent event) {
		ScriptRunningReply_bScript data=((ScriptRunningReply)event.body()).bscript;
		scriptReply(event.region(),data.vobjectid.toUUIDString(),data.vitemid.toUUIDString(),data.vrunning.value!=0);
	}
	public void scriptRunningReplyXMLImmediate(XMLEvent event) throws IOException {
		if (!(event.body() instanceof LLSDMap body)||!(body.get("Script") instanceof LLSDArray blocks)||
		    blocks.get().size()!=1||!(blocks.get().get(0) instanceof LLSDMap script)||
		    !(script.get("Running") instanceof LLSDBoolean running)) {
			throw new IOException("Invalid EventQueue ScriptRunningReply Script block/Running boolean");
		}
		scriptReply(event.region(),Inventory.primUUID(script,"ObjectID"),Inventory.primUUID(script,"ItemID"),running.get());
	}
	private void scriptReply(Regional region,String object,String item,boolean running) {
		ScriptReply pending=scriptReplies.get(new LLUUID(object).toUUIDString()+":"+new LLUUID(item).toUUIDString());
		if (pending!=null&&pending.requested&&pending.connection.region()==region&&bot.getRegional()==region&&bot.getSession()!=null&&
		    pending.connection.session().equalsIgnoreCase(bot.getSession().toUUIDString())&&bot.getUUID()!=null&&
		    pending.connection.agent().equalsIgnoreCase(bot.getUUID().toUUIDString())&&
		    region.getObject(new LLUUID(object))==pending.prim.object()&&pending.prim.object().id.value==pending.prim.local()) {
			pending.receive(running);
		}
	}
	public synchronized String setScriptRunning(String selector,String item,boolean running,boolean execute) {
		Layout.uuid(item);
		if (!execute) { return "Preview: set script "+item+" running="+running; }
		Regional region=bot.getRegional(); ObjectData object=editable(region,selector);
		requireScript(taskList(selector),item);
		SetScriptRunning request=new SetScriptRunning(bot); request.bscript.vobjectid=object.fullid;
		request.bscript.vitemid=new LLUUID(item); request.bscript.vrunning=PrimPackets.bool(running);
		send(region,request);
		if (scriptRunning(selector,item)!=running) { throw new IllegalStateException("Simulator did not change script state"); }
		return "Script running state verified";
	}
	public synchronized String resetScript(String selector,String item,boolean execute,boolean confirmReset) {
		if (!execute) { return "Preview: reset script "+item; }
		require(confirmReset,"confirmReset"); Regional region=bot.getRegional(); ObjectData object=editable(region,selector);
		requireScript(taskList(selector),item);
		ScriptReset request=new ScriptReset(bot); request.bscript.vobjectid=object.fullid; request.bscript.vitemid=new LLUUID(item);
		send(region,request); return "Script reset submitted; the protocol provides no reset completion reply";
	}
	public synchronized String taskAdd(String selector,String agentItem,boolean execute,boolean allowNoCopy) throws IOException {
		TaskInventory.Item item=((Inventory)bot.getHandler("Inventory")).primItem(new LLUUID(Layout.uuid(agentItem)));
		if (!execute) { return "Preview: add agent inventory item "+item.name()+" to "+selector; }
		if ((item.ownerMask()&0x8000)==0) { require(allowNoCopy,"allowNoCopy"); }
		Regional region=bot.getRegional(); ObjectData object=editable(region,selector);
		List<TaskInventory.Item> before=taskList(selector);
		if (before.stream().anyMatch(i->i.name().equals(item.name()))) {
			throw new IllegalArgumentException("Same-named item exists; explicit script replacement/removal required");
		}
		send(region,PrimPackets.taskAdd(identity(),object.id.value,item,false));
		List<TaskInventory.Item> after=taskList(selector);
		if (after.stream().noneMatch(i->i.name().equals(item.name())&&i.type()==item.type())) {
			throw new IllegalStateException("Task inventory add not verified; do not retry a no-copy transfer blindly");
		}
		return "Task inventory item added and read back; scripts start stopped";
	}
	public synchronized String taskRemove(String selector,String item,boolean execute,boolean confirmRemove) {
		Layout.uuid(item);
		if (!execute) { return "Preview: remove task item "+item; }
		require(confirmRemove,"confirmRemove"); Regional region=bot.getRegional(); ObjectData object=editable(region,selector);
		if (taskList(selector).stream().noneMatch(i->i.id().equalsIgnoreCase(item))) { throw new IllegalArgumentException("No such task item"); }
		RemoveTaskInventory packet=new RemoveTaskInventory(bot); packet.binventorydata.vlocalid=object.id;
		packet.binventorydata.vitemid=new LLUUID(item); send(region,packet);
		if (taskList(selector).stream().anyMatch(i->i.id().equalsIgnoreCase(item))) { throw new IllegalStateException("Task removal not verified"); }
		return "Task inventory removal verified";
	}
	public synchronized String uploadScript(String selector,String item,String source,boolean running,
	                                        boolean execute,boolean confirmReplace) throws IOException {
		source(source);
		if (!execute) { return "Preview: compile/replace task script "+item; }
		require(confirmReplace,"confirmReplace"); Regional region=bot.getRegional(); editable(region,selector);
		TaskInventory.Item original=requireScript(taskList(selector),item);
		if ((original.ownerMask()&0x4000)==0) { throw new IllegalArgumentException("Task script Modify permission unavailable; no source upload sent"); }
		LLSDMap request=new LLSDMap(); request.put("task_id",new LLSDUUID(new LLUUID(resolve(region,selector).fullid.toUUIDString())));
		request.put("item_id",new LLSDUUID(new LLUUID(item))); request.put("target",new LLSDString("mono"));
		request.put("is_script_running",new LLSDBoolean(running));
		uploadTaskScript(region,request,source.getBytes(StandardCharsets.UTF_8));
		if (scriptRunning(selector,item)!=running) { throw new IllegalStateException("Compiled script running state mismatch"); }
		return "Script compiled and running state verified";
	}
	protected LLSDMap uploadTaskScript(Regional region,LLSDMap request,byte[] source) throws IOException {
		return region.circuit().getCAPS().uploadScript("UpdateScriptTask",request,source);
	}
	public record StoppedUploadRecovery(String phase,String root,String target,String item,ScriptMigration.Identity before,
	                                    ScriptMigration.Identity observed,String compiledAsset,boolean assetReadbackVerified,
	                                    String runningState,List<String> identityLimitations,String error,
	                                    String experienceBefore,String experienceRequested,String experienceObserved,boolean experienceVerified,
	                                    String errorMessage,boolean confirmUnbound,boolean confirmExperienceAssignment,
	                                    String experienceBeforeObservation,
	                                    String experienceReadbackObservation,Map<String,Object> performance) {}
	private static class StoppedGuardFailure extends IllegalStateException {
		StoppedGuardFailure(String message) { super(message); }
	}
	private static String stoppedFailureMessage(Throwable failure,String phase) {
		return failure instanceof StoppedGuardFailure?failure.getMessage():
			"Dependency failed during "+phase+"; untrusted exception text withheld";
	}
	public static final class StoppedUploadFailure extends IOException {
		private final StoppedUploadRecovery recovery;
		public StoppedUploadFailure(StoppedUploadRecovery recovery) {
			super("Stopped replacement failed; "+(recovery.runningState().startsWith("RUNNING")?
				"startup barrier violated; callbacks may have run. ":"")+
				"No reset/start/automatic retry or rollback. Recovery="+Layout.JSON.toJson(recovery));
			this.recovery=recovery;
		}
	}
	public synchronized String uploadStoppedScript(String root,String target,String item,String source,
	                                              boolean execute,boolean confirmReplace) throws IOException {
		return uploadStoppedScript(root,target,item,source,execute,confirmReplace,(String)null);
	}
	public synchronized String uploadStoppedScript(String root,String target,String item,String source,
	                                              boolean execute,boolean confirmReplace,String experience) throws IOException {
		return uploadStoppedScript(root,target,item,source,execute,confirmReplace,experience,false);
	}
	public synchronized String uploadStoppedScript(String root,String target,String item,String source,
	                                              boolean execute,boolean confirmReplace,String experience,boolean confirmUnbound) throws IOException {
		return uploadStoppedScript(root,target,item,source,execute,confirmReplace,experience,confirmUnbound,false);
	}
	public synchronized String uploadStoppedScript(String root,String target,String item,String source,
	                                              boolean execute,boolean confirmReplace,String experience,boolean confirmUnbound,
	                                              boolean confirmExperienceAssignment) throws IOException {
		if (experience!=null) {
			experience=Reindex.id(experience);
			if (experience.equals(Experience.ZERO)) { throw new IllegalArgumentException("Explicit Experience must be nonzero; omission preserves current association"); }
			if (confirmUnbound) { throw new IllegalArgumentException("Select an authorized Experience or confirmUnbound, not both"); }
		}
		if (confirmExperienceAssignment&&(experience==null||confirmUnbound)) {
			throw new IllegalArgumentException("confirmExperienceAssignment requires an explicit Experience and cannot be combined with confirmUnbound");
		}
		if (!execute) { return uploadStoppedScript(root,target,item,source,false,confirmReplace,false,experience,null,confirmUnbound,
			confirmExperienceAssignment); }
		ReadOperation previous=readOperation.get(),operation=new ReadOperation(connection());
		operation.scopedMigration=root.equalsIgnoreCase(target); operation.boundary=true; operation.mutableInventoryRoot=Reindex.id(root);
		operation.stoppedInPlace=true;
		if (!operation.scopedMigration) { migrationCaches.remove(Reindex.id(root)); }
		operation.metrics=new MigrationMetrics();
		readOperation.set(operation);
		boolean complete=false;
		try {
			String result=uploadStoppedScript(root,target,item,source,true,confirmReplace,false,experience,null,confirmUnbound,
				confirmExperienceAssignment);
			var receipt=Layout.JSON.fromJson(result,com.google.gson.JsonObject.class);
			receipt.add("fingerprint",Layout.JSON.toJsonTree(migrationTag(operation)));
			receipt.add("performance",Layout.JSON.toJsonTree(operation.metrics.snapshot()));
			complete=true; return Layout.JSON.toJson(receipt);
		} finally {
			if (!complete) { migrationCaches.remove(Reindex.id(root)); }
			if (previous==null) { readOperation.remove(); } else { readOperation.set(previous); }
		}
	}
	private String uploadStoppedScript(String root,String target,String item,String source,
	                                   boolean execute,boolean confirmReplace,boolean migrationPrivate,String experience) throws IOException {
		return uploadStoppedScript(root,target,item,source,execute,confirmReplace,migrationPrivate,experience,null);
	}
	private String uploadStoppedScript(String root,String target,String item,String source,
	                                   boolean execute,boolean confirmReplace,boolean migrationPrivate,String experience,
	                                   Map<String,TaskInventory.Item> verifiedScope) throws IOException {
		return uploadStoppedScript(root,target,item,source,execute,confirmReplace,migrationPrivate,experience,verifiedScope,false);
	}
	private String uploadStoppedScript(String root,String target,String item,String source,
	                                   boolean execute,boolean confirmReplace,boolean migrationPrivate,String experience,
	                                   Map<String,TaskInventory.Item> verifiedScope,boolean confirmUnbound) throws IOException {
		return uploadStoppedScript(root,target,item,source,execute,confirmReplace,migrationPrivate,experience,verifiedScope,
			confirmUnbound,false);
	}
	private String uploadStoppedScript(String root,String target,String item,String source,
	                                   boolean execute,boolean confirmReplace,boolean migrationPrivate,String experience,
	                                   Map<String,TaskInventory.Item> verifiedScope,boolean confirmUnbound,
	                                   boolean confirmExperienceAssignment) throws IOException {
		source(source); root=Reindex.id(root); target=Reindex.id(target); item=Reindex.id(item);
		if (confirmExperienceAssignment&&(migrationPrivate||experience==null||confirmUnbound)) {
			throw new IllegalArgumentException("confirmExperienceAssignment requires an explicit Experience on a non-private upload");
		}
		if (!execute) { return "Preview: exact-item UpdateScriptTask is_script_running=false; source must already be stopped; root="+
			root+" target="+target+" item="+item+" experience="+(confirmUnbound?"confirmed-unbound-with-readback":
				experience==null?"preserve-fresh-observed-association":experience)+
			" confirmExperienceAssignment="+confirmExperienceAssignment; }
		require(confirmReplace,"confirmReplace"); Connection connection=connection();
		checkStoppedUploadTarget(connection,root,target);
		TaskInventory.Item before=requireScript(taskList(target),item);
		if (migrationPrivate) { ScriptMigration.requirePrivateItem(before,connection.agent()); }
		if (before.name().equals("JSLPrimCapture")) { throw new IllegalArgumentException("Stopped migration upload must not replace the capture helper"); }
		if (!before.parent().equalsIgnoreCase(target)||!before.owner().equalsIgnoreCase(connection.agent())||
		    before.groupOwned()||(before.baseMask()&before.ownerMask()&0x4000)==0) {
			throw new IllegalArgumentException("Owned task script Modify permission unavailable; no upload sent");
		}
		if (scriptRunning(target,item)) { throw new IllegalStateException("Source script is running; explicitly stop and verify it before replacement; no upload sent"); }
		Experience.MetadataObservation beforeMetadata=null;
		String experienceBefore=null,selectedExperience=experience;
		Map<String,TaskInventory.Item> scope=verifiedScope==null?Map.of():verifiedScope;
		String phase="experience-preflight",asset=null; boolean assetReadbackVerified=false;
		String experienceObserved=null;
		Experience.MetadataObservation observedMetadata=null;
		TaskInventory.Item observed=null;
		try {
			if (!migrationPrivate) {
				beforeMetadata=stoppedExperience(connection,target,item,confirmUnbound,confirmExperienceAssignment);
				experienceBefore=beforeMetadata.experience();
				if (selectedExperience==null) { selectedExperience=experienceBefore; }
				if (!selectedExperience.equals(Experience.ZERO)) { requireAuthorizedExperience(connection,selectedExperience); }
			}
			phase="scope-preflight";
			if (verifiedScope==null) { scope=stoppedUploadScope(connection,root); }
			phase="upload-pending";
			checkStoppedUploadTarget(connection,root,target);
			TaskInventory.Item presend=requireScript(taskList(target),item);
			if (migrationPrivate) { ScriptMigration.requirePrivateItem(presend,connection.agent()); }
			if (!sameScriptItem(before,presend)||!sameAsset(before.asset(),presend.asset())||scriptRunning(target,item)) {
				throw new StoppedGuardFailure("Script identity/running state changed before upload; no upload sent");
			}
			verifyUploadScope(scope,stoppedUploadScope(connection,root),null,null);
			LLSDMap request=new LLSDMap();
			request.put("task_id",new LLSDUUID(new LLUUID(target))); request.put("item_id",new LLSDUUID(new LLUUID(item)));
			request.put("target",new LLSDString("mono")); request.put("is_script_running",new LLSDBoolean(false));
			if (selectedExperience!=null) {
				if (!selectedExperience.equals(Experience.ZERO)) { requireAuthorizedExperience(connection,selectedExperience); }
				if (!migrationPrivate&&!Objects.equals(experienceBefore,
					stoppedExperience(connection,target,item,confirmUnbound,confirmExperienceAssignment).experience())) {
					throw new StoppedGuardFailure("Experience association changed before upload; no source sent");
				}
				request.put("experience",new LLSDUUID(new LLUUID(selectedExperience)));
			}
			MigrationCache presendCache=readOperation.get()==null?null:readOperation.get().migration;
			checkMigrationBeforeWrite();
			if (!migrationPrivate&&readOperation.get().migration!=presendCache) {
				if (!Objects.equals(experienceBefore,
					stoppedExperience(connection,target,item,confirmUnbound,confirmExperienceAssignment).experience())) {
					throw new StoppedGuardFailure("Experience association changed during cold revalidation; no source sent");
				}
				if (!selectedExperience.equals(Experience.ZERO)) { requireAuthorizedExperience(connection,selectedExperience); }
				checkMigrationBeforeWrite();
			}
			phase="compile-upload";
			if (!migrationPrivate) { readOperation.get().metrics.phase("compile-upload"); }
			if (readOperation.get()!=null) { readOperation.get().uploadAttempted=true; }
			LLSDMap result=uploadTaskScript(connection.region(),request,source.getBytes(StandardCharsets.UTF_8));
			phase="compile-response"; connected(connection);
			if (result==null||!"complete".equals(result.get("state")==null?null:result.get("state").toString())||
			    !(result.get("compiled") instanceof LLSDBoolean compiled)||!compiled.get()) {
				throw new StoppedGuardFailure("Simulator did not confirm successful compilation");
			}
			if (!(result.get("new_asset") instanceof LLSDUUID newAsset)) { throw new StoppedGuardFailure("Compiled asset UUID missing from simulator response"); }
			asset=Reindex.id(newAsset.toLLUUID().toUUIDString());
			if (asset.equals("00000000-0000-0000-0000-000000000000")) { throw new StoppedGuardFailure("Compiled asset UUID is null"); }
			String expectedAsset=asset,exactTarget=target,exactItem=item;
			phase="inventory-readback";
			if (!migrationPrivate) { readOperation.get().metrics.phase(phase); }
			await(()->{
				connected(connection);
				TaskInventory.Item now=requireScript(taskList(exactTarget),exactItem);
				if (!sameScriptItem(before,now)) { throw new StoppedGuardFailure("Exact task item identity changed after upload"); }
				return !knownAsset(now.asset())||sameAsset(expectedAsset,now.asset());
			},refreshTimeoutMillis,"Compiled task asset not read back; upload may have succeeded, do not retry blindly");
			observed=requireScript(taskList(target),item);
			if (migrationPrivate) { ScriptMigration.requirePrivateItem(observed,connection.agent()); }
			if (!sameScriptItem(before,observed)||knownAsset(observed.asset())&&!sameAsset(asset,observed.asset())) {
				throw new StoppedGuardFailure("Task item/asset changed during final readback");
			}
			assetReadbackVerified=knownAsset(observed.asset());
			phase="stopped-readback"; checkStoppedUploadTarget(connection,root,target);
			if (!migrationPrivate) { readOperation.get().metrics.phase(phase); }
			if (scriptRunning(target,item)) {
				throw new StoppedGuardFailure("Simulator reported running despite is_script_running=false; startup barrier violated, callbacks may have run");
			}
			if (!migrationPrivate) {
				phase="experience-readback";
				readOperation.get().metrics.phase(phase);
				observedMetadata=stoppedExperience(connection,target,item,confirmUnbound);
				experienceObserved=observedMetadata.experience();
				if (!selectedExperience.equals(experienceObserved)) { throw new StoppedGuardFailure("Compiled Experience association not read back; do not retry blindly"); }
			}
			ReadOperation operation=readOperation.get();
			if (operation!=null&&!migrationPrivate) {
				phase="fingerprint-readback"; operation.metrics.phase(phase);
				if (operation.scopedMigration) { operation.boundary=true; }
			}
			Map<String,TaskInventory.Item> finalScope=stoppedUploadScope(connection,root);
			verifyUploadScope(scope,finalScope,target+":"+item,asset);
			if (operation!=null&&operation.scopedMigration&&!migrationPrivate) { finishMigrationCache(operation,finalScope); }
			List<String> limitations=new ArrayList<>(uploadIdentityLimitations(scope,assetReadbackVerified));
			if (confirmUnbound) { limitations.add("Explicit unbound mode sends zero Experience. Empty or undefined metadata is an operator-confirmed inference, not independently verified association."); }
			return Layout.JSON.toJson(new StoppedUploadRecovery(assetReadbackVerified?"compiled-stopped-exact-item-verified":
				"compiled-stopped-item-verified-asset-hidden",root,target,item,ScriptMigration.identity(before),ScriptMigration.identity(observed),asset,assetReadbackVerified,
				"stopped",List.copyOf(limitations),null,
				experienceBefore,selectedExperience,experienceObserved,!migrationPrivate&&"observed".equals(observedMetadata.category()),
				null,confirmUnbound,confirmExperienceAssignment,beforeMetadata==null?null:beforeMetadata.category(),
				observedMetadata==null?null:observedMetadata.category(),null));
		} catch (IOException|RuntimeException failure) {
			String runningState="unknown";
			try { connected(connection); observed=requireScript(taskList(target),item); runningState=scriptRunning(target,item)?"RUNNING - barrier violated":"stopped"; }
			catch (RuntimeException readbackFailure) { runningState="unknown"; }
			if (failure instanceof ScopeStateFailure state) {
				runningState=(state.runtimeRunning?"RUNNING - scope startup barrier violated":"unknown - scope barrier violated")+
					"; offending="+state.key+"; target="+runningState;
			}
			throw new StoppedUploadFailure(new StoppedUploadRecovery(phase,root,target,item,ScriptMigration.identity(before),
					observed==null?null:ScriptMigration.identity(observed),asset,assetReadbackVerified,
					runningState,uploadIdentityLimitations(scope,assetReadbackVerified),failure.getClass().getSimpleName(),
					experienceBefore,selectedExperience,experienceObserved,false,stoppedFailureMessage(failure,phase),confirmUnbound,
					confirmExperienceAssignment,
					beforeMetadata==null?null:beforeMetadata.category(),observedMetadata==null?null:observedMetadata.category(),
					readOperation.get()==null||readOperation.get().metrics==null?null:readOperation.get().metrics.snapshot()));
		}
	}
	private static boolean sameScriptItem(TaskInventory.Item a,TaskInventory.Item b) {
		return ScriptMigration.sameItem(a,b);
	}
	protected LLSDMap experienceRequest(Regional region,String capability,String suffix,LLSDMap request) throws IOException {
		try { return region.circuit().getCAPS().invokeCAPS(capability,suffix,request==null?null:new LLSD(request)); }
		catch (IOException|RuntimeException|AssertionError e) { throw new IOException("Experience capability observation failed"); }
	}
	private Set<String> authorizedExperiences(Connection connection) throws IOException {
		connected(connection);
		Set<String> ids=Experience.authorizedIds(experienceRequest(connection.region(),"GetCreatorExperiences","",null));
		connected(connection); return ids;
	}
	private void requireAuthorizedExperience(Connection connection,String experience) throws IOException {
		if (experience.equals(Experience.ZERO)||!authorizedExperiences(connection).contains(experience)) {
			throw new StoppedGuardFailure("Experience is not in the agent's fresh creator/contributor compile list");
		}
	}
	private String associatedExperience(Connection connection,String root,String item) throws IOException {
		connected(connection);
		String id=Experience.association(experienceRequest(connection.region(),"GetMetadata","",Experience.metadataRequest(root,item)));
		connected(connection); return id;
	}
	private Experience.MetadataObservation stoppedExperience(Connection connection,String target,String item,boolean confirmUnbound) throws IOException {
		return stoppedExperience(connection,target,item,confirmUnbound,false);
	}
	private Experience.MetadataObservation stoppedExperience(Connection connection,String target,String item,boolean confirmUnbound,
	                                                          boolean confirmExperienceAssignment) throws IOException {
		Experience.MetadataObservation observed=null;
		CAPS.MetadataDiagnostics diagnostics=null;
		for (int attempt=0;attempt<3;attempt++) {
			connected(connection); countMigration("experienceMetadataReads");
			LLSDMap response;
			try (CAPS.MetadataTrace trace=CAPS.traceMetadata()) {
				try { response=experienceRequest(connection.region(),"GetMetadata","",Experience.metadataRequest(target,item)); }
				catch (IOException failure) { throw new StoppedGuardFailure("Stopped upload Experience request failed; association unknown"); }
				diagnostics=trace.snapshot();
			}
			if (diagnostics!=null&&"read-error-observed".equals(diagnostics.streamRead())) {
				throw new StoppedGuardFailure("Stopped upload Experience response had a read error; association unknown");
			}
			observed=Experience.observeMetadata(response);
			if ("metadata-field-missing".equals(observed.category())&&!response.keys().isEmpty()) {
				observed=new Experience.MetadataObservation(null,"metadata-field-missing-nonempty-response");
			}
			connected(connection);
			if (!observed.category().equals("metadata-field-missing")) { break; }
			if (attempt<2) { countMigration("experienceMetadataRetries"); sleep(100); }
		}
		if (observed!=null&&"observed".equals(observed.category())) {
			if (confirmUnbound&&!Experience.ZERO.equals(observed.experience())) {
				throw new StoppedGuardFailure("confirmUnbound cannot clear an observed bound Experience; no unbound result accepted");
			}
			return observed;
		}
		if (confirmUnbound&&observed!=null&&"metadata-field-missing".equals(observed.category())) {
			return new Experience.MetadataObservation(Experience.ZERO,"confirmed-unbound-metadata-field-missing");
		}
		if (confirmUnbound&&observed!=null&&"metadata-response-missing".equals(observed.category())&&
		    new CAPS.MetadataDiagnostics("complete","no-read-error-observed","undefined").equals(diagnostics)) {
			return new Experience.MetadataObservation(Experience.ZERO,"confirmed-unbound-metadata-undefined");
		}
		if (confirmExperienceAssignment&&observed!=null&&"metadata-response-missing".equals(observed.category())&&
		    new CAPS.MetadataDiagnostics("complete","no-read-error-observed","undefined").equals(diagnostics)) {
			return observed;
		}
		throw new StoppedGuardFailure("Stopped upload Experience unavailable: "+(observed==null?"metadata-response-missing":observed.category())+
			"; association unknown or unsupported for the selected mode");
	}
	private Experience.PublicInfo publicExperience(Connection connection,String id) throws IOException {
		Experience.PublicInfo info=Experience.publicInfo(experienceRequest(connection.region(),"GetExperienceInfo",
			"id/?page_size=1&public_id="+id,null),id);
		connected(connection); return info;
	}
	private TaskInventory.Item experienceReference(Connection connection,String root,String item) {
		connected(connection); ObjectData object=resolve(connection.region(),root); refreshForRead(connection,object);
		if (object.primState.parentId()!=0||object.primState.attachmentState()!=0||object.primState.pcode()!=9||
		    !object.fullProperties.owner().equalsIgnoreCase(connection.agent())||conflictingUpdateOwner(object,connection.agent())) {
			throw new IllegalStateException("Experience inspection requires an exact owned standalone root");
		}
		TaskInventory.Item reference=requireScript(taskList(root),item);
		if (!reference.parent().equalsIgnoreCase(root)||!reference.owner().equalsIgnoreCase(connection.agent())||reference.groupOwned()) {
			throw new IllegalStateException("Exact owned reference task script unavailable");
		}
		connected(connection); return reference;
	}
	public synchronized Experience.Preflight experiencePreflight(String root,String item) throws IOException {
		try {
			root=Reindex.id(root); item=Reindex.id(item); Connection connection=connection();
			TaskInventory.Item before=experienceReference(connection,root,item);
			String associated=associatedExperience(connection,root,item); Set<String> ids=authorizedExperiences(connection);
			Map<String,Experience.PublicInfo> infos=new LinkedHashMap<>();
			for (String id:ids) { infos.put(id,publicExperience(connection,id)); }
			String name=null;
			if (!associated.equals(Experience.ZERO)) {
				Experience.PublicInfo info=infos.containsKey(associated)?infos.get(associated):publicExperience(connection,associated);
				name=info.name();
			}
			TaskInventory.Item after=experienceReference(connection,root,item);
			if (!sameScriptItem(before,after)||!sameAsset(before.asset(),after.asset())) {
				throw new IllegalStateException("Reference item changed during Experience inspection");
			}
			return new Experience.Preflight(root,item,associated,name,ids.contains(associated),
				ids.isEmpty()?"no-authorized-experiences":associated.equals(Experience.ZERO)?"reference-unbound":
					ids.contains(associated)?"reference-authorized":"reference-not-authorized",List.copyOf(infos.values()));
		} catch (IOException|RuntimeException|AssertionError failure) {
			throw new IOException("Experience preflight unknown: missing, invalid, failed or changed observation; no authorization inferred");
		}
	}
	private void requireExperienceInspectionTarget(Connection connection,ObjectData root,ObjectData target,
	                                               FreshPrim rootIdentity,FreshPrim targetIdentity) {
		connected(connection); rootIdentity.check(connection); targetIdentity.check(connection);
		if (root.primState.pcode()!=9||root.primState.parentId()!=0||root.primState.attachmentState()!=0||
		    target.primState.pcode()!=9||target.primState.parentId()!=(root==target?0:root.id.value)||
		    target.primState.attachmentState()!=0||!root.fullProperties.owner().equalsIgnoreCase(connection.agent())||
		    !target.fullProperties.owner().equalsIgnoreCase(connection.agent())||conflictingUpdateOwner(root,connection.agent())||
		    conflictingUpdateOwner(target,connection.agent())) {
			throw new IllegalStateException("Exact owned standalone root/direct-child identity not verified");
		}
	}
	private TaskInventory.Item experienceInspectionItem(Connection connection,ObjectData root,ObjectData target,
	                                                    FreshPrim rootIdentity,FreshPrim targetIdentity,String item,String name) {
		requireExperienceInspectionTarget(connection,root,target,rootIdentity,targetIdentity);
		List<TaskInventory.Item> found=taskList(target.fullid.toUUIDString()).stream().filter(i->i.id().equalsIgnoreCase(item)).toList();
		requireExperienceInspectionTarget(connection,root,target,rootIdentity,targetIdentity);
		if (found.size()!=1) { throw new IllegalStateException("Exact task item unavailable or ambiguous"); }
		TaskInventory.Item script=found.get(0);
		if (!script.script()||!script.name().equals(name)||!script.parent().equalsIgnoreCase(target.fullid.toUUIDString())||
		    !script.owner().equalsIgnoreCase(connection.agent())||script.groupOwned()) {
			throw new IllegalStateException("Task script UUID/name/parent/owner mismatch");
		}
		return script;
	}
	public synchronized Experience.TargetPreflight experienceTargetPreflight(String rootId,String targetId,String item,String name) throws IOException {
		try {
			String root=Reindex.id(rootId),target=Reindex.id(targetId),selected=Reindex.id(item);
			if (name==null||name.isEmpty()) { throw new IllegalArgumentException("Exact task script name required"); }
			Connection connection=connection();
			ObjectData rootObject=resolve(connection.region(),root),targetObject=resolve(connection.region(),target);
			List<ObjectData> members=rootObject==targetObject?List.of(rootObject):List.of(rootObject,targetObject);
			ReadOperation previous=readOperation.get(),operation=new ReadOperation(connection); operation.mutableInventoryRoot=target;
			readOperation.set(operation);
			try {
				refresh(connection.region(),members); operation.batch=readBatch(connection,members);
				FreshPrim rootIdentity=new FreshPrim(rootObject),targetIdentity=new FreshPrim(targetObject);
				TaskInventory.Item before=experienceInspectionItem(connection,rootObject,targetObject,rootIdentity,targetIdentity,selected,name);
				String observed=null,observation;
				LLSDMap metadata=null; boolean requestFailed=false;
				CAPS.MetadataDiagnostics diagnostics;
				try (CAPS.MetadataTrace trace=CAPS.traceMetadata()) {
					try { metadata=experienceRequest(connection.region(),"GetMetadata","",Experience.metadataRequest(target,selected)); }
					catch (IOException|RuntimeException|AssertionError failure) { requestFailed=true; }
					diagnostics=trace.snapshot();
				}
				requireExperienceInspectionTarget(connection,rootObject,targetObject,rootIdentity,targetIdentity);
				if (requestFailed) { observation="metadata-request-failed"; }
				else {
					Experience.MetadataObservation classified=Experience.observeMetadata(metadata);
					observed=classified.experience(); observation=classified.category();
				}
				List<String> authorized=null; String authorizationStatus;
				try { authorized=List.copyOf(authorizedExperiences(connection)); authorizationStatus="observed"; }
				catch (IOException|RuntimeException|AssertionError failure) { authorizationStatus="unknown"; }
				requireExperienceInspectionTarget(connection,rootObject,targetObject,rootIdentity,targetIdentity);
				refresh(connection.region(),members); operation.batch=readBatch(connection,members);
				rootIdentity=new FreshPrim(rootObject); targetIdentity=new FreshPrim(targetObject);
				TaskInventory.Item after=experienceInspectionItem(connection,rootObject,targetObject,rootIdentity,targetIdentity,selected,name);
				if (!sameScriptItem(before,after)||!sameAsset(before.asset(),after.asset())) {
					throw new IllegalStateException("Task item changed during Experience inspection");
				}
				return new Experience.TargetPreflight(observed,observed==null?"unknown":
					observed.equals(Experience.ZERO)?"unbound":"bound",observation,authorizationStatus,authorized,diagnostics);
			} finally { if (previous==null) { readOperation.remove(); } else { readOperation.set(previous); } }
		} catch (RuntimeException|AssertionError failure) {
			throw new IOException("Target Experience preflight unknown: exact owned root/target/item identity, name or freshness unavailable; no result inferred");
		}
	}
	private TaskInventory.Item stagePrivateStoppedScript(Connection connection,String root,String name,String description) {
		checkStoppedUploadTarget(connection,root,root);
		List<TaskInventory.Item> inventory=taskList(root); Set<String> before=new HashSet<>();
		for (TaskInventory.Item i:inventory) { before.add(Reindex.id(i.id())); }
		if (inventory.stream().anyMatch(i->i.name().equals(name))) { throw new IllegalStateException("Staging name collision"); }
		ObjectData object=resolve(connection.region(),root); FreshPrim identity=new FreshPrim(object);
		guardedSend(connection,PrimPackets.newScript(connection.identity(),object.id.value,root,name,description,
			(int)(System.currentTimeMillis()/1000)),()->{
				connected(connection); identity.check(connection); checkStoppedUploadTarget(connection,root,root);
				if (taskList(root).stream().anyMatch(i->i.name().equals(name))) { throw new IllegalStateException("Staging name collision before send"); }
			},()->{
				identity.check(connection);
				requireStoppedUploadTarget(connection,object,object,true);
			});
		long deadline=System.nanoTime()+refreshTimeoutMillis*1_000_000;
		while (true) {
			connected(connection); List<TaskInventory.Item> found=taskList(root).stream().filter(i->i.name().equals(name)).toList();
			if (found.size()>1) { throw new ScriptMigration.ObservationFailure("Ambiguous staged task script",found); }
			if (found.size()==1) {
				TaskInventory.Item item=found.get(0);
				try {
					ScriptMigration.requirePrivateItem(item,connection.agent());
					if (before.contains(Reindex.id(item.id()))||!item.parent().equalsIgnoreCase(root)||scriptRunning(root,item.id())) {
						throw new IllegalStateException("New script not uniquely owned/Modify/stopped");
					}
				} catch (RuntimeException failure) {
					throw new ScriptMigration.ObservationFailure("New script binding/stopped readback unavailable",found);
				}
				return item;
			}
			if (System.nanoTime()>=deadline) { throw new IllegalStateException("Stage creation response lost; inspect unique stage name, no retry"); }
			sleep(100);
		}
	}
	private static final String BLANK_CONTROL_SOURCE="default { state_entry() { } }";
	private static final String BLANK_CONTROL_DESCRIPTION="JSLBot stopped blank control";
	public record BlankControlResult(String phase,String root,String name,String item,boolean itemVerified,boolean complete,
	                                 String runningState,String experienceObservation,String experienceBeforeObservation,
	                                 String experienceInitialReadbackObservation,String experienceReadbackObservation,
	                                 String experienceRequested,boolean experienceVerified,String compiledAsset,
	                                 boolean assetReadbackVerified,String uploadPhase,String error,List<String> limitations) {}
	private Experience.MetadataObservation blankControlMetadata(Connection connection,String root,String item) {
		connected(connection); LLSDMap response;
		try { response=experienceRequest(connection.region(),"GetMetadata","",Experience.metadataRequest(root,item)); }
		catch (IOException failure) { return new Experience.MetadataObservation(null,"metadata-request-failed"); }
		connected(connection);
		Experience.MetadataObservation observation=Experience.observeMetadata(response);
		if ("metadata-field-missing".equals(observation.category())&&!response.keys().isEmpty()) {
			return new Experience.MetadataObservation(null,"metadata-field-missing-nonempty-response");
		}
		return observation;
	}
	private static String blankControlAssociation(Experience.MetadataObservation observation) {
		if ("observed".equals(observation.category())) {
			if (!Experience.ZERO.equals(observation.experience())) {
				throw new StoppedGuardFailure("Blank control Experience is observed bound; operation refused");
			}
			return "observed-unbound";
		}
		if ("metadata-response-missing".equals(observation.category())||"metadata-field-missing".equals(observation.category())) {
			return "unknown";
		}
		throw new StoppedGuardFailure("Blank control Experience metadata unavailable: "+observation.category());
	}
	public synchronized String createBlankControl(String root,boolean execute,boolean confirmCreate) throws IOException {
		root=Reindex.id(root);
		if (!execute) {
			return Layout.JSON.toJson(new BlankControlResult("preview",root,null,null,false,false,"not-read",
				"not-read","not-read","not-read","not-read",null,false,null,false,null,null,
				List.of("Execution requires a standalone single prim containing only its running capture helper.",
				"Creates one private stopped script and compiles fixed blank source; no reset, start, replacement or automatic retry.")));
		}
		require(confirmCreate,"confirmCreate");
		final String target=root;
		try {
			return operationReads(()->{
				try { return createBlankControlInOperation(target); }
				catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
			});
		} catch (java.io.UncheckedIOException failure) { throw failure.getCause(); }
	}
	private String createBlankControlInOperation(String root) throws IOException {
		String name="JSLBlank_"+UUID.randomUUID().toString().replace("-","");
		String phase="preflight",item=null,running="unknown",association="not-read",beforeMetadata="not-read",
			initialReadbackMetadata="not-read",readbackMetadata="not-read",requestedExperience=null,asset=null,uploadPhase=null;
		boolean assetVerified=false,itemVerified=false;
		Connection connection=connection();
		ReadOperation operation=readOperation.get(); operation.mutableInventoryRoot=root;
		try {
			checkStoppedUploadTarget(connection,root,root);
			Map<String,TaskInventory.Item> initial=deepStoppedUploadScope(connection,root);
			List<TaskInventory.Item> existing=taskList(root);
			if (migrationMembers(connection,root).size()!=1||initial.size()!=1||existing.size()!=1||
			    !existing.get(0).name().equals("JSLPrimCapture")||
			    !initial.containsKey(root+":"+Reindex.id(existing.get(0).id()))) {
				throw new StoppedGuardFailure("Blank control requires one standalone prim with only the running root capture helper");
			}
			TaskInventory.Item helper=existing.get(0);
			FreshPrim rootIdentity=new FreshPrim(resolve(connection.region(),root));
			migrationCaches.remove(root);
			phase="create-pending";
			rootIdentity.check(connection);
			TaskInventory.Item staged=stagePrivateStoppedScript(connection,root,name,BLANK_CONTROL_DESCRIPTION);
			item=Reindex.id(staged.id()); itemVerified=true; running="stopped";
			if (!staged.creator().equalsIgnoreCase(connection.agent())||!staged.description().equals(BLANK_CONTROL_DESCRIPTION)) {
				throw new StoppedGuardFailure("Created item identity or creator not verified");
			}
			phase="created-verification";
			rootIdentity.check(connection);
			Map<String,TaskInventory.Item> created=new TreeMap<>(deepStoppedUploadScope(connection,root));
			TaskInventory.Item scoped=created.remove(root+":"+item);
			if (scoped==null||!sameScriptItem(staged,scoped)||!sameAsset(staged.asset(),scoped.asset())||
			    migrationMembers(connection,root).size()!=1||taskList(root).size()!=2) {
				throw new StoppedGuardFailure("Created item or exact single-prim inventory not verified");
			}
			verifyUploadScope(initial,created,null,null);
			if (!taskList(root).contains(helper)) { throw new StoppedGuardFailure("Existing helper metadata changed"); }
			phase="experience-before-compile";
			association="unknown";
			Experience.MetadataObservation observed=blankControlMetadata(connection,root,item);
			beforeMetadata=observed.category();
			if ("observed".equals(beforeMetadata)&&!Experience.ZERO.equals(observed.experience())) { association="observed-bound"; }
			association=blankControlAssociation(observed);
			phase="compile-pending";
			rootIdentity.check(connection);
			requestedExperience=Experience.ZERO;
			StoppedUploadRecovery compiled=Layout.JSON.fromJson(
				uploadStoppedScript(root,root,item,BLANK_CONTROL_SOURCE,true,true,true,Experience.ZERO),
				StoppedUploadRecovery.class);
			asset=compiled.compiledAsset(); assetVerified=compiled.assetReadbackVerified();
			phase="experience-readback";
			association="unknown";
			observed=blankControlMetadata(connection,root,item); initialReadbackMetadata=observed.category();
			if ("observed".equals(initialReadbackMetadata)&&!Experience.ZERO.equals(observed.experience())) { association="observed-bound"; }
			association=blankControlAssociation(observed);
			phase="final-verification";
			rootIdentity.check(connection);
			Map<String,TaskInventory.Item> finalScope=new TreeMap<>(deepStoppedUploadScope(connection,root));
			TaskInventory.Item finalItem=finalScope.remove(root+":"+item);
			if (finalItem==null||!sameScriptItem(staged,finalItem)||
			    knownAsset(finalItem.asset())&&!sameAsset(asset,finalItem.asset())||
			    migrationMembers(connection,root).size()!=1||taskList(root).size()!=2||!taskList(root).contains(helper)) {
				throw new StoppedGuardFailure("Final item, helper or single-prim inventory not verified");
			}
			ScriptMigration.requirePrivateItem(finalItem,connection.agent());
			verifyUploadScope(initial,finalScope,null,null);
			if (scriptRunning(root,item)) { running="RUNNING - startup barrier violated"; throw new StoppedGuardFailure("Created script unexpectedly running"); }
			phase="final-experience-readback"; association="unknown";
			observed=blankControlMetadata(connection,root,item); readbackMetadata=observed.category();
			if ("observed".equals(readbackMetadata)&&!Experience.ZERO.equals(observed.experience())) { association="observed-bound"; }
			association=blankControlAssociation(observed);
			List<String> limitations=new ArrayList<>(uploadIdentityLimitations(finalScope,assetVerified));
			if (!"observed".equals(beforeMetadata)||!"observed".equals(initialReadbackMetadata)||!"observed".equals(readbackMetadata)) {
				limitations.add("Zero Experience was explicitly requested on the fresh blank item; missing metadata is unknown, not independent association proof.");
			}
			return Layout.JSON.toJson(new BlankControlResult("complete",root,name,item,true,true,"stopped",association,
				beforeMetadata,initialReadbackMetadata,readbackMetadata,requestedExperience,"observed-unbound".equals(association),
				asset,assetVerified,null,null,List.copyOf(limitations)));
		} catch (IOException|RuntimeException failure) {
			if (failure instanceof StoppedUploadFailure upload) {
				asset=upload.recovery.compiledAsset(); assetVerified=upload.recovery.assetReadbackVerified();
				running=upload.recovery.runningState(); uploadPhase=upload.recovery.phase();
			}
			if (item==null&&phase.equals("create-pending")) {
				try {
					connected(connection);
					List<TaskInventory.Item> candidates=taskList(root).stream().filter(i->i.name().equals(name)).toList();
					if (candidates.size()==1) { item=Reindex.id(candidates.get(0).id()); }
				} catch (RuntimeException unavailable) { running="unknown"; }
			}
			if (item!=null) {
				try {
					connected(connection);
					boolean currentRunning=scriptRunning(root,item);
					if (currentRunning||!running.startsWith("RUNNING")) { running=currentRunning?"RUNNING - startup barrier violated":"stopped"; }
				}
				catch (RuntimeException unavailable) {
					running=running.startsWith("RUNNING")?running+"; current readback unknown":"unknown";
				}
			}
			List<String> limitations=List.of("Creation or compilation may have succeeded. Inspect the exact root, unique name and item before any action.",
				"Do not retry, remove, start or reset automatically. Missing Experience metadata is unknown, not unbound.",
				"Independent task asset readback may be hidden; source contents are not independently fetched.");
			BlankControlResult recovery=new BlankControlResult(phase,root,name,item,itemVerified,false,running,association,
				beforeMetadata,initialReadbackMetadata,readbackMetadata,requestedExperience,false,asset,assetVerified,
				uploadPhase,failure instanceof StoppedGuardFailure?failure.getMessage():failure.getClass().getSimpleName(),limitations);
			throw new IOException("Blank control incomplete; Recovery="+Layout.JSON.toJson(recovery));
		}
	}
	public record ExperienceTestResult(String root,String item,String name,String experienceId,String experienceName,
	                                   String phase,boolean complete,boolean stopped,boolean assetReadbackVerified,String errorCode) {}
	public synchronized String createExperienceTest(String root,String reference,String experience,String name,String source,
	                                                boolean execute,boolean confirmCreate) throws IOException {
		try {
			return operationReads(()->{
				ReadOperation operation=readOperation.get(); String previousRoot=operation.mutableInventoryRoot;
				try { return createExperienceTestInOperation(root,reference,experience,name,source,execute,confirmCreate,false); }
				catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
				finally { operation.mutableInventoryRoot=previousRoot; }
			});
		} catch (java.io.UncheckedIOException failure) { throw failure.getCause(); }
	}
	public synchronized String createRuntimeScript(String root,String reference,String experience,String source,
	                                               boolean execute,boolean confirmCreate) throws IOException {
		return createRuntimeScript(root,reference,experience,"LSHUD_EquipPanel",source,execute,confirmCreate);
	}
	public synchronized String createRuntimeScript(String root,String reference,String experience,String name,String source,
	                                               boolean execute,boolean confirmCreate) throws IOException {
		try {
			return operationReads(()->{
				ReadOperation operation=readOperation.get(); String previousRoot=operation.mutableInventoryRoot;
				try { return createExperienceTestInOperation(root,reference,experience,name,source,execute,confirmCreate,true); }
				catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
				finally { operation.mutableInventoryRoot=previousRoot; }
			});
		} catch (java.io.UncheckedIOException failure) { throw failure.getCause(); }
	}
	private static final Set<String> RUNTIME_SCRIPT_NAMES=Set.of(
		"LSHUD_EquipPanel","LSHUD_EquipPanelData","LSHUD_Bestiary","LSHUD_MainPanel","LSHUD_MainPanelData");
	private String createExperienceTestInOperation(String root,String reference,String experience,String name,String source,
	                                              boolean execute,boolean confirmCreate,boolean runtime) throws IOException {
		String created=null,phase="preflight",compiledAsset=null;
		try {
			root=Reindex.id(root); reference=Reindex.id(reference); experience=Reindex.id(experience);
			if (experience.equals(Experience.ZERO)||name==null||
			    !(runtime?RUNTIME_SCRIPT_NAMES.contains(name):name.matches("JSLExpTest_[A-Za-z0-9_-]{1,80}"))) {
				throw new IllegalArgumentException("Explicit nonzero Experience and permitted unique name required");
			}
			if (execute) { require(confirmCreate,"confirmCreate"); source(source); }
			Connection connection=connection(); ReadOperation operation=readOperation.get(); operation.mutableInventoryRoot=root;
			checkStoppedUploadTarget(connection,root,root);
			Experience.Preflight preflight=experiencePreflight(root,reference);
			if (!preflight.authorized()||!preflight.associatedExperience().equals(experience)) {
				throw new IllegalStateException("Requested Experience must match the authorized reference association");
			}
			if (taskList(root).stream().anyMatch(i->i.name().equals(name))) { throw new IllegalStateException("Test name already exists"); }
			Map<String,TaskInventory.Item> originals=stoppedUploadScope(connection,root);
			TaskInventory.Item referenceItem=originals.get(root+":"+reference);
			if (referenceItem==null) { throw new IllegalStateException("Reference must be an exact root script in stopped scope"); }
			if (runtime&&((referenceItem.nextOwnerMask()&0xe000)!=0xe000||
			    referenceItem.groupMask()!=0||referenceItem.everyoneMask()!=0)) {
				throw new IllegalStateException("Reference next-owner permissions must include Modify/Copy/Transfer with no group/everyone access");
			}
			if (!execute) { return Layout.JSON.toJson(new ExperienceTestResult(root,null,name,experience,preflight.associatedName(),
				runtime?"preview-new-stopped-runtime":"preview-new-private-stopped-test",false,false,false,null)); }
			phase="create-pending";
			verifyUploadScope(originals,stoppedUploadScope(connection,root),null,null);
			requireAuthorizedExperience(connection,experience);
			if (!associatedExperience(connection,root,reference).equals(experience)) { throw new IllegalStateException("Reference association changed"); }
			String description=runtime?"JSLBot stopped runtime creation":"JSLBot private stopped Experience compile test";
			TaskInventory.Item staged=stagePrivateStoppedScript(connection,root,name,description);
			created=Reindex.id(staged.id()); String key=root+":"+created;
			if (!staged.creator().equalsIgnoreCase(connection.agent())||!staged.description().equals(description)) {
				throw new IllegalStateException("New test creation metadata not verified");
			}
			Map<String,TaskInventory.Item> afterCreate=new TreeMap<>(stoppedUploadScope(connection,root));
			TaskInventory.Item scoped=afterCreate.remove(key);
			if (scoped==null||!sameScriptItem(staged,scoped)) { throw new IllegalStateException("Exact new test item not observed"); }
			verifyUploadScope(originals,afterCreate,null,null);
			phase="compile-pending";
			StoppedUploadRecovery compiled=Layout.JSON.fromJson(uploadStoppedScript(root,root,created,source,true,true,true,experience),
				StoppedUploadRecovery.class);
			compiledAsset=compiled.compiledAsset();
			phase="association-readback";
			String exactRoot=root,exactItem=created,expectedExperience=experience;
			await(()->{
				try {
					String association=associatedExperience(connection,exactRoot,exactItem);
					if (!association.equals(Experience.ZERO)&&!association.equals(expectedExperience)) {
						throw new IllegalStateException("Conflicting Experience association");
					}
					return association.equals(expectedExperience);
				}
				catch (IOException e) { throw new IllegalStateException("Experience association readback unknown"); }
			},refreshTimeoutMillis,"Experience association not verified; no retry");
			TaskInventory.Item observed=requireScript(taskList(root),created);
			ScriptMigration.requirePrivateItem(observed,connection.agent());
			if (!sameScriptItem(staged,observed)||knownAsset(observed.asset())&&!sameAsset(compiled.compiledAsset(),observed.asset())||
			    taskList(root).stream().filter(i->i.name().equals(name)).count()!=1||scriptRunning(root,created)) {
				throw new IllegalStateException("Exact private stopped compiled item not verified");
			}
			Map<String,TaskInventory.Item> finalScope; boolean previousForce=operation.forceInventory;
			operation.forceInventory=true;
			try { finalScope=new TreeMap<>(stoppedUploadScope(connection,root)); }
			finally { operation.forceInventory=previousForce; }
			TaskInventory.Item finalItem=finalScope.remove(key);
			if (finalItem==null||!sameScriptItem(observed,finalItem)||!sameAsset(observed.asset(),finalItem.asset())) {
				throw new IllegalStateException("Final test item changed");
			}
			verifyUploadScope(originals,finalScope,null,null);
			if (!associatedExperience(connection,root,created).equals(experience)||!associatedExperience(connection,root,reference).equals(experience)) {
				throw new IllegalStateException("Final Experience association changed");
			}
			requireAuthorizedExperience(connection,experience); checkStoppedUploadTarget(connection,root,root);
			TaskInventory.Item last=requireScript(taskList(root),created);
			if (!sameScriptItem(observed,last)||!sameAsset(observed.asset(),last.asset())||scriptRunning(root,created)) {
				throw new IllegalStateException("Final exact item/stopped observation changed");
			}
			if (runtime) {
				phase="permissions-pending";
				int desired=referenceItem.nextOwnerMask();
				if ((last.nextOwnerMask()&~desired)!=0||((last.baseMask()&last.ownerMask()&desired)!=desired)) {
					throw new IllegalStateException("New item cannot match reference next-owner permissions");
				}
				TaskInventory.Item intended=new TaskInventory.Item(last.id(),last.parent(),compiled.compiledAsset(),last.creator(),last.owner(),last.group(),
					last.baseMask(),last.ownerMask(),last.groupMask(),last.everyoneMask(),desired,last.groupOwned(),
					last.type(),last.inventoryType(),last.flags(),last.saleType(),last.salePrice(),last.name(),last.description(),last.creationDate());
				ObjectData rootObject=resolve(connection.region(),root); FreshPrim identity=new FreshPrim(rootObject);
				String exactRootId=root,exactCreated=created;
				guardedSend(connection,PrimPackets.taskMetadata(connection.identity(),rootObject.id.value,intended),()->{
					identity.check(connection); checkStoppedUploadTarget(connection,exactRootId,exactRootId);
					TaskInventory.Item current=requireScript(taskList(exactRootId),exactCreated);
					if (!sameScriptItem(last,current)||!sameAsset(last.asset(),current.asset())||scriptRunning(exactRootId,exactCreated)) {
						throw new IllegalStateException("New item changed before permission write");
					}
				},()->{ identity.check(connection); requireStoppedUploadTarget(connection,rootObject,rootObject,true); });
				phase="permissions-readback";
				await(()->sameScriptItem(intended,requireScript(taskList(exactRootId),exactCreated)),refreshTimeoutMillis,
					"New item permission readback unknown or capped");
				TaskInventory.Item permitted=requireScript(taskList(root),created);
				if (!sameScriptItem(intended,permitted)||!sameAsset(last.asset(),permitted.asset())||scriptRunning(root,created)) {
					throw new IllegalStateException("Final permissions or stopped state not verified");
				}
				boolean force=operation.forceInventory; operation.forceInventory=true;
				try { finalScope=new TreeMap<>(stoppedUploadScope(connection,root)); }
				finally { operation.forceInventory=force; }
				TaskInventory.Item checked=finalScope.remove(key);
				if (checked==null||!sameScriptItem(permitted,checked)||!sameAsset(permitted.asset(),checked.asset())) {
					throw new IllegalStateException("Final permitted item not verified");
				}
				verifyUploadScope(originals,finalScope,null,null);
				if (!associatedExperience(connection,root,created).equals(experience)||
				    !associatedExperience(connection,root,reference).equals(experience)) {
					throw new IllegalStateException("Final Experience association changed");
				}
				requireAuthorizedExperience(connection,experience);
			}
			connected(connection);
			return Layout.JSON.toJson(new ExperienceTestResult(root,created,name,experience,preflight.associatedName(),
				runtime?"compiled-stopped-runtime-permissions-experience-verified":"compiled-private-stopped-experience-verified",
				true,true,compiled.assetReadbackVerified(),null));
		} catch (IOException|RuntimeException|AssertionError|StackOverflowError failure) {
			// No source, paths, compiler diagnostics, description hashes or nested exception causes escape.
			if (phase.equals("preflight")) { throw new IOException("Experience test preflight rejected; no writes sent; "+failure.getClass().getSimpleName()); }
			boolean barrierViolation=failure instanceof StoppedUploadFailure upload&&upload.recovery.runningState().startsWith("RUNNING");
			String evidence="";
			if (runtime) {
				List<String> candidates=failure instanceof ScriptMigration.ObservationFailure observed?observed.candidateIds():List.of();
				String asset=failure instanceof StoppedUploadFailure upload?upload.recovery.compiledAsset():compiledAsset;
				Map<String,Object> details=new LinkedHashMap<>();
				details.put("candidateItems",candidates); details.put("compiledAsset",asset);
				evidence=" RuntimeRecovery="+Layout.JSON.toJson(details);
			}
			throw new IOException("Experience test outcome unknown; inspect the unique test name/exact item; never blindly retry, delete or start. "+
				(barrierViolation?"Simulator reported running despite false; callbacks may have executed. ":"")+
				Layout.JSON.toJson(new ExperienceTestResult(root,created,name,experience,null,phase,false,false,false,
					barrierViolation?"STARTUP_BARRIER_VIOLATION":failure.getClass().getSimpleName()))+evidence);
		}
	}
	private void checkStoppedUploadTarget(Connection connection,String rootId,String targetId) {
		connected(connection); ObjectData root=editable(connection.region(),rootId);
		ObjectData target=rootId.equalsIgnoreCase(targetId)?root:editable(connection.region(),targetId);
		requireStoppedUploadTarget(connection,root,target,rootId.equalsIgnoreCase(targetId));
	}
	private void requireStoppedUploadTarget(Connection connection,ObjectData root,ObjectData target,boolean isRoot) {
		connected(connection); requireEditable(connection.region(),root); requireEditable(connection.region(),target);
		if (root.primState.parentId()!=0||root.primState.attachmentState()!=0||
		    !root.fullProperties.owner().equalsIgnoreCase(connection.agent())||
		    !target.fullProperties.owner().equalsIgnoreCase(connection.agent())||
		    target.primState.parentId()!=(isRoot?0:root.id.value)||target.primState.attachmentState()!=0) {
			throw new IllegalArgumentException("Stopped migration upload requires an exact bot-owned Modify prim in the named standalone root");
		}
		connected(connection);
	}
	private Map<String,TaskInventory.Item> stoppedUploadScope(Connection connection,String rootId) {
		ReadOperation operation=readOperation.get();
		MigrationMetrics metrics=operation==null?null:operation.metrics;
		long started=System.nanoTime();
		if (metrics!=null) { metrics.count("scopeReads"); }
		try {
			if (operation!=null&&operation.scopedMigration) {
				return migrationScope(connection,rootId,operation);
			}
			return deepStoppedUploadScope(connection,rootId);
		} finally {
			if (metrics!=null) { metrics.scopeNanos+=System.nanoTime()-started; }
		}
	}
	private List<ObjectData> migrationMembers(Connection connection,String rootId) {
		ObjectData root=resolve(connection.region(),rootId);
		return connection.region().getObjects().stream().map(connection.region()::getObject)
			.filter(p->p==root||p.primState!=null&&p.primState.parentId()==root.id.value).toList();
	}
	private static PrimTracking.State migrationState(PrimTracking.State s) {
		// Create-selected is a delivery hint; absent compressed hover text has no transmitted style.
		Layout.Text text=s.text().value().isEmpty()?new Layout.Text("",new Layout.Vec(0,0,0),0):s.text();
		return new PrimTracking.State(s.uuid(),s.localId(),s.parentId(),s.pcode(),
			s.attachmentState(),s.flags()&~2,s.position(),s.rotation(),s.scale(),s.shape(),s.textureEntry(),text,s.mediaUrl(),0);
	}
	private static PrimTracking.State migrationComparableState(PrimTracking.State before,PrimTracking.RotationEncoding beforeEncoding,
	                                                           PrimTracking.State after,PrimTracking.RotationEncoding afterEncoding) {
		if (!before.rotation().equals(after.rotation())&&rotationQuantizationMatches(before.rotation(),beforeEncoding,
		    after.rotation(),afterEncoding)) {
			return new PrimTracking.State(after.uuid(),after.localId(),after.parentId(),after.pcode(),after.attachmentState(),
				after.flags(),after.position(),before.rotation(),after.scale(),after.shape(),after.textureEntry(),after.text(),after.mediaUrl(),0);
		}
		return after;
	}
	private static boolean rotationQuantizationMatches(Layout.Rotation before,PrimTracking.RotationEncoding beforeEncoding,
	                                                   Layout.Rotation after,PrimTracking.RotationEncoding afterEncoding) {
		int terse=(beforeEncoding==PrimTracking.RotationEncoding.TERSE?1:0)+(afterEncoding==PrimTracking.RotationEncoding.TERSE?1:0);
		if (terse==0||beforeEncoding==null||afterEncoding==null||
		    beforeEncoding==PrimTracking.RotationEncoding.UNKNOWN||afterEncoding==PrimTracking.RotationEncoding.UNKNOWN) { return false; }
		double a=Math.sqrt(before.x()*before.x()+before.y()*before.y()+before.z()*before.z()+before.w()*before.w());
		double b=Math.sqrt(after.x()*after.x()+after.y()*after.y()+after.z()*after.z()+after.w()*after.w());
		if (!(a>0&&b>0)) { return false; }
		double dx=before.x()/a-after.x()/b,dy=before.y()/a-after.y()/b,dz=before.z()/a-after.z()/b,dw=before.w()/a-after.w()/b;
		// Four unsigned 16-bit components each differ by at most one 2/65535 bin before normalization.
		double epsilon=4.0/65535.0;
		double bound=terse*2*Math.sin(Math.asin(epsilon)/2);
		return Math.sqrt(dx*dx+dy*dy+dz*dz+dw*dw)<=Math.nextUp(bound);
	}
	private static String numericStateDrift(PrimTracking.State before,PrimTracking.State after) {
		List<String> values=new ArrayList<>();
		if (!before.position().equals(after.position())) { values.add("position before="+before.position()+" observed="+after.position()); }
		if (!before.rotation().equals(after.rotation())) { values.add("rotation before="+before.rotation()+" observed="+after.rotation()); }
		if (!before.scale().equals(after.scale())) { values.add("scale before="+before.scale()+" observed="+after.scale()); }
		if (before.parentId()!=after.parentId()) { values.add("parentId before="+before.parentId()+" observed="+after.parentId()); }
		if (before.pcode()!=after.pcode()) { values.add("pcode before="+before.pcode()+" observed="+after.pcode()); }
		if (before.attachmentState()!=after.attachmentState()) { values.add("attachmentState before="+before.attachmentState()+" observed="+after.attachmentState()); }
		if (before.flags()!=after.flags()) { values.add("flags before="+before.flags()+" observed="+after.flags()); }
		if (!before.shape().equals(after.shape())) { values.add("shape before="+before.shape()+" observed="+after.shape()); }
		return values.isEmpty()?"":"; "+String.join("; ",values);
	}
	private static ObjectData.Properties migrationProperties(ObjectData object) {
		ObjectData.Properties p=object.fullProperties;
		return new ObjectData.Properties(p.name(),p.description(),p.owner(),p.group(),
			p.creator(),p.lastOwner(),p.ownerMask(),p.groupMask(),p.everyoneMask(),"ObjectProperties",0,null,p.baseMask(),p.nextOwnerMask());
	}
	private static String migrationFieldsChanged(Object before,Object after) {
		var old=Layout.JSON.toJsonTree(before).getAsJsonObject(); var current=Layout.JSON.toJsonTree(after).getAsJsonObject();
		return old.keySet().stream().filter(key->!Objects.equals(old.get(key),current.get(key))).sorted()
			.collect(java.util.stream.Collectors.joining(","));
	}
	private static String fingerprintHash(Object observation) {
		return ScriptMigration.hash(Layout.JSON.toJson(observation).getBytes(StandardCharsets.UTF_8));
	}
	private MigrationCache migrationCache(Connection connection,String root,Map<String,TaskInventory.Item> scripts,
	                                     List<WarmEdits.Binding> bindings) {
		Map<String,MigrationPrim> stamps=new TreeMap<>();
		ReadOperation operation=readOperation.get();
		for (ObjectData object:migrationMembers(connection,root)) {
			String uuid=Reindex.id(object.fullid.toUUIDString());
			PrimTracking.ExtraParams extraParams=object.extraParams;
			PrimTracking.State liveState=object.primState;
			String unavailable=liveState==null||object.fullProperties==null?"missing-complete-observation":
				!object.crcKnown||object.crc==0?"missing-crc":extraParams==null?"missing-extra-parameters":
				object.fullProperties.inventorySerial()==null?"missing-inventory-serial":
				operation!=null&&operation.inventoryAnomalies.contains(uuid)?"inventory-header-serial-mismatch":null;
			if (unavailable!=null) {
				if (operation!=null&&operation.metrics!=null) {
					String reason=unavailable+":"+uuid;
					if (!operation.metrics.escalations.contains(reason)) { operation.metrics.escalations.add(reason); }
					operation.metrics.count("fingerprintIneligible");
				}
				return null;
			}
			stamps.put(uuid,new MigrationPrim(new FreshPrim(object),object.crc,
				object.fullProperties.inventorySerial(),migrationState(liveState),migrationProperties(object),extraParams,liveState.rotationEncoding()));
		}
		MigrationCache cache=new MigrationCache(connection,root,stamps,scripts);
		cache.otherRootItems=operation==null?Map.of():operation.otherRootItems;
		cache.otherTaskItems=operation==null?Map.of():operation.otherTaskItems;
		cache.bindings=bindings==null?migrationBindings(root):bindings;
		if (!cache.bindings.stream().map(b->Reindex.id(b.uuid())).collect(java.util.stream.Collectors.toSet()).equals(stamps.keySet())||
		    cache.bindings.size()!=stamps.size()) {
			throw new StoppedGuardFailure("Fingerprint link bindings do not match refreshed membership");
		}
		return cache;
	}
	private String migrationMismatch(Connection connection,String root,MigrationCache cache) {
		if (!cache.connection.equals(connection)) { return "connection-or-login-changed"; }
		List<ObjectData> members=migrationMembers(connection,root);
		if (!members.stream().map(p->Reindex.id(p.fullid.toUUIDString())).collect(java.util.stream.Collectors.toSet()).equals(cache.prims.keySet())) {
			return "linkset-membership-changed";
		}
		for (var entry:cache.prims.entrySet()) {
			MigrationPrim stamp=entry.getValue();
			stamp.identity().check(connection);
			ObjectData object=stamp.identity().object();
			if (!object.crcKnown||object.crc==0) { return "missing-crc:"+entry.getKey(); }
			if (object.extraParams==null) { return "missing-extra-parameters:"+entry.getKey(); }
			if (!stamp.extraParams().equals(object.extraParams)) { return "extra-parameters-changed:"+entry.getKey(); }
			if (object.fullProperties.inventorySerial()==null) { return "missing-inventory-serial:"+entry.getKey(); }
			if (conflictingUpdateOwner(object,connection.agent())) { return "conflicting-update-owner:"+entry.getKey(); }
			PrimTracking.State liveState=object.primState, state=migrationState(liveState);
			PrimTracking.State comparable=migrationComparableState(stamp.state(),stamp.rotationEncoding(),state,liveState.rotationEncoding());
			ObjectData.Properties properties=migrationProperties(object);
			if (!comparable.equals(stamp.state())) {
				return "observed-prim-drift:"+entry.getKey()+":state."+migrationFieldsChanged(stamp.state(),comparable)+
					numericStateDrift(stamp.state(),comparable);
			}
			if (!properties.equals(stamp.properties())) {
				return "observed-prim-drift:"+entry.getKey()+":properties."+migrationFieldsChanged(stamp.properties(),properties);
			}
			// Root inventory is intentionally mutable; its fresh item readback is checked by the orchestration.
			if (!entry.getKey().equals(root)&&(object.crc!=stamp.crc()||
			    !Objects.equals(object.fullProperties.inventorySerial(),stamp.serial()))) {
				return "crc-or-inventory-serial-changed:"+entry.getKey();
			}
		}
		return null;
	}
	private Map<String,TaskInventory.Item> migrationScope(Connection connection,String root,ReadOperation operation) {
		boolean first=operation.migration==null,boundary=operation.boundary;
		MigrationCache cache=first?migrationCaches.remove(root):operation.migration;
		operation.boundary=false;
		String mismatch=null;
		if (cache!=null) {
			connected(connection);
			mismatch=migrationMismatch(connection,root,cache);
			if (mismatch==null) {
				List<ObjectData> members=migrationMembers(connection,root);
				refresh(connection.region(),boundary?members:List.of(resolve(connection.region(),root)));
				operation.batch=readBatch(connection,members);
				mismatch=migrationMismatch(connection,root,cache);
				ObjectData rootObject=resolve(connection.region(),root);
				MigrationPrim rootStamp=cache.prims.get(root);
				if (mismatch==null&&first&&(rootObject.crc!=rootStamp.crc()||
				    !Objects.equals(rootObject.fullProperties.inventorySerial(),rootStamp.serial()))) { mismatch="root-crc-or-inventory-serial-changed"; }
				if (mismatch==null&&boundary&&!cache.bindings.equals(migrationBindings(root))) { mismatch="logical-link-bindings-changed"; }
			}
			if (mismatch==null) {
				Map<String,TaskInventory.Item> result=new TreeMap<>(cache.scripts);
				result.keySet().removeIf(k->k.startsWith(root+":"));
				List<TaskInventory.Item> rootItems=taskList(root);
				operation.otherRootItems=otherItems(rootItems);
				if (!cache.otherRootItems.equals(operation.otherRootItems)||operation.inventoryAnomalies.contains(root)) {
					throw new StoppedGuardFailure("Root inventory changed outside the checked script mutations; full revalidation required");
				}
				for (TaskInventory.Item script:rootItems) {
					if (script.script()&&result.put(root+":"+Reindex.id(script.id()),script)!=null) {
						throw new StoppedGuardFailure("Duplicate root script identity during warm verification");
					}
				}
				if (first) { verifyUploadScope(cache.scripts,result,null,null); }
				Map<String,TaskInventory.Item> queried=boundary?result:new TreeMap<>();
				if (!boundary) {
					for (var entry:result.entrySet()) {
						if (entry.getKey().startsWith(root+":")&&
						    (entry.getValue().name().equals("JSLPrimCapture")||!entry.getValue().equals(cache.scripts.get(entry.getKey())))) {
							queried.put(entry.getKey(),entry.getValue());
						}
					}
				}
				verifyStoppedStates(root,queried);
				cache.scripts=Map.copyOf(result);
				operation.migration=cache;
				countMigration(boundary?"fingerprintBoundaryReads":"scopedRootReads");
				return result;
			}
			countMigration("fingerprintEscalations");
			if (operation.metrics!=null) { operation.metrics.escalations.add(mismatch); }
		}
		operation.migration=null; operation.batch=null;
		boolean cold=canRevalidateCold(operation,cache);
		boolean forceInventory=operation.forceInventory;
		Map<String,TaskInventory.Item> scope;
		try {
			operation.forceInventory|=cold;
			scope=deepStoppedUploadScope(connection,root);
		} finally { operation.forceInventory=forceInventory; }
		if (cache!=null) {
			if (first) { verifyUploadScope(cache.scripts,scope,null,null); }
			if (cold) {
				verifyUploadScope(cache.scripts,scope,null,null);
				if (!cache.otherTaskItems.equals(operation.otherTaskItems)) {
					throw new StoppedGuardFailure("Cold fingerprint revalidation found changed non-script inventory; no upload sent");
				}
				MigrationCache fresh=migrationCache(connection,root,scope,null);
				if (fresh==null||!fresh.prims.keySet().equals(cache.prims.keySet())||!fresh.bindings.equals(cache.bindings)) {
					throw new StoppedGuardFailure("Cold fingerprint revalidation could not verify exact membership/bindings; no upload sent");
				}
				for (var entry:cache.prims.entrySet()) {
					MigrationPrim old=entry.getValue(),now=fresh.prims.get(entry.getKey());
					old.identity().check(connection);
					PrimTracking.State comparable=migrationComparableState(old.state(),old.rotationEncoding(),now.state(),now.rotationEncoding());
					if (old.identity().object()!=now.identity().object()||
					    !old.state().equals(comparable)||
					    !old.properties().equals(now.properties())||
					    !(old.extraParams().equals(now.extraParams())||old.extraParams().types().isEmpty()&&now.extraParams().types().isEmpty())) {
						throw new StoppedGuardFailure("Cold fingerprint revalidation found persistent property/ExtraParams drift; no upload sent: "+
							entry.getKey()+"; initial="+mismatch+numericStateDrift(old.state(),comparable));
					}
				}
				String unsettled=migrationMismatch(connection,root,fresh);
				if (unsettled!=null) { throw new StoppedGuardFailure("Cold fingerprint did not settle after revalidation: "+unsettled); }
				operation.coldRevalidated=true; operation.migration=fresh;
				operation.batch=readBatch(connection,migrationMembers(connection,root));
				countMigration("coldFingerprintRevalidations"); return scope;
			}
			verifyMigrationExtras(cache);
			if (cache.baseline==null) {
				throw new StoppedGuardFailure("Stopped fingerprint mismatch; next operation requires fresh scope registration; inspect any uncertain upload before retry: "+mismatch);
			}
			verifyMigrationLayout(cache.baseline,operation.metrics);
			WarmEdits.checkBindings(cache.baseline,migrationBindings(root));
		}
		operation.batch=readBatch(connection,migrationMembers(connection,root));
		operation.migration=migrationCache(connection,root,scope,null);
		if (cache==null&&operation.stoppedInPlace&&!operation.uploadAttempted&&operation.coldRegistration==null) {
			operation.coldRegistration=operation.migration;
		}
		if (operation.migration!=null&&cache!=null) {
			operation.migration.baseline=cache.baseline; operation.migration.baselineSha256=cache.baselineSha256;
		}
		return scope;
	}
	private static boolean canRevalidateCold(ReadOperation operation,MigrationCache cache) {
		return cache!=null&&operation.stoppedInPlace&&!operation.uploadAttempted&&!operation.coldRevalidated&&
			cache==operation.coldRegistration&&cache.baseline==null;
	}
	private void finishMigrationCache(ReadOperation operation,Map<String,TaskInventory.Item> scripts) {
		if (operation.migration==null) { return; }
		String mismatch=migrationMismatch(operation.connection,operation.migration.root,operation.migration);
		if (mismatch!=null) { throw new StoppedGuardFailure("Fingerprint changed before completion: "+mismatch); }
		MigrationCache next=migrationCache(operation.connection,operation.migration.root,scripts,operation.migration.bindings);
		if (next==null) { return; }
		next.baseline=operation.migration.baseline; next.baselineSha256=operation.migration.baselineSha256;
		next.parentRevision=operation.migration.revision; operation.migration=next;
		if (migrationCaches.size()>=32) { migrationCaches.clear(); }
		migrationCaches.put(next.root,next);
	}
	private void checkMigrationBeforeWrite() {
		ReadOperation operation=readOperation.get();
		if (operation==null||!operation.scopedMigration||operation.migration==null) { return; }
		String mismatch=migrationMismatch(operation.connection,operation.migration.root,operation.migration);
		if (mismatch!=null&&canRevalidateCold(operation,operation.migration)) {
			Map<String,TaskInventory.Item> expected=operation.migration.scripts;
			verifyUploadScope(expected,stoppedUploadScope(operation.connection,operation.migration.root),null,null); return;
		}
		if (mismatch!=null) { throw new StoppedGuardFailure("Fingerprint changed before mutation; full revalidation required: "+mismatch); }
	}
	private ScriptMigration.Fingerprint migrationTag(ReadOperation operation) {
		MigrationCache cache=operation.migration;
		if (cache==null) { return new ScriptMigration.Fingerprint(1,null,null,"unavailable-requires-full-read",null,List.of(),Map.of(),null,null); }
		Map<String,ScriptMigration.PrimFingerprint> prims=new TreeMap<>();
		cache.prims.forEach((id,stamp)->prims.put(id,new ScriptMigration.PrimFingerprint(Integer.toUnsignedLong(stamp.crc()),
			stamp.serial(),fingerprintHash(stamp.state()),fingerprintHash(stamp.properties()),stamp.extraParams())));
		return new ScriptMigration.Fingerprint(1,cache.revision,cache.parentRevision==null?"registration":cache.parentRevision,
			"warm-observed-not-cold-trusted",cache.root,cache.bindings,prims,ScriptMigration.hash(Layout.JSON.toJson(
				cache.scripts.entrySet().stream().collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,
					e->Map.of("identity",ScriptMigration.identity(e.getValue()),"asset",knownAsset(e.getValue().asset())?e.getValue().asset():"unknown"))))
				.getBytes(StandardCharsets.UTF_8)),
			"Per-object cache tokens, observed properties and raw ExtraParams hashes, not asset/source checksums or continuous script-state proof");
	}
	private void verifyMigrationLayout(Layout.Snapshot baseline,MigrationMetrics metrics) {
		long started=System.nanoTime();
		if (metrics!=null) { metrics.count("fullCaptures"); }
		try { Reindex.verify(baseline,captureHUD(baseline.root(),baseline.runtimeState()),List.of()); }
		finally { if (metrics!=null) { metrics.captureNanos+=System.nanoTime()-started; } }
	}
	private static void verifyMigrationExtras(MigrationCache cache) {
		for (var entry:cache.prims.entrySet()) {
			if (!entry.getValue().extraParams().equals(entry.getValue().identity().object().extraParams)) {
				throw new StoppedGuardFailure("Extra parameters differ after deep read; full registration required before retry: "+entry.getKey());
			}
		}
	}
	private String registerMeasuredCapture(Connection connection,Layout.Snapshot snapshot,String sha256) {
		String root=Reindex.id(snapshot.root());
		measuredCaptures.remove(root); connected(connection);
		if (snapshot.wearer()!=null||snapshot.attachmentPoint()!=0||snapshot.region()!=connection.region().handle()) {
			return "unavailable:not-standalone-in-current-region";
		}
		List<WarmEdits.Binding> bindings=snapshot.prims().stream().map(p->new WarmEdits.Binding(p.uuid(),p.faceCount())).toList();
		MigrationCache fingerprint=migrationCache(connection,root,Map.of(),bindings);
		if (fingerprint==null) { return "unavailable:incomplete-fingerprint"; }
		for (Layout.Prim prim:snapshot.prims()) {
			ObjectData object=resolve(connection.region(),prim.uuid());
			PrimTracking.State state=object.primState;
			if (prim.localId()!=Integer.toUnsignedLong(object.id.value)||state==null||
			    !near(prim.position(),state.position(),.0001)||!near(prim.scale(),state.scale(),.0001)||
			    !near(prim.rotation(),state.rotation(),.0001)||
			    !Objects.equals(prim.textureEntry(),state.textureEntry())||!Objects.equals(prim.mediaUrl(),state.mediaUrl())) {
				return "unavailable:capture-observation-drift:"+prim.uuid();
			}
			List<Layout.Face> faces;
			try { faces=new TextureEntry(Base64.getDecoder().decode(state.textureEntry())).faces(prim.faceCount()); }
			catch (IllegalArgumentException failure) { return "unavailable:unreadable-texture-entry:"+prim.uuid(); }
			Layout.Prim observed=new Layout.Prim(prim.link(),prim.uuid(),prim.localId(),object.fullProperties.name(),
				object.fullProperties.description(),state.position(),state.rotation(),state.scale(),state.shape(),
				prim.faceCount(),faces,state.text(),state.textureEntry(),state.mediaUrl());
			try {
				verifyEdit(observed,new Layout.Edit("update",prim.link(),prim.uuid(),prim.name(),prim.description(),prim.position(),
					prim.rotation(),prim.scale(),prim.shape(),prim.faces(),prim.text()));
			} catch (IllegalStateException failure) { return "unavailable:capture-properties-disagree:"+prim.uuid(); }
		}
		String mismatch=migrationMismatch(connection,root,fingerprint);
		if (mismatch!=null) { return "unavailable:"+mismatch; }
		MigrationCache stopped=migrationCaches.get(root);
		if (stopped!=null&&migrationMismatch(connection,root,stopped)!=null) { migrationCaches.remove(root,stopped); }
		if (measuredCaptures.size()>=32) { measuredCaptures.clear(); }
		measuredCaptures.put(root,new MeasuredCapture(sha256,snapshot,fingerprint));
		return "registered-same-process-not-cold-trusted";
	}
	private boolean reuseMeasuredCapture(Connection connection,String root,Layout.Snapshot baseline,String sha256,
	                                    MigrationCache cache,MigrationMetrics metrics) {
		MeasuredCapture capture=measuredCaptures.get(root);
		if (capture==null) { return false; }
		String mismatch=!capture.sha256().equals(sha256)||!capture.snapshot().equals(baseline)?"baseline-sha256-mismatch":
			migrationMismatch(connection,root,capture.fingerprint());
		if (mismatch==null&&!cache.bindings.equals(capture.fingerprint().bindings)) { mismatch="logical-link-bindings-changed"; }
		MigrationPrim stamp=capture.fingerprint().prims.get(root);
		if (mismatch==null&&(stamp.identity().object().crc!=stamp.crc()||
		    !Objects.equals(stamp.identity().object().fullProperties.inventorySerial(),stamp.serial()))) {
			mismatch="root-crc-or-inventory-serial-changed";
		}
		if (mismatch!=null) {
			measuredCaptures.remove(root,capture);
			metrics.count("captureCacheEscalations"); metrics.escalations.add("captured-baseline-"+mismatch);
			verifyMigrationExtras(capture.fingerprint());
			return false;
		}
		cache.baseline=baseline; cache.baselineSha256=sha256;
		metrics.count("cachedCaptureReuses"); return true;
	}
	private Map<String,TaskInventory.Item> deepStoppedUploadScope(Connection connection,String rootId) {
		countMigration("deepScopeReads");
		List<ObjectData> members=migrationMembers(connection,rootId);
		countMigration("scopeHelperProbes");
		Capture.Meta meta=probeHelper(rootId);
		if (meta.count()!=members.size()||meta.attachmentPoint()!=0||!meta.root().equalsIgnoreCase(rootId)) {
			throw new StoppedGuardFailure("Complete standalone script scope unavailable; no safe startup barrier");
		}
		return batchedReads(connection,members,null,()->stoppedUploadMembers(connection,rootId,members));
	}
	private Map<String,TaskInventory.Item> stoppedUploadMembers(Connection connection,String rootId,List<ObjectData> members) {
		Map<String,TaskInventory.Item> result=new TreeMap<>(),others=new TreeMap<>(); int helpers=0;
		for (ObjectData p:members) {
			String uuid=Reindex.id(p.fullid.toUUIDString()); checkStoppedUploadTarget(connection,rootId,uuid);
			List<TaskInventory.Item> items=taskList(uuid);
			ReadOperation operation=readOperation.get();
			if (operation!=null&&operation.scopedMigration&&uuid.equals(rootId)) { operation.otherRootItems=otherItems(items); }
			otherItems(items).forEach((id,item)->others.put(uuid+":"+id,item));
			for (TaskInventory.Item script:items) {
				if (!script.script()) { continue; }
				String key=uuid+":"+Reindex.id(script.id());
				if (result.put(key,script)!=null) { throw new StoppedGuardFailure("Duplicate script identity in stopped-upload scope"); }
				boolean helper=uuid.equals(rootId)&&script.name().equals("JSLPrimCapture");
				if (helper) { helpers++; }
			}
		}
		if (helpers!=1) { throw new StoppedGuardFailure("Unique unchanged root capture helper unavailable"); }
		verifyStoppedStates(rootId,result);
		if (readOperation.get()!=null) { readOperation.get().otherTaskItems=Map.copyOf(others); }
		return result;
	}
	private static Map<String,TaskInventory.Item> otherItems(List<TaskInventory.Item> items) {
		Map<String,TaskInventory.Item> result=new TreeMap<>();
		for (TaskInventory.Item item:items) {
			if (!item.script()&&result.put(Reindex.id(item.id()),item)!=null) { throw new IllegalStateException("Duplicate non-script task item"); }
		}
		return Map.copyOf(result);
	}
	private static final class ScopeStateFailure extends StoppedGuardFailure {
		final String key;
		final boolean runtimeRunning;
		ScopeStateFailure(String key,Boolean running,boolean helper) {
			super("Startup barrier requires only root capture helper running; offending script "+key);
			this.key=key; runtimeRunning=Boolean.TRUE.equals(running)&&!helper;
		}
	}
	private void verifyStoppedStates(String rootId,Map<String,TaskInventory.Item> scripts) {
		Map<String,Boolean> states=scriptRunningBatch(scripts);
		for (var entry:scripts.entrySet()) {
			boolean helper=entry.getKey().startsWith(rootId+":")&&entry.getValue().name().equals("JSLPrimCapture");
			Boolean running=states.get(entry.getKey());
			if (running==null||running!=helper) {
				ReadOperation operation=readOperation.get();
				if (operation!=null&&operation.metrics!=null) { operation.metrics.escalations.add("script-state-barrier:"+entry.getKey()); }
				throw new ScopeStateFailure(entry.getKey(),running,helper);
			}
		}
	}
	private static void verifyUploadScope(Map<String,TaskInventory.Item> before,Map<String,TaskInventory.Item> after,
	                                      String changed,String asset) {
		if (!before.keySet().equals(after.keySet())) { throw new StoppedGuardFailure("Task script membership changed during stopped upload"); }
		for (var entry:before.entrySet()) {
			TaskInventory.Item now=after.get(entry.getKey());
			boolean hiddenReplacement=entry.getKey().equals(changed)&&!knownAsset(now.asset());
			if (!sameScriptItem(entry.getValue(),now)||!hiddenReplacement&&
			    !sameAsset(entry.getKey().equals(changed)?asset:entry.getValue().asset(),now.asset())) {
				throw new StoppedGuardFailure("Unexpected script/helper identity or asset change: "+entry.getKey());
			}
		}
	}
	private static boolean knownAsset(String asset) { return asset!=null&&!asset.equals("00000000-0000-0000-0000-000000000000"); }
	private static List<String> uploadIdentityLimitations(Map<String,TaskInventory.Item> scope,boolean readback) {
		List<String> limitations=new ArrayList<>();
		if (scope.values().stream().anyMatch(i->!knownAsset(i.asset()))) {
			limitations.add("Hidden/null script or helper asset IDs are unknown, not proof of unchanged source; "+
				"observable item/name/permission/running-state and authenticated helper checks apply. No other script/helper is written.");
		}
		if (!readback) { limitations.add("Compiled asset binding relies on the targeted UpdateScriptTask acknowledgement; "+
			"independent task asset readback is hidden/unverified. No protected source is fetched or permissions changed."); }
		return List.copyOf(limitations);
	}
	public record ScriptSource(String name,String item,String file,String sha256) {}
	public record ScriptManifest(int version,String root,String baseline,String baselineSha256,List<ScriptSource> scripts) {}
	public synchronized String migrateRemainingScript(RemainingScriptMigration.Plan plan,byte[] source,boolean execute,
	                                                  boolean confirmReplace,boolean confirmNextOwner,String previewHash,
	                                                  Path migrationFile) throws Exception {
		String text=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(source)).toString(); source(text);
		if (execute) {
			require(confirmReplace,"confirmReplace"); require(confirmNextOwner,"confirmNextOwner");
			if (migrationFile==null||Files.exists(migrationFile)) { throw new IllegalArgumentException("New recovery journal required"); }
		}
		Connection connection=connection(); Inventory inventory=inventory();
		ReadOperation previous=readOperation.get(),operation=new ReadOperation(connection); operation.mutableInventoryRoot=plan.target();
		readOperation.set(operation);
		try {
			RemainingScriptMigration.Backend backend=new RemainingScriptMigration.Backend() {
				private ObjectData root,target;
				private FreshPrim rootIdentity,targetIdentity;
				public String agent() { return connection.agent(); }
				public void prepare() {
					connected(connection); root=resolve(connection.region(),plan.root()); target=resolve(connection.region(),plan.target());
					List<ObjectData> members=root==target?List.of(root):List.of(root,target);
					refresh(connection.region(),members); ownedStandalone(connection,root,0x4000);
					requireStoppedUploadTarget(connection,root,target,root==target);
					if (target.primState.pcode()!=9||conflictingUpdateOwner(target,connection.agent())) {
						throw new RemainingScriptMigration.Failure("TARGET_IDENTITY_OR_OWNERSHIP_CONFLICT");
					}
					rootIdentity=new FreshPrim(root); targetIdentity=new FreshPrim(target);
					operation.batch=readBatch(connection,members);
				}
				private void guard() {
					connected(connection); rootIdentity.check(connection); targetIdentity.check(connection);
					ownedStandalone(connection,root,0x4000); requireStoppedUploadTarget(connection,root,target,root==target);
					if (target.primState.pcode()!=9||conflictingUpdateOwner(target,connection.agent())) {
						throw new RemainingScriptMigration.Failure("TARGET_IDENTITY_OR_OWNERSHIP_CONFLICT");
					}
				}
				public List<TaskInventory.Item> targetItems() { guard(); return taskList(plan.target()); }
				public List<TaskInventory.Item> folderItems(String folder) throws IOException {
					guard(); List<TaskInventory.Item> result=inventory.refreshPrimFolderItems(new LLUUID(folder)); guard(); return result;
				}
				public boolean running(String item) { guard(); boolean value=scriptRunning(plan.target(),item); guard(); return value; }
				public Experience.MetadataObservation association(String item) {
					try {
						guard(); LLSDMap response=experienceRequest(connection.region(),"GetMetadata","",Experience.metadataRequest(plan.target(),item));
						guard(); return Experience.observeMetadata(response);
					}
					catch (IOException|RuntimeException failure) { throw new RemainingScriptMigration.Failure("EXPERIENCE_OBSERVATION_UNKNOWN"); }
				}
				public void authorize(String experience) {
					try { guard(); requireAuthorizedExperience(connection,experience); guard(); }
					catch (IOException|RuntimeException failure) { throw new RemainingScriptMigration.Failure("EXPERIENCE_AUTHORIZATION_UNKNOWN_OR_DENIED"); }
				}
				public void copy(String item,String folder) { copy(item,folder,null); }
				public void copy(String item,String folder,Consumer<Packet.Transmission> observer) {
					moveTaskInventory(connection,target.id,item,folder,this::guard,observer);
				}
				public void create(String name) {
					guardedSend(connection,PrimPackets.newScript(connection.identity(),target.id.value,plan.target(),name,
						"JSLBot stopped migration staging",(int)(System.currentTimeMillis()/1000)),this::guard);
				}
				public String compile(String item,byte[] bytes,String experience) throws IOException {
					guard(); LLSDMap request=new LLSDMap();
					request.put("task_id",new LLSDUUID(new LLUUID(plan.target())));
					request.put("item_id",new LLSDUUID(new LLUUID(item))); request.put("target",new LLSDString("mono"));
					request.put("is_script_running",new LLSDBoolean(false));
					if (!experience.equals(Experience.ZERO)) { request.put("experience",new LLSDUUID(new LLUUID(experience))); }
					LLSDMap response=uploadTaskScript(connection.region(),request,bytes); guard();
					if (response==null||!"complete".equals(response.get("state")==null?null:response.get("state").toString())||
					    !(response.get("compiled") instanceof LLSDBoolean compiled)||!compiled.get()||
					    !(response.get("new_asset") instanceof LLSDUUID asset)) {
						throw new IOException("Compilation was not confirmed");
					}
					String value=Reindex.id(asset.toLLUUID().toUUIDString());
					if (value.equals(Experience.ZERO)) { throw new IOException("Compiled asset missing"); }
					return value;
				}
				public void remove(String item) {
					RemoveTaskInventory packet=new RemoveTaskInventory(bot);
					packet.binventorydata.vlocalid=target.id; packet.binventorydata.vitemid=new LLUUID(item);
					guardedSend(connection,packet,this::guard);
				}
				public void install(TaskInventory.Item item,String asset,String name,String description) {
					TaskInventory.Item updated=new TaskInventory.Item(item.id(),item.parent(),asset,item.creator(),item.owner(),item.group(),
						item.baseMask(),item.ownerMask(),item.groupMask(),item.everyoneMask(),item.nextOwnerMask()|RemainingScriptMigration.RECIPIENT_BITS,
						item.groupOwned(),item.type(),item.inventoryType(),item.flags(),item.saleType(),item.salePrice(),name,description,item.creationDate());
					guardedSend(connection,PrimPackets.taskMetadata(connection.identity(),target.id.value,updated),this::guard);
				}
				public void journal(RemainingScriptMigration.Recovery state,boolean create) { Prims.journal(migrationFile,state,create); }
			};
			if (!execute) { return Layout.JSON.toJson(RemainingScriptMigration.preview(plan,source,backend)); }
			return Layout.JSON.toJson(RemainingScriptMigration.run(plan,source,previewHash,backend,refreshTimeoutMillis));
		} finally { if (previous==null) { readOperation.remove(); } else { readOperation.set(previous); } }
	}
	public synchronized String migrateScriptsFast(ScriptManifest manifest,String backupFolder,Path priorJournal,
	                                             boolean execute,boolean confirmReplace,String previewHash,Path migrationFile,
	                                             String experience,int nextOwnerBits,boolean confirmNextOwner) throws Exception {
		if (manifest.version()!=1||manifest.scripts()==null||priorJournal==null) { throw new IllegalArgumentException("Manifest and prior journal required"); }
		String root=Reindex.id(manifest.root()),folder=Reindex.id(backupFolder),selectedExperience=Reindex.id(experience);
		byte[] baselineBytes=Files.readAllBytes(Path.of(manifest.baseline()));
		if (!ScriptMigration.hash(baselineBytes).equals(manifest.baselineSha256())) { throw new IllegalArgumentException("Baseline hash mismatch"); }
		Layout.Snapshot baseline=Layout.parse(new String(baselineBytes,StandardCharsets.UTF_8),Layout.Snapshot.class);
		if (!baseline.root().equalsIgnoreCase(root)||baseline.attachmentPoint()!=0||baseline.wearer()!=null||
		    !baseline.runtimeState().equals("reindexed-awaiting-script-migration")) {
			throw new IllegalArgumentException("Measured standalone reindexed baseline required");
		}
		Map<String,byte[]> sources=new HashMap<>(); List<ScriptMigration.Entry> entries=new ArrayList<>();
		for (ScriptSource input:manifest.scripts()) {
			if (!input.file().toLowerCase(Locale.ROOT).endsWith(".lsl")) { throw new IllegalArgumentException("Only preprocessed LSL accepted"); }
			byte[] bytes=Files.readAllBytes(Path.of(input.file()));
			source(StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString());
			if (!ScriptMigration.hash(bytes).equals(input.sha256())) { throw new IllegalArgumentException("Source hash mismatch"); }
			sources.put(Reindex.id(input.item()),bytes); entries.add(new ScriptMigration.Entry(input.name(),input.item(),input.sha256()));
		}
		ScriptMigration.Plan plan=new ScriptMigration.Plan(root,manifest.baselineSha256(),entries,selectedExperience,nextOwnerBits);
		byte[] priorBytes=Files.readAllBytes(priorJournal);
		String[] lines=new String(priorBytes,StandardCharsets.UTF_8).strip().split("\\R");
		ScriptMigration.Recovery prior=Layout.parse(lines[lines.length-1],ScriptMigration.Recovery.class);
		String priorHash=ScriptMigration.hash(priorBytes),digest=FastScriptMigration.previewHash(plan,folder,priorHash);
		if (execute) {
			require(confirmReplace,"confirmReplace");
			if (nextOwnerBits!=0) { require(confirmNextOwner,"confirmNextOwner"); }
			if (!digest.equals(previewHash)||migrationFile==null||Files.exists(migrationFile)) {
				throw new IllegalArgumentException("Matching fast preview and new migration journal required");
			}
		}
		Connection connection=connection(); Inventory inventory=inventory();
		ReadOperation previous=readOperation.get(),operation=new ReadOperation(connection); operation.mutableInventoryRoot=root;
		readOperation.set(operation);
		try {
			FastScriptMigration.Backend backend=new FastScriptMigration.Backend() {
				private ObjectData object;
				private FreshPrim identity;
				public String agent() { return connection.agent(); }
				public void prepare() {
					connected(connection); object=resolve(connection.region(),root);
					refresh(connection.region(),List.of(object)); requireStoppedUploadTarget(connection,object,object,true);
					if (object.primState.pcode()!=9||conflictingUpdateOwner(object,connection.agent())) {
						throw new IllegalStateException("Root identity or ownership conflicts with fresh update");
					}
					identity=new FreshPrim(object); operation.batch=readBatch(connection,List.of(object));
				}
				private void guard() {
					connected(connection); identity.check(connection); requireStoppedUploadTarget(connection,object,object,true);
					if (object.primState.pcode()!=9||conflictingUpdateOwner(object,connection.agent())) {
						throw new IllegalStateException("Root identity or ownership changed");
					}
				}
				public List<TaskInventory.Item> rootItems() { guard(); return taskList(root); }
				public List<TaskInventory.Item> backupItems(String id) throws IOException {
					guard(); return inventory.refreshPrimFolderItems(new LLUUID(id));
				}
				public void create(String name) {
					guardedSend(connection,PrimPackets.newScript(connection.identity(),object.id.value,root,name,
						"JSLBot stopped migration staging",(int)(System.currentTimeMillis()/1000)),this::guard);
				}
				public boolean running(String item) { guard(); return scriptRunning(root,item); }
				public String compile(String item,byte[] bytes,String selected) throws IOException {
					guard(); requireAuthorizedExperience(connection,selected); guard();
					LLSDMap request=new LLSDMap(); request.put("task_id",new LLSDUUID(new LLUUID(root)));
					request.put("item_id",new LLSDUUID(new LLUUID(item))); request.put("target",new LLSDString("mono"));
					request.put("is_script_running",new LLSDBoolean(false)); request.put("experience",new LLSDUUID(new LLUUID(selected)));
					LLSDMap result=uploadTaskScript(connection.region(),request,bytes); guard();
					if (result==null||!"complete".equals(result.get("state")==null?null:result.get("state").toString())||
					    !(result.get("compiled") instanceof LLSDBoolean compiled)||!compiled.get()||
					    !(result.get("new_asset") instanceof LLSDUUID asset)) {
						throw new IOException("Compilation was not confirmed");
					}
					String value=Reindex.id(asset.toLLUUID().toUUIDString());
					if (value.equals(Experience.ZERO)) { throw new IOException("Compiled asset missing"); }
					return value;
				}
				public String association(String item) throws IOException { guard(); return associatedExperience(connection,root,item); }
				public void remove(String item) {
					RemoveTaskInventory packet=new RemoveTaskInventory(bot);
					packet.binventorydata.vlocalid=object.id; packet.binventorydata.vitemid=new LLUUID(item);
					guardedSend(connection,packet,this::guard);
				}
				public void install(TaskInventory.Item item,String asset,String name,String description,int bits) {
					TaskInventory.Item intended=new TaskInventory.Item(item.id(),item.parent(),asset,item.creator(),item.owner(),item.group(),
						item.baseMask(),item.ownerMask(),item.groupMask(),item.everyoneMask(),item.nextOwnerMask()|bits,item.groupOwned(),
						item.type(),item.inventoryType(),item.flags(),item.saleType(),item.salePrice(),name,description,item.creationDate());
					guardedSend(connection,PrimPackets.taskMetadata(connection.identity(),object.id.value,intended),this::guard);
				}
				public void journal(FastScriptMigration.Recovery state,boolean create) { Prims.journal(migrationFile,state,create); }
			};
			requireAuthorizedExperience(connection,selectedExperience);
			if (!execute) {
				backend.prepare();
				FastScriptMigration.validateBackups(plan,folder,prior,backend.rootItems(),backend.backupItems(folder),connection.agent());
				return Layout.JSON.toJson(Map.of("preview",true,"previewHash",digest,"root",root,"backupFolder",folder,
					"experience",selectedExperience,"nextOwnerBits",nextOwnerBits,"items",
					entries.stream().map(e->Map.of("name",e.name(),"item",e.item())).toList(),
					"warning","Root-only fast mode does not audit geometry, other prims or running originals; hidden assets cannot independently prove source equivalence."));
			}
			migrationCaches.remove(root);
			return Layout.JSON.toJson(FastScriptMigration.run(plan,folder,priorHash,previewHash,prior,sources,backend,refreshTimeoutMillis));
		} finally { if (previous==null) { readOperation.remove(); } else { readOperation.set(previous); } }
	}
	public synchronized String migrateScripts(ScriptManifest manifest,String backupParent,boolean execute,
	                                         boolean confirmReplace,String previewHash,Path migrationFile,
	                                         String experience,int nextOwnerBits,boolean confirmNextOwner) throws Exception {
		experience=Reindex.id(experience);
		if (experience.equals(Experience.ZERO)||(nextOwnerBits&~0xe000)!=0) {
			throw new IllegalArgumentException("Explicit nonzero Experience and valid next-owner bits required");
		}
		if (execute&&nextOwnerBits!=0) { require(confirmNextOwner,"confirmNextOwner"); }
		final String selectedExperience=experience;
		if (manifest.version()!=1||manifest.scripts()==null) { throw new IllegalArgumentException("Script manifest version 1 required"); }
		String root=Reindex.id(manifest.root()),parent=Reindex.id(backupParent);
		byte[] baselineBytes=Files.readAllBytes(Path.of(manifest.baseline()));
		if (!ScriptMigration.hash(baselineBytes).equals(manifest.baselineSha256())) { throw new IllegalArgumentException("Measured baseline hash mismatch"); }
		Layout.Snapshot baseline=Layout.parse(new String(baselineBytes,StandardCharsets.UTF_8),Layout.Snapshot.class);
		if (!baseline.root().equalsIgnoreCase(root)||baseline.attachmentPoint()!=0||baseline.wearer()!=null||
		    !baseline.runtimeState().equals("reindexed-awaiting-script-migration")) {
			throw new IllegalArgumentException("Use the final measured standalone reindexed-awaiting-script-migration snapshot, not a guessed pre-link map");
		}
		Map<String,byte[]> sources=new HashMap<>(); List<ScriptMigration.Entry> entries=new ArrayList<>();
		for (ScriptSource source:manifest.scripts()) {
			if (!source.file().toLowerCase(Locale.ROOT).endsWith(".lsl")) { throw new IllegalArgumentException("Only preprocessed LSL source files are accepted"); }
			byte[] bytes=Files.readAllBytes(Path.of(source.file()));
			String text=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString(); source(text);
			if (!ScriptMigration.hash(bytes).equals(source.sha256())) { throw new IllegalArgumentException("Source hash mismatch"); }
			sources.put(Reindex.id(source.item()),bytes); entries.add(new ScriptMigration.Entry(source.name(),source.item(),source.sha256()));
		}
		ScriptMigration.Plan plan=new ScriptMigration.Plan(root,manifest.baselineSha256(),entries,selectedExperience,nextOwnerBits);
		String digest=ScriptMigration.previewHash(plan,parent);
		if (!execute) { return Layout.JSON.toJson(Map.of("preview",true,"previewHash",digest,"root",root,
			"experience",selectedExperience,"nextOwnerBits",nextOwnerBits,
			"sources",entries,"requirements",List.of("execute true","confirmReplace true","previewHash "+digest,
			nextOwnerBits==0?"Private next-owner default":"confirmNextOwner true; replacement items only",
			"fresh new-item private permissions: owned Modify, zero group/everyone, next-owner Move/none, not for sale",
			"new migrationFile; fresh Copy backups; all runtime scripts already stopped; helper unchanged; no automatic resume"))); }
		require(confirmReplace,"confirmReplace");
		if (!digest.equals(previewHash)||migrationFile==null||Files.exists(migrationFile)) {
			throw new IllegalArgumentException("Matching reviewed previewHash and new migrationFile required");
		}
		Connection connection=connection(); Inventory inventory=inventory();
		requireAuthorizedExperience(connection,selectedExperience);
		MigrationMetrics metrics=new MigrationMetrics();
		ScriptMigration.Backend backend=new ScriptMigration.Backend() {
			public String agent() { return connection.agent(); }
			public Map<String,TaskInventory.Item> scope() { checkStoppedUploadTarget(connection,root,root); return stoppedUploadScope(connection,root); }
			public Map<String,TaskInventory.Item> finalScope() {
				ReadOperation operation=readOperation.get();
				if (operation.scopedMigration&&operation.migration!=null) {
					operation.boundary=true; return scope();
				}
				boolean previous=operation.forceInventory; operation.forceInventory=true;
				try { return scope(); } finally { operation.forceInventory=previous; }
			}
			public void geometry() {
				ReadOperation operation=readOperation.get();
				MigrationCache cache=operation.migration;
				if (cache!=null&&migrationMismatch(connection,root,cache)==null&&
				    (cache.baseline!=null&&cache.baseline.equals(baseline)&&Objects.equals(cache.baselineSha256,manifest.baselineSha256())||
				    reuseMeasuredCapture(connection,root,baseline,manifest.baselineSha256(),cache,metrics))) {
					metrics.count("cachedGeometryChecks"); return;
				}
				verifyMigrationLayout(baseline,metrics);
				if (cache!=null) {
					WarmEdits.checkBindings(baseline,cache.bindings); cache.baseline=baseline; cache.baselineSha256=manifest.baselineSha256();
				}
			}
			public void journal(ScriptMigration.Recovery state,boolean create) {
				metrics.phase(state.phase());
				var record=Layout.JSON.toJsonTree(state).getAsJsonObject();
				record.add("performance",Layout.JSON.toJsonTree(metrics.snapshot()));
				ReadOperation operation=readOperation.get();
				if (state.complete()) {
					finishMigrationCache(operation,operation.migration==null?Map.of():operation.migration.scripts);
				}
				record.add("fingerprint",Layout.JSON.toJsonTree(migrationTag(operation)));
				Prims.journal(migrationFile,record,create);
			}
			public List<TaskInventory.Item> folder(String id) throws IOException { connected(connection); return inventory.refreshPrimFolderItems(new LLUUID(id)); }
			public void createFolder(String parent,String id,String name) throws Exception {
				connected(connection); inventory.requireOwnedFolder(new LLUUID(parent));
				if (inventory.verifyNewPrimFolder(new LLUUID(parent),new LLUUID(id),name)) { throw new IllegalStateException("Backup folder already exists"); }
				CreateInventoryFolder request=new CreateInventoryFolder(bot);
				request.bfolderdata.vfolderid=new LLUUID(id); request.bfolderdata.vparentid=new LLUUID(parent);
				request.bfolderdata.vtype.value=-1; request.bfolderdata.vname=PrimPackets.text(name);
				guardedSend(connection,request,()->connected(connection));
				long deadline=System.nanoTime()+refreshTimeoutMillis*1_000_000;
				while (!inventory.verifyNewPrimFolder(new LLUUID(parent),new LLUUID(id),name)) {
					connected(connection);
					if (System.nanoTime()>=deadline) { throw new IllegalStateException("New backup folder not observed; no retry"); }
					sleep(100);
				}
			}
			public void copy(String item,String folder) { copy(item,folder,null); }
			public void copy(String item,String folder,Consumer<Packet.Transmission> observer) {
				checkStoppedUploadTarget(connection,root,root);
				TaskInventory.Item original=requireScript(taskList(root),item);
				if ((original.baseMask()&original.ownerMask()&0x8000)==0) { throw new IllegalStateException("Fresh Copy permission missing"); }
				moveTaskInventory(connection,resolve(connection.region(),root).id,item,folder,()->connected(connection),observer);
			}
			public TaskInventory.Item stage(String name) {
				return stagePrivateStoppedScript(connection,root,name,"JSLBot stopped migration staging");
			}
			public String compile(String item,byte[] bytes) throws IOException {
				return compile(item,bytes,null);
			}
			public String compile(String item,byte[] bytes,Map<String,TaskInventory.Item> verifiedScope) throws IOException {
				StoppedUploadRecovery result;
				try {
					result=Layout.JSON.fromJson(uploadStoppedScript(root,root,item,new String(bytes,StandardCharsets.UTF_8),true,true,true,selectedExperience,verifiedScope),StoppedUploadRecovery.class);
				} catch (StoppedUploadFailure failure) {
					StoppedUploadRecovery observed=failure.recovery;
					throw new ScriptMigration.CompilationFailure(new ScriptMigration.CompilationObservation(observed.item(),observed.phase(),
						observed.compiledAsset(),observed.assetReadbackVerified(),observed.runningState(),observed.observed(),observed.error()));
				}
				if (!result.runningState().equals("stopped")||result.compiledAsset()==null) { throw new IOException("Stopped compilation not verified"); }
				return result.compiledAsset();
			}
			public String association(String item) throws IOException { return associatedExperience(connection,root,item); }
			public void remove(String item) {
				checkStoppedUploadTarget(connection,root,root);
				TaskInventory.Item original=requireScript(taskList(root),item);
				if ((original.baseMask()&original.ownerMask()&0x8000)==0) { throw new IllegalStateException("Fresh original Copy permission lost before removal"); }
				taskRemove(root,item,true,true);
			}
			public void rename(TaskInventory.Item item,String asset,String name,String description) {
				checkStoppedUploadTarget(connection,root,root);
				TaskInventory.Item current=requireScript(taskList(root),item.id());
				ScriptMigration.requirePrivateItem(current,connection.agent());
				if (!sameScriptItem(item,current)||(current.ownerMask()&current.baseMask()&0x4000)==0||scriptRunning(root,item.id())) {
					throw new IllegalStateException("Staged owned/stopped item changed before installation");
				}
				TaskInventory.Item renamed=new TaskInventory.Item(item.id(),item.parent(),asset,item.creator(),item.owner(),item.group(),
					item.baseMask(),item.ownerMask(),item.groupMask(),item.everyoneMask(),item.nextOwnerMask(),item.groupOwned(),
					item.type(),item.inventoryType(),item.flags(),item.saleType(),item.salePrice(),name,description,item.creationDate());
				guardedSend(connection,PrimPackets.taskMetadata(connection.identity(),resolve(connection.region(),root).id.value,renamed),()->connected(connection));
				await(()->requireScript(taskList(root),item.id()).name().equals(name),refreshTimeoutMillis,"Exact stopped replacement name not read back");
			}
			public TaskInventory.Item nextOwner(TaskInventory.Item item,String asset,int bits) {
				TaskInventory.Item intended=new TaskInventory.Item(item.id(),item.parent(),asset,item.creator(),item.owner(),item.group(),
					item.baseMask(),item.ownerMask(),item.groupMask(),item.everyoneMask(),item.nextOwnerMask()|bits,item.groupOwned(),
					item.type(),item.inventoryType(),item.flags(),item.saleType(),item.salePrice(),item.name(),item.description(),item.creationDate());
				checkStoppedUploadTarget(connection,root,root);
				ObjectData object=resolve(connection.region(),root); FreshPrim identity=new FreshPrim(object);
				guardedSend(connection,PrimPackets.taskMetadata(connection.identity(),object.id.value,intended),()->{
					identity.check(connection); checkStoppedUploadTarget(connection,root,root);
					TaskInventory.Item current=requireScript(taskList(root),item.id());
					if (!sameScriptItem(item,current)||!sameAsset(item.asset(),current.asset())||scriptRunning(root,item.id())) {
						throw new IllegalStateException("Exact installed item or stopped state changed before permission write");
					}
				},()->{ identity.check(connection); requireStoppedUploadTarget(connection,object,object,true); });
				long deadline=System.nanoTime()+refreshTimeoutMillis*1_000_000;
				while (true) {
					checkStoppedUploadTarget(connection,root,root);
					TaskInventory.Item observed=requireScript(taskList(root),item.id());
					if (sameScriptItem(intended,observed)&&(!knownAsset(observed.asset())||sameAsset(asset,observed.asset()))&&
					    !scriptRunning(root,item.id())) { return observed; }
					if (System.nanoTime()>=deadline) {
						throw new ScriptMigration.ObservationFailure("Replacement permission/stopped readback unknown or capped",List.of(observed));
					}
					sleep(100);
				}
			}
		};
		ReadOperation previous=readOperation.get();
		ReadOperation operation=new ReadOperation(connection); operation.mutableInventoryRoot=root; operation.metrics=metrics;
		operation.scopedMigration=true; operation.boundary=true;
		readOperation.set(operation);
		boolean complete=false;
		try {
			var result=Layout.JSON.toJsonTree(ScriptMigration.run(plan,parent,previewHash,sources,backend,refreshTimeoutMillis)).getAsJsonObject();
			complete=true;
			result.add("performance",Layout.JSON.toJsonTree(metrics.snapshot()));
			result.add("fingerprint",Layout.JSON.toJsonTree(migrationTag(operation)));
			return Layout.JSON.toJson(result);
		}
		finally {
			if (!complete) { migrationCaches.remove(root); }
			if (previous==null) { readOperation.remove(); } else { readOperation.set(previous); }
		}
	}
	private static String helperSource(String agent,String owner,String startupToken) throws IOException {
		try (var in=Prims.class.getResourceAsStream("/JSLPrimCapture.lsl")) {
			if (in==null) { throw new IOException("Capture helper resource missing"); }
			String template=new String(in.readAllBytes(),StandardCharsets.UTF_8);
			if (!template.contains("key BOT = NULL_KEY;")||!template.contains("key OWNER = NULL_KEY;")||
			    !template.contains("string STARTUP_TOKEN = \"\";")) {
				throw new IOException("Capture helper binding/startup template missing");
			}
			String source=template
				.replace("key BOT = NULL_KEY;","key BOT = \""+InventoryHandoff.id(agent)+"\";")
				.replace("key OWNER = NULL_KEY;","key OWNER = \""+InventoryHandoff.id(owner)+"\";")
				.replace("string STARTUP_TOKEN = \"\";","string STARTUP_TOKEN = \""+InventoryHandoff.id(startupToken)+"\";");
			source(source); return source;
		}
	}
	private void verifyHelperMetadata(Connection connection,ObjectData root,int parent,int point,Capture.Meta meta) {
		connected(connection);
		String uuid=Layout.uuid(root.fullid.toUUIDString());
		if (resolve(connection.region(),uuid)!=root||root.primState==null||root.primState.parentId()!=parent||
		    (parent==0?0:attachmentPoint(root.primState.attachmentState()))!=point||root.fullProperties==null||
		    !root.fullProperties.owner().equalsIgnoreCase(connection.agent())||
		    !meta.root().equals(uuid)||!meta.wearer().equalsIgnoreCase(connection.agent())||meta.attachmentPoint()!=point) {
			throw new IllegalStateException("Helper response root/account/attachment identity mismatch");
		}
	}
	private void compileHelper(Connection connection,ObjectData root,String item,String source,String nonce) throws IOException {
		String uuid=Layout.uuid(root.fullid.toUUIDString());
		int parent=root.primState.parentId(),point=parent==0?0:attachmentPoint(root.primState.attachmentState());
		Capture startup=new Capture(uuid,nonce,true);
		CaptureRequest pending=new CaptureRequest(connection.region(),startup);
		if (captures.putIfAbsent(uuid,pending)!=null) {
			throw new IllegalStateException("Helper probe/capture already active; no helper upload sent");
		}
		try {
			synchronized (listenerWindows) {
				for (String id:listenerWindows.keySet()) { listenerWindow(id); }
				if (listenerWindows.size()>=32&&!listenerWindows.containsKey(uuid)) { throw new IllegalStateException("Listener diagnostic window limit reached; no upload sent"); }
				listenerWindows.put(uuid,new ListenerWindow(connection,startup,System.nanoTime()+120_000_000_000L));
			}
			uploadScript(uuid,item,source,true,true,true);
			connected(connection);
			verifyHelperMetadata(connection,root,parent,point,startup.awaitMetadata(helperTimeoutMillis));
		} finally { captures.remove(uuid,pending); }
	}
	private ListenerWindow listenerWindow(String root) {
		ListenerWindow window=listenerWindows.get(root);
		if (window!=null&&(System.nanoTime()>=window.expires()||bot.getRegional()!=window.connection().region()||
		    bot.getSession()==null||bot.getUUID()==null||
		    !window.connection().session().equalsIgnoreCase(bot.getSession().toUUIDString())||
		    !window.connection().agent().equalsIgnoreCase(bot.getUUID().toUUIDString()))) {
			listenerWindows.remove(root,window); return null;
		}
		return window;
	}
	private void attachListenerTrace(String root,Capture capture) {
		ListenerWindow window=listenerWindow(root);
		if (window!=null) { capture.listenerTrace(window.trace()); }
	}
	private ObjectData helperRoot(Connection connection,String selector,boolean modify) {
		Regional region=connection.region();
		ObjectData target=modify?editable(region,selector):resolve(region,selector);
		if (!modify) { refresh(region,List.of(target)); }
		connected(connection);
		ObjectData avatar=region.getObject(bot.getUUID());
		if (target.primState.parentId()!=0&&(avatar==null||target.primState.parentId()!=avatar.id.value)) {
			throw new IllegalArgumentException("Capture helper target must be a root, not a child or another avatar's attachment");
		}
		if (!target.fullProperties.owner().equalsIgnoreCase(connection.agent())) {
			throw new IllegalArgumentException("Use the helper only on a bot-owned working copy");
		}
		return target;
	}
	public Capture.Meta probeHelper(String selector) {
		return probeHelper(selector,null);
	}
	public Capture.Meta probeHelper(String selector,String speech) {
		String mode=speech==null||speech.isBlank()?"normal":speech.trim().toLowerCase(Locale.ROOT);
		if (!mode.equals("normal")) {
			throw new IllegalArgumentException("Helper requests use negative-channel ScriptDialogReply with no speech-volume field; only normal is supported, no request sent");
		}
		safeWaitThread(); Connection connection=connection();
		ObjectData root=helperRoot(connection,selector,false);
		String uuid=Layout.uuid(root.fullid.toUUIDString()),token=UUID.randomUUID().toString();
		int parent=root.primState.parentId(),point=parent==0?0:attachmentPoint(root.primState.attachmentState());
		Capture pending=new Capture(uuid,token);
		attachListenerTrace(uuid,pending);
		CaptureRequest requestState=new CaptureRequest(connection.region(),pending);
		if (captures.putIfAbsent(uuid,requestState)!=null) { throw new IllegalStateException("Helper probe/capture already active"); }
		var transmission=new java.util.concurrent.atomic.AtomicReference<Packet.Transmission>();
		try {
			ScriptDialogReply request=PrimPackets.helperRequest(connection.identity(),"JSLPRIM|"+token+"|probe|"+uuid);
			sendObserver.set(transmission::set);
			try { guardedSend(connection,request,()->connected(connection)); }
			finally { sendObserver.remove(); }
			Capture.Meta meta=pending.awaitMetadata(helperTimeoutMillis); connected(connection);
			verifyHelperMetadata(connection,root,parent,point,meta);
			return meta;
		} catch (IllegalStateException e) {
			throw new IllegalStateException("Read-only helper probe speech="+mode+" route=ScriptDialogReply failed; no automatic speech-mode fallback. "+e.getMessage()+"; "+
				(transmission.get()==null?"packetTx=unobserved (no transmission inference)":transmission.get().describe()),e);
		} finally { captures.remove(uuid,requestState); }
	}
	public synchronized String recoverHelper(String selector,String item,boolean execute,boolean confirmRecover) throws IOException {
		Connection connection=connection(); ObjectData root=helperRoot(connection,selector,true);
		String uuid=root.fullid.toUUIDString(),selected=InventoryHandoff.id(item);
		List<TaskInventory.Item> helpers=taskList(uuid).stream().filter(i->i.name().equals("JSLPrimCapture")).toList();
		if (helpers.size()!=1||!helpers.get(0).id().equalsIgnoreCase(selected)) {
			throw new IllegalArgumentException("Select the exact UUID of the single existing JSLPrimCapture helper; no creation/removal was sent");
		}
		TaskInventory.Item helper=helpers.get(0);
		if (!helper.parent().equalsIgnoreCase(uuid)||!helper.script()||!helper.owner().equalsIgnoreCase(connection.agent())||helper.groupOwned()||
		    (helper.baseMask()&helper.ownerMask()&0x4000)==0) {
			throw new IllegalArgumentException("Existing helper script ownership/Modify permission is missing");
		}
		if (!execute) { return "Preview: recompile/enable only existing JSLPrimCapture "+selected+" in root "+uuid+"; no creation/removal"; }
		require(confirmRecover,"confirmRecover"); connected(connection);
		boolean startupVerified=false;
		try {
			String nonce=UUID.randomUUID().toString();
			compileHelper(connection,root,selected,helperSource(connection.agent(),root.fullProperties.owner(),nonce),nonce);
			startupVerified=true;
			connected(connection); Capture.Meta meta=probeHelper(uuid); connected(connection);
			return "Existing helper recompiled; running state and authenticated response verified; startup/listener acknowledgement verified; "+
				"task item="+selected+"; metadata="+Layout.JSON.toJson(meta);
		} catch (IOException|RuntimeException e) {
			throw new IOException("Existing helper recovery incomplete for root "+uuid+", task item="+selected+
				"; no creation/removal/retry. "+
				(startupVerified?"Passed phases: compilation, running state, startup/listener acknowledgement; failed phase: probe. ":
					"Compilation/running/startup verification did not finish; probe was not attempted. ")+e.getMessage(),e);
		}
	}
	public synchronized String installHelper(String selector,boolean execute,boolean confirmInstall) throws IOException {
		if (!execute) { return "Preview: create and install JSLPrimCapture script, then enable it"; }
		require(confirmInstall,"confirmInstall"); Connection connection=connection();
		Regional region=connection.region(); ObjectData target=helperRoot(connection,selector,true);
		selector=target.fullid.toUUIDString();
		String nonce=UUID.randomUUID().toString(),source=helperSource(connection.agent(),target.fullProperties.owner(),nonce);
		List<TaskInventory.Item> before=taskList(selector);
		if (before.stream().anyMatch(i->i.name().equals("JSLPrimCapture"))) {
			throw new IllegalArgumentException("Capture helper already exists; inspect it rather than overwrite");
		}
		Set<String> existing=before.stream().map(i->Layout.uuid(i.id())).collect(java.util.stream.Collectors.toSet());
		String root=target.fullid.toUUIDString(),createdItem=null;
		int local=target.id.value,parent=target.primState.parentId();
		try {
			guardedSend(connection,PrimPackets.newScript(connection.identity(),local,root,"JSLPrimCapture",
				"Explicit read-only HUD capture helper",(int)(System.currentTimeMillis()/1000)),()->{
				connected(connection);
				if (region.getObject(new LLUUID(root))!=target||target.fullid==null||!target.fullid.toUUIDString().equalsIgnoreCase(root)||
				    target.id.value!=local||target.primState==null||
				    target.primState.parentId()!=parent||target.fullProperties==null||
				    !target.fullProperties.owner().equalsIgnoreCase(connection.agent())||(target.fullProperties.ownerMask()&0x4000)==0) {
					throw new IllegalStateException("Helper target identity/ownership/permissions changed; no creation sent");
				}
			});
			long deadline=System.nanoTime()+refreshTimeoutMillis*1_000_000;
			while (true) {
				connected(connection);
				List<TaskInventory.Item> candidates=taskList(root).stream().filter(i->i.name().equals("JSLPrimCapture")).toList();
				if (candidates.size()>1) { throw new IllegalStateException("Ambiguous helper creation; multiple same-named task items"); }
				if (candidates.size()==1) {
					TaskInventory.Item item=candidates.get(0); createdItem=InventoryHandoff.id(item.id());
					if (existing.contains(createdItem)||!item.script()||!item.owner().equalsIgnoreCase(connection.agent())||
					    item.groupOwned()||(item.ownerMask()&item.baseMask()&0x4000)==0) {
						throw new IllegalStateException("New helper task identity/type/Modify permission did not verify");
					}
					break;
				}
				if (System.nanoTime()>=deadline) { throw new IllegalStateException("New helper task inventory item not observed"); }
				sleep(100);
			}
			connected(connection); compileHelper(connection,target,createdItem,source,nonce); connected(connection);
			Capture.Meta meta=probeHelper(root); connected(connection);
			return "Read-only helper installed; compilation, running state and authenticated response verified; startup/listener acknowledgement verified; task script item="+createdItem+
				"; no agent inventory source item created; metadata="+Layout.JSON.toJson(meta);
		} catch (IOException|RuntimeException e) {
			throw new IOException("Helper creation/upload attempted for root "+root+", created task item="+createdItem+
				"; inspect primTaskList before retrying. No automatic removal/retry; an unfinished helper may remain stopped. "+e.getMessage(),e);
		}
	}
	private static void source(String source) {
		FirestormScript.validate(source);
	}
	private static TaskInventory.Item requireScript(List<TaskInventory.Item> items,String id) {
		return items.stream().filter(i->i.id().equalsIgnoreCase(id)&&i.script()).findFirst()
		            .orElseThrow(()->new IllegalArgumentException("Task script UUID unavailable"));
	}
	private ObjectData editable(Regional region,String selector) {
		ObjectData object=resolve(region,selector); refreshForRead(connection(),object);
		return requireEditable(region,object);
	}
	private ObjectData requireEditable(Regional region,ObjectData object) {
		requireAttachmentOwner(region,object);
		boolean owner=object.fullProperties.owner().equalsIgnoreCase(bot.getUUID().toUUIDString());
		int flags=object.primState.flags();
		if ((owner&&(object.fullProperties.ownerMask()&0x4000)==0)||(!owner&&(flags&4)==0)) {
			throw new IllegalArgumentException("Simulator Modify permission is missing or unknown");
		}
		return object;
	}
	private void requireAttachmentOwner(Regional region,ObjectData object) {
		if (object.fullProperties.owner().equalsIgnoreCase(bot.getUUID().toUUIDString())) { return; }
		ObjectData current=object;
		for (int count=0;count<256;count++) {
			if (current.agent) { throw new IllegalArgumentException("Foreign-owned attachment is read-only; use a bot-owned editable working copy for edits or task/script inspection"); }
			if (current.primState==null) { throw new IllegalArgumentException("Attachment ancestry unavailable; do not edit or inspect scripts"); }
			int parent=current.primState.parentId();
			if (parent==0) { return; }
			if (!region.hasObject(parent)) { throw new IllegalArgumentException("Attachment ancestry unavailable; do not edit or inspect scripts"); }
			current=region.getObject(parent);
		}
		throw new IllegalArgumentException("Invalid/cyclic attachment ancestry; do not edit or inspect scripts");
	}
	private PrimPackets.Identity identity() { return new PrimPackets.Identity(bot.getUUID().toUUIDString(),bot.getSession().toUUIDString()); }
	private static void require(boolean value,String name) {
		if (!value) { throw new IllegalArgumentException("Explicit "+name+" true is required"); }
	}

	public void selectPrim(String selector,boolean selected) {
		synchronized(selectionLock) {
			Regional region=bot.getRegional(); ObjectData object=resolve(region,selector);
			send(region,PrimPackets.select(identity(),object.id.value,selected));
			if (selected) { manualSelections.add(object.fullid.toUUIDString()); } else { manualSelections.remove(object.fullid.toUUIDString()); }
		}
	}
	public synchronized RezResult rezPrim(Layout.Edit spec,boolean execute) {
		return rezPrimInternal(spec,execute,null);
	}
	protected RezResult rezReindexPrim(Layout.Edit spec,java.util.function.Consumer<String> identified) {
		return rezPrimInternal(spec,true,identified);
	}
	private RezResult rezPrimInternal(Layout.Edit spec,boolean execute,java.util.function.Consumer<String> identified) {
		if (!"add".equals(spec.action())) { throw new IllegalArgumentException("Rez requires an add specification"); }
		if (spec.text()!=null||spec.faces()!=null&&!spec.faces().isEmpty()) {
			throw new IllegalArgumentException("Rez geometry/labels first, then capture/link and apply measured appearance");
		}
		if (!execute) { return new RezResult(true,null,"Preview: rez new prim with explicit world-space parameters"); }
		Connection connection=connection(); Regional region=connection.region();
		Set<Integer> before=region.getObjects();
		send(region,PrimPackets.rez(identity(),spec.position(),spec.rotation(),spec.scale(),spec.shape()));
		await(()->{ connected(connection); return !newPrims(region,before,spec).isEmpty(); },15000,
		      "Rez not observed; do not retry blindly because a prim may have been created");
		sleep(750); connected(connection);
		List<ObjectData> candidates=newPrims(region,before,spec);
		if (candidates.size()!=1) { throw new IllegalStateException("Ambiguous rez result; inspect prims before continuing: "+
			candidates.stream().map(p->p.fullid.toUUIDString()).toList()); }
		ObjectData object=candidates.get(0); String uuid=object.fullid.toUUIDString();
		editable(region,uuid); connected(connection);
		if (!object.fullProperties.owner().equalsIgnoreCase(bot.getUUID().toUUIDString())) {
			throw new IllegalStateException("Rez candidate is not bot-owned: "+uuid+"; candidate was not moved, labelled or linked");
		}
		if (identified!=null) { identified.accept(uuid); }
		if (object.primState.pcode()!=9||object.primState.parentId()!=0||object.primState.attachmentState()!=0) {
			throw new IllegalStateException("Rez candidate is no longer a standalone prim: "+uuid+"; no parameter writes sent");
		}
		if (!near(spec.position(),object.primState.position(),.001)) {
			// ObjectAdd RayEnd is placement input, not a guaranteed center. Correct this new identity once.
			Layout.Edit position=new Layout.Edit("update",1,uuid,null,null,spec.position(),null,null,null,null,null);
			for (Message packet:PrimPackets.edit(identity(),object.id.value,position,object.primState,6)) {
				connected(connection); sendChecked(region,packet,object,uuid);
			}
		}
		Layout.Edit label=new Layout.Edit("update",1,uuid,spec.name(),spec.description(),null,null,null,null,null,null);
		for (Message packet: PrimPackets.edit(identity(),object.id.value,label,object.primState,6)) {
			connected(connection); sendChecked(region,packet,object,uuid);
		}
		connected(connection);
		refresh(region,List.of(object),spec);
		connected(connection);
		return new RezResult(false,uuid,"Prim rezzed and identity/parameters read back");
	}
	private static List<String> rezPropertyMismatches(Layout.Edit expected,ObjectData.Properties actual) {
		List<String> result=new ArrayList<>();
		if (actual==null) { result.add("properties expected=ObjectProperties observed=unavailable"); return result; }
		if (expected.name()!=null&&!expected.name().equals(actual.name())) { mismatch(result,"name",expected.name(),actual.name()); }
		if (expected.description()!=null&&!expected.description().equals(actual.description())) {
			mismatch(result,"description",expected.description(),actual.description());
		}
		return result;
	}
	private static List<String> rezGeometryMismatches(Layout.Edit expected,PrimTracking.State actual) {
		return rezGeometryMismatches(expected,actual,0);
	}
	private static List<String> rezGeometryMismatches(Layout.Edit expected,PrimTracking.State actual,int parent) {
		List<String> result=new ArrayList<>();
		if (actual==null) { result.add("geometry expected=full ObjectUpdate observed=unavailable"); return result; }
		if (actual.pcode()!=9) { mismatch(result,"pcode",9,actual.pcode()); }
		if (actual.parentId()!=parent) { mismatch(result,"parentId",parent,actual.parentId()); }
		if (actual.attachmentState()!=0) { mismatch(result,"attachmentState",0,actual.attachmentState()); }
		if (!near(expected.position(),actual.position(),.001)) { mismatch(result,"position",expected.position(),actual.position()); }
		if (!near(expected.scale(),actual.scale(),.001)) { mismatch(result,"scale",expected.scale(),actual.scale()); }
		if (!near(expected.rotation(),actual.rotation(),.001)) { mismatch(result,"rotation",expected.rotation(),actual.rotation()); }
		Map<String,Integer> shape=new TreeMap<>(PrimPackets.boxShape());
		if (expected.shape()!=null) { shape.putAll(expected.shape()); }
		for (var entry:shape.entrySet()) {
			if (!entry.getValue().equals(actual.shape().get(entry.getKey()))) {
				mismatch(result,"shape."+entry.getKey(),entry.getValue(),actual.shape().get(entry.getKey()));
			}
		}
		return result;
	}
	private static void mismatch(List<String> result,String field,Object expected,Object observed) {
		result.add(field+" expected="+Layout.JSON.toJson(expected)+" observed="+Layout.JSON.toJson(observed));
	}
	private List<ObjectData> newPrims(Regional region,Set<Integer> before,Layout.Edit spec) {
		List<ObjectData> result=new ArrayList<>();
		Layout.Vec scale=spec.scale();
		// Includes a rotated box's half-diagonal and OpenSim's default 0.5m-prim placement offset.
		double radius=Math.max(.25,.5*Math.sqrt(scale.x()*scale.x()+scale.y()*scale.y()+scale.z()*scale.z()))+.1;
		for (int id: region.getObjects()) {
			ObjectData p=region.getObject(id); PrimTracking.State s=p.primState;
			if (!before.contains(id)&&s!=null&&s.pcode()==9&&s.parentId()==0&&s.attachmentState()==0&&(s.flags()&2)!=0&&
			    Math.pow(s.position().x()-spec.position().x(),2)+Math.pow(s.position().y()-spec.position().y(),2)+
			    Math.pow(s.position().z()-spec.position().z(),2)<=radius*radius) {
				result.add(p);
			}
		}
		return result;
	}
	public synchronized String derezPrim(String selector,String destination,String folder,boolean execute,boolean confirmDelete) {
		if ("copy".equals(destination)) {
			try { return takeCopy(selector,folder,execute); }
			catch (IOException e) { throw new IllegalStateException(e.getMessage(),e); }
		}
		int code=switch (destination) { case "take"->4; case "trash"->6; case "return"->9;
			default->throw new IllegalArgumentException("Destination must be take, trash or return"); };
		if (code!=9) { Layout.uuid(folder); }
		if (!execute) { return "Preview: "+destination+" prim "+selector; }
		if (code==4) {
			try { return takePrim(selector,folder,confirmDelete); }
			catch (IOException e) { throw new IllegalStateException(e.getMessage(),e); }
		}
		require(confirmDelete,"confirmDelete"); Regional region=bot.getRegional(); ObjectData p=editable(region,selector);
		if (p.primState.parentId()!=0) { throw new IllegalArgumentException("Derez requires an unparented rezzed root; delink explicitly first"); }
		String uuid=p.fullid.toUUIDString();
		sendChecked(region,PrimPackets.derez(identity(),p.id.value,code,folder),p,uuid);
		await(()->region.getObject(new LLUUID(uuid))==null,15000,"Derez not verified; inspect before retrying");
		return "Derez disappearance verified";
	}
	private String takePrim(String selector,String folder,boolean confirmDelete) throws IOException {
		require(confirmDelete,"confirmDelete");
		Connection connection=connection(); Inventory inventory=inventory(); LLUUID destination=new LLUUID(folder);
		inventory.requireOwnedFolder(destination);
		ObjectData root=editable(connection.region(),selector);
		if (root.primState.parentId()!=0) { throw new IllegalArgumentException("Derez requires an unparented rezzed root; delink explicitly first"); }
		String uuid=root.fullid.toUUIDString(); int local=root.id.value;
		String name=root.fullProperties.name(),description=root.fullProperties.description();
		DeRezObject packet=(DeRezObject)PrimPackets.derez(connection.identity(),local,4,folder);
		String transaction=packet.bagentblock.vtransactionid.toUUIDString();
		boolean attempted=false,disappeared=false;
		try (Inventory.CopyReceipt receipt=inventory.beginCopy(packet.bagentblock.vtransactionid,destination,name,description)) {
			attempted=true;
			Runnable check=()->{
				inventory.requireOwnedFolder(destination);
				if (connection.region().getObject(new LLUUID(uuid))!=root||root.id.value!=local||
				    root.primState==null||root.primState.parentId()!=0||root.fullProperties==null||
				    !name.equals(root.fullProperties.name())||!description.equals(root.fullProperties.description())) {
					throw new IllegalStateException("Take root identity or parent changed");
				}
				requireEditable(connection.region(),root);
				receipt.markSent();
			};
			guardedSend(connection,packet,check,check);
			await(()->{ connected(connection); return connection.region().getObject(new LLUUID(uuid))==null; },
			      15000,"Take disappearance not verified");
			disappeared=true;
			TaskInventory.Item item=awaitInventoryReceipt(connection,inventory,receipt,destination);
			connected(connection);
			if (!item.equals(receipt.item())||!item.equals(inventory.primItem(new LLUUID(item.id())))) {
				throw new IOException("Take item evidence changed during verification");
			}
			Map<String,Object> result=new LinkedHashMap<>();
			result.put("status","root-disappeared-item-observed"); result.put("transaction",transaction);
			result.put("binding",receipt.binding()); result.put("original",uuid); result.put("item",item.id());
			result.put("folder",item.parent()); result.put("name",item.name()); result.put("description",item.description());
			result.put("type",item.type()); result.put("inventoryType",item.inventoryType());
			return Layout.JSON.toJson(result);
		} catch (IOException|RuntimeException e) {
			if (!attempted) { throw e; }
			throw new IOException((disappeared?"Take root disappearance verified but inventory arrival unverified":
				"Take outcome unknown; root disappearance not verified")+"; transaction="+transaction+" root="+uuid+
				" local="+Integer.toUnsignedString(local)+"; never auto-retry: "+e.getMessage(),e);
		}
	}
	private TaskInventory.Item awaitInventoryReceipt(Connection connection,Inventory inventory,Inventory.CopyReceipt receipt,
	                                                LLUUID destination) throws IOException {
		long deadline=System.nanoTime()+handoffTimeoutMillis*1_000_000;
		TaskInventory.Item item=receipt.item();
		while (item==null&&System.nanoTime()<deadline) {
			connected(connection);
			try { Thread.sleep(25); }
			catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Inventory arrival wait interrupted",e); }
			item=receipt.item();
		}
		return item==null?receipt.fallback(inventory.refreshAgentFolderItems(destination)):item;
	}
	private static boolean conflictingUpdateOwner(ObjectData object,String agent) {
		// ObjectUpdate's sound/particle OwnerID can be unspecified; full ObjectProperties proves ownership.
		LLUUID owner=object.updateOwner;
		return owner!=null&&!owner.equals(new LLUUID())&&!owner.toUUIDString().equalsIgnoreCase(agent);
	}
	private void ownedStandalone(Connection connection,ObjectData root,int permission) {
		connected(connection);
		if (root.fullid==null||connection.region().getObject(root.fullid)!=root||root.primState==null||
		    root.primState.pcode()!=9||root.primState.parentId()!=0||root.primState.attachmentState()!=0||
		    root.fullProperties==null||root.fullProperties.baseMask()==null||
		    !root.fullProperties.owner().equalsIgnoreCase(connection.agent())||
		    conflictingUpdateOwner(root,connection.agent())||
		    (root.fullProperties.ownerMask()&root.fullProperties.baseMask()&permission)!=permission) {
			throw new IllegalStateException("Requires an exact bot-owned, unattached rezzed root with observed Base/Owner permissions");
		}
	}
	public synchronized String takeCopy(String selector,String folder,boolean execute) throws IOException {
		return takeCopy(selector,folder,execute,ignored->{},(item,binding)->{});
	}
	private String takeCopy(String selector,String folder,boolean execute,
	                        java.util.function.Consumer<String> beforeSubmit,
	                        java.util.function.BiConsumer<TaskInventory.Item,String> candidate) throws IOException {
		String uuid=Reindex.id(selector); Layout.uuid(folder);
		if (!execute) { return "Preview: non-destructive take-copy of "+uuid+" into explicit owned agent folder "+folder+"; execute true required"; }
		Connection connection=connection(); Inventory inventory=inventory(); LLUUID destination=new LLUUID(folder);
		inventory.requireOwnedFolder(destination);
		ObjectData root=resolve(connection.region(),uuid); int local=root.id.value;
		refresh(connection.region(),List.of(root)); ownedStandalone(connection,root,0x8000);
		Message raw=PrimPackets.derez(connection.identity(),local,1,folder);
		DeRezObject packet=(DeRezObject)raw;
		String transaction=packet.bagentblock.vtransactionid.toUUIDString();
		boolean attempted=false;
		try (Inventory.CopyReceipt receipt=inventory.beginCopy(packet.bagentblock.vtransactionid,destination,
		                                                     root.fullProperties.name(),root.fullProperties.description())) {
			beforeSubmit.accept(transaction);
			attempted=true;
			guardedSend(connection,packet,()->{
				ownedStandalone(connection,root,0x8000);
				if (root.id.value!=local||!root.fullid.toUUIDString().equalsIgnoreCase(uuid)) { throw new IllegalStateException("Take-copy root identity changed"); }
				receipt.markSent();
			});
			TaskInventory.Item item=awaitInventoryReceipt(connection,inventory,receipt,destination);
			candidate.accept(item,receipt.binding());
			connected(connection);
			if (resolve(connection.region(),uuid)!=root||root.id.value!=local) { throw new IOException("Original root identity not preserved"); }
			refresh(connection.region(),List.of(root)); ownedStandalone(connection,root,0x8000);
			if (!root.fullid.toUUIDString().equalsIgnoreCase(uuid)||root.id.value!=local) { throw new IOException("Original root identity changed during readback"); }
			if (!item.equals(receipt.item())||!item.equals(inventory.primItem(new LLUUID(item.id())))) {
				throw new IOException("Take-copy item evidence changed during original-root verification");
			}
			connected(connection);
			Map<String,Object> result=new LinkedHashMap<>();
			result.put("status","copy-item-observed-original-preserved"); result.put("transaction",transaction);
			result.put("binding",receipt.binding()); result.put("original",uuid); result.put("item",item.id());
			result.put("name",item.name()); result.put("folder",item.parent()); result.put("type",item.type());
			result.put("inventoryType",item.inventoryType()); result.put("baseMask",Integer.toUnsignedLong(item.baseMask()));
			result.put("ownerMask",Integer.toUnsignedLong(item.ownerMask())); result.put("nextOwnerMask",Integer.toUnsignedLong(item.nextOwnerMask()));
			result.put("everyoneMask",Integer.toUnsignedLong(item.everyoneMask())); result.put("groupMask",Integer.toUnsignedLong(item.groupMask()));
			result.put("groupOwned",item.groupOwned()); result.put("flags",Integer.toUnsignedLong(item.flags()));
			result.put("recipientAcceptance","not offered or verified");
			return Layout.JSON.toJson(result);
		} catch (IOException|RuntimeException e) {
			if (!attempted) { throw e; }
			throw new IOException("Take-copy outcome unknown; transaction="+transaction+" root="+uuid+" local="+Integer.toUnsignedString(local)+
			                      "; never auto-retry (duplicate copies possible): "+e.getMessage(),e);
		}
	}
	private void permissionMembers(Connection connection,ObjectData root,List<ObjectData> members,Map<ObjectData,Integer> locals) {
		ownedStandalone(connection,root,0x4000); Set<ObjectData> expected=new HashSet<>(members),observed=new HashSet<>();
		for (int id:connection.region().getObjects()) {
			ObjectData object=connection.region().getObject(id);
			if (object==root||object.primState!=null&&object.primState.parentId()==root.id.value) { observed.add(object); }
		}
		if (!observed.equals(expected)) { throw new IllegalStateException("Permission target linkset membership changed/incomplete"); }
		for (ObjectData object:members) {
			if (connection.region().getObject(object.fullid)!=object||object.id.value!=locals.get(object)||
			    object.primState==null||object.primState.attachmentState()!=0||
			    object.primState.parentId()!=(object==root?0:root.id.value)||object.fullProperties==null||
			    object.fullProperties.baseMask()==null||object.fullProperties.nextOwnerMask()==null||
			    !object.fullProperties.owner().equalsIgnoreCase(connection.agent())||conflictingUpdateOwner(object,connection.agent())||
			    (object.fullProperties.ownerMask()&object.fullProperties.baseMask()&0x4000)==0) {
				throw new IllegalStateException("Permission target identity/owner/Modify/observed masks unavailable: "+object.fullid.toUUIDString());
			}
		}
	}
	public synchronized String addNextOwner(String selector,int bits,boolean execute,boolean confirm) {
		String uuid=Reindex.id(selector);
		PrimPackets.nextOwner(identity(),List.of(1),bits);
		if (execute) { require(confirm,"confirmPermissions"); }
		Connection connection=connection();
		Layout.Snapshot snapshot=captureHUD(uuid,null);
		ObjectData root=resolve(connection.region(),uuid);
		List<ObjectData> members=snapshot.prims().stream().map(p->resolve(connection.region(),p.uuid())).toList();
		Map<ObjectData,Integer> locals=new HashMap<>(); Map<ObjectData,ObjectData.Properties> before=new HashMap<>();
		Map<ObjectData,String> identities=new HashMap<>();
		for (int index=0;index<members.size();index++) {
			ObjectData member=members.get(index); Layout.Prim captured=snapshot.prims().get(index);
			if (captured.localId()!=Integer.toUnsignedLong(member.id.value)||!captured.uuid().equalsIgnoreCase(member.fullid.toUUIDString())) {
				throw new IllegalStateException("Permission target UUID/local identity changed after capture: "+captured.uuid());
			}
			locals.put(member,member.id.value); before.put(member,member.fullProperties); identities.put(member,member.fullid.toUUIDString());
		}
		permissionMembers(connection,root,members,locals);
		List<Integer> submitted=new ArrayList<>();
		try {
			if (execute) {
				for (int offset=0;offset<members.size();offset+=32) {
					List<Integer> chunk=members.subList(offset,Math.min(offset+32,members.size())).stream().map(p->p.id.value).toList();
					guardedSend(connection,PrimPackets.nextOwner(connection.identity(),chunk,bits),()->{
						permissionMembers(connection,root,members,locals);
						for (ObjectData member:members) { if (!member.fullid.toUUIDString().equalsIgnoreCase(identities.get(member))) { throw new IllegalStateException("Permission target UUID changed"); } }
					});
					submitted.addAll(chunk);
				}
				refresh(connection.region(),members); permissionMembers(connection,root,members,locals);
			}
			List<Map<String,Object>> rows=new ArrayList<>(); boolean capped=false;
			for (ObjectData member:members) {
				ObjectData.Properties old=before.get(member),now=member.fullProperties;
				if (!member.fullid.toUUIDString().equalsIgnoreCase(identities.get(member))||
				    !old.baseMask().equals(now.baseMask())||old.ownerMask()!=now.ownerMask()||
				    old.groupMask()!=now.groupMask()||old.everyoneMask()!=now.everyoneMask()||
				    (now.nextOwnerMask()&old.nextOwnerMask())!=old.nextOwnerMask()) {
					throw new IllegalStateException("Permission readback changed unrelated masks or cleared existing next-owner bits: "+identities.get(member));
				}
				int missing=bits&~now.nextOwnerMask(); capped|=missing!=0;
				Map<String,Object> row=new LinkedHashMap<>(); row.put("uuid",identities.get(member)); row.put("local",Integer.toUnsignedLong(member.id.value));
				row.put("before",Integer.toUnsignedLong(old.nextOwnerMask())); row.put("after",Integer.toUnsignedLong(now.nextOwnerMask()));
				row.put("missingRequestedBits",Integer.toUnsignedLong(missing)); rows.add(row);
			}
			Map<String,Object> result=new LinkedHashMap<>(); result.put("preview",!execute); result.put("root",uuid);
			result.put("requestedMask",Integer.toUnsignedLong(bits)); result.put("status",!execute?"preview":capped?"partial-simulator-capped":"verified");
			result.put("prims",rows); result.put("contents","Task inventory/script permissions untouched; editable contents not certified");
			connected(connection);
			return Layout.JSON.toJson(result);
		} catch (RuntimeException e) {
			throw new IllegalStateException("Next-owner additions not fully verified; submitted locals="+submitted+
				"; inspect readbacks before any retry; no rollback/clear attempted: "+e.getMessage(),e);
		}
	}
	public synchronized ApplyResult apply(Layout.Snapshot baseline,Layout.Document layout,Options options) {
		if (options.allowReindex()) {
			List<Layout.Change> changes=Reindex.plan(baseline,layout);
			List<String> confirmations=List.of("execute true","confirmTopology true","pauseScripts true",
			                                   "allowReindex true","migrationFile <new JSONL path>");
			if (!options.execute()) {
				return new ApplyResult(true,changes,baseline,confirmations,List.of(),
				                       Reindex.recovery("preview-runtime-migration-required",baseline,baseline,Map.of(),List.of(),false,null));
			}
			require(options.confirmTopology(),"confirmTopology"); require(options.pauseScripts(),"pauseScripts");
			if (options.migrationFile()==null||Files.exists(options.migrationFile())) {
				throw new IllegalArgumentException("allowReindex requires a new, nonexistent migrationFile; inspect prior journals before retrying");
			}
			return withSession(()->applyReindexed(baseline,changes,options));
		}
		if (options.migrationFile()!=null) { throw new IllegalArgumentException("migrationFile requires explicit allowReindex true"); }
		if (!options.execute()) { return applyInternal(baseline,layout,options); }
		requireAppendSupported(baseline,Layout.diff(baseline,layout).stream().filter(c->c.action().equals("add")).count());
		return withSession(()->applyInternal(baseline,layout,options));
	}
	public synchronized BatchReceipt applyBatch(Layout.Snapshot baseline,LayoutBatch.Document batch,
	                                             boolean execute,boolean pauseScripts,boolean confirmRuntime) {
		String warning="Scripts can redraw or override these properties; capture readback does not verify runtime behavior.";
		Layout.Document combined=null;
		try {
			combined=LayoutBatch.compose(baseline,batch);
			if (execute&&!confirmRuntime) { throw new IllegalArgumentException("confirmRuntime true is required"); }
			ApplyResult result=apply(baseline,combined,new Options(execute,false,false,pauseScripts));
			boolean verified=execute&&!result.changes().isEmpty();
			if (verified) { LayoutBatch.verifyUnchanged(baseline,result.snapshot(),combined); }
			return new BatchReceipt(!execute?"preview":verified?"verified":"no-changes",baseline.version(),baseline.root(),
				baseline.capturedAt(),verified?"full-preflight-and-readback":"none",
				"Persistent source lineage and fresh-rez link bindings are not established; cache reuse is disabled.",
				result.changes(),verified?result.changes().stream().map(Layout.Change::link).toList():List.of(),
				verified?"verified":!execute?"not-executed":"not-read",warning,result.snapshot());
		} catch (IllegalArgumentException|IllegalStateException failure) {
			BatchReceipt receipt=new BatchReceipt("failed",baseline.version(),baseline.root(),baseline.capturedAt(),
				"full-walk-required",failure.getMessage(),combined==null?List.of():Layout.diff(baseline,combined),
				List.of(),"unverified; partial changes may exist",warning,null);
			throw new IllegalStateException(Layout.JSON.toJson(receipt),failure);
		}
	}
	private static void journal(Path file,Object state,boolean create) {
		String json=new com.google.gson.GsonBuilder().serializeNulls().create().toJson(state)+"\n";
		try {
			Files.writeString(file,json,StandardCharsets.UTF_8,create?StandardOpenOption.CREATE_NEW:StandardOpenOption.APPEND,
			                  StandardOpenOption.WRITE);
		} catch (IOException e) {
			throw new IllegalStateException("Cannot persist migration journal "+file+"; recovery state: "+Layout.JSON.toJson(state),e);
		}
	}
	public record WarmPacket(int link,List<String> properties,String outcome) {}
	public record WarmReceipt(String status,int schemaVersion,String registrationId,long baseRevision,long buildRevision,
	                          String root,String sourceItem,String validation,List<Integer> attempted,List<Integer> verified,
	                          List<Layout.Change> changes,List<WarmPacket> packets,String readback,String runtimeWarning,String reason) {}
	private static final String WARM_WARNING="Scripts can redraw or override these properties; scoped readback does not verify runtime behavior.";
	public synchronized WarmReceipt registerWarmBuild(String selector,String runtimeState,Path file) {
		Connection connection=connection();
		Layout.Snapshot snapshot=captureHUD(selector,runtimeState);
		connected(connection);
		ObjectData root=resolve(connection.region(),snapshot.root());
		refresh(connection.region(),List.of(root)); requireEditable(connection.region(),root);
		if (!root.fullProperties.owner().equalsIgnoreCase(connection.agent())) { throw new IllegalStateException("Warm build requires bot ownership"); }
		String source=root.attachmentItemId==null?null:Layout.uuid(root.attachmentItemId);
		List<Integer> simple=snapshot.prims().stream().filter(p->resolve(connection.region(),p.uuid()).noExtraParams)
			.map(Layout.Prim::link).toList();
		BuildRecord record=new BuildRecord(1,UUID.randomUUID().toString(),0,connection.agent(),source,
			"full-capture; warm-instance-only; source-lineage-unverified",simple,snapshot);
		WarmBuild warm=new WarmBuild(connection,file,root.id.value,record);
		List<WarmEdits.Binding> bindings=warmBindings(warm);
		WarmEdits.checkBindings(snapshot,bindings);
		for (int link=1;link<=snapshot.primCount();link++) {
			if (bindings.get(link-1).faceCount()!=snapshot.byLink(link).faceCount()) {
				throw new IllegalStateException("Face count changed during registration; full capture required");
			}
		}
		journal(file,record,true);
		warm.journalHash=warmJournalHash(file);
		warmBuilds.put(snapshot.root(),warm);
		return new WarmReceipt("registered",1,record.registrationId(),0,0,snapshot.root(),source,"full-capture",List.of(),
			List.of(),List.of(),List.of(),"not-applicable",WARM_WARNING,"Persisted record is not trusted after reconnect or restart; source lineage is unverified.");
	}
	private ObjectData warmRoot(WarmBuild warm,boolean fresh) {
		Connection connection=warm.connection; connected(connection);
		Layout.Snapshot snapshot=warm.record.snapshot();
		ObjectData root=resolve(connection.region(),snapshot.root());
		if (root.id.value!=warm.rootLocal) { throw new IllegalStateException("Root local identity changed; full capture required"); }
		if (fresh) { refresh(connection.region(),List.of(root)); }
		requireEditable(connection.region(),root);
		if (!root.fullProperties.owner().equalsIgnoreCase(connection.agent())) { throw new IllegalStateException("Root ownership changed; full capture required"); }
		ObjectData avatar=connection.region().getObject(new LLUUID(connection.agent()));
		int parent=snapshot.wearer()==null?0:avatar==null?-1:avatar.id.value;
		if (root.primState.parentId()!=parent||
		    (snapshot.wearer()!=null&&!snapshot.wearer().equalsIgnoreCase(connection.agent()))||
		    (snapshot.wearer()!=null&&attachmentPoint(root.primState.attachmentState())!=snapshot.attachmentPoint())||
		    (snapshot.wearer()==null&&root.primState.attachmentState()!=0)||
		    !Objects.equals(warm.record.sourceItem(),root.attachmentItemId==null?null:Layout.uuid(root.attachmentItemId))) {
			throw new IllegalStateException("Root attachment or source identity changed; full capture required");
		}
		connected(connection); return root;
	}
	private List<WarmEdits.Binding> warmBindings(WarmBuild warm) {
		Connection connection=warm.connection; warmRoot(warm,true);
		List<WarmEdits.Binding> result=readBindings(connection,warm.record.snapshot().root());
		warmRoot(warm,false); return result;
	}
	protected List<WarmEdits.Binding> migrationBindings(String root) { return readBindings(connection(),root); }
	private List<WarmEdits.Binding> readBindings(Connection connection,String root) {
		String token=UUID.randomUUID().toString();
		BindingProbe probe=new BindingProbe(root,token);
		BindingRequest request=new BindingRequest(connection.region(),probe);
		if (bindingRequests.putIfAbsent(root,request)!=null) { throw new IllegalStateException("Binding request already active"); }
		try {
			send(connection.region(),PrimPackets.helperRequest(connection.identity(),"JSLPRIM|"+token+"|bindings|"+root));
			List<WarmEdits.Binding> result=probe.await(helperTimeoutMillis);
			connected(connection); return result;
		} finally { bindingRequests.remove(root,request); }
	}
	private static String warmJournalHash(Path file) {
		try {
			java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
			try (var stream=Files.newInputStream(file)) {
				byte[] buffer=new byte[8192]; int read;
				while ((read=stream.read(buffer))!=-1) { digest.update(buffer,0,read); }
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (IOException|java.security.NoSuchAlgorithmException failure) {
			throw new IllegalStateException("Cannot verify warm build journal",failure);
		}
	}
	private static void checkWarmJournal(WarmBuild warm) {
		if (!Objects.equals(warm.journalHash,warmJournalHash(warm.journal))) {
			throw new IllegalStateException("Warm build journal changed; full registration required");
		}
	}
	private void validateHandoffBuild(VersionedHandoff.Plan plan,WarmBuild warm,long revision) {
		if (warmBuilds.get(plan.root())!=warm||!warm.record.registrationId().equals(plan.registrationId())||
		    warm.record.buildRevision()!=revision) {
			throw new IllegalStateException("Registered root, registration or build revision changed; full registration required");
		}
		checkWarmJournal(warm);
		if (plan.recipient().equalsIgnoreCase(warm.connection.agent())) {
			throw new IllegalArgumentException("Handoff recipient must be another avatar");
		}
		inventory().requireOwnedFolder(new LLUUID(plan.folder()));
		ObjectData root=warmRoot(warm,true);
		ownedStandalone(warm.connection,root,0x8000);
		WarmEdits.checkBindings(warm.record.snapshot(),warmBindings(warm));
		Layout.Snapshot actual=captureHUD(plan.root(),warm.record.snapshot().runtimeState());
		connected(warm.connection); checkWarmJournal(warm);
		checkBaseline(warm.record.snapshot(),actual);
		for (Layout.Prim prim:warm.record.snapshot().prims()) {
			Layout.Prim current=actual.byLink(prim.link());
			if (!Objects.equals(prim.textureEntry(),current.textureEntry())||!Objects.equals(prim.mediaUrl(),current.mediaUrl())) {
				throw new IllegalStateException("Raw texture or media state changed at link "+prim.link()+"; full registration required");
			}
		}
	}
	public synchronized VersionedHandoff.Receipt handoffWarmBuild(VersionedHandoff.Plan plan) {
		WarmBuild warm=warmBuilds.get(plan.root());
		if (warm==null) {
			throw new IllegalStateException("No warm registration for the exact root; full registration required");
		}
		Path file=warm.journal.resolveSibling("handoff-"+plan.id()+".jsonl");
		long[] validatedRevision={plan.baseRevision()};
		VersionedHandoff.Port port=new VersionedHandoff.Port() {
			public void validate(long revision) {
				validateHandoffBuild(plan,warm,revision); validatedRevision[0]=revision;
			}
			public long rename(String name,long revision) {
				Layout.Prim root=warm.record.snapshot().byLink(1);
				Layout.Edit update=new Layout.Edit("update",1,root.uuid(),name,null,null,null,null,null,null,null);
				Layout.Edit expect=new Layout.Edit("update",1,root.uuid(),root.name(),null,null,null,null,null,null,null);
				WarmReceipt result=applyWarmBuild(plan.root(),new LayoutBatch.Document(1,plan.root(),
					List.of(new LayoutBatch.Item(expect,update))),true,true);
				if (result.baseRevision()!=revision) { throw new IllegalStateException("Revision changed during rename"); }
				return result.buildRevision();
			}
			public VersionedHandoff.Copy copy(java.util.function.Consumer<String> beforeSubmit,
			                                    java.util.function.BiConsumer<String,String> candidate) throws IOException {
				String json=takeCopy(plan.root(),plan.folder(),true,tx->{
					validateHandoffBuild(plan,warm,validatedRevision[0]); beforeSubmit.accept(tx);
				},(item,binding)->candidate.accept(item.id(),binding));
				com.google.gson.JsonObject data=com.google.gson.JsonParser.parseString(json).getAsJsonObject();
				if (!"copy-item-observed-original-preserved".equals(data.get("status").getAsString())) {
					throw new IllegalStateException("Copy receipt does not identify the requested root and folder: "+json);
				}
				return new VersionedHandoff.Copy(data.get("item").getAsString(),data.get("transaction").getAsString(),
					data.get("binding").getAsString(),data.get("original").getAsString(),data.get("folder").getAsString());
			}
			public VersionedHandoff.OfferCheck inspect(String item) throws IOException {
				CheckedInventoryOffer result=Layout.JSON.fromJson(sendInventoryChecked(item,plan.recipient(),plan.expectedBits(),false,false),
					CheckedInventoryOffer.class);
				return new VersionedHandoff.OfferCheck(result.eligible(),Layout.JSON.toJsonTree(result).getAsJsonObject());
			}
			public VersionedHandoff.Offer offer(String item,java.util.function.Consumer<String> beforeSubmit) throws IOException {
				CheckedInventoryOffer result=Layout.JSON.fromJson(sendInventoryChecked(item,plan.recipient(),plan.expectedBits(),true,true,tx->{
					validateHandoffBuild(plan,warm,validatedRevision[0]);
					beforeSubmit.accept(tx);
				}),CheckedInventoryOffer.class);
				return new VersionedHandoff.Offer(result.status(),result.offerTransaction(),Layout.JSON.toJson(result));
			}
			public void journal(VersionedHandoff.Receipt receipt,boolean create) {
				String line=new com.google.gson.GsonBuilder().serializeNulls().create().toJson(receipt)+"\n";
				try (var channel=java.nio.channels.FileChannel.open(file,StandardOpenOption.WRITE,StandardOpenOption.SYNC,
						create?StandardOpenOption.CREATE_NEW:StandardOpenOption.APPEND)) {
					var bytes=StandardCharsets.UTF_8.encode(line);
					while (bytes.hasRemaining()) { channel.write(bytes); }
					channel.force(true);
				} catch (IOException failure) {
					throw new IllegalStateException("Cannot persist handoff journal "+file+"; recovery state: "+line,failure);
				}
			}
			public VersionedHandoff.Receipt previous() {
				if (!Files.exists(file)) { return null; }
				try {
					List<String> lines=Files.readAllLines(file,StandardCharsets.UTF_8);
					if (lines.isEmpty()) { throw new IllegalStateException("Handoff journal is empty"); }
					VersionedHandoff.Receipt receipt=Layout.JSON.fromJson(lines.get(lines.size()-1),VersionedHandoff.Receipt.class);
					if (receipt==null||!plan.id().equals(receipt.handoffId())||receipt.lastStage()==null) {
						throw new IllegalStateException("Handoff journal identity or stage is invalid");
					}
					return receipt;
				} catch (IOException|com.google.gson.JsonParseException failure) {
					throw new IllegalStateException("Cannot read prior handoff journal "+file+": "+failure.getMessage(),failure);
				}
			}
		};
		return VersionedHandoff.run(plan,port);
	}
	public synchronized WarmReceipt applyWarmBuild(String root,LayoutBatch.Document batch,boolean execute,boolean confirmRuntime) {
		String id=Layout.uuid(root); WarmBuild warm=warmBuilds.get(id);
		if (warm==null) {
			throw new IllegalStateException(Layout.JSON.toJson(new WarmReceipt("failed",1,null,0,0,id,null,
				"full-capture-required",List.of(),List.of(),List.of(),List.of(),"not-executed",WARM_WARNING,
				"No warm registration for this root; full capture/registration required")));
		}
		long base=warm.record.buildRevision();
		if (!execute) {
			Layout.Document preview=LayoutBatch.compose(warm.record.snapshot(),new LayoutBatch.Document(batch.version(),batch.root(),
				batch.items().stream().map(i->new LayoutBatch.Item(null,i.update())).toList()));
			if (preview.edits().stream().anyMatch(e->e.shape()!=null)) {
				throw new IllegalArgumentException("Shape edits require full capture and hudApply");
			}
			return new WarmReceipt("preview",1,warm.record.registrationId(),base,base,id,warm.record.sourceItem(),
				"not-validated",List.of(),List.of(),List.of(),List.of(),"not-executed",WARM_WARNING,"Live bindings and expectations are checked only on execution.");
		}
		if (!confirmRuntime) {
			throw new IllegalStateException(Layout.JSON.toJson(new WarmReceipt("failed",1,warm.record.registrationId(),base,base,id,
				warm.record.sourceItem(),"not-validated",List.of(),List.of(),List.of(),List.of(),"not-executed",WARM_WARNING,
				"confirmRuntime true is required")));
		}
		Map<Integer,FreshPrim> reads=new HashMap<>();
		List<WarmPacket> packetAttempts=new ArrayList<>();
		WarmEdits.Port port=new WarmEdits.Port() {
			public List<WarmEdits.Binding> bindings() { return warmBindings(warm); }
			public Layout.Prim read(Layout.Prim registered,WarmEdits.Binding binding) {
				Connection c=warm.connection; ObjectData rootObject=warmRoot(warm,false);
				ObjectData target=resolve(c.region(),registered.uuid()); refresh(c.region(),List.of(target)); requireEditable(c.region(),target);
				if (!target.fullProperties.owner().equalsIgnoreCase(c.agent())||
				    target.id.value!=(int)registered.localId()||
				    target.primState.parentId()!=(registered.link()==1?rootObject.primState.parentId():rootObject.id.value)) {
					throw new IllegalStateException("Target identity, parent or owner changed; full capture required");
				}
				if (!warm.record.noExtraParameterLinks().contains(registered.link())||!target.noExtraParams) {
					throw new IllegalStateException("Target extra parameters cannot be fingerprinted; full capture and hudApply required");
				}
				PrimTracking.State state=target.primState;
				Layout.Prim prim=new Layout.Prim(registered.link(),registered.uuid(),registered.localId(),
					target.fullProperties.name(),target.fullProperties.description(),state.position(),state.rotation(),state.scale(),
					state.shape(),binding.faceCount(),new TextureEntry(Base64.getDecoder().decode(state.textureEntry())).faces(binding.faceCount()),
					state.text(),state.textureEntry(),state.mediaUrl());
				reads.put(registered.link(),new FreshPrim(target)); connected(c); return prim;
			}
			public void write(Layout.Edit edit,Layout.Prim current) {
				Connection c=warm.connection; FreshPrim read=reads.get(edit.link());
				ObjectData object=read.object();
				List<Layout.Edit> steps=warmEditSteps(edit);
				int[] submitted={0}; Set<Integer> observed=new HashSet<>();
				String[] expectedTexture={null};
				Runnable check=()->{
					warmRoot(warm,false); read.check(c); requireEditable(c.region(),object);
					PrimTracking.State state=object.primState;
					if (!object.noExtraParams||state.parentId()!=(edit.link()==1?warmRoot(warm,false).primState.parentId():warm.rootLocal)||
					    !state.shape().equals(current.shape())||!object.fullProperties.owner().equalsIgnoreCase(c.agent())) {
						throw new IllegalStateException("Target dependencies changed after scoped read; full capture required");
					}
					Layout.Prim now=new Layout.Prim(current.link(),current.uuid(),current.localId(),object.fullProperties.name(),
						object.fullProperties.description(),state.position(),state.rotation(),state.scale(),state.shape(),current.faceCount(),
						new TextureEntry(Base64.getDecoder().decode(state.textureEntry())).faces(current.faceCount()),state.text(),
						state.textureEntry(),state.mediaUrl());
					for (int i=0;i<steps.size();i++) {
						Layout.Edit step=steps.get(i);
						Layout.Edit before=WarmEdits.expectedFields(current,step);
						if (i>=submitted[0]) {
							if (!matchesGuard(now,before,false)) {
								throw new IllegalStateException("Unsubmitted property changed at link "+edit.link());
							}
						} else if (matchesGuard(now,step,true)) { observed.add(i); }
						else if (observed.contains(i)||!matchesGuard(now,before,false)) {
							throw new IllegalStateException("Submitted property changed unexpectedly at link "+edit.link());
						}
						if (step.faces()!=null&&!step.faces().isEmpty()) {
							boolean old=Objects.equals(state.textureEntry(),current.textureEntry());
							boolean expected=expectedTexture[0]!=null&&Objects.equals(state.textureEntry(),expectedTexture[0]);
							if (!Objects.equals(state.mediaUrl(),current.mediaUrl())||
							    (i>=submitted[0]?!old:(!old&&!expected||observed.contains(i)&&!expected))) {
								throw new IllegalStateException("Target texture dependencies changed after scoped read");
							}
						}
					}
				};
				for (Layout.Edit step:steps) {
					int attempt=packetAttempts.size();
					packetAttempts.add(new WarmPacket(edit.link(),warmPacketProperties(step),"attempted-unconfirmed"));
					if (step.text()!=null) {
						SendGuard previous=beforeSend.get();
						try { beforeSend.set(new SendGuard(c,check,check)); writeText(c.region(),id,step); }
						finally { if (previous==null) { beforeSend.remove(); } else { beforeSend.set(previous); } }
					} else {
						List<Message> packets=PrimPackets.edit(c.identity(),object.id.value,step,object.primState,current.faceCount());
						if (packets.size()!=1) { throw new IllegalStateException("Unexpected warm edit packet count"); }
						Message packet=packets.get(0);
						if (packet instanceof ObjectImage image) {
							expectedTexture[0]=Base64.getEncoder().encodeToString(image.bobjectdata.get(0).vtextureentry.value);
						}
						guardedSend(c,packet,check,check);
					}
					packetAttempts.set(attempt,new WarmPacket(edit.link(),warmPacketProperties(step),"submitted-unverified"));
					submitted[0]++;
				}
			}
			public void verify(Layout.Prim actual,Layout.Edit edit) { verifyEdit(actual,edit); }
		};
		WarmEdits.Result result=null;
		try {
			checkWarmJournal(warm);
			result=withSession(()->WarmEdits.apply(warm.record.snapshot(),batch,port));
			long revision=base+(result.changes().isEmpty()?0:1);
			BuildRecord next=new BuildRecord(1,warm.record.registrationId(),revision,warm.record.owner(),warm.record.sourceItem(),
				"warm-scoped-targets-verified; other properties may be stale; source-lineage-unverified",
				warm.record.noExtraParameterLinks(),result.snapshot());
			checkWarmJournal(warm);
			if (revision!=base) {
				journal(warm.journal,next,false); warm.journalHash=warmJournalHash(warm.journal); warm.record=next;
			}
			return new WarmReceipt(result.changes().isEmpty()?"no-changes":"verified",1,next.registrationId(),base,revision,id,next.sourceItem(),
				"warm-instance-bindings-and-scoped-targets",result.submitted(),result.verified(),result.changes(),
				List.copyOf(packetAttempts),result.changes().isEmpty()?"no-write":"verified",WARM_WARNING,null);
		} catch (WarmEdits.Failure failure) {
			warmBuilds.remove(id,warm);
			WarmReceipt receipt=new WarmReceipt("failed",1,warm.record.registrationId(),base,base,id,warm.record.sourceItem(),
				"warm-invalidated-full-capture-required",failure.submitted(),failure.verified(),List.of(),
				List.copyOf(packetAttempts),"unverified",WARM_WARNING,failure.getMessage());
			throw new IllegalStateException(Layout.JSON.toJson(receipt),failure);
		} catch (IllegalStateException failure) {
			warmBuilds.remove(id,warm);
			WarmReceipt receipt=new WarmReceipt("failed",1,warm.record.registrationId(),base,base,id,warm.record.sourceItem(),
				"warm-invalidated-full-capture-required",result==null?List.of():result.submitted(),
				result==null?List.of():result.verified(),result==null?List.of():result.changes(),
				List.copyOf(packetAttempts),result==null?"unverified":"verified-but-record-not-persisted",WARM_WARNING,failure.getMessage());
			throw new IllegalStateException(Layout.JSON.toJson(receipt),failure);
		}
	}
	private static boolean matchesGuard(Layout.Prim prim,Layout.Edit edit,boolean written) {
		try {
			verifyEdit(prim,edit);
			if (!written) {
				return (edit.position()==null||edit.position().equals(prim.position()))&&
					(edit.rotation()==null||edit.rotation().equals(prim.rotation()))&&
					(edit.scale()==null||edit.scale().equals(prim.scale()))&&
					(edit.text()==null||edit.text().equals(prim.text()));
			}
			return (edit.position()==null||near(edit.position(),prim.position(),.0001))&&
				(edit.scale()==null||near(edit.scale(),prim.scale(),.0001))&&
				(edit.rotation()==null||nearRotationComponents(edit.rotation(),prim.rotation(),.0001));
		}
		catch (IllegalStateException failure) { return false; }
	}
	private static boolean nearRotationComponents(Layout.Rotation a,Layout.Rotation b,double epsilon) {
		double sign=a.x()*b.x()+a.y()*b.y()+a.z()*b.z()+a.w()*b.w()<0?-1:1;
		return Math.abs(a.x()-sign*b.x())<epsilon&&Math.abs(a.y()-sign*b.y())<epsilon&&
			Math.abs(a.z()-sign*b.z())<epsilon&&Math.abs(a.w()-sign*b.w())<epsilon;
	}
	private static List<String> warmPacketProperties(Layout.Edit edit) {
		List<String> properties=new ArrayList<>();
		if (edit.name()!=null) { properties.add("name"); }
		if (edit.description()!=null) { properties.add("description"); }
		if (edit.position()!=null) { properties.add("position"); }
		if (edit.rotation()!=null) { properties.add("rotation"); }
		if (edit.scale()!=null) { properties.add("scale"); }
		if (edit.faces()!=null&&!edit.faces().isEmpty()) { properties.add("faces"); }
		if (edit.text()!=null) { properties.add("text"); }
		return List.copyOf(properties);
	}
	private static List<Layout.Edit> warmEditSteps(Layout.Edit edit) {
		List<Layout.Edit> steps=new ArrayList<>();
		if (edit.name()!=null) { steps.add(new Layout.Edit("update",edit.link(),edit.uuid(),edit.name(),null,null,null,null,null,null,null)); }
		if (edit.description()!=null) { steps.add(new Layout.Edit("update",edit.link(),edit.uuid(),null,edit.description(),null,null,null,null,null,null)); }
		if (edit.position()!=null||edit.rotation()!=null||edit.scale()!=null) {
			steps.add(new Layout.Edit("update",edit.link(),edit.uuid(),null,null,edit.position(),edit.rotation(),edit.scale(),null,null,null));
		}
		if (edit.faces()!=null&&!edit.faces().isEmpty()) {
			steps.add(new Layout.Edit("update",edit.link(),edit.uuid(),null,null,null,null,null,null,edit.faces(),null));
		}
		if (edit.text()!=null) { steps.add(new Layout.Edit("update",edit.link(),edit.uuid(),null,null,null,null,null,null,null,edit.text())); }
		return List.copyOf(steps);
	}
	private ApplyResult applyReindexed(Layout.Snapshot baseline,List<Layout.Change> changes,Options options) {
		return operationReads(()->applyReindexedReads(baseline,changes,options));
	}
	private ApplyResult applyReindexedReads(Layout.Snapshot baseline,List<Layout.Change> changes,Options options) {
		Layout.Snapshot current=captureHUD(Reindex.id(baseline.root()),baseline.runtimeState());
		Reindex.verify(baseline,current,List.of());
		Layout.Snapshot before=current;
		Layout.Snapshot authenticated=current;
		Map<Integer,String> created=new TreeMap<>();
		List<Reindex.Script> scripts=new ArrayList<>();
		String phase="prepared-no-mutations";
		journal(options.migrationFile(),Reindex.recovery(phase,before,current,created,scripts,false,null),true);
		try {
			checkUnlinkedReindexAdditions(current,changes);
			TaskInventory.Item helper=batchedReads(current,true,()->collectReindexScripts(before,scripts));
			journal(options.migrationFile(),Reindex.recovery("script-stop-plan",before,current,created,scripts,false,null),false);
			for (Reindex.Script script: scripts) {
				if (!script.originallyRunning()) { continue; }
				phase="stopping-script:"+script.prim()+":"+script.item();
				journal(options.migrationFile(),Reindex.recovery(phase,before,current,created,scripts,false,null),false);
				setScriptRunning(script.prim(),script.item(),false,true);
			}
			current=captureHUD(before.root(),baseline.runtimeState());
			authenticated=current;
			Reindex.verify(before,current,List.of());
			checkReindexScripts(current,helper,scripts,options.migrationFile(),before,created,authenticated,true,true);
			for (Layout.Change change: changes) {
				Layout.Snapshot protectedBefore=current;
				batchedReads(authenticated,true,()->{ checkReindexEditable(protectedBefore); return null; });
				Layout.Edit e=change.edit(); Layout.Edit world=reindexWorldEdit(current.byLink(1),e);
				checkUnlinkedReindexAdditions(current,List.of(change));
				phase="rez-pending-plan:"+change.link();
				journal(options.migrationFile(),Reindex.recovery(phase,before,authenticated,created,scripts,false,null),false);
				Layout.Snapshot rezJournal=authenticated;
				String uuid=Reindex.id(rezReindexPrim(world,identified->{
					String id=Reindex.id(identified);
					if (Reindex.index(protectedBefore).containsKey(id)||created.containsValue(id)) {
						throw new IllegalStateException("New rez UUID is not a distinct identity");
					}
					created.put(change.link(),id);
					journal(options.migrationFile(),Reindex.recovery("rez-identified-plan:"+change.link(),
					        before,rezJournal,created,scripts,false,null),false);
				}).uuid());
				if (!uuid.equals(created.get(change.link()))) { throw new IllegalStateException("Rez identity changed after identification"); }
				phase="link-pending-plan:"+change.link();
				journal(options.migrationFile(),Reindex.recovery(phase,before,authenticated,created,scripts,false,null),false);
				checkReindexScripts(current,helper,scripts,options.migrationFile(),before,created,authenticated,false,false);
				List<Reindex.Script> unexpected=new ArrayList<>();
				for (TaskInventory.Item item: taskList(uuid)) {
					if (item.script()) { unexpected.add(new Reindex.Script(uuid,item.id(),item.name(),item.asset(),scriptRunning(uuid,item.id()))); }
				}
				if (!unexpected.isEmpty()) {
					scripts.addAll(unexpected); phase="unexpected-new-scripts-stop-plan:"+uuid;
					journal(options.migrationFile(),Reindex.recovery(phase,before,authenticated,created,scripts,false,null),false);
					for (Reindex.Script script: unexpected) {
						if (script.originallyRunning()) { setScriptRunning(uuid,script.item(),false,true); }
					}
					throw new IllegalStateException("Unexpected scripts in newly rezzed prim; stopped before linking");
				}
				try { linkReindexPrim(current.root(),uuid); }
				catch (RuntimeException linkFailure) {
					try { verifyKnownReindexScripts(authenticated,helper,scripts,options.migrationFile(),before,created); }
					catch (RuntimeException scriptFailure) { linkFailure.addSuppressed(scriptFailure); }
					throw linkFailure;
				}
				Layout.Snapshot postLinkJournal=authenticated;
				batchedReads(postLinkJournal,true,()->{
					verifyKnownReindexScripts(postLinkJournal,helper,scripts,options.migrationFile(),before,created); return null;
				});
				phase="linked-awaiting-capture-plan:"+change.link();
				current=captureHUD(before.root(),baseline.runtimeState());
				authenticated=current;
				Reindex.verify(protectedBefore,current,List.of(uuid));
				Layout.Prim observed=Reindex.index(current).get(uuid);
				Layout.Edit geometry=new Layout.Edit("update",observed.link(),uuid,e.name(),e.description(),
					e.position(),e.rotation(),e.scale(),e.shape()==null?PrimPackets.boxShape():e.shape(),null,null);
				verifyEdit(observed,geometry);
				phase="configuring-new-uuid:"+uuid;
				journal(options.migrationFile(),Reindex.recovery(phase,before,current,created,scripts,false,null),false);
				configureReindexPrim(uuid,e,current);
				Layout.Prim configured=readConfiguredReindexPrim(uuid,e,current);
				List<Layout.Prim> configuredPrims=current.prims().stream().map(p->p.uuid().equalsIgnoreCase(uuid)?configured:p).toList();
				current=new Layout.Snapshot(current.version(),current.root(),current.wearer(),current.attachmentPoint(),current.region(),
					current.runtimeState(),current.capturedAt(),current.primCount(),configuredPrims);
				Reindex.verify(protectedBefore,current,List.of(uuid));
				verifyEdit(Reindex.index(current).get(uuid),e);
				phase="configured-target-verified-plan:"+change.link();
				journal(options.migrationFile(),Reindex.recovery(phase,before,authenticated,created,scripts,false,null),false);
			}
			phase="final-capture-and-script-verification";
			Layout.Snapshot expected=current;
			current=captureHUD(before.root(),baseline.runtimeState());
			authenticated=current;
			Reindex.verify(expected,current,List.of());
			Reindex.verify(before,current,created.values());
			for (Layout.Change c: changes) { verifyEdit(Reindex.index(current).get(created.get(c.link())),c.edit()); }
			checkReindexScripts(current,helper,scripts,options.migrationFile(),before,created,authenticated,true,true);
			current=new Layout.Snapshot(current.version(),current.root(),current.wearer(),current.attachmentPoint(),current.region(),
			                            "reindexed-awaiting-script-migration",current.capturedAt(),current.primCount(),current.prims());
			Reindex.Recovery result=Reindex.recovery("complete-runtime-scripts-remain-stopped",before,current,created,scripts,true,null);
			journal(options.migrationFile(),result,false);
			return new ApplyResult(false,changes,current,List.of(),List.of(),result);
		} catch (RuntimeException failure) {
			Reindex.Recovery recovery=Reindex.recovery(phase,before,authenticated,created,scripts,false,failure.getMessage());
			try { journal(options.migrationFile(),recovery,false); }
			catch (IllegalStateException journalFailure) { failure.addSuppressed(journalFailure); }
			throw new IllegalStateException("Reindex stopped; no rollback/retry or script resume. Inspect migration journal "+
				options.migrationFile()+" and recapture before recovery; state: "+Layout.JSON.toJson(recovery),failure);
		}
	}
	private TaskInventory.Item collectReindexScripts(Layout.Snapshot snapshot,List<Reindex.Script> scripts) {
		checkReindexEditable(snapshot);
		TaskInventory.Item helper=null;
		for (Layout.Prim p:snapshot.prims()) {
			for (TaskInventory.Item item:taskList(p.uuid())) {
				if (!item.script()) { continue; }
				if (p.uuid().equalsIgnoreCase(snapshot.root())&&item.name().equals("JSLPrimCapture")) {
					if (helper!=null||item.asset()==null) { throw new IllegalStateException("Capture helper inventory identity is ambiguous or unknown"); }
					helper=item;
				} else { scripts.add(new Reindex.Script(p.uuid(),item.id(),item.name(),item.asset(),scriptRunning(p.uuid(),item.id()))); }
			}
		}
		if (helper==null||!scriptRunning(snapshot.root(),helper.id())) { throw new IllegalStateException("Unchanged root capture helper must remain running"); }
		return helper;
	}
	private void checkReindexScripts(Layout.Snapshot snapshot,TaskInventory.Item helper,List<Reindex.Script> scripts,
	                                Path file,Layout.Snapshot before,Map<Integer,String> created,Layout.Snapshot authenticated,
	                                boolean captured,boolean fullInventory) {
		ReadOperation operation=readOperation.get();
		boolean previous=operation!=null&&operation.forceInventory;
		if (operation!=null) { operation.forceInventory=fullInventory; }
		try {
			batchedReads(snapshot,captured,()->{
				checkReindexEditable(snapshot);
				verifyReindexScripts(snapshot,helper,scripts,file,before,created,authenticated); return null;
			});
		} finally { if (operation!=null) { operation.forceInventory=previous; } }
	}
	private static Layout.Edit reindexWorldEdit(Layout.Prim root,Layout.Edit edit) {
		Layout.Vec rotated=PrimTracking.rotate(root.rotation(),edit.position());
		return new Layout.Edit("add",edit.link(),null,edit.name(),edit.description(),
			new Layout.Vec(root.position().x()+rotated.x(),root.position().y()+rotated.y(),root.position().z()+rotated.z()),
			PrimTracking.worldRotation(root.rotation(),edit.rotation()),edit.scale(),edit.shape(),null,null);
	}
	protected void checkUnlinkedReindexAdditions(Layout.Snapshot snapshot,List<Layout.Change> changes) {
		Connection connection=connection(); Regional region=connection.region();
		Set<String> protectedIds=Reindex.index(snapshot).keySet();
		List<Layout.Edit> worlds=changes.stream().map(c->reindexWorldEdit(snapshot.byLink(1),c.edit())).toList();
		List<ObjectData> candidates=new ArrayList<>();
		for (int local:region.getObjects()) {
			ObjectData object=region.getObject(local);
			if (object.fullid==null||protectedIds.contains(Reindex.id(object.fullid.toUUIDString()))) { continue; }
			if (unlinkedRezCollision(object,worlds)) { candidates.add(object); }
		}
		if (candidates.isEmpty()) { connected(connection); return; }
		refresh(region,candidates); connected(connection);
		List<String> collisions=candidates.stream().filter(p->unlinkedRezCollision(p,worlds))
			.map(p->p.fullid.toUUIDString()+" local:"+Integer.toUnsignedString(p.id.value)).toList();
		if (!collisions.isEmpty()) {
			throw new IllegalStateException("Existing unlinked prim(s) match a planned addition by label or position: "+collisions+
				"; no adoption or automatic deletion. Review prior journal created UUIDs; explicitly delete only a verified owned "+
				"single-prim leftover before a new run. Do not delete unrelated objects.");
		}
	}
	private static boolean unlinkedRezCollision(ObjectData object,List<Layout.Edit> worlds) {
		PrimTracking.State state=object.primState;
		if (state!=null&&(state.pcode()!=9||state.parentId()!=0)) { return false; }
		return worlds.stream().anyMatch(e->e.name()!=null&&!e.name().isEmpty()&&(e.name().equals(object.name)||
			object.fullProperties!=null&&e.name().equals(object.fullProperties.name()))||
			e.description()!=null&&!e.description().isEmpty()&&(e.description().equals(object.description)||
			object.fullProperties!=null&&e.description().equals(object.fullProperties.description()))||
			state!=null&&near(e.position(),state.position(),.1));
	}
	protected void checkReindexEditable(Layout.Snapshot snapshot) {
		Regional region=bot.getRegional(); ObjectData root=editable(region,snapshot.root());
		if (root.primState.parentId()!=0||root.primState.attachmentState()!=0) {
			throw new IllegalArgumentException("Reindex requires an unparented, unattached standalone root");
		}
		for (Layout.Prim p: snapshot.prims()) {
			ObjectData object=editable(region,p.uuid());
			if (!object.fullProperties.owner().equalsIgnoreCase(bot.getUUID().toUUIDString())||
			    (object.fullProperties.ownerMask()&0x4000)==0||
			    object.primState.parentId()!=(p.uuid().equalsIgnoreCase(snapshot.root())?0:root.id.value)) {
				throw new IllegalStateException("Reindex requires bot-owned Modify prims in the measured standalone linkset");
			}
		}
	}
	protected void linkReindexPrim(String rootId,String uuid) {
		Regional region=bot.getRegional(); ObjectData root=editable(region,rootId),child=editable(region,uuid);
		if (root.primState.parentId()!=0||root.primState.attachmentState()!=0||child.primState.parentId()!=0||child.primState.attachmentState()!=0||
		    !root.fullProperties.owner().equalsIgnoreCase(bot.getUUID().toUUIDString())||
		    !child.fullProperties.owner().equalsIgnoreCase(bot.getUUID().toUUIDString())||
		    region.getObjects().stream().anyMatch(id->region.getObject(id).primState!=null&&region.getObject(id).primState.parentId()==child.id.value)) {
			throw new IllegalStateException("Reindex target/child ceased to be distinct owned standalone objects");
		}
		sendChecked(region,PrimPackets.topology(identity(),List.of(root.id.value,child.id.value),true),root,rootId);
		await(()->child.primState!=null&&child.primState.parentId()==root.id.value,15000,"Reindex link not observed; inspect journal before retry");
	}
	protected void configureReindexPrim(String uuid,Layout.Edit e,Layout.Snapshot snapshot) {
		Regional region=bot.getRegional(); ObjectData p=editable(region,uuid);
		Layout.Prim actual=Reindex.index(snapshot).get(Reindex.id(uuid));
		Layout.Edit update=new Layout.Edit("update",actual.link(),uuid,e.name(),e.description(),e.position(),e.rotation(),e.scale(),null,e.faces(),null);
		for (Message packet: PrimPackets.edit(identity(),p.id.value,update,p.primState,actual.faceCount())) { sendChecked(region,packet,p,uuid); }
	}
	protected Layout.Prim readConfiguredReindexPrim(String uuid,Layout.Edit edit,Layout.Snapshot snapshot) {
		Connection connection=connection(); ObjectData root=resolve(connection.region(),snapshot.root());
		ObjectData object=resolve(connection.region(),uuid);
		Layout.Prim previous=Reindex.index(snapshot).get(Reindex.id(uuid));
		if (Integer.toUnsignedLong(root.id.value)!=snapshot.byLink(1).localId()) {
			throw new IllegalStateException("Configured prim root local identity changed");
		}
		refresh(connection.region(),List.of(object),edit,root.id.value,previous.faceCount());
		requireEditable(connection.region(),object);
		if (Integer.toUnsignedLong(object.id.value)!=previous.localId()||object.primState.parentId()!=root.id.value||
		    object.primState.attachmentState()!=0||!object.fullProperties.owner().equalsIgnoreCase(connection.agent())||
		    !object.primState.shape().equals(previous.shape())) {
			throw new IllegalStateException("Configured prim identity/parent/ownership/shape changed: "+uuid);
		}
		PrimTracking.State state=object.primState;
		Layout.Prim measured=new Layout.Prim(previous.link(),uuid,Integer.toUnsignedLong(object.id.value),
			object.fullProperties.name(),object.fullProperties.description(),state.position(),state.rotation(),state.scale(),
			state.shape(),previous.faceCount(),new TextureEntry(Base64.getDecoder().decode(state.textureEntry())).faces(previous.faceCount()),
			state.text(),state.textureEntry(),state.mediaUrl());
		verifyEdit(measured,edit); connected(connection);
		// UDP text colour is quantized; retain untouched helper-measured fields in the expected composite.
		List<Layout.Face> faces=new ArrayList<>(previous.faces());
		if (edit.faces()!=null) {
			for (Layout.Face face:edit.faces()) {
				Layout.Face actual=measured.faces().stream().filter(f->f.face()==face.face()).findFirst().orElseThrow();
				for (int i=0;i<faces.size();i++) { if (faces.get(i).face()==face.face()) { faces.set(i,actual); } }
			}
		}
		return new Layout.Prim(measured.link(),uuid,measured.localId(),measured.name(),measured.description(),
			measured.position(),measured.rotation(),measured.scale(),previous.shape(),previous.faceCount(),faces,
			edit.text()==null?previous.text():measured.text(),measured.textureEntry(),previous.mediaUrl());
	}
	private static boolean sameAsset(String a,String b) { return a==null?b==null:b!=null&&a.equalsIgnoreCase(b); }
	private void verifyReindexScripts(Layout.Snapshot snapshot,TaskInventory.Item helper,List<Reindex.Script> scripts,
	                                 Path file,Layout.Snapshot before,Map<Integer,String> created,Layout.Snapshot authenticated) {
		Set<String> found=new HashSet<>(); boolean helperFound=false,drift=false;
		for (Layout.Prim p: snapshot.prims()) {
			for (TaskInventory.Item item: taskList(p.uuid())) {
				if (!item.script()) { continue; }
				if (p.uuid().equalsIgnoreCase(snapshot.root())&&item.id().equalsIgnoreCase(helper.id())) {
					if (!item.name().equals(helper.name())||!sameAsset(item.asset(),helper.asset())||!scriptRunning(p.uuid(),item.id())) { drift=true; }
					helperFound=true; continue;
				}
				String key=Reindex.id(p.uuid())+":"+Reindex.id(item.id()); found.add(key);
				Reindex.Script expected=scripts.stream().filter(s->s.prim().equalsIgnoreCase(p.uuid())&&s.item().equalsIgnoreCase(item.id())).findFirst().orElse(null);
				boolean running=scriptRunning(p.uuid(),item.id());
				if (expected==null) { scripts.add(new Reindex.Script(p.uuid(),item.id(),item.name(),item.asset(),running)); }
				if (running) {
					journal(file,Reindex.recovery("runtime-script-drift-stop:"+key,before,authenticated,created,scripts,false,null),false);
					setScriptRunning(p.uuid(),item.id(),false,true);
				}
				if (expected==null||!item.name().equals(expected.name())||!sameAsset(item.asset(),expected.asset())||running) { drift=true; }
			}
		}
		if (drift||!helperFound||scripts.stream().anyMatch(s->!found.contains(Reindex.id(s.prim())+":"+Reindex.id(s.item())))) {
			throw new IllegalStateException("Script/helper inventory or running-state drift; observed running runtime scripts were stopped, "+
				"helper was not altered. Do not continue topology or resume stale scripts");
		}
	}
	private void verifyKnownReindexScripts(Layout.Snapshot authenticated,TaskInventory.Item helper,List<Reindex.Script> scripts,
	                                      Path file,Layout.Snapshot before,Map<Integer,String> created) {
		boolean drift=!scriptRunning(authenticated.root(),helper.id());
		for (Reindex.Script script:scripts) {
			if (scriptRunning(script.prim(),script.item())) {
				drift=true;
				journal(file,Reindex.recovery("runtime-script-drift-stop:"+script.prim()+":"+script.item(),
					before,authenticated,created,scripts,false,null),false);
				setScriptRunning(script.prim(),script.item(),false,true);
			}
		}
		if (drift) { throw new IllegalStateException("Known runtime/helper running-state drift; runtime scripts stopped; no automatic resume"); }
	}
	private static List<String> appendBlockers(Layout.Snapshot baseline,long additions) {
		if (additions==0||baseline.primCount()==1&&additions==1) { return List.of(); }
		return List.of("Protected append unsupported: ObjectLink has no desired link index; insertion into an existing "+
		               "multi-prim root or sequential additions cannot be proven to preserve existing/requested indices. "+
		               "Only one child linked to a standalone single-prim root is supported. Confirmations cannot override "+
		               "this block; no script pause, rez or topology mutation has started.");
	}
	private static void requireAppendSupported(Layout.Snapshot baseline,long additions) {
		List<String> blockers=appendBlockers(baseline,additions);
		if (!blockers.isEmpty()) { throw new IllegalArgumentException(String.join("; ",blockers)); }
	}
	private <T> T withSession(java.util.function.Supplier<T> operation) {
		String old=operationSession.get(),current=bot.getSession().toUUIDString();
		if (old!=null&&!old.equals(current)) { throw new IllegalStateException("Login session changed; operation cancelled"); }
		operationSession.set(current);
		try { return operation.get(); }
		finally { if (old==null) { operationSession.remove(); } else { operationSession.set(old); } }
	}
	private ApplyResult applyInternal(Layout.Snapshot baseline,Layout.Document layout,Options options) {
		List<Layout.Change> changes=Layout.diff(baseline,layout);
		long additions=changes.stream().filter(c->c.action().equals("add")).count();
		List<String> blockers=appendBlockers(baseline,additions);
		boolean topology=changes.stream().anyMatch(c->!c.action().equals("update"));
		List<String> confirmations=new ArrayList<>();
		if (!changes.isEmpty()) { confirmations.add("execute true"); }
		if (topology) { confirmations.add("confirmTopology true"); confirmations.add("pauseScripts true"); }
		if (changes.stream().anyMatch(c->c.action().equals("remove"))) { confirmations.add("confirmDelete true"); }
		if (!options.execute()) { return new ApplyResult(true,changes,baseline,List.copyOf(confirmations),blockers); }
		requireAppendSupported(baseline,additions);
		if (changes.isEmpty()) { return new ApplyResult(false,changes,baseline,List.of()); }
		if (topology) { require(options.confirmTopology(),"confirmTopology"); require(options.pauseScripts(),"pauseScripts"); }
		for (Layout.Change c: changes) {
			if (c.action().equals("remove")) {
				require(options.confirmDelete(),"confirmDelete");
				if (c.link()<=Math.min(78,baseline.primCount())) { throw new IllegalArgumentException("Existing protected HUD link cannot be removed"); }
			}
		}
		List<Layout.Change> plannedRemovals=changes.stream().filter(c->c.action().equals("remove"))
		                                         .sorted(Comparator.comparingInt(Layout.Change::link).reversed()).toList();
		int plannedCount=baseline.primCount();
		for (Layout.Change c: plannedRemovals) {
			if (c.link()!=plannedCount--) { throw new IllegalArgumentException("Only trailing unprotected links may be removed"); }
		}
		for (Layout.Change c: changes.stream().filter(v->v.action().equals("add")).sorted(Comparator.comparingInt(Layout.Change::link)).toList()) {
			if (c.link()!=++plannedCount) { throw new IllegalArgumentException("New links must be consecutive"); }
		}
		String trashFolder=plannedRemovals.isEmpty()?null:((Inventory)bot.getHandler("Inventory")).folderForType(14).toUUIDString();
		Layout.Snapshot current=operationReads(()->{
			Layout.Snapshot preflight=captureHUD(baseline.root(),baseline.runtimeState());
			checkBaseline(baseline,preflight);
			requireAppendSupported(preflight,additions);
			Regional region=bot.getRegional();
			if (topology&&preflight.attachmentPoint()!=0) { throw new IllegalArgumentException("Structural apply requires a rezzed editable copy"); }
			batchedReads(preflight,true,()->{
				for (Layout.Change change: changes) {
					if (change.action().equals("update")) {
						ObjectData p=editable(region,change.uuid());
						if (change.edit().shape()!=null&&change.edit().faces()!=null&&!change.edit().faces().isEmpty()) {
							throw new IllegalArgumentException("Change shape first and recapture face count before editing appearance");
						}
						PrimPackets.edit(identity(),p.id.value,change.edit(),p.primState,preflight.byLink(change.link()).faceCount());
						if (change.edit().text()!=null) { textMessage(preflight.root(),change.edit(),"00000000-0000-0000-0000-000000000000"); }
					} else if (change.action().equals("add")) {
						PrimPackets.rez(identity(),change.edit().position(),change.edit().rotation(),change.edit().scale(),change.edit().shape());
					}
				}
				return null;
			});
			return preflight;
		});
		Regional region=bot.getRegional();
		List<Paused> paused=new ArrayList<>();
		Map<Integer,String> created=new TreeMap<>();
		Set<String> removed=new HashSet<>();
		try {
			if (options.pauseScripts()) { pause(current,paused); }
			// Removals run from the tail; existing source-addressed links are always protected.
			List<Layout.Change> removals=changes.stream().filter(c->c.action().equals("remove"))
			                                   .sorted(Comparator.comparingInt(Layout.Change::link).reversed()).toList();
			for (Layout.Change c: removals) {
				if (c.link()!=current.primCount()) { throw new IllegalArgumentException("Only trailing unprotected links may be removed"); }
				ObjectData p=editable(region,c.uuid());
				sendChecked(region,PrimPackets.topology(identity(),List.of(p.id.value),false),p,c.uuid());
				await(()->p.primState!=null&&p.primState.parentId()==0,15000,"Delink not verified");
				current=captureHUD(baseline.root(),baseline.runtimeState());
				removed.add(c.uuid()); verifyRemaining(baseline,current,removed);
				derezPrim(c.uuid(),"trash",trashFolder,true,true);
			}
			List<Layout.Change> adds=changes.stream().filter(c->c.action().equals("add"))
			                              .sorted(Comparator.comparingInt(Layout.Change::link)).toList();
			for (Layout.Change c: adds) {
				if (c.link()!=current.primCount()+1) { throw new IllegalArgumentException("Added links must be consecutive measured postconditions"); }
				PrimTracking.State root=resolve(region,baseline.root()).primState;
				Layout.Edit e=c.edit();
				Layout.Edit world=new Layout.Edit("add",e.link(),null,e.name(),e.description(),
				                       worldPosition(root,e.position()),worldRotation(root.rotation(),e.rotation()),e.scale(),e.shape(),null,null);
				String uuid=rezPrim(world,true).uuid(); created.put(c.link(),uuid);
				ObjectData newPrim=editable(region,uuid),rootPrim=editable(region,baseline.root());
				sendChecked(region,PrimPackets.topology(identity(),List.of(rootPrim.id.value,newPrim.id.value),true),rootPrim,baseline.root());
				await(()->newPrim.primState!=null&&newPrim.primState.parentId()==rootPrim.id.value,15000,"Link not verified");
				current=captureHUD(baseline.root(),baseline.runtimeState());
				verifyRemaining(baseline,current,removed);
				if (!current.byLink(c.link()).uuid().equals(uuid)) { throw new IllegalStateException("New prim did not receive requested link "+c.link()); }
			}
			for (Layout.Change c: changes) {
				if (c.action().equals("remove")) { continue; }
				String uuid=c.action().equals("add")?created.get(c.link()):c.uuid();
				Layout.Edit e=c.edit();
				Layout.Edit update=new Layout.Edit("update",c.link(),uuid,e.name(),e.description(),e.position(),
				                         e.rotation(),e.scale(),e.shape(),e.faces(),e.text());
				ObjectData p=editable(region,uuid);
				for (Message packet: PrimPackets.edit(identity(),p.id.value,update,p.primState,current.byLink(c.link()).faceCount())) {
					sendChecked(region,packet,p,uuid);
				}
				if (update.text()!=null) { writeText(region,current.root(),update); }
			}
			Layout.Snapshot after=captureHUD(baseline.root(),baseline.runtimeState());
			current=after;
			verifyRemaining(baseline,after,removed);
			for (Layout.Change c: changes) {
				if (!c.action().equals("remove")) { verifyEdit(after.byLink(c.link()),c.edit()); }
			}
			for (Iterator<Paused> iterator=paused.iterator();iterator.hasNext();) {
				Paused p=iterator.next();
				if (!removed.contains(p.prim)) { setScriptRunning(p.prim,p.item,true,true); }
				iterator.remove();
			}
			return new ApplyResult(false,changes,after,List.of());
		} catch (RuntimeException e) {
			throw new IllegalStateException("Apply stopped; partial changes/new prims may exist. Runtime scripts left paused: "+
			                                Layout.JSON.toJson(paused)+"; created UUID/link expectations: "+Layout.JSON.toJson(created)+
			                                "; last observed UUID/link map: "+Layout.JSON.toJson(linkMap(current))+"; "+e.getMessage(),e);
		}
	}
	private static Map<Integer,String> linkMap(Layout.Snapshot snapshot) {
		Map<Integer,String> result=new TreeMap<>(); for (Layout.Prim p: snapshot.prims()) { result.put(p.link(),p.uuid()); } return result;
	}
	private static void verifyRemaining(Layout.Snapshot before,Layout.Snapshot after,Set<String> removed) {
		if (!before.root().equals(after.root())) { throw new IllegalStateException("Root UUID changed"); }
		for (Layout.Prim p: before.prims()) {
			if (!removed.contains(p.uuid())&&!after.byLink(p.link()).uuid().equals(p.uuid())) {
				throw new IllegalStateException("Renumbered protected link "+p.link()+" "+p.name());
			}
		}
	}
	private void pause(Layout.Snapshot snapshot,List<Paused> paused) {
		for (Layout.Prim p: snapshot.prims()) {
			for (TaskInventory.Item item: taskList(p.uuid())) {
				if (item.script()&&!item.name().equals("JSLPrimCapture")&&scriptRunning(p.uuid(),item.id())) {
					// Record intent before sending: a timeout can still mean the simulator stopped the script.
					paused.add(new Paused(p.uuid(),item.id()));
					setScriptRunning(p.uuid(),item.id(),false,true);
				}
			}
		}
	}
	private void sendChecked(Regional region,Message message,ObjectData expected,String uuid) {
		ObjectData live=resolve(region,uuid);
		if (live!=expected||live.id.value!=expected.id.value) { throw new IllegalStateException("Prim local identity changed"); }
		send(region,message);
	}
	private void writeText(Regional region,String root,Layout.Edit edit) {
		String token=UUID.randomUUID().toString(); TextReply pending=new TextReply(root,region);
		textReplies.put(token,pending);
		try {
			ScriptDialogReply packet=PrimPackets.helperRequest(identity(),textMessage(root,edit,token));
			send(region,packet);
			await(()->pending.result!=null,15000,"Explicit floating-text helper reply unavailable");
			if (!pending.result.isEmpty()) { throw new IllegalStateException("Floating-text helper rejected edit: "+pending.result); }
		} finally { textReplies.remove(token,pending); }
	}
	private static String textMessage(String root,Layout.Edit edit,String token) {
		String json=new com.google.gson.Gson().toJson(Map.of("link",edit.link(),"uuid",edit.uuid(),"text",edit.text()));
		String message="JSLPRIM|"+token+"|text|"+root+"|"+json;
		if (message.getBytes(StandardCharsets.UTF_8).length>254) { throw new IllegalArgumentException("Floating-text request exceeds negative-channel 254-byte protocol limit"); }
		return message;
	}
	private static void checkBaseline(Layout.Snapshot before,Layout.Snapshot after) {
		Layout.verifyProtected(before,after);
		if (before.primCount()!=after.primCount()) { throw new IllegalStateException("HUD count drifted; recapture before applying"); }
		for (Layout.Prim p: before.prims()) {
			Layout.Prim live=after.byLink(p.link());
			if (!p.name().equals(live.name())||!p.description().equals(live.description())||
			    !near(p.position(),live.position(),.0001)||!near(p.scale(),live.scale(),.0001)||
			    !near(p.rotation(),live.rotation(),.0001)||!p.shape().equals(live.shape())||!p.faces().equals(live.faces())||
			    !Objects.equals(p.text(),live.text())) { throw new IllegalStateException("Baseline drift at link "+p.link()+"; recapture first"); }
		}
	}
	private static void verifyEdit(Layout.Prim actual,Layout.Edit edit) {
		if (edit.name()!=null&&!edit.name().equals(actual.name())||edit.description()!=null&&!edit.description().equals(actual.description())||
		    edit.position()!=null&&!near(edit.position(),actual.position(),.001)||
		    edit.rotation()!=null&&!near(edit.rotation(),actual.rotation(),.001)||
		    edit.scale()!=null&&!near(edit.scale(),actual.scale(),.001)||
		    edit.text()!=null&&(!edit.text().value().equals(actual.text().value())||
		    !near(edit.text().colour(),actual.text().colour(),.01)||Math.abs(edit.text().alpha()-actual.text().alpha())>.01)||
		    edit.shape()!=null&&!actual.shape().entrySet().containsAll(edit.shape().entrySet())) {
			throw new IllegalStateException("Simulator did not retain requested properties for link "+actual.link());
		}
		if (edit.faces()!=null) {
			for (Layout.Face face: edit.faces()) {
				Layout.Face got=actual.faces().stream().filter(f->f.face()==face.face()).findFirst().orElseThrow();
				if (face.texture()!=null&&!face.texture().equalsIgnoreCase(got.texture())||
				    face.colour()!=null&&!near(face.colour(),got.colour(),.01)||
				    face.fullbright()!=null&&!face.fullbright().equals(got.fullbright())||
				    !nearNullable(face.alpha(),got.alpha(),.01)||!nearNullable(face.glow(),got.glow(),.01)||
				    !nearNullable(face.repeatU(),got.repeatU(),.001)||!nearNullable(face.repeatV(),got.repeatV(),.001)||
				    !nearNullable(face.offsetU(),got.offsetU(),.001)||!nearNullable(face.offsetV(),got.offsetV(),.001)||
				    face.rotation()!=null&&Math.abs(Math.IEEEremainder(face.rotation()-got.rotation(),Math.PI*2))>.001) {
					throw new IllegalStateException("Face edit not verified at link "+actual.link()+" face "+face.face());
				}
			}
		}
	}
	private static boolean nearNullable(Double a,Double b,double epsilon) { return a==null||b!=null&&Math.abs(a-b)<epsilon; }
	private static boolean near(Layout.Vec a,Layout.Vec b,double e) {
		return Math.abs(a.x()-b.x())<e&&Math.abs(a.y()-b.y())<e&&Math.abs(a.z()-b.z())<e;
	}
	private static boolean near(Layout.Rotation a,Layout.Rotation b,double e) {
		double dot=Math.abs(a.x()*b.x()+a.y()*b.y()+a.z()*b.z()+a.w()*b.w()); return 1-dot<e;
	}
	private static Layout.Vec worldPosition(PrimTracking.State root,Layout.Vec local) {
		return PrimTracking.worldPosition(root,local);
	}
	private static Layout.Rotation worldRotation(Layout.Rotation a,Layout.Rotation b) {
		return PrimTracking.worldRotation(a,b);
	}
	public synchronized String setPrim(String selector,Layout.Edit edit,boolean execute) {
		if (!"update".equals(edit.action())) { throw new IllegalArgumentException("primSet accepts update patches only"); }
		if (edit.text()!=null||edit.faces()!=null&&!edit.faces().isEmpty()) {
			throw new IllegalArgumentException("Face/text edits require a measured baseline via hudApply or primSet baseline");
		}
		Regional region=connection().region(); ObjectData target=resolve(region,selector);
		if (edit.uuid()!=null&&!target.fullid.equals(new LLUUID(edit.uuid()))) {
			throw new IllegalArgumentException("Patch target UUID mismatch");
		}
		if (!execute) { return "Preview: "+Layout.JSON.toJson(edit); }
		ObjectData p=editable(region,selector);
		String uuid=p.fullid.toUUIDString();
		if (p!=target||edit.uuid()!=null&&!p.fullid.equals(new LLUUID(edit.uuid()))) { throw new IllegalArgumentException("Patch target UUID mismatch"); }
		for (Message packet: PrimPackets.edit(identity(),p.id.value,edit,p.primState,0)) { sendChecked(region,packet,p,uuid); }
		refresh(region,List.of(p)); PrimTracking.State state=p.primState;
		if (edit.name()!=null&&!edit.name().equals(p.name)||edit.description()!=null&&!edit.description().equals(p.description)||
		    edit.position()!=null&&!near(edit.position(),state.position(),.001)||
		    edit.rotation()!=null&&!near(edit.rotation(),state.rotation(),.001)||
		    edit.scale()!=null&&!near(edit.scale(),state.scale(),.001)||
		    edit.shape()!=null&&!state.shape().entrySet().containsAll(edit.shape().entrySet())) {
			throw new IllegalStateException("Prim edit not verified; simulator may have rejected or runtime scripts overwritten it");
		}
		return "Prim properties read back and verified";
	}
	public synchronized String linkExisting(Layout.Snapshot baseline,String child,Options options) {
		List<String> blockers=appendBlockers(baseline,1);
		if (!options.execute()) {
			if (!blockers.isEmpty()) { return "BLOCKED preview: "+String.join("; ",blockers); }
			return "Preview: link standalone prim "+child+" to single-prim root "+baseline.root()+" at link 2; verify root/child identities";
		}
		requireAppendSupported(baseline,1);
		return withSession(()->linkExistingInternal(baseline,child,options));
	}
	private String linkExistingInternal(Layout.Snapshot baseline,String child,Options options) {
		require(options.confirmTopology(),"confirmTopology"); require(options.pauseScripts(),"pauseScripts");
		Layout.Snapshot before=captureHUD(baseline.root(),baseline.runtimeState()); checkBaseline(baseline,before);
		requireAppendSupported(before,1);
		if (before.attachmentPoint()!=0) { throw new IllegalArgumentException("Linking requires a rezzed copy"); }
		Regional region=bot.getRegional(); ObjectData root=editable(region,baseline.root()),p=editable(region,child);
		if (p==root||p.primState.parentId()!=0||region.getObjects().stream().anyMatch(id->{
			PrimTracking.State s=region.getObject(id).primState; return s!=null&&s.parentId()==p.id.value;
		})) { throw new IllegalArgumentException("Child must be a distinct standalone prim"); }
		List<Paused> paused=new ArrayList<>();
		Layout.Snapshot observed=before;
		try {
			pause(before,paused); pausePrim(p.fullid.toUUIDString(),paused);
			sendChecked(region,PrimPackets.topology(identity(),List.of(root.id.value,p.id.value),true),root,baseline.root());
			await(()->p.primState!=null&&p.primState.parentId()==root.id.value,15000,"Link not observed");
			Layout.Snapshot after=captureHUD(baseline.root(),baseline.runtimeState()); observed=after;
			Layout.verifyProtected(before,after);
			if (after.primCount()!=before.primCount()+1||!after.byLink(after.primCount()).uuid().equals(p.fullid.toUUIDString())) {
				throw new IllegalStateException("New child did not append at expected link");
			}
			for (Iterator<Paused> iterator=paused.iterator();iterator.hasNext();) {
				Paused script=iterator.next(); setScriptRunning(script.prim,script.item,true,true); iterator.remove();
			}
			return Layout.JSON.toJson(after);
		} catch (RuntimeException e) {
			throw new IllegalStateException("Link stopped; scripts remain paused "+Layout.JSON.toJson(paused)+
			                                "; before UUID/link map "+Layout.JSON.toJson(linkMap(before))+
			                                "; observed UUID/link map "+Layout.JSON.toJson(linkMap(observed))+"; "+e.getMessage(),e);
		}
	}
	public synchronized String delinkExisting(Layout.Snapshot baseline,int link,Options options) {
		if (!options.execute()) { return "Preview: delink "+link+"; runtime scripts will remain paused for explicit recovery"; }
		return withSession(()->delinkExistingInternal(baseline,link,options));
	}
	private String delinkExistingInternal(Layout.Snapshot baseline,int link,Options options) {
		require(options.confirmTopology(),"confirmTopology"); require(options.pauseScripts(),"pauseScripts");
		if (link==1||link!=baseline.primCount()) { throw new IllegalArgumentException("Safe delink is restricted to the final child, never the root"); }
		Layout.Snapshot before=captureHUD(baseline.root(),baseline.runtimeState()); checkBaseline(baseline,before);
		if (before.attachmentPoint()!=0) { throw new IllegalArgumentException("Delinking requires a rezzed copy"); }
		Regional region=bot.getRegional(); ObjectData p=editable(region,before.byLink(link).uuid());
		List<Paused> paused=new ArrayList<>();
		try {
			pause(before,paused);
			sendChecked(region,PrimPackets.topology(identity(),List.of(p.id.value),false),p,p.fullid.toUUIDString());
			await(()->p.primState!=null&&p.primState.parentId()==0,15000,"Delink not observed");
			Layout.Snapshot after=captureHUD(baseline.root(),baseline.runtimeState());
			verifyRemaining(before,after,Set.of(p.fullid.toUUIDString()));
			return "Delink verified; runtime scripts intentionally remain paused until missing-link references are reviewed: "+
			       Layout.JSON.toJson(paused)+"; after snapshot: "+Layout.JSON.toJson(after);
		} catch (RuntimeException e) {
			throw new IllegalStateException("Delink stopped; scripts remain paused "+Layout.JSON.toJson(paused)+"; "+e.getMessage(),e);
		}
	}
	private void pausePrim(String prim,List<Paused> paused) {
		for (TaskInventory.Item item: taskList(prim)) {
			if (item.script()&&!item.name().equals("JSLPrimCapture")&&scriptRunning(prim,item.id())) {
				paused.add(new Paused(prim,item.id())); setScriptRunning(prim,item.id(),false,true);
			}
		}
	}
	private record RefreshTarget(ObjectData object,String uuid,int local,long prim,long properties,Layout.Edit expected,int parent,int faceCount) {
		boolean sameIdentity() { return object.id.value==local&&object.fullid!=null&&object.fullid.toUUIDString().equals(uuid); }
		boolean primStale() { return object.primState==null||object.completePrimRevision<=prim||
			expected!=null&&!geometryMismatches().isEmpty(); }
		List<String> geometryMismatches() {
			List<String> result=new ArrayList<>(rezGeometryMismatches(expected,object.primState,parent));
			if (faceCount>0&&expected.faces()!=null&&object.primState!=null) {
				try {
					PrimTracking.State s=object.primState;
					List<Layout.Face> faces=new TextureEntry(Base64.getDecoder().decode(s.textureEntry())).faces(faceCount);
					Layout.Prim actual=new Layout.Prim(expected.link(),uuid,Integer.toUnsignedLong(local),"","",s.position(),
						s.rotation(),s.scale(),s.shape(),faceCount,faces,s.text(),s.textureEntry(),s.mediaUrl());
					verifyEdit(actual,new Layout.Edit("update",expected.link(),uuid,null,null,null,null,null,null,expected.faces(),null));
				} catch (IllegalStateException|IllegalArgumentException failure) { result.add(failure.getMessage()); }
			}
			return result;
		}
		boolean propertiesStale() { return object.fullProperties==null||object.fullPropertiesRevision<=properties||
			expected!=null&&!rezPropertyMismatches(expected,object.fullProperties).isEmpty(); }
		boolean complete() { return !primStale()&&!propertiesStale()&&sameIdentity()&&object.primState.uuid().equals(uuid); }
		String stale() {
			List<String> fields=new ArrayList<>();
			if (object.primState==null||object.completePrimRevision<=prim) { fields.add("prim (last full update="+object.completePrimAt+", decode error="+object.primError+")"); }
			if (object.fullProperties==null||object.fullPropertiesRevision<=properties) {
				fields.add("properties/ObjectProperties (last full reply="+(object.fullProperties==null?0:object.fullProperties.receivedAt())+")");
			}
			if (expected!=null) {
				if (object.completePrimRevision<=prim) { mismatch(fields,"primRevision",">"+prim,object.completePrimRevision); }
				if (object.fullPropertiesRevision<=properties) { mismatch(fields,"propertiesRevision",">"+properties,object.fullPropertiesRevision); }
				fields.addAll(rezPropertyMismatches(expected,object.fullProperties));
				fields.addAll(geometryMismatches());
			}
			return uuid+" local:"+Integer.toUnsignedString(local)+" stale: "+String.join(", ",fields);
		}
	}
	private static final int REFRESH_RETRIES=2;
	private void checkRefreshTargets(Regional region,LLUUID session,List<RefreshTarget> targets) {
		if (bot.getRegional()!=region) { throw new IllegalStateException("Region changed while awaiting prim/property replies"); }
		if (!session.equals(bot.getSession())) { throw new IllegalStateException("Login changed while awaiting prim/property replies"); }
		for (RefreshTarget target:targets) {
			if (!target.sameIdentity()||region.getObject(new LLUUID(target.uuid()))!=target.object()) {
				throw new IllegalStateException("Prim identity changed during read: "+target.uuid());
			}
		}
	}
	private static final class IncompleteRefresh extends IllegalStateException {
		IncompleteRefresh(String message) { super(message); }
	}
	private static IncompleteRefresh incompleteRefresh(List<RefreshTarget> targets,int retries) {
		String prefix=targets.stream().anyMatch(t->t.faceCount()>0)?"Configured prim parameters not verified: ":
			targets.stream().anyMatch(t->t.expected()!=null)?"Rezzed prim parameters not verified: ":"Fresh read incomplete: ";
		return new IncompleteRefresh(prefix+String.join("; ",
			targets.stream().filter(t->!t.complete()).map(RefreshTarget::stale).toList())+"; retries: "+retries);
	}
	void refresh(Regional region,List<ObjectData> objects) {
		refresh(region,objects,null);
	}
	private void refresh(Regional region,List<ObjectData> objects,Layout.Edit expected) {
		refresh(region,objects,expected,0,0);
	}
	private void refresh(Regional region,List<ObjectData> objects,Layout.Edit expected,int parent,int faceCount) {
		refreshTargets(region,objects.stream().map(p->new RefreshTarget(p,p.fullid.toUUIDString(),p.id.value,p.completePrimRevision,p.fullPropertiesRevision,expected,parent,faceCount)).toList());
	}
	private void refreshTargets(Regional region,List<RefreshTarget> targets) {
		safeWaitThread();
		LLUUID session=bot.getSession();
		List<RefreshTarget> temporary=new ArrayList<>();
		RuntimeException failure=null;
		long deadline=System.nanoTime()+(refreshTimeoutMillis+spacingMillis*(9L*targets.size()+1))*1_000_000;
		int retries=0;
		try {
			for (int round=0;round<=REFRESH_RETRIES;round++) {
				checkRefreshTargets(region,session,targets);
				if (round>0&&targets.stream().allMatch(RefreshTarget::complete)) { return; }
				retries=round;
				ReadOperation operation=readOperation.get();
				int packetSize=operation!=null&&operation.scopedMigration?32:1;
				for (int offset=0;offset<targets.size();offset+=packetSize) {
					List<RefreshTarget> chunk=targets.subList(offset,Math.min(offset+packetSize,targets.size()));
					checkRefreshTargets(region,session,targets);
					if (System.nanoTime()>=deadline) { throw incompleteRefresh(targets,retries); }
					List<RefreshTarget> updates=chunk.stream().filter(t->t.primStale()).toList();
					if (round==0) { updates=chunk; }
					if (!updates.isEmpty()) {
						RequestMultipleObjects request=new RequestMultipleObjects(bot);
						request.bobjectdata=updates.stream().map(t->{
							var data=new RequestMultipleObjects_bObjectData();
							data.vid=new U32(t.local()); data.vcachemisstype=new U8(0); return data;
						}).toList();
						countMigration("primUpdateRequests"); send(region,request);
					}
					List<RefreshTarget> selections=chunk.stream().filter(t->t.propertiesStale()).toList();
					if (round==0) { selections=chunk; }
					if (!selections.isEmpty()) {
						synchronized(selectionLock) {
							List<RefreshTarget> unselected=selections.stream().filter(t->!manualSelections.contains(t.uuid())).toList();
							if (round==0) { temporary.addAll(unselected); }
							else if (!unselected.isEmpty()) {
								send(region,PrimPackets.select(identity(),unselected.stream().map(RefreshTarget::local).toList(),false));
							}
							checkRefreshTargets(region,session,targets);
							countMigration("primPropertySelections");
							send(region,PrimPackets.select(identity(),selections.stream().map(RefreshTarget::local).toList(),true));
						}
					}
				}
				long waitMillis=refreshTimeoutMillis/(REFRESH_RETRIES+1)+
					(round==REFRESH_RETRIES?refreshTimeoutMillis%(REFRESH_RETRIES+1):0);
				long roundDeadline=Math.min(deadline,System.nanoTime()+waitMillis*1_000_000);
				while (!targets.stream().allMatch(RefreshTarget::complete)&&System.nanoTime()<roundDeadline) {
					checkRefreshTargets(region,session,targets);
					long remaining=(roundDeadline-System.nanoTime())/1_000_000;
					sleep(Math.max(1,Math.min(25,remaining)));
				}
				checkRefreshTargets(region,session,targets);
				if (targets.stream().allMatch(RefreshTarget::complete)) { return; }
			}
			throw incompleteRefresh(targets,retries);
		} catch (RuntimeException e) { failure=e; throw e; }
		finally {
			ReadOperation operation=readOperation.get();
			int packetSize=operation!=null&&operation.scopedMigration?32:1;
			for (int offset=0;offset<temporary.size();offset+=packetSize) {
				List<RefreshTarget> chunk=temporary.subList(offset,Math.min(offset+packetSize,temporary.size()));
				try {
					synchronized(selectionLock) {
						List<RefreshTarget> deselect=chunk.stream().filter(t->!manualSelections.contains(t.uuid())).toList();
						if (deselect.isEmpty()) { continue; }
						if (bot.getRegional()!=region||!session.equals(bot.getSession())||deselect.stream().anyMatch(t->!t.sameIdentity())) {
							throw new IllegalStateException("Connection/prim identity changed; temporary selection cannot be restored");
						}
						send(region,PrimPackets.select(identity(),deselect.stream().map(RefreshTarget::local).toList(),false));
					}
				}
				catch (RuntimeException e) {
					if (failure!=null) { failure.addSuppressed(e); } else { failure=e; }
					log.log(java.util.logging.Level.WARNING,"Could not restore temporary prim selections "+chunk.stream().map(RefreshTarget::uuid).toList(),e);
				}
			}
			if (failure!=null&&targets.stream().allMatch(RefreshTarget::complete)) { throw failure; }
		}
	}
	protected void send(Regional region,Message message) {
		safeWaitThread();
		if (bot.getRegional()!=region) { throw new IllegalStateException("Region changed; edit cancelled"); }
		synchronized(sendLock) {
			long left=nextSend-System.nanoTime();
			if (left>0) { sleep(Math.max(1,left/1_000_000)); }
			if (bot.getRegional()!=region) { throw new IllegalStateException("Region changed; edit cancelled"); }
			if (operationSession.get()!=null&&!operationSession.get().equals(bot.getSession().toUUIDString())) {
				throw new IllegalStateException("Login session changed; operation cancelled");
			}
			SendGuard guard=beforeSend.get();
			if (guard!=null) { validateSend(guard); }
			left=nextSend-System.nanoTime();
			if (left>0) { sleep(Math.max(1,(left+999999)/1_000_000)); }
			if (bot.getRegional()!=region) { throw new IllegalStateException("Region changed; edit cancelled"); }
			if (operationSession.get()!=null&&!operationSession.get().equals(bot.getSession().toUUIDString())) {
				throw new IllegalStateException("Login session changed; operation cancelled");
			}
			if (guard!=null) { connected(guard.connection()); guard.finalCheck().run(); connected(guard.connection()); }
			if (message instanceof GetScriptRunning request) { scriptQuerySent(request); }
			region.circuit().send(message,true,sendObserver.get());
			nextSend=System.nanoTime()+spacingMillis*1_000_000;
		}
	}
	static void await(BooleanSupplier condition,long timeout,String failure) {
		long deadline=System.nanoTime()+timeout*1_000_000;
		while (!condition.getAsBoolean()) {
			if (System.nanoTime()>=deadline) { throw new IllegalStateException(failure); }
			sleep(25);
		}
	}
	private static void sleep(long millis) {
		try { Thread.sleep(millis); } catch (InterruptedException e) {
			Thread.currentThread().interrupt(); throw new IllegalStateException("Prim operation interrupted",e);
		}
	}
	private static void localFile(CommandEvent event) {
		if (!event.localConsole()) {
			throw new IllegalArgumentException("File commands are restricted to the local console/API");
		}
	}
	@CmdHelp(description="Discover HUD attachments on the bot's own logged-in avatar")
	public String hudDiscoverCommand(CommandEvent event) { return Layout.JSON.toJson(discoverHUDs()); }
	@CmdHelp(description="Interrogate the existing HUD and write a complete measured JSON snapshot; no writes/uploads")
	public synchronized String hudCaptureCommand(CommandEvent event,
	                                @Param(name="target",description="HUD UUID, local:id, name:exact; omitted for sole worn HUD") String target,
	                                @Param(name="file",description="Local output JSON file; omitted returns JSON") String file,
	                                @Param(name="state",description="Measured runtime state label, e.g. expanded") String state) throws IOException {
		if (file!=null) { localFile(event); }
		Connection connection=connection();
		Layout.Snapshot snapshot=captureHUD(target,state);
		String json=Layout.JSON.toJson(snapshot);
		if (file==null) { return json; }
		Files.writeString(Path.of(file),json,StandardOpenOption.CREATE_NEW);
		String sha256=ScriptMigration.hash(json.getBytes(StandardCharsets.UTF_8));
		String registration=registerMeasuredCapture(connection,snapshot,sha256);
		return "Complete measured HUD snapshot written; sha256="+sha256+"; migrationBaselineCache="+registration;
	}
	@CmdHelp(description="Read cached prim state with explicit unknowns; refresh using primRead")
	public String primFindCommand(CommandEvent event,
	                              @Param(name="target",description="UUID, local:id, name:exact") String target) {
		ObjectData p=resolve(event.region(),target);
		ObjectData.Properties properties=p.fullProperties!=null?p.fullProperties:p.properties;
		Map<String,Object> result=new LinkedHashMap<>();
		result.put("uuid",p.fullid.toUUIDString()); result.put("state",p.primState);
		result.put("name",properties==null?p.name:properties.name()); result.put("description",properties==null?p.description:properties.description()); result.put("unknown",p.primError);
		List<String> unknowns=new ArrayList<>();
		if (p.primState==null) { unknowns.add("Complete geometry unavailable"+(p.primError==null?"":": "+p.primError)); }
		if (p.name==null) { unknowns.add("Name not received"); }
		if (p.description==null) { unknowns.add("Description not received"); }
		if (properties==null) { unknowns.add("Permissions not received"); }
		if (properties==null||properties.baseMask()==null) { unknowns.add("baseMask not received in full ObjectProperties"); }
		if (properties==null||properties.nextOwnerMask()==null) { unknowns.add("nextOwnerMask not received in full ObjectProperties"); }
		result.put("unknowns",unknowns);
		result.put("owner",properties==null?null:properties.owner()); result.put("group",properties==null?null:properties.group());
		result.put("creator",properties==null?null:properties.creator());
		result.put("ownerMask",properties==null?null:Integer.toUnsignedLong(properties.ownerMask()));
		result.put("groupMask",properties==null?null:Integer.toUnsignedLong(properties.groupMask()));
		result.put("everyoneMask",properties==null?null:Integer.toUnsignedLong(properties.everyoneMask()));
		result.put("baseMask",properties==null||properties.baseMask()==null?null:Integer.toUnsignedLong(properties.baseMask()));
		result.put("nextOwnerMask",properties==null||properties.nextOwnerMask()==null?null:Integer.toUnsignedLong(properties.nextOwnerMask()));
		result.put("propertiesSource",properties==null?null:properties.source());
		result.put("propertiesAt",properties==null?null:properties.receivedAt()); result.put("completePrimAt",p.completePrimAt);
		result.put("updateOwner",p.updateOwner==null?null:p.updateOwner.toUUIDString());
		result.put("noExtraParams",p.noExtraParams);
		result.put("extraParams",p.extraParams);
		result.put("attachmentItemId",p.attachmentItemId);
		ObjectData avatar=event.region().getObject(bot.getUUID());
		result.put("wearer",p.primState!=null&&avatar!=null&&p.primState.parentId()==avatar.id.value?bot.getUUID().toUUIDString():null);
		return Layout.JSON.toJson(result);
	}
	@CmdHelp(description="Request fresh prim geometry and properties")
	public String primReadCommand(CommandEvent event,@Param(name="target",description="Prim selector") String target) {
		refresh(event.region(),List.of(resolve(event.region(),target))); return primFindCommand(event,target);
	}
	/** Where the renderer gets viewer-permitted mesh/texture bytes; tests override this to mock the region. */
	protected net.coagulate.JSLBot.Render.AssetSource assetSource(Regional region) {
		return new net.coagulate.JSLBot.Render.CapsAssetSource(region.circuit().getCAPS());
	}
	/**
	 * Renders one rezzed static linkset from fixed virtual cameras. Read-only: it refreshes the linkset like primRead
	 * does, fetches only the mesh/texture bytes the region capabilities return, and writes nothing.
	 */
	public net.coagulate.JSLBot.Render.ObjectRenderer.Result renderObject(String selector,net.coagulate.JSLBot.Render.ObjectRenderer.Options options) {
		Connection connection=connection();
		Regional region=connection.region();
		ObjectData root=resolve(region,selector);
		refresh(region,List.of(root));
		connected(connection);
		PrimTracking.State rootState=root.primState;
		if (rootState==null) { throw new IllegalStateException("Complete geometry unavailable for the target"+(root.primError==null?"":": "+root.primError)); }
		if (rootState.parentId()!=0) {
			throw new IllegalArgumentException("Target is a child prim or an attachment (parent local:"+Integer.toUnsignedString(rootState.parentId())+
				"); choose the root prim of a rezzed object");
		}
		if (rootState.pcode()!=9) { throw new IllegalArgumentException("Target is not a prim (pcode "+rootState.pcode()+")"); }
		List<ObjectData> children=new ArrayList<>();
		for (int id: region.getObjects()) {
			ObjectData child=region.getObject(id);
			if (child==root||child.agent||child.fullid==null) { continue; }
			boolean linked=child.parentid!=null&&child.parentid.value==root.id.value||
				child.primState!=null&&child.primState.parentId()==root.id.value;
			if (linked) { children.add(child); }
		}
		children.sort(Comparator.comparingInt(c->c.id.value));
		Map<ObjectData,Long> before=new HashMap<>();
		for (ObjectData child: children) { before.put(child,child.completePrimRevision); }
		String refreshFailure=null;
		if (!children.isEmpty()) {
			try { refresh(region,children); }
			catch (IllegalStateException e) { connected(connection); refreshFailure=e.getMessage(); }
		}
		String rootId=root.fullid.toUUIDString();
		List<net.coagulate.JSLBot.Render.ObjectRenderer.PrimSpec> prims=new ArrayList<>();
		List<net.coagulate.JSLBot.Render.ObjectRenderer.Gap> unresolved=new ArrayList<>();
		prims.add(renderSpec(1,root,true));
		int link=1;
		for (ObjectData child: children) {
			link++;
			String scope="part "+link+" ("+child.fullid.toUUIDString()+")";
			PrimTracking.State s=child.primState;
			if (s==null||child.completePrimRevision<=before.get(child)) {
				unresolved.add(new net.coagulate.JSLBot.Render.ObjectRenderer.Gap(scope,"prim-not-refreshed",
					"Child update was not freshly received"+(refreshFailure==null?"":" ("+refreshFailure+")")+"; its geometry is not drawn"));
			} else if (s.pcode()!=9) {
				unresolved.add(new net.coagulate.JSLBot.Render.ObjectRenderer.Gap(scope,"not-prim","Child is not a prim (pcode "+s.pcode()+")"));
			} else if (child.sculpt==null) {
				unresolved.add(new net.coagulate.JSLBot.Render.ObjectRenderer.Gap(scope,"mesh-parameters-unknown","Mesh/sculpt parameters were not received"));
			} else { prims.add(renderSpec(link,child,false)); }
		}
		connected(connection);
		if (resolve(region,rootId)!=root) { throw new IllegalStateException("Connection/identity changed during render read"); }
		String name=root.fullProperties!=null?root.fullProperties.name():root.name;
		var scene=new net.coagulate.JSLBot.Render.ObjectRenderer.Scene(rootId,name==null?"":name,rootState.position(),rootState.rotation(),prims,unresolved);
		return net.coagulate.JSLBot.Render.ObjectRenderer.render(scene,options,assetSource(region));
	}
	private net.coagulate.JSLBot.Render.ObjectRenderer.PrimSpec renderSpec(int link,ObjectData object,boolean root) {
		PrimTracking.State s=object.primState; PrimTracking.Sculpt sculpt=object.sculpt;
		String name=object.fullProperties!=null?object.fullProperties.name():object.name;
		if (sculpt==null) { throw new IllegalStateException("Mesh/sculpt parameters were not received for "+(root?"the root prim":"a prim")+"; a mesh cannot be told from a parametric prim"); }
		boolean renderMaterial=object.extraParams!=null&&object.extraParams.types().contains(0x80);
		return new net.coagulate.JSLBot.Render.ObjectRenderer.PrimSpec(link,object.fullid.toUUIDString(),name==null?"":name,
			root?new Layout.Vec(0,0,0):s.position(),root?new Layout.Rotation(0,0,0,1):s.rotation(),s.scale(),
			sculpt.mesh()?sculpt.asset():null,sculpt.sculpted()?sculpt.type()&7:0,sculpt.animatedMesh(),sculpt.flexible(),s.textureEntry(),renderMaterial);
	}
	@CmdHelp(description="Render labelled PNG views of one rezzed object (root + linked prims) from fixed cameras into a NEW local directory; read-only, offline decode")
	public String primRenderCommand(CommandEvent event,
	                                @Param(name="target",description="Root prim UUID, local:id or name:exact") String target,
	                                @Param(name="dir",description="New local output directory (must not exist); receives view PNGs, sheet.png, report.json") String dir,
	                                @Param(name="frame",description="world (default), root or both") String frame,
	                                @Param(name="views",description="Comma list: north,south,east,west,top,bottom (world) or +x,-x,+y,-y,+z,-z,+x+y+z (root); default all six") String views,
	                                @Param(name="size",description="Tile size 256..1024 pixels (default 512)") String size,
	                                @Param(name="lod",description="high (default), medium, low or lowest mesh detail") String lod,
	                                @Param(name="textures",description="true (default) decodes face textures; false uses base colour only") String textures,
	                                @Param(name="backfaces",description="true (default) tints back-facing triangles magenta; false culls them") String backfaces) throws IOException {
		localFile(event);
		if (dir==null||dir.isBlank()) { throw new IllegalArgumentException("Supply dir, a new local output directory"); }
		var defaults=net.coagulate.JSLBot.Render.ObjectRenderer.Options.defaults();
		var options=new net.coagulate.JSLBot.Render.ObjectRenderer.Options(frame==null?defaults.frame():frame.toLowerCase(Locale.ROOT),
			views==null||views.isBlank()?null:views,size==null?defaults.size():Integer.parseInt(size),
			net.coagulate.JSLBot.Render.ObjectRenderer.Options.lod(lod),textures==null||flag(textures),backfaces==null||flag(backfaces),defaults.textureBytes());
		Path output=Path.of(dir);
		if (Files.exists(output)) { throw new IllegalArgumentException("Output directory already exists; choose a new one"); }
		var result=renderObject(target,options);
		if (result.views().isEmpty()) {
			return "No image produced: "+result.report().status()+"; "+result.report().orientationEvidence()+"; gaps="+Layout.JSON.toJson(result.report().gaps());
		}
		Files.createDirectory(output);
		var report=result.report();
		for (var view: result.views()) { writePng(output.resolve(view.id()+".png"),view.image()); }
		writePng(output.resolve("sheet.png"),result.sheet());
		Files.writeString(output.resolve("report.json"),Layout.JSON.toJson(report),StandardOpenOption.CREATE_NEW);
		return "Render "+report.status()+": "+report.orientationEvidence()+"; wrote "+result.views().size()+" views, sheet.png and report.json to "+output;
	}
	private static void writePng(Path file,java.awt.image.BufferedImage image) throws IOException {
		try (var out=Files.newOutputStream(file,StandardOpenOption.CREATE_NEW)) {
			if (!javax.imageio.ImageIO.write(image,"png",out)) { throw new IOException("No PNG writer available"); }
		}
	}
	@CmdHelp(description="Preview a declarative layout against a measured snapshot; no grid connection needed")
	public String hudDiffCommand(CommandEvent event,@Param(name="baseline",description="Measured snapshot file") String baseline,
	                             @Param(name="layout",description="Layout patch file") String layout) throws IOException {
		localFile(event);
		return Layout.JSON.toJson(Layout.diff(Layout.parse(Files.readString(Path.of(baseline)),Layout.Snapshot.class),
		                                     Layout.parse(Files.readString(Path.of(layout)),Layout.Document.class)));
	}
	@CmdHelp(description="Check source HUD constants against actual measured link coverage")
	public String hudCheckCommand(CommandEvent event,@Param(name="file",description="Measured snapshot file") String file,
	                              @Param(name="constants",description="Read-only LSHUDConstants.lsl path") String constants) throws IOException {
		localFile(event); Layout.checkConstants(Layout.parse(Files.readString(Path.of(file)),Layout.Snapshot.class),
		                                       Files.readString(Path.of(constants)));
		return "Measured links cover numeric HUD constants; symbolic names are not inferred prim names";
	}
	private static boolean flag(String value) {
		if (value==null) { return false; }
		if (value.equalsIgnoreCase("true")) { return true; }
		if (value.equalsIgnoreCase("false")) { return false; }
		throw new IllegalArgumentException("Boolean parameters must be true or false");
	}
	private static Options options(String execute,String topology,String delete,String pause) {
		return new Options(flag(execute),flag(topology),flag(delete),flag(pause));
	}
	private static Layout.Snapshot baseline(CommandEvent event,String file) throws IOException {
		localFile(event); return Layout.parse(Files.readString(Path.of(file)),Layout.Snapshot.class);
	}
	@CmdHelp(description="Preview/apply a measured HUD layout; default is preview; topology requires explicit confirmation and pausing")
	public String hudApplyCommand(CommandEvent event,@Param(name="baseline",description="Measured snapshot file") String baseline,
	                              @Param(name="layout",description="Declarative layout file") String layout,
	                              @Param(name="execute",description="true to execute, omitted/false previews") String execute,
	                              @Param(name="confirmTopology",description="Explicit true for link/delink/rez layout operations") String topology,
	                              @Param(name="confirmDelete",description="Explicit true for layout deletions") String delete,
	                              @Param(name="pauseScripts",description="Explicit true to stop runtime scripts; reindex never restores them") String pause,
	                              @Param(name="allowReindex",description="Explicit true for additions-only UUID-verified migration; scripts remain stopped") String reindex,
	                              @Param(name="migrationFile",description="New local JSONL recovery journal required for executing reindex") String migration) throws IOException {
		Layout.Snapshot before=baseline(event,baseline);
		Layout.Document patch=Layout.parse(Files.readString(Path.of(layout)),Layout.Document.class);
		return Layout.JSON.toJson(apply(before,patch,new Options(flag(execute),flag(topology),flag(delete),flag(pause),
		                                                     flag(reindex),migration==null?null:Path.of(migration))));
	}
	@CmdHelp(description="Combine compatible update patches into one full-preflight/readback apply; default preview")
	public String hudBatchApplyCommand(CommandEvent event,@Param(name="baseline",description="Measured snapshot file") String baseline,
	                                   @Param(name="batch",description="Batch JSON file") String batch,
	                                   @Param(name="execute",description="Explicit true to write") String execute,
	                                   @Param(name="pauseScripts",description="Explicit true to pause runtime scripts") String pause,
	                                   @Param(name="confirmRuntime",description="Acknowledge scripts may override edits") String confirm) throws IOException {
		Layout.Snapshot before=baseline(event,baseline);
		LayoutBatch.Document document=Layout.parse(Files.readString(Path.of(batch)),LayoutBatch.Document.class);
		return Layout.JSON.toJson(applyBatch(before,document,flag(execute),flag(pause),flag(confirm)));
	}
	@CmdHelp(description="Capture and register a warm owned HUD; writes a new local build journal")
	public String hudWarmRegisterCommand(CommandEvent event,@Param(name="target",description="Exact owned HUD root") String target,
	                                     @Param(name="state",description="Runtime state label") String state,
	                                     @Param(name="journal",description="New local JSONL build record") String journal) {
		localFile(event);
		return Layout.JSON.toJson(registerWarmBuild(target,state,Path.of(Objects.requireNonNull(journal,"journal is required"))));
	}
	@CmdHelp(description="Apply scoped edits to a currently registered warm HUD; default preview")
	public String hudWarmApplyCommand(CommandEvent event,@Param(name="root",description="Registered live root UUID") String root,
	                                  @Param(name="batch",description="Local batch JSON file") String batch,
	                                  @Param(name="execute",description="Explicit true to write") String execute,
	                                  @Param(name="confirmRuntime",description="Acknowledge scripts can override edits") String confirm) throws IOException {
		localFile(event);
		LayoutBatch.Document document=Layout.parse(Files.readString(Path.of(batch)),LayoutBatch.Document.class);
		return Layout.JSON.toJson(applyWarmBuild(root,document,flag(execute),flag(confirm)));
	}
	@CmdHelp(description="Preview or execute a one-shot journaled versioned take-copy and checked offer")
	public String hudWarmHandoffCommand(CommandEvent event,
		@Param(name="id",description="New stable handoff UUID") String id,
		@Param(name="root",description="Exact warm registered root UUID") String root,
		@Param(name="registration",description="Warm registration UUID") String registration,
		@Param(name="revision",description="Expected build revision") String revision,
		@Param(name="folder",description="Owned destination folder UUID") String folder,
		@Param(name="target",description="Recipient avatar UUID") String target,
		@Param(name="permissions",description="Required recipient modify,copy,transfer bits") String permissions,
		@Param(name="rename",description="Optional explicitly requested working-root name") String rename,
		@Param(name="execute",description="Explicit true to execute") String execute,
		@Param(name="confirmCopy",description="Explicit true to take one copy") String confirmCopy,
		@Param(name="confirmSend",description="Explicit true to submit one checked offer") String confirmSend,
		@Param(name="confirmRename",description="Explicit true to rename the working root") String confirmRename,
		@Param(name="confirmRuntime",description="Acknowledge scripts may override renamed properties") String confirmRuntime) {
		localFile(event);
		var plan=new VersionedHandoff.Plan(id,root,registration,Long.parseLong(Objects.requireNonNull(revision,"revision required")),
			folder,target,InventoryHandoff.recipientBits(permissions),rename,flag(execute),flag(confirmCopy),flag(confirmSend),
			flag(confirmRename),flag(confirmRuntime));
		return Layout.JSON.toJson(handoffWarmBuild(plan));
	}
	@CmdHelp(description="Preview/set prim properties from an update patch; face/text changes require baseline")
	public String primSetCommand(CommandEvent event,@Param(name="target",description="Prim selector") String target,
	                             @Param(name="file",description="Local update patch JSON file") String file,
	                             @Param(name="patch",description="Compact update JSON; use file for names containing spaces") String patch,
	                             @Param(name="baseline",description="Measured snapshot file for HUD faces/text/link validation") String baseline,
	                             @Param(name="execute",description="Explicit true to write; default preview") String execute,
	                             @Param(name="pauseScripts",description="Explicit true to pause runtime scripts") String pause) throws IOException {
		if (file!=null) { localFile(event); patch=Files.readString(Path.of(file)); }
		Layout.Edit edit=Layout.parse(Objects.requireNonNull(patch,"Supply file or patch"),Layout.Edit.class);
		if (baseline!=null) {
			Layout.Snapshot snapshot=baseline(event,baseline);
			if (!"update".equals(edit.action())) { throw new IllegalArgumentException("primSet accepts update only"); }
			if (target!=null&&(edit.uuid()==null||!new LLUUID(Layout.uuid(target)).equals(new LLUUID(edit.uuid())))) {
				throw new IllegalArgumentException("With baseline, target must equal patch UUID");
			}
			if (edit.uuid()!=null) {
				String measured=snapshot.byLink(edit.link()).uuid();
				if (new LLUUID(measured).equals(new LLUUID(edit.uuid()))) {
					edit=new Layout.Edit(edit.action(),edit.link(),measured,edit.name(),edit.description(),edit.position(),
					                     edit.rotation(),edit.scale(),edit.shape(),edit.faces(),edit.text());
				}
			}
			return Layout.JSON.toJson(apply(snapshot,new Layout.Document(1,snapshot.root(),List.of(edit)),
			                               new Options(flag(execute),false,false,flag(pause))));
		}
		return setPrim(target,edit,flag(execute));
	}
	@CmdHelp(description="Select/deselect a prim for viewer property requests")
	public String primSelectCommand(CommandEvent event,@Param(name="target",description="Prim selector") String target,
	                                @Param(name="selected",description="true selects; false deselects") String selected) {
		selectPrim(target,selected==null||flag(selected)); return "Selection request submitted";
	}
	@CmdHelp(description="Deselect a prim")
	public String primDeselectCommand(CommandEvent event,@Param(name="target",description="Prim selector") String target) {
		selectPrim(target,false); return "Deselection request submitted";
	}
	@CmdHelp(description="Preview/rez a prim from an add specification with world-space coordinates")
	public String primRezCommand(CommandEvent event,@Param(name="file",description="Local add specification file") String file,
	                             @Param(name="execute",description="Explicit true to rez, default preview") String execute) throws IOException {
		localFile(event); return Layout.JSON.toJson(rezPrim(Layout.parse(Files.readString(Path.of(file)),Layout.Edit.class),flag(execute)));
	}
	@CmdHelp(description="Link one existing standalone prim to a measured root and verify link ordering")
	public String primLinkCommand(CommandEvent event,@Param(name="baseline",description="Measured root snapshot file") String file,
	                              @Param(name="child",description="Standalone child UUID/selector") String child,
	                              @Param(name="execute",description="Explicit true to link") String execute,
	                              @Param(name="confirmTopology",description="Explicit true topology confirmation") String confirm,
	                              @Param(name="pauseScripts",description="Explicit true to pause runtime scripts") String pause) throws IOException {
		return linkExisting(baseline(event,file),child,options(execute,confirm,null,pause));
	}
	@CmdHelp(description="Delink the final child of a measured root; leaves runtime scripts paused for explicit recovery")
	public String primDelinkCommand(CommandEvent event,@Param(name="baseline",description="Measured root snapshot file") String file,
	                                @Param(name="link",description="Final child link number") String link,
	                                @Param(name="execute",description="Explicit true to delink") String execute,
	                                @Param(name="confirmTopology",description="Explicit true topology confirmation") String confirm,
	                                @Param(name="pauseScripts",description="Explicit true to pause scripts") String pause) throws IOException {
		return delinkExisting(baseline(event,file),Integer.parseInt(link),options(execute,confirm,null,pause));
	}
	@CmdHelp(description="Preview/copy, take, trash or return a rezzed root; never silently detaches a worn HUD")
	public String primDerezCommand(CommandEvent event,@Param(name="target",description="Rezzed root selector") String target,
	                               @Param(name="destination",description="copy, take, trash, or return") String destination,
	                               @Param(name="folder",description="Explicit inventory folder UUID; copy requires an owned Objects/custom folder") String folder,
	                               @Param(name="execute",description="Explicit true to derez") String execute,
	                               @Param(name="confirmDelete",description="Explicit true destructive-operation confirmation") String confirm) {
		return derezPrim(target,destination,folder,flag(execute),flag(confirm));
	}
	@CmdHelp(description="Add only next-owner Modify/Copy/Transfer bits across a fully captured standalone linkset; never edits contents")
	public String primNextOwnerCommand(CommandEvent event,@Param(name="target",description="Exact standalone root UUID") String target,
	                                  @Param(name="permissions",description="Comma-separated modify,copy,transfer bits to add") String permissions,
	                                  @Param(name="execute",description="Explicit true to add; default read-only preview") String execute,
	                                  @Param(name="confirmPermissions",description="Explicit true whole-linkset permission confirmation") String confirm) {
		int bits=0;
		if (permissions==null) { throw new IllegalArgumentException("Explicit permissions required"); }
		for (String permission:permissions.split(",",-1)) {
			bits|=switch(permission.trim()) { case "modify"->0x4000; case "copy"->0x8000; case "transfer"->0x2000;
				default->throw new IllegalArgumentException("Only modify,copy,transfer additions allowed"); };
		}
		return addNextOwner(target,bits,flag(execute),flag(confirm));
	}
	@CmdHelp(description="Move a rezzed root to the explicit trash folder; requires both confirmations")
	public String primDeleteCommand(CommandEvent event,@Param(name="target",description="Rezzed root selector") String target,
	                                @Param(name="folder",description="Trash folder UUID") String folder,
	                                @Param(name="execute",description="Explicit true to delete") String execute,
	                                @Param(name="confirmDelete",description="Explicit true deletion confirmation") String confirm) {
		return derezPrim(target,"trash",folder,flag(execute),flag(confirm));
	}
	@CmdHelp(description="Retrieve complete task inventory using reliable bounded Xfer")
	public String primTaskListCommand(CommandEvent event,@Param(name="target",description="Prim selector") String target) {
		return Layout.JSON.toJson(taskList(target));
	}
	@CmdHelp(description="Copy an agent inventory item to a prim; scripts start stopped; no-copy moves require explicit intent")
	public String primTaskAddCommand(CommandEvent event,@Param(name="target",description="Prim selector") String target,
	                                 @Param(name="item",description="Agent inventory item UUID") String item,
	                                 @Param(name="execute",description="Explicit true to add, default preview") String execute,
	                                 @Param(name="allowNoCopy",description="Explicit true to allow moving a no-copy item") String noCopy) throws IOException {
		return taskAdd(target,item,flag(execute),flag(noCopy));
	}
	@CmdHelp(description="Explicitly remove a task inventory item")
	public String primTaskRemoveCommand(CommandEvent event,@Param(name="target",description="Prim selector") String target,
	                                    @Param(name="item",description="Task item UUID") String item,
	                                    @Param(name="execute",description="Explicit true to remove") String execute,
	                                    @Param(name="confirmRemove",description="Explicit true removal confirmation") String confirm) {
		return taskRemove(target,item,flag(execute),flag(confirm));
	}
	@CmdHelp(description="Read or explicitly change the running state of a task script")
	public String primScriptRunningCommand(CommandEvent event,@Param(name="target",description="Prim selector") String target,
	                                       @Param(name="item",description="Task script UUID") String item,
	                                       @Param(name="running",description="Omitted reads; true/false requests new state") String running,
	                                       @Param(name="execute",description="Explicit true to write") String execute) {
		return running==null?Boolean.toString(scriptRunning(target,item)):setScriptRunning(target,item,flag(running),flag(execute));
	}
	@CmdHelp(description="Submit an explicitly confirmed script reset")
	public String primScriptResetCommand(CommandEvent event,@Param(name="target",description="Prim selector") String target,
	                                     @Param(name="item",description="Task script UUID") String item,
	                                     @Param(name="execute",description="Explicit true to reset") String execute,
	                                     @Param(name="confirmReset",description="Explicit true reset confirmation") String confirm) {
		return resetScript(target,item,flag(execute),flag(confirm));
	}
	@CmdHelp(description="Compile/replace an existing task script using UpdateScriptTask; source must be preprocessed")
	public String primScriptUploadCommand(CommandEvent event,@Param(name="target",description="Prim selector") String target,
	                                      @Param(name="item",description="Existing task script UUID") String item,
	                                      @Param(name="file",description="Local preprocessed LSL source file") String file,
	                                      @Param(name="running",description="Explicit true to run compiled script; default stopped") String running,
	                                      @Param(name="execute",description="Explicit true to upload") String execute,
	                                      @Param(name="confirmReplace",description="Explicit true script replacement confirmation") String confirm) throws IOException {
		localFile(event); return uploadScript(target,item,Files.readString(Path.of(file)),flag(running),flag(execute),flag(confirm));
	}
	@CmdHelp(description="Replace an existing task script's source; alias for primScriptUpload")
	public String primTaskReplaceCommand(CommandEvent event,@Param(name="target",description="Prim selector") String target,
	                                     @Param(name="item",description="Existing task script UUID") String item,
	                                     @Param(name="file",description="Local preprocessed LSL source file") String file,
	                                     @Param(name="running",description="Explicit true to run; default stopped") String running,
	                                     @Param(name="execute",description="Explicit true to upload") String execute,
	                                     @Param(name="confirmReplace",description="Explicit true replacement confirmation") String confirm) throws IOException {
		return primScriptUploadCommand(event,target,item,file,running,execute,confirm);
	}
	@CmdHelp(description="Migration-only exact-item stopped compilation on a bot-owned standalone copy; never starts/resets scripts")
	public String primScriptUploadStoppedCommand(CommandEvent event,
		@Param(name="root",description="Exact standalone root UUID") String root,
		@Param(name="target",description="Exact root/child prim UUID containing the script") String target,
		@Param(name="item",description="Exact existing task script UUID") String item,
		@Param(name="file",description="Local preprocessed LSL source") String file,
		@Param(name="execute",description="Explicit true to upload; otherwise preview") String execute,
		@Param(name="confirmReplace",description="Explicit true replacement confirmation") String confirm,
		@Param(name="experience",description="Optional authorized nonzero Experience UUID; omission preserves freshly observed association") String experience,
		@Param(name="confirmUnbound",description="Explicit unbound mode: reject bound association; accept observed zero, empty map or fully read top-level undefined metadata") String confirmUnbound,
		@Param(name="confirmExperienceAssignment",description="Explicitly assign the selected authorized Experience when prior metadata is exactly a complete undefined response") String confirmExperienceAssignment) throws IOException {
		localFile(event); return uploadStoppedScript(root,target,item,Files.readString(Path.of(file)),flag(execute),flag(confirm),
			experience==null||experience.isBlank()?null:experience,flag(confirmUnbound),flag(confirmExperienceAssignment));
	}
	@CmdHelp(description="Read-only original task script Experience association and fresh creator/contributor compile authorization; no source")
	public String primExperiencePreflightCommand(CommandEvent event,
		@Param(name="root",description="Exact bot-owned standalone root UUID") String root,
		@Param(name="item",description="Exact original reference task script UUID; Modify/Copy not required on script") String item) throws IOException {
		return Layout.JSON.toJson(experiencePreflight(root,item));
	}
	@CmdHelp(description="Read-only Experience metadata for an exact owned standalone root or direct-child task script")
	public String primExperienceInspectCommand(CommandEvent event,
		@Param(name="root",description="Exact bot-owned standalone HUD root UUID") String root,
		@Param(name="target",description="Exact root or direct-child prim UUID") String target,
		@Param(name="item",description="Exact owned task script UUID") String item,
		@Param(name="name",description="Exact task script name") String name) throws IOException {
		return Layout.JSON.toJson(experienceTargetPreflight(root,target,item,name));
	}
	@CmdHelp(description="Create one fixed-source private unbound stopped script on a single-prim helper-only control")
	public String primBlankControlCreateCommand(CommandEvent event,
		@Param(name="root",description="Exact bot-owned standalone single-prim control root UUID") String root,
		@Param(name="execute",description="Explicit true to create; otherwise preview") String execute,
		@Param(name="confirmCreate",description="Explicit true confirmation") String confirm) throws IOException {
		return createBlankControl(root,flag(execute),flag(confirm));
	}
	@CmdHelp(description="Create/compile only a new unique private stopped Experience test; never replaces, starts or deletes originals")
	public String primExperienceTestCreateCommand(CommandEvent event,
		@Param(name="root",description="Exact bot-owned standalone root UUID") String root,
		@Param(name="reference",description="Exact original task script whose authorized Experience must match") String reference,
		@Param(name="experience",description="Explicit authorized nonzero public Experience UUID") String experience,
		@Param(name="name",description="Unique JSLExpTest_ name followed by ASCII letters/digits/underscore/hyphen") String name,
		@Param(name="file",description="Private local preprocessed LSL source; never echoed/persisted by command") String file,
		@Param(name="execute",description="Explicit true to create and compile; default read-only preview") String execute,
		@Param(name="confirmCreate",description="Explicit true confirmation; no replacement permission") String confirm) throws IOException {
		try {
			localFile(event); boolean run=flag(execute),confirmed=flag(confirm);
			if (run) { require(confirmed,"confirmCreate"); }
			return createExperienceTest(root,reference,experience,name,run?Files.readString(Path.of(file)):null,run,confirmed);
		} catch (IOException|RuntimeException failure) {
			if (failure instanceof IOException io&&io.getMessage()!=null&&io.getMessage().startsWith("Experience test outcome unknown;")) { throw io; }
			throw new IOException("Private Experience test input/preflight failed; no source/path/diagnostics reported");
		}
	}
	@CmdHelp(description="Create one permitted new stopped runtime script using verified reference Experience and next-owner permissions")
	public String primRuntimeScriptCreateCommand(CommandEvent event,
		@Param(name="root",description="Exact bot-owned standalone root UUID") String root,
		@Param(name="reference",description="Exact stopped root script whose Experience and next-owner permissions are copied") String reference,
		@Param(name="experience",description="Explicit authorized nonzero Experience UUID matching reference") String experience,
		@Param(name="file",description="Private local preprocessed LSL source") String file,
		@Param(name="execute",description="Explicit true to create and compile; default preview") String execute,
		@Param(name="confirmCreate",description="Explicit true creation confirmation") String confirm,
		@Param(name="name",description="LSHUD_EquipPanel, LSHUD_EquipPanelData, LSHUD_Bestiary, LSHUD_MainPanel or LSHUD_MainPanelData; omitted defaults to LSHUD_EquipPanel") String name) throws IOException {
		try {
			localFile(event); boolean run=flag(execute),confirmed=flag(confirm);
			if (run) { require(confirmed,"confirmCreate"); }
			return createRuntimeScript(root,reference,experience,name==null?"LSHUD_EquipPanel":name,
				run?Files.readString(Path.of(file)):null,run,confirmed);
		} catch (IOException|RuntimeException failure) {
			if (failure instanceof IOException io&&io.getMessage()!=null&&io.getMessage().startsWith("Experience test outcome unknown;")) { throw io; }
			throw new IOException("Private runtime script input/preflight failed; no source/path/diagnostics reported");
		}
	}
	@CmdHelp(description="Preview-bound protected Copy backups and stopped source staging/replacement; never starts runtime scripts")
	public String hudScriptMigrateCommand(CommandEvent event,
		@Param(name="manifest",description="Local reviewed source/hash/post-link baseline manifest") String file,
		@Param(name="backupParent",description="Owned Objects/custom folder UUID; a new child folder is created") String parent,
		@Param(name="experience",description="Explicit authorized nonzero Experience UUID") String experience,
		@Param(name="nextOwner",description="Optional replacement-only modify,copy,transfer bits; default private") String nextOwner,
		@Param(name="confirmNextOwner",description="Explicit true to grant requested replacement permissions") String confirmNextOwner,
		@Param(name="execute",description="Explicit true to back up/stage/replace; default preview") String execute,
		@Param(name="confirmReplace",description="Explicit true to remove only verified backed-up originals") String confirm,
		@Param(name="previewHash",description="Matching hash returned by reviewed preview") String preview,
		@Param(name="migrationFile",description="New JSONL recovery journal required for execute") String journal) throws Exception {
		localFile(event); return migrateScripts(Layout.parse(Files.readString(Path.of(file)),ScriptManifest.class),parent,
			flag(execute),flag(confirm),preview,journal==null?null:Path.of(journal),experience,
			nextOwner==null?0:InventoryHandoff.recipientBits(nextOwner),flag(confirmNextOwner));
	}
	@CmdHelp(description="Fast root-only stopped replacements using verified prior backups; no linkset or running-original audit")
	public String hudScriptMigrateFastCommand(CommandEvent event,
		@Param(name="manifest",description="Private local reviewed source/hash/baseline manifest") String file,
		@Param(name="backupFolder",description="Existing owned backup folder UUID") String folder,
		@Param(name="priorJournal",description="Private local JSONL journal from backup-producing migration") String prior,
		@Param(name="experience",description="Explicit authorized nonzero Experience UUID") String experience,
		@Param(name="nextOwner",description="Optional replacement-only modify,copy,transfer bits") String nextOwner,
		@Param(name="confirmNextOwner",description="Explicit true to grant replacement permissions") String confirmNextOwner,
		@Param(name="execute",description="Explicit true to replace; default preview") String execute,
		@Param(name="confirmReplace",description="Explicit true to remove verified originals") String confirm,
		@Param(name="previewHash",description="Matching reviewed fast preview hash") String preview,
		@Param(name="migrationFile",description="New private JSONL recovery journal") String journal) throws Exception {
		try {
			localFile(event);
			return migrateScriptsFast(Layout.parse(Files.readString(Path.of(file)),ScriptManifest.class),folder,Path.of(prior),
				flag(execute),flag(confirm),preview,journal==null?null:Path.of(journal),experience,
				nextOwner==null?0:InventoryHandoff.recipientBits(nextOwner),flag(confirmNextOwner));
		} catch (IOException|RuntimeException failure) {
			if (failure instanceof IOException io&&io.getMessage()!=null&&io.getMessage().startsWith("Fast migration ")) { throw io; }
			throw new IOException("Fast migration input/preflight rejected; no private paths, source or diagnostics reported");
		}
	}
	@CmdHelp(description="Replace one exact root UI/Attacher or child Floating text script with an Experience-preserving stopped copy")
	public String hudRemainingScriptMigrateCommand(CommandEvent event,
		@Param(name="root",description="Exact bot-owned standalone HUD root UUID") String root,
		@Param(name="target",description="Exact root or direct child prim UUID") String target,
		@Param(name="item",description="Exact original task script UUID") String item,
		@Param(name="name",description="Exact original name: UI, Attacher, or Floating text") String name,
		@Param(name="file",description="Private authorized preprocessed LSL source") String file,
		@Param(name="sourceSha256",description="Reviewed SHA256 of the source bytes") String sourceSha256,
		@Param(name="backupFolder",description="Explicit bot-owned backup folder UUID") String folder,
		@Param(name="confirmUnbound",description="Explicitly accept successful empty/missing Experience metadata as unbound") String confirmUnbound,
		@Param(name="execute",description="Explicit true to replace; default preview") String execute,
		@Param(name="confirmReplace",description="Explicit true to remove the backed-up original") String confirmReplace,
		@Param(name="confirmNextOwner",description="Explicit true to grant M/C/T to the new script only") String confirmNextOwner,
		@Param(name="previewHash",description="Matching reviewed preview hash") String preview,
		@Param(name="migrationFile",description="New private JSONL recovery journal") String journal) throws IOException {
		try {
			localFile(event);
			RemainingScriptMigration.Plan plan=new RemainingScriptMigration.Plan(root,target,item,name,sourceSha256,folder,flag(confirmUnbound));
			return migrateRemainingScript(plan,Files.readAllBytes(Path.of(file)),flag(execute),flag(confirmReplace),
				flag(confirmNextOwner),preview,journal==null?null:Path.of(journal));
		} catch (Exception failure) {
			if (failure instanceof IOException io&&io.getMessage()!=null&&io.getMessage().startsWith("Remaining migration ")) { throw io; }
			throw new IOException("Remaining migration input/preflight rejected; no writes sent; "+RemainingScriptMigration.safeError(failure));
		}
	}
	@CmdHelp(description="Explicitly create/install/compile the interrogation helper; never performed by hudCapture")
	public String primHelperInstallCommand(CommandEvent event,@Param(name="target",description="HUD root selector") String target,
	                                       @Param(name="execute",description="Explicit true to install; default preview") String execute,
	                                       @Param(name="confirmInstall",description="Explicit true helper installation confirmation") String confirm) throws IOException {
		return installHelper(target,flag(execute),flag(confirm));
	}
	@CmdHelp(description="Read-only authenticated helper metadata probe; not a complete capture or installation")
	public String primHelperProbeCommand(CommandEvent event,@Param(name="target",description="Exact working-copy root selector") String target,
		@Param(name="speech",description="normal only; negative-channel ScriptDialogReply has no shout/whisper field, no fallback") String speech) {
		return Layout.JSON.toJson(probeHelper(target,speech));
	}
	@CmdHelp(description="Explicitly recompile/enable only the selected existing helper; no duplicate creation/removal")
	public String primHelperRecoverCommand(CommandEvent event,@Param(name="target",description="Working-copy root selector") String target,
		@Param(name="item",description="Exact existing JSLPrimCapture task item UUID") String item,
		@Param(name="execute",description="Explicit true to recompile; default preview") String execute,
		@Param(name="confirmRecover",description="Explicit confirmation to replace only this helper source and enable it") String confirm) throws IOException {
		return recoverHelper(target,item,flag(execute),flag(confirm));
	}
	@CmdHelp(description="Explicitly remove the interrogation helper only; no agent inventory item is changed")
	public String primHelperRemoveCommand(CommandEvent event,@Param(name="target",description="HUD root selector") String target,
	                                      @Param(name="execute",description="Explicit true to remove") String execute,
	                                      @Param(name="confirmRemove",description="Explicit true helper removal confirmation") String confirm) {
		if (!flag(execute)) { return "Preview: remove JSLPrimCapture helper"; }
		require(flag(confirm),"confirmRemove");
		TaskInventory.Item helper=taskList(target).stream().filter(i->i.name().equals("JSLPrimCapture")).findFirst()
		                             .orElseThrow(()->new IllegalArgumentException("Capture helper not found"));
		return taskRemove(target,helper.id(),true,true);
	}
}
