package net.coagulate.JSLBot.Prims;

import java.util.*;

/** UUID-addressed checks for explicitly approved additions with runtime scripts stopped. */
public final class Reindex {
	private Reindex() {}
	public record Script(String prim,String item,String name,String asset,boolean originallyRunning) {}
	public record Binding(String uuid,String name,String description,Integer beforeLink,int observedLink,Integer planLink) {}
	public record Recovery(String phase,Layout.Snapshot before,Layout.Snapshot lastAuthenticatedSnapshot,
	                       Map<Integer,String> created,List<Binding> bindings,List<Script> scriptsToMigrate,
	                       boolean complete,boolean runtimeMigrationRequired,String error) {}
	public static String id(String value) { return Layout.uuid(value).toLowerCase(Locale.ROOT); }
	public static Map<String,Layout.Prim> index(Layout.Snapshot snapshot) {
		Map<String,Layout.Prim> result=new LinkedHashMap<>();
		for (Layout.Prim p: snapshot.prims()) {
			if (result.put(id(p.uuid()),p)!=null) { throw new IllegalArgumentException("Duplicate case-insensitive prim UUID"); }
		}
		return result;
	}
	public static List<Layout.Change> plan(Layout.Snapshot baseline,Layout.Document layout) {
		if (baseline.attachmentPoint()!=0||baseline.wearer()!=null) {
			throw new IllegalArgumentException("Reindex requires a standalone, unworn baseline");
		}
		index(baseline);
		if (!id(baseline.root()).equals(id(layout.root()))) { throw new IllegalArgumentException("Reindex root mismatch"); }
		if (layout.edits().isEmpty()||layout.edits().stream().anyMatch(e->!e.action().equals("add"))) {
			throw new IllegalArgumentException("allowReindex accepts additions only; never replay existing geometry edits or removals");
		}
		if (baseline.primCount()+layout.edits().size()>256) { throw new IllegalArgumentException("Reindex linkset exceeds 256 prims"); }
		List<Layout.Edit> edits=layout.edits().stream().sorted(Comparator.comparingInt(Layout.Edit::link)).toList();
		int next=baseline.primCount();
		for (Layout.Edit edit: edits) {
			if (edit.link()!=++next||edit.uuid()!=null) { throw new IllegalArgumentException("Reindex plan IDs must be consecutive new additions"); }
			if (edit.text()!=null||edit.shape()!=null&&!PrimPackets.boxShape().entrySet().containsAll(edit.shape().entrySet())) {
				throw new IllegalArgumentException("Reindex additions support static boxes without floating-text writes");
			}
			if (edit.faces()!=null&&edit.faces().stream().anyMatch(f->f.face()>=6)) {
				throw new IllegalArgumentException("Reindex box face must be 0..5");
			}
		}
		return Layout.diff(baseline,new Layout.Document(layout.version(),baseline.root(),edits));
	}
	public static void verify(Layout.Snapshot before,Layout.Snapshot after,Collection<String> added) {
		if (!id(before.root()).equals(id(after.root()))||before.region()!=after.region()||
		    before.attachmentPoint()!=0||after.attachmentPoint()!=0||before.wearer()!=null||after.wearer()!=null) {
			throw new IllegalStateException("Reindex root/region/standalone context changed");
		}
		Map<String,Layout.Prim> old=index(before),now=index(after);
		Set<String> expected=new HashSet<>(old.keySet());
		for (String uuid: added) {
			if (!expected.add(id(uuid))) { throw new IllegalStateException("Reindex addition UUID collides with an existing identity"); }
		}
		if (after.primCount()!=expected.size()||!now.keySet().equals(expected)) {
			throw new IllegalStateException("Reindex UUID membership/count changed; unexpected, missing or unlinked prim");
		}
		for (var entry: old.entrySet()) {
			Layout.Prim p=entry.getValue(),live=now.get(entry.getKey());
			if (!p.name().equals(live.name())||!p.description().equals(live.description())||
			    !near(p.position(),live.position())||!near(p.scale(),live.scale())||!rotation(p.rotation(),live.rotation())||
			    !p.shape().equals(live.shape())||p.faceCount()!=live.faceCount()||!faces(p.faces(),live.faces())||
			    !text(p.text(),live.text())||!Objects.equals(p.mediaUrl(),live.mediaUrl())) {
				throw new IllegalStateException("Existing prim state changed by UUID "+p.uuid()+" (links "+p.link()+" -> "+live.link()+")");
			}
		}
	}
	private static boolean near(Layout.Vec a,Layout.Vec b) {
		return Math.abs(a.x()-b.x())<.0001&&Math.abs(a.y()-b.y())<.0001&&Math.abs(a.z()-b.z())<.0001;
	}
	private static boolean rotation(Layout.Rotation a,Layout.Rotation b) {
		double dot=a.x()*b.x()+a.y()*b.y()+a.z()*b.z()+a.w()*b.w();
		double na=a.x()*a.x()+a.y()*a.y()+a.z()*a.z()+a.w()*a.w();
		double nb=b.x()*b.x()+b.y()*b.y()+b.z()*b.z()+b.w()*b.w();
		return 1-Math.abs(dot)/Math.sqrt(na*nb)<1e-8;
	}
	private static boolean number(Double a,Double b) { return Objects.equals(a,b)||a!=null&&b!=null&&Math.abs(a-b)<.000001; }
	private static boolean text(Layout.Text a,Layout.Text b) {
		return a==null?b==null:b!=null&&a.value().equals(b.value())&&near(a.colour(),b.colour())&&number(a.alpha(),b.alpha());
	}
	private static boolean faces(List<Layout.Face> a,List<Layout.Face> b) {
		Map<Integer,Layout.Face> now=new HashMap<>(); for (Layout.Face f: b) { now.put(f.face(),f); }
		for (Layout.Face f: a) {
			Layout.Face g=now.get(f.face());
			if (g==null||!id(f.texture()).equals(id(g.texture()))||!near(f.colour(),g.colour())||
			    !number(f.alpha(),g.alpha())||!number(f.glow(),g.glow())||!f.fullbright().equals(g.fullbright())||
			    !number(f.repeatU(),g.repeatU())||!number(f.repeatV(),g.repeatV())||!number(f.offsetU(),g.offsetU())||
			    !number(f.offsetV(),g.offsetV())||!number(f.rotation(),g.rotation())) { return false; }
		}
		return a.size()==b.size();
	}
	public static Recovery recovery(String phase,Layout.Snapshot before,Layout.Snapshot observed,
	                                Map<Integer,String> created,List<Script> scripts,boolean complete,String error) {
		Map<String,Layout.Prim> original=index(before);
		List<Binding> bindings=new ArrayList<>();
		for (Layout.Prim p: observed.prims().stream().sorted(Comparator.comparingInt(Layout.Prim::link)).toList()) {
			Layout.Prim old=original.get(id(p.uuid()));
			Integer plan=created.entrySet().stream().filter(e->id(e.getValue()).equals(id(p.uuid())))
			                    .map(Map.Entry::getKey).findFirst().orElse(null);
			bindings.add(new Binding(p.uuid(),p.name(),p.description(),old==null?null:old.link(),p.link(),plan));
		}
		return new Recovery(phase,before,observed,Map.copyOf(created),List.copyOf(bindings),List.copyOf(scripts),complete,true,error);
	}
}
