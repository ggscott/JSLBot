package net.coagulate.JSLBot.Prims;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WarmEditsTest {
	private static final String TEXTURE="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
	private static Layout.Snapshot snapshot() { return ServiceTest.baseline(82); }
	private static Layout.Edit update(Layout.Prim p,Layout.Vec position,Layout.Face face) {
		return new Layout.Edit("update",p.link(),p.uuid(),null,null,position,null,null,null,
			face==null?null:List.of(face),null);
	}
	private static LayoutBatch.Document batch(Layout.Snapshot s,Layout.Edit... edits) {
		return new LayoutBatch.Document(1,s.root(),Arrays.stream(edits).map(e->new LayoutBatch.Item(null,e)).toList());
	}
	private static class Fake implements WarmEdits.Port {
		final Map<Integer,Layout.Prim> live=new HashMap<>();
		final List<WarmEdits.Binding> bindings=new ArrayList<>();
		int reads,writes,binds,fullCaptures,inventoryWalks;
		boolean failWrite;
		Fake(Layout.Snapshot s) {
			for (Layout.Prim p:s.prims()) { live.put(p.link(),p); bindings.add(new WarmEdits.Binding(p.uuid(),p.faceCount())); }
		}
		public List<WarmEdits.Binding> bindings() { binds++; return List.copyOf(bindings); }
		public Layout.Prim read(Layout.Prim p,WarmEdits.Binding binding) { reads++; return live.get(p.link()); }
		public void write(Layout.Edit e,Layout.Prim old) {
			writes++;
			List<Layout.Face> faces=new ArrayList<>(old.faces());
			if (e.faces()!=null) {
				Layout.Face patch=e.faces().get(0),f=faces.get(patch.face());
				faces.set(patch.face(),new Layout.Face(f.face(),patch.texture()==null?f.texture():patch.texture(),
					f.colour(),f.alpha(),f.glow(),f.fullbright(),f.repeatU(),f.repeatV(),f.offsetU(),f.offsetV(),f.rotation()));
			}
			live.put(e.link(),new Layout.Prim(old.link(),old.uuid(),old.localId(),old.name(),old.description(),
				e.position()==null?old.position():e.position(),old.rotation(),old.scale(),old.shape(),old.faceCount(),faces,
				old.text(),old.textureEntry(),old.mediaUrl()));
			if (failWrite) { throw new IllegalStateException("write acknowledgement lost"); }
		}
		public void verify(Layout.Prim p,Layout.Edit e) {
			if (e.position()!=null&&!e.position().equals(p.position())) { throw new IllegalStateException("position mismatch"); }
			if (e.name()!=null&&!e.name().equals(p.name())) { throw new IllegalStateException("name mismatch"); }
			if (e.faces()!=null) {
				for (Layout.Face f:e.faces()) {
					if (f.texture()!=null&&!f.texture().equals(p.faces().get(f.face()).texture())) {
						throw new IllegalStateException("texture mismatch");
					}
				}
			}
		}
	}
	@Test void oneFaceEditUsesOnlyTargetReadsAndCompactBindingChecks() {
		var s=snapshot(); var fake=new Fake(s); var p=s.byLink(82);
		var face=new Layout.Face(0,TEXTURE,null,null,null,null,null,null,null,null,null);
		var result=WarmEdits.apply(s,batch(s,update(p,null,face)),fake);
		assertEquals(2,fake.reads); assertEquals(1,fake.writes); assertEquals(2,fake.binds);
		assertEquals(0,fake.fullCaptures); assertEquals(0,fake.inventoryWalks);
		assertEquals(List.of(82),result.verified()); assertEquals(TEXTURE,result.snapshot().byLink(82).faces().get(0).texture());
		assertEquals(p.faces().get(0).colour(),result.snapshot().byLink(82).faces().get(0).colour());
		assertEquals(p.description(),result.snapshot().byLink(82).description());
	}
	@Test void severalTransformsReadOnlyTheirTargets() {
		var s=snapshot(); var fake=new Fake(s);
		var result=WarmEdits.apply(s,batch(s,update(s.byLink(4),new Layout.Vec(1,0,0),null),
			update(s.byLink(20),new Layout.Vec(0,2,0),null),update(s.byLink(82),new Layout.Vec(0,0,3),null)),fake);
		assertEquals(6,fake.reads); assertEquals(3,fake.writes); assertEquals(List.of(4,20,82),result.verified());
		assertEquals(0,fake.fullCaptures); assertEquals(0,fake.inventoryWalks);
	}
	@Test void staleBindingsAndOldValuesRejectBeforeAnyWrite() {
		var s=snapshot(); var fake=new Fake(s); var p=s.byLink(82);
		var edit=update(p,new Layout.Vec(1,0,0),null);
		Collections.swap(fake.bindings,2,3);
		Fake first=fake;
		assertThrows(WarmEdits.Failure.class,()->WarmEdits.apply(s,batch(s,edit),first));
		assertEquals(0,fake.writes);
		fake=new Fake(s); var changed=new Layout.Prim(p.link(),p.uuid(),p.localId(),p.name(),p.description(),
			new Layout.Vec(9,0,0),p.rotation(),p.scale(),p.shape(),p.faceCount(),p.faces(),p.text(),p.textureEntry(),p.mediaUrl());
		fake.live.put(82,changed); Fake second=fake;
		var failure=assertThrows(WarmEdits.Failure.class,()->WarmEdits.apply(s,batch(s,edit),second));
		assertTrue(failure.getMessage().contains("Requested property changed")); assertTrue(failure.submitted().isEmpty());
		assertEquals(0,second.writes);
	}
	@Test void unknownOutcomeIsReportedAsSubmittedButNotVerified() {
		var s=snapshot(); var fake=new Fake(s); fake.failWrite=true;
		var failure=assertThrows(WarmEdits.Failure.class,()->WarmEdits.apply(s,
			batch(s,update(s.byLink(82),new Layout.Vec(1,0,0),null)),fake));
		assertEquals(List.of(82),failure.submitted()); assertTrue(failure.verified().isEmpty());
	}
	@Test void compactFramesArePrivateBoundedAndMapped() {
		String token="bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
		var probe=new BindingProbe(LayoutTest.ROOT,token);
		probe.receive(LayoutTest.ROOT,"JSLBIND|"+token+"|1|2|"+LayoutTest.CHILD+":1",true,8);
		probe.receive(LayoutTest.ROOT,"JSLBIND|"+token+"|0|2|"+LayoutTest.ROOT+":1,",true,8);
		assertEquals(List.of(new WarmEdits.Binding(LayoutTest.ROOT,1),new WarmEdits.Binding(LayoutTest.CHILD,1)),probe.await(10));
		var wrong=new BindingProbe(LayoutTest.ROOT,token);
		wrong.receive(LayoutTest.ROOT,"JSLBIND|"+token+"|0|1|"+LayoutTest.ROOT+":1",true,1);
		assertThrows(IllegalStateException.class,()->wrong.await(1));
	}
}
