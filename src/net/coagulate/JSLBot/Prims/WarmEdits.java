package net.coagulate.JSLBot.Prims;

import java.util.*;

/** Scoped edit orchestration; the port must obtain fresh authenticated bindings and target reads. */
public final class WarmEdits {
	private WarmEdits() {}
	public record Binding(String uuid,int faceCount) {
		public Binding {
			uuid=Layout.uuid(uuid);
			if (faceCount<1||faceCount>32) { throw new IllegalArgumentException("Invalid face count"); }
		}
	}
	public interface Port {
		List<Binding> bindings();
		Layout.Prim read(Layout.Prim registered,Binding binding);
		void write(Layout.Edit edit,Layout.Prim current);
		void verify(Layout.Prim actual,Layout.Edit edit);
	}
	public record Result(Layout.Snapshot snapshot,List<Integer> submitted,List<Integer> verified,List<Layout.Change> changes) {}
	public static final class Failure extends IllegalStateException {
		private final List<Integer> submitted,verified;
		Failure(String message,Throwable cause,List<Integer> submitted,List<Integer> verified) {
			super(message,cause); this.submitted=List.copyOf(submitted); this.verified=List.copyOf(verified);
		}
		public List<Integer> submitted() { return submitted; }
		public List<Integer> verified() { return verified; }
	}
	public static Result apply(Layout.Snapshot registered,LayoutBatch.Document batch,Port port) {
		List<Integer> submitted=new ArrayList<>(),verified=new ArrayList<>();
		try {
			List<LayoutBatch.Item> updates=batch.items().stream().map(i->new LayoutBatch.Item(null,i.update())).toList();
			Layout.Document document=LayoutBatch.compose(registered,new LayoutBatch.Document(batch.version(),batch.root(),updates));
			for (Layout.Edit edit:document.edits()) {
				if (edit.shape()!=null) { throw new IllegalArgumentException("Shape edits require full capture and hudApply"); }
			}
			List<Binding> bindings=port.bindings(); checkBindings(registered,bindings);
			Map<Integer,Layout.Prim> current=new TreeMap<>();
			for (Layout.Edit edit:document.edits()) {
				Layout.Prim old=registered.byLink(edit.link()); Binding binding=bindings.get(edit.link()-1);
				if (binding.faceCount()!=old.faceCount()) { throw new IllegalStateException("Target face count changed; full capture required"); }
				Layout.Prim live=port.read(old,binding);
				if (!live.uuid().equals(old.uuid())||live.link()!=old.link()||live.faceCount()!=old.faceCount()||
				    !live.shape().equals(old.shape())) { throw new IllegalStateException("Target identity, shape or face count changed; full capture required"); }
				Layout.Edit expected=expectedFields(old,edit);
				try { port.verify(live,expected); }
				catch (IllegalStateException failure) {
					throw new IllegalStateException("Requested property changed at link "+edit.link()+"; no writes sent",failure);
				}
				for (LayoutBatch.Item item:batch.items()) {
					if (item.update().link()!=edit.link()||item.expect()==null) { continue; }
					Layout.Edit e=item.expect();
					if (!"update".equals(e.action())||e.link()!=edit.link()||!Objects.equals(e.uuid(),edit.uuid())) {
						throw new IllegalStateException("Caller expectation mismatch at link "+edit.link()+"; no writes sent");
					}
					try { port.verify(live,e); }
					catch (IllegalStateException failure) {
						throw new IllegalStateException("Caller expectation mismatch at link "+edit.link()+"; no writes sent",failure);
					}
				}
				current.put(edit.link(),live);
			}
			List<Layout.Change> changes=new ArrayList<>();
			Layout.Snapshot updated=registered;
			for (Layout.Edit edit:document.edits()) {
				Layout.Prim live=current.get(edit.link());
				List<Layout.Change> changed=Layout.diff(replace(registered,live),new Layout.Document(1,registered.root(),List.of(edit)));
				if (changed.isEmpty()) { continue; }
				submitted.add(edit.link()); port.write(edit,live);
				Layout.Prim actual=port.read(live,bindings.get(edit.link()-1));
				port.verify(actual,edit);
				Layout.Snapshot oldSnapshot=replace(registered,live),newSnapshot=replace(registered,actual);
				LayoutBatch.verifyUnchanged(oldSnapshot,newSnapshot,new Layout.Document(1,registered.root(),List.of(edit)));
				updated=replace(updated,actual); verified.add(edit.link()); changes.addAll(changed);
			}
			List<Binding> after=port.bindings();
			checkBindings(registered,after);
			for (Layout.Edit edit:document.edits()) {
				if (after.get(edit.link()-1).faceCount()!=bindings.get(edit.link()-1).faceCount()) {
					throw new IllegalStateException("Target face count changed during edit; full capture required");
				}
			}
			return new Result(updated,List.copyOf(submitted),List.copyOf(verified),List.copyOf(changes));
		} catch (RuntimeException failure) {
			throw new Failure(failure.getMessage(),failure,submitted,verified);
		}
	}
	public static void checkBindings(Layout.Snapshot snapshot,List<Binding> bindings) {
		if (bindings.size()!=snapshot.primCount()) { throw new IllegalStateException("Link count changed; full capture required"); }
		for (int i=0;i<bindings.size();i++) {
			if (!bindings.get(i).uuid().equals(snapshot.byLink(i+1).uuid())) {
				throw new IllegalStateException("Link topology changed; full capture required");
			}
		}
	}
	private static Layout.Snapshot replace(Layout.Snapshot snapshot,Layout.Prim prim) {
		return new Layout.Snapshot(snapshot.version(),snapshot.root(),snapshot.wearer(),snapshot.attachmentPoint(),snapshot.region(),
			snapshot.runtimeState(),snapshot.capturedAt(),snapshot.primCount(),
			snapshot.prims().stream().map(p->p.link()==prim.link()?prim:p).toList());
	}
	public static Layout.Edit expectedFields(Layout.Prim old,Layout.Edit edit) {
		List<Layout.Face> faces=null;
		if (edit.faces()!=null) {
			faces=new ArrayList<>();
			for (Layout.Face f:edit.faces()) {
				Layout.Face p=old.faces().stream().filter(v->v.face()==f.face()).findFirst().orElseThrow();
				faces.add(new Layout.Face(f.face(),f.texture()==null?null:p.texture(),f.colour()==null?null:p.colour(),
					f.alpha()==null?null:p.alpha(),f.glow()==null?null:p.glow(),f.fullbright()==null?null:p.fullbright(),
					f.repeatU()==null?null:p.repeatU(),f.repeatV()==null?null:p.repeatV(),
					f.offsetU()==null?null:p.offsetU(),f.offsetV()==null?null:p.offsetV(),f.rotation()==null?null:p.rotation()));
			}
		}
		return new Layout.Edit("update",old.link(),old.uuid(),edit.name()==null?null:old.name(),
			edit.description()==null?null:old.description(),edit.position()==null?null:old.position(),
			edit.rotation()==null?null:old.rotation(),edit.scale()==null?null:old.scale(),null,faces,
			edit.text()==null?null:old.text());
	}
}
