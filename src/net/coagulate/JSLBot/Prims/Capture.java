package net.coagulate.JSLBot.Prims;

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
	private final String root,token,metadataKind;
	private final Map<Integer,Map<Integer,String>> chunks=new HashMap<>();
	private final Map<Integer,Integer> sizes=new HashMap<>();
	private Meta meta;
	private String error;
	private int bytes;
	private int rootChatUDP,rootChatLLSD,rootOwnerSay,rootDebug,rootProtocol,matchingToken,wrongSource,wrongRegion;
	public Capture(String root,String token) { this(root,token,false); }
	public Capture(String root,String token,boolean startup) {
		this.root=Layout.uuid(root); this.token=token; metadataKind=startup?"ready":"meta";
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
					transport()+"; inspect the existing helper and partial reply counts before any explicitly confirmed recovery; no automatic installation/retry");
			}
			try { wait(Math.max(1,left/1_000_000)); }
			catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Capture interrupted",e); }
		}
		if (error!=null) { throw new IllegalStateException(error); }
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
					transport()+"; request channel=-782190, type=normal, root="+root+
					". Counts cover only this probe/capture window; unrelated chat and payloads are not retained. "+
					"Zero counts do not distinguish an unheard request, an inactive script/listener, or an undelivered reply. "+
					"Nothing was installed or changed by this read");
			}
			try { wait(Math.max(1,left/1_000_000)); }
			catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Capture interrupted",e); }
		}
		if (error!=null) { throw new IllegalStateException(error); }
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
