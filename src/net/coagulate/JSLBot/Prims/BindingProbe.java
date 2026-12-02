package net.coagulate.JSLBot.Prims;

import java.util.*;

/** Reassembles one private, nonce-bound compact link map from the root helper. */
public final class BindingProbe {
	private final String root,token;
	private final Map<Integer,String> chunks=new HashMap<>();
	private int total=-1,bytes;
	private String error;
	public BindingProbe(String root,String token) { this.root=Layout.uuid(root); this.token=Layout.uuid(token); }
	public synchronized void receive(String source,String message,boolean sameRegion,int type) {
		if (!sameRegion||type!=8||!root.equalsIgnoreCase(source)||!message.startsWith("JSLBIND|"+token+"|")) { return; }
		try {
			String[] fields=message.split("\\|",5);
			if (fields.length!=5||message.length()>1024) { throw new IllegalArgumentException("Invalid binding frame"); }
			int part=Integer.parseInt(fields[2]),count=Integer.parseInt(fields[3]);
			if (count<1||count>32||part<0||part>=count||total!=-1&&total!=count) {
				throw new IllegalArgumentException("Invalid binding chunk count");
			}
			total=count;
			String prior=chunks.putIfAbsent(part,fields[4]);
			if (prior!=null&&!prior.equals(fields[4])) { throw new IllegalArgumentException("Conflicting binding frame"); }
			if (prior==null) { bytes+=fields[4].length(); }
			if (bytes>15000) { throw new IllegalArgumentException("Binding response too large"); }
		} catch (IllegalArgumentException failure) { error=failure.getMessage(); }
		notifyAll();
	}
	public synchronized List<WarmEdits.Binding> await(long timeoutMillis) {
		long deadline=System.nanoTime()+timeoutMillis*1_000_000;
		while (error==null&&(total<0||chunks.size()!=total)) {
			long left=deadline-System.nanoTime();
			if (left<=0) { throw new IllegalStateException("Compact link binding unavailable; full capture required or helper upgrade needed"); }
			try { wait(Math.max(1,left/1_000_000)); }
			catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Binding read interrupted",e); }
		}
		if (error!=null) { throw new IllegalStateException(error); }
		StringBuilder data=new StringBuilder(); for (int i=0;i<total;i++) { data.append(chunks.get(i)); }
		String[] entries=data.toString().split(",",-1);
		if (entries.length<1||entries.length>256) { throw new IllegalStateException("Invalid binding count"); }
		List<WarmEdits.Binding> result=new ArrayList<>(); Set<String> seen=new HashSet<>();
		for (String entry:entries) {
			String[] pair=entry.split(":",-1);
			if (pair.length!=2) { throw new IllegalStateException("Invalid binding entry"); }
			WarmEdits.Binding binding=new WarmEdits.Binding(pair[0],Integer.parseInt(pair[1]));
			if (!seen.add(binding.uuid())) { throw new IllegalStateException("Duplicate link binding"); }
			result.add(binding);
		}
		if (!result.get(0).uuid().equals(root)) { throw new IllegalStateException("Binding root mismatch"); }
		return List.copyOf(result);
	}
}
