package net.coagulate.JSLBot.Prims;

import com.google.gson.JsonParser;
import java.util.*;

/** Bounded assembly of read-only helper replies; never used as a command channel. */
public final class Capture {
	public record Probe(int link,String uuid,String name,String description,Layout.Vec position,
	                    Layout.Rotation rotation,Layout.Vec scale,int faceCount,List<Layout.Face> faces,Layout.Text text) {
		public Probe { uuid=Layout.uuid(uuid); }
	}
	public record Meta(String root,String wearer,int attachmentPoint,int count) {
		public Meta { root=Layout.uuid(root); wearer=Layout.uuid(wearer); }
	}
	public record ListenerSnapshot(String root,int sequence,int channel,boolean active,int entered,int sourceRejected,
	                               int ownerRejected,int protocolRejected,int rootRejected,int tokenRejected,int actionRejected,int accepted) {
		public ListenerSnapshot {
			root=Layout.uuid(root);
			if (sequence<1||sequence>64||channel!=-782190) { throw new IllegalArgumentException("Invalid listener summary identity"); }
			for (int value:new int[]{entered,sourceRejected,ownerRejected,protocolRejected,rootRejected,tokenRejected,actionRejected,accepted}) {
				if (value<0||value>255) { throw new IllegalArgumentException("Invalid listener counter"); }
			}
		}
	}
	private static final Set<String> LISTENER_COUNTS=Set.of("sequence","channel","entered","sourceRejected","ownerRejected",
		"protocolRejected","rootRejected","tokenRejected","actionRejected","accepted");
	private static final Set<String> LISTENER_STAGES=Set.of("entered","accepted","reject_source","reject_owner",
		"reject_protocol","reject_root","reject_token","reject_action");
	private final String root,token,metadataKind;
	private final Map<Integer,Map<Integer,String>> chunks=new HashMap<>();
	private final Map<Integer,Integer> sizes=new HashMap<>();
	private Meta meta;
	private String error;
	private int bytes;
	private int rootChatUDP,rootChatLLSD,rootOwnerSay,rootDebug,rootProtocol,matchingToken,wrongSource,wrongRegion;
	private Capture listenerTrace;
	private ListenerSnapshot listenerSnapshot;
	private int listenerFrames,invalidListenerFrames;
	private long listenerReceivedAt;
	private boolean listenEntered,listenAccepted;
	private String listenRejection;
	public Capture(String root,String token) { this(root,token,false); }
	public Capture(String root,String token,boolean startup) {
		this.root=Layout.uuid(root); this.token=token; metadataKind=startup?"ready":"meta";
	}
	public synchronized void listenerTrace(Capture trace) {
		if (trace==this||!root.equals(trace.root)||!"ready".equals(trace.metadataKind)) {
			throw new IllegalArgumentException("Listener trace must match this root's compilation");
		}
		listenerTrace=trace;
	}
	public synchronized boolean receiveListenerSummary(String source,String message,boolean sameRegion,int type) {
		String prefix="JSLPRIMDIAG|"+token+"|";
		if (!"ready".equals(metadataKind)||!sameRegion||!root.equalsIgnoreCase(source)||!message.startsWith(prefix)) { return false; }
		try {
			if (type!=8||message.length()>1024) { throw new IllegalArgumentException("Invalid private listener envelope"); }
			var json=JsonParser.parseString(message.substring(prefix.length())).getAsJsonObject();
			if (json.size()!=LISTENER_COUNTS.size()+2||!json.has("root")||!json.has("active")||
			    !json.get("root").isJsonPrimitive()||!json.get("root").getAsJsonPrimitive().isString()||
			    !json.get("active").isJsonPrimitive()||!json.get("active").getAsJsonPrimitive().isBoolean()) {
				throw new IllegalArgumentException("Invalid listener summary shape");
			}
			for (String field:LISTENER_COUNTS) {
				if (!json.has(field)||!json.get(field).isJsonPrimitive()||!json.get(field).getAsJsonPrimitive().isNumber()||
				    !json.get(field).getAsString().matches("-?\\d+")) { throw new IllegalArgumentException("Invalid listener counter shape"); }
				Integer.parseInt(json.get(field).getAsString());
			}
			ListenerSnapshot received=Layout.JSON.fromJson(json,ListenerSnapshot.class);
			if (!root.equals(received.root())) { throw new IllegalArgumentException("Wrong listener root"); }
			if (listenerSnapshot==null||received.sequence()>listenerSnapshot.sequence()) {
				listenerSnapshot=received; listenerFrames++; listenerReceivedAt=System.nanoTime();
			}
			return true;
		} catch (RuntimeException e) {
			invalidListenerFrames=Math.min(255,invalidListenerFrames+1);
			return false;
		}
	}
	private synchronized String compilationListenerStatus() {
		long age=listenerSnapshot==null?-1:Math.max(0,(System.nanoTime()-listenerReceivedAt)/1_000_000);
		return "compilationListener{frames="+listenerFrames+", invalidFrames="+invalidListenerFrames+
			", ageMillis="+age+", fresh="+(age>=0&&age<=10000)+", latest="+
			(listenerSnapshot==null?"unavailable (not a zero-entry result)":Layout.JSON.toJsonTree(listenerSnapshot).toString())+
			"; counters cumulative since helper initialization, saturating at 255}";
	}
	public synchronized String listenerStatus() {
		return "requestListen{entered="+listenEntered+", accepted="+listenAccepted+", rejection="+
			Objects.requireNonNullElse(listenRejection,"none")+"}; "+
			(listenerTrace==null?"compilationListener=not armed/expired (no inference)":listenerTrace.compilationListenerStatus());
	}
	public synchronized void receiveChat(String source,String message,boolean sameRegion,boolean xml,int type) {
		boolean fromRoot=root.equalsIgnoreCase(source),matches=message.startsWith("JSLPRIM|"+token+"|");
		if (!fromRoot&&!matches) { return; }
		if (!sameRegion) { wrongRegion++; return; }
		if (!fromRoot) { wrongSource++; return; }
		if (xml) { rootChatLLSD++; } else { rootChatUDP++; }
		if (type==8) { rootOwnerSay++; }
		if (type==6) { rootDebug++; }
		if (message.startsWith("JSLPRIM|")) { rootProtocol++; }
		if (matches) { matchingToken++; }
		if ("ready".equals(metadataKind)&&matches&&type!=8) {
			error="Helper startup acknowledgement was not private owner-say"; notifyAll(); return;
		}
		if (matches&&message.startsWith("JSLPRIM|"+token+"|listen|")&&type!=8) {
			error="Helper listener diagnostic was not private owner-say"; notifyAll(); return;
		}
		accept(source,message);
	}
	private String transport() {
		return "transport{rootChatUDP="+rootChatUDP+", rootChatLLSD="+rootChatLLSD+", rootOwnerSay="+rootOwnerSay+", rootDebug="+rootDebug+
			", rootProtocol="+rootProtocol+", matchingToken="+matchingToken+", wrongSource="+wrongSource+
			", wrongRegion="+wrongRegion+"}";
	}
	public synchronized boolean accept(String source,String message) {
		if (!root.equalsIgnoreCase(source)||!message.startsWith("JSLPRIM|"+token+"|")) { return false; }
		try {
			String[] parts=message.split("\\|",7);
			if (metadataKind.equals(parts[2])) {
				Meta received=Layout.parse(message.substring(("JSLPRIM|"+token+"|"+metadataKind+"|").length()),Meta.class);
				if (!root.equals(received.root)||received.count<1||received.count>256) {
					throw new IllegalArgumentException("Invalid helper root/count");
				}
				if (meta!=null&&!meta.equals(received)) { throw new IllegalArgumentException("Changed helper metadata"); }
				meta=received;
			} else if ("listen".equals(parts[2])&&"meta".equals(metadataKind)) {
				if (parts.length!=4||!LISTENER_STAGES.contains(parts[3])) { throw new IllegalArgumentException("Invalid helper listener stage"); }
				listenEntered=true;
				if ("accepted".equals(parts[3])) { listenAccepted=true; }
				else if (parts[3].startsWith("reject_")) {
					listenRejection=parts[3].substring("reject_".length());
					error="Helper listener rejected request: "+listenRejection+" check";
				}
			} else if ("data".equals(parts[2])&&"meta".equals(metadataKind)) {
				int link=Integer.parseInt(parts[3]),part=Integer.parseInt(parts[4]),total=Integer.parseInt(parts[5]);
				if (link<1||link>256||total<1||total>64||part<0||part>=total||parts.length!=7) {
					throw new IllegalArgumentException("Invalid capture chunk");
				}
				Integer existing=sizes.putIfAbsent(link,total);
				if (existing!=null&&existing!=total) { throw new IllegalArgumentException("Changed chunk count"); }
				String old=chunks.computeIfAbsent(link,k->new HashMap<>()).putIfAbsent(part,parts[6]);
				if (old!=null&&!old.equals(parts[6])) { throw new IllegalArgumentException("Conflicting duplicate chunk"); }
				if (old==null) { bytes+=parts[6].length(); }
				if (bytes>2_000_000) { throw new IllegalArgumentException("Capture exceeds size limit"); }
			} else { throw new IllegalArgumentException("Unknown capture reply"); }
		} catch (RuntimeException e) { error=e.getMessage(); }
		notifyAll(); return true;
	}
	public synchronized List<Probe> await(long timeoutMillis) {
		long deadline=System.nanoTime()+timeoutMillis*1_000_000;
		while (!complete()&&error==null) {
			long left=deadline-System.nanoTime();
			if (left<=0) {
				throw new IllegalStateException("Incomplete HUD capture: received "+chunks.size()+" prims; "+
					transport()+"; "+listenerStatus()+"; inspect the existing helper and partial reply counts before any explicitly confirmed recovery; no automatic installation/retry");
			}
			try { wait(Math.max(1,left/1_000_000)); }
			catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Capture interrupted",e); }
		}
		if (error!=null) { throw new IllegalStateException(error+"; "+listenerStatus()); }
		List<Probe> result=new ArrayList<>(); Set<String> uuids=new HashSet<>();
		for (int link=1;link<=meta.count;link++) {
			StringBuilder json=new StringBuilder();
			for (int part=0;part<sizes.get(link);part++) { json.append(chunks.get(link).get(part)); }
			Probe p=Layout.parse(json.toString(),Probe.class);
			Layout.uuid(p.uuid);
			if (p.link!=link||!uuids.add(p.uuid)||link==1&&!p.uuid.equals(root)) {
				throw new IllegalStateException("Invalid UUID/link map");
			}
			result.add(p);
		}
		return List.copyOf(result);
	}
	public synchronized Meta awaitMetadata(long timeoutMillis) {
		long deadline=System.nanoTime()+timeoutMillis*1_000_000;
		while (meta==null&&error==null) {
			long left=deadline-System.nanoTime();
			if (left<=0) {
				if ("ready".equals(metadataKind)) {
					throw new IllegalStateException("Helper startup/listener acknowledgement unavailable for "+root+
						"; no authenticated ready frame for this compilation nonce. "+transport()+
						"; compilation and running state do not prove initialization/listener execution or private reply delivery. "+
						"The existing helper may already be updated; no automatic reupload, installation or removal");
				}
				throw new IllegalStateException("Capture helper metadata unavailable for "+root+
					"; fresh prim/properties read completed, but no authenticated helper response arrived. "+
					"This does not prove the helper is absent or stopped; inspect primTaskList/primScriptRunning and probe or explicitly recover the existing helper. "+
					transport()+"; "+listenerStatus()+"; request channel=-782190, root="+root+
					". Counts cover only this probe/capture window; unrelated chat and payloads are not retained. "+
					"Zero counts do not distinguish an unheard request, an inactive script/listener, or an undelivered reply. "+
					"Nothing was installed or changed by this read");
			}
			try { wait(Math.max(1,left/1_000_000)); }
			catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Capture interrupted",e); }
		}
		if (error!=null) { throw new IllegalStateException(error+"; "+listenerStatus()); }
		return meta;
	}
	private boolean complete() {
		if (meta==null||chunks.size()!=meta.count) { return false; }
		for (int link=1;link<=meta.count;link++) {
			if (!chunks.containsKey(link)||chunks.get(link).size()!=sizes.get(link)) { return false; }
		}
		return true;
	}
	public synchronized Meta metadata() { return meta; }
}
