package net.coagulate.JSLBot.Prims;

import java.util.*;

/** Combines compatible edits against one measured baseline for a single guarded apply. */
public final class LayoutBatch {
	private LayoutBatch() {}

	public record Item(Layout.Edit expect,Layout.Edit update) {
		public Item { Objects.requireNonNull(update,"Batch update is required"); }
	}
	public record Document(int version,String root,List<Item> items) {
		public Document {
			if (version!=1) { throw new IllegalArgumentException("Unsupported batch version"); }
			root=Layout.uuid(root);
			items=List.copyOf(items);
			if (items.isEmpty()) { throw new IllegalArgumentException("Batch must contain at least one item"); }
		}
	}

	public static Layout.Document compose(Layout.Snapshot baseline,Document batch) {
		if (!baseline.root().equals(batch.root())) { throw new IllegalArgumentException("Batch root mismatch; full capture required"); }
		Map<Integer,Layout.Edit> edits=new TreeMap<>();
		for (Item item:batch.items()) {
			Layout.Edit update=item.update();
			if (!"update".equals(update.action())) {
				throw new IllegalArgumentException("Structural edits require the full-walk hudApply path");
			}
			Layout.Prim prim=baseline.byLink(update.link());
			if (update.uuid()==null||!prim.uuid().equals(update.uuid())) {
				throw new IllegalArgumentException("Batch target UUID mismatch; full capture required");
			}
			Layout.diff(baseline,new Layout.Document(1,baseline.root(),List.of(update)));
			if (item.expect()!=null) {
				Layout.Edit expected=item.expect();
				if (!"update".equals(expected.action())||expected.link()!=update.link()||
				    !Objects.equals(expected.uuid(),update.uuid())||
				    !Layout.diff(baseline,new Layout.Document(1,baseline.root(),List.of(expected))).isEmpty()) {
					throw new IllegalArgumentException("Batch expectation mismatch at link "+update.link()+"; full capture required");
				}
			}
			Layout.Edit previous=edits.get(update.link());
			edits.put(update.link(),previous==null?update:merge(previous,update));
		}
		return new Layout.Document(1,baseline.root(),List.copyOf(edits.values()));
	}

	public static void verifyUnchanged(Layout.Snapshot before,Layout.Snapshot after,Layout.Document document) {
		Layout.verifyProtected(before,after);
		if (before.primCount()!=after.primCount()) { throw new IllegalStateException("Link count changed"); }
		Map<Integer,Layout.Edit> edits=new HashMap<>();
		for (Layout.Edit edit:document.edits()) { edits.put(edit.link(),edit); }
		for (Layout.Prim old:before.prims()) {
			Layout.Prim now=after.byLink(old.link()); Layout.Edit edit=edits.get(old.link());
			if (edit==null) { edit=new Layout.Edit("update",old.link(),old.uuid(),null,null,null,null,null,null,null,null); }
			if (edit.name()==null&&!old.name().equals(now.name())||
			    edit.description()==null&&!old.description().equals(now.description())||
			    edit.position()==null&&!old.position().equals(now.position())||
			    edit.rotation()==null&&!old.rotation().equals(now.rotation())||
			    edit.scale()==null&&!old.scale().equals(now.scale())||
			    edit.text()==null&&!Objects.equals(old.text(),now.text())||
			    !Objects.equals(old.mediaUrl(),now.mediaUrl())||old.faceCount()!=now.faceCount()) {
				throw new IllegalStateException("Unrequested property changed at link "+old.link());
			}
			for (var field:old.shape().entrySet()) {
				if ((edit.shape()==null||!edit.shape().containsKey(field.getKey()))&&
				    !Objects.equals(field.getValue(),now.shape().get(field.getKey()))) {
					throw new IllegalStateException("Unrequested shape changed at link "+old.link());
				}
			}
			Map<Integer,Layout.Face> patches=new HashMap<>();
			if (edit.faces()!=null) { for (var face:edit.faces()) { patches.put(face.face(),face); } }
			for (Layout.Face face:old.faces()) {
				Layout.Face actual=now.faces().stream().filter(f->f.face()==face.face()).findFirst().orElseThrow();
				Layout.Face patch=patches.get(face.face());
				if (patch==null) {
					if (!face.equals(actual)) { throw new IllegalStateException("Unrequested face changed at link "+old.link()); }
				} else if (patch.texture()==null&&!Objects.equals(face.texture(),actual.texture())||
				           patch.colour()==null&&!Objects.equals(face.colour(),actual.colour())||
				           patch.alpha()==null&&!Objects.equals(face.alpha(),actual.alpha())||
				           patch.glow()==null&&!Objects.equals(face.glow(),actual.glow())||
				           patch.fullbright()==null&&!Objects.equals(face.fullbright(),actual.fullbright())||
				           patch.repeatU()==null&&!Objects.equals(face.repeatU(),actual.repeatU())||
				           patch.repeatV()==null&&!Objects.equals(face.repeatV(),actual.repeatV())||
				           patch.offsetU()==null&&!Objects.equals(face.offsetU(),actual.offsetU())||
				           patch.offsetV()==null&&!Objects.equals(face.offsetV(),actual.offsetV())||
				           patch.rotation()==null&&!Objects.equals(face.rotation(),actual.rotation())) {
					throw new IllegalStateException("Unrequested face property changed at link "+old.link()+" face "+face.face());
				}
			}
		}
	}

	private static <T> T mergeValue(T a,T b,String field) {
		if (a!=null&&b!=null&&!a.equals(b)) { throw new IllegalArgumentException("Conflicting batch field "+field); }
		return a!=null?a:b;
	}
	private static Layout.Edit merge(Layout.Edit a,Layout.Edit b) {
		Map<String,Integer> shape=null;
		if (a.shape()!=null||b.shape()!=null) {
			shape=new HashMap<>();
			if (a.shape()!=null) { shape.putAll(a.shape()); }
			if (b.shape()!=null) {
				for (var e:b.shape().entrySet()) { shape.put(e.getKey(),mergeValue(shape.get(e.getKey()),e.getValue(),"shape."+e.getKey())); }
			}
		}
		List<Layout.Face> faces=null;
		if (a.faces()!=null||b.faces()!=null) {
			Map<Integer,Layout.Face> merged=new TreeMap<>();
			if (a.faces()!=null) { for (var face:a.faces()) { merged.put(face.face(),face); } }
			if (b.faces()!=null) {
				for (var face:b.faces()) {
					Layout.Face old=merged.get(face.face());
					merged.put(face.face(),old==null?face:mergeFace(old,face));
				}
			}
			faces=List.copyOf(merged.values());
		}
		return new Layout.Edit("update",a.link(),a.uuid(),mergeValue(a.name(),b.name(),"name"),
			mergeValue(a.description(),b.description(),"description"),mergeValue(a.position(),b.position(),"position"),
			mergeValue(a.rotation(),b.rotation(),"rotation"),mergeValue(a.scale(),b.scale(),"scale"),shape,faces,
			mergeValue(a.text(),b.text(),"text"));
	}
	private static Layout.Face mergeFace(Layout.Face a,Layout.Face b) {
		String prefix="face "+a.face()+" ";
		return new Layout.Face(a.face(),mergeValue(a.texture(),b.texture(),prefix+"texture"),
			mergeValue(a.colour(),b.colour(),prefix+"colour"),mergeValue(a.alpha(),b.alpha(),prefix+"alpha"),
			mergeValue(a.glow(),b.glow(),prefix+"glow"),mergeValue(a.fullbright(),b.fullbright(),prefix+"fullbright"),
			mergeValue(a.repeatU(),b.repeatU(),prefix+"repeatU"),mergeValue(a.repeatV(),b.repeatV(),prefix+"repeatV"),
			mergeValue(a.offsetU(),b.offsetU(),prefix+"offsetU"),mergeValue(a.offsetV(),b.offsetV(),prefix+"offsetV"),
			mergeValue(a.rotation(),b.rotation(),prefix+"rotation"));
	}
}
