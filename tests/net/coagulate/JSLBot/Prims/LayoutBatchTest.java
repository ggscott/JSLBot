package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.Handlers.Prims;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LayoutBatchTest {
	private static Layout.Edit edit(String name,Layout.Vec position,List<Layout.Face> faces) {
		return new Layout.Edit("update",2,LayoutTest.CHILD,name,null,position,null,null,null,faces,null);
	}
	private static LayoutBatch.Document batch(LayoutBatch.Item... items) {
		return new LayoutBatch.Document(1,LayoutTest.ROOT,List.of(items));
	}
	private static Layout.Face face(String texture,Double alpha) {
		return new Layout.Face(0,texture,null,alpha,null,null,null,null,null,null,null);
	}
	@Test void combinesTargetPatchesAndPreservesUnrequestedProperties() {
		var before=LayoutTest.snapshot();
		var first=edit("new",null,List.of(face(LayoutTest.CHILD,null)));
		var second=edit(null,new Layout.Vec(1,0,0),List.of(face(null,.5)));
		var composed=LayoutBatch.compose(before,batch(new LayoutBatch.Item(null,first),new LayoutBatch.Item(null,second)));
		assertEquals(1,composed.edits().size());
		var merged=composed.edits().get(0);
		assertEquals("new",merged.name()); assertEquals(second.position(),merged.position());
		assertEquals(LayoutTest.CHILD,merged.faces().get(0).texture()); assertEquals(.5,merged.faces().get(0).alpha());
		TextureEntry entry=new TextureEntry(CodecTest.texture());
		var original=entry.faces(2);
		for (var f:merged.faces()) { entry.patch(f,2); }
		var actual=new TextureEntry(entry.bytes()).faces(2);
		assertEquals(original.get(1),actual.get(1));
		assertEquals(original.get(0).colour(),actual.get(0).colour());
		assertEquals(original.get(0).repeatU(),actual.get(0).repeatU());
		assertEquals(LayoutTest.CHILD,actual.get(0).texture());
	}
	@Test void rejectsStaleExpectationsReboundIdsAndConflictsBeforeApply() {
		var before=LayoutTest.snapshot();
		var update=edit("new",null,null);
		var stale=edit("wrong",null,null);
		assertThrows(IllegalArgumentException.class,()->LayoutBatch.compose(before,batch(new LayoutBatch.Item(stale,update))));
		var rebound=new Layout.Edit("update",2,LayoutTest.ROOT,"new",null,null,null,null,null,null,null);
		assertThrows(IllegalArgumentException.class,()->LayoutBatch.compose(before,batch(new LayoutBatch.Item(null,rebound))));
		assertThrows(IllegalArgumentException.class,()->LayoutBatch.compose(before,batch(
			new LayoutBatch.Item(null,update),new LayoutBatch.Item(null,edit("different",null,null)))));
		var topology=new Layout.Edit("remove",2,LayoutTest.CHILD,null,null,null,null,null,null,null,null);
		assertTrue(assertThrows(IllegalArgumentException.class,()->LayoutBatch.compose(before,
			batch(new LayoutBatch.Item(null,topology)))).getMessage().contains("full-walk"));
	}
	@Test void checksUnrequestedReadbackAndRequiresRuntimeConfirmation() throws Exception {
		var before=LayoutTest.snapshot(); var update=edit("new",null,null);
		var document=LayoutBatch.compose(before,batch(new LayoutBatch.Item(null,update)));
		var old=before.byLink(2);
		var changed=new Layout.Prim(2,old.uuid(),old.localId(),"new","unexpected",old.position(),old.rotation(),
			old.scale(),old.shape(),old.faceCount(),old.faces(),old.text(),old.textureEntry(),old.mediaUrl());
		var after=new Layout.Snapshot(1,before.root(),null,0,1,"expanded",2,2,List.of(before.byLink(1),changed));
		assertThrows(IllegalStateException.class,()->LayoutBatch.verifyUnchanged(before,after,document));
		Prims prims=ServiceTest.offlineBot().api().prims();
		var preview=prims.applyBatch(before,batch(new LayoutBatch.Item(null,update)),false,false,false);
		assertEquals("preview",preview.status()); assertEquals("not-executed",preview.readback());
		var error=assertThrows(IllegalStateException.class,()->prims.applyBatch(before,batch(new LayoutBatch.Item(null,update)),true,false,false));
		assertTrue(error.getMessage().contains("confirmRuntime true"));
		assertTrue(error.getMessage().contains("\"status\": \"failed\""));
	}
	@Test void delegatesCompatibleEditsOnceAndReportsVerifiedReadback() throws Exception {
		var before=LayoutTest.snapshot(); var old=before.byLink(2);
		var expected=edit("prim2",null,null);
		var name=edit("new",null,null); var move=edit(null,new Layout.Vec(1,0,0),null);
		var resultPrim=new Layout.Prim(2,old.uuid(),old.localId(),"new",old.description(),move.position(),old.rotation(),
			old.scale(),old.shape(),old.faceCount(),old.faces(),old.text(),old.textureEntry(),old.mediaUrl());
		var result=new Layout.Snapshot(1,before.root(),null,0,1,"expanded",2,2,List.of(before.byLink(1),resultPrim));
		int[] calls={0};
		Prims prims=new Prims(ServiceTest.offlineBot(),new net.coagulate.JSLBot.TransientConfiguration()) {
			@Override public synchronized ApplyResult apply(Layout.Snapshot baseline,Layout.Document layout,Options options) {
				calls[0]++;
				assertTrue(options.execute()); assertEquals(1,layout.edits().size());
				return new ApplyResult(false,Layout.diff(baseline,layout),result,List.of());
			}
		};
		var receipt=prims.applyBatch(before,batch(new LayoutBatch.Item(expected,name),new LayoutBatch.Item(null,move)),true,false,true);
		assertEquals(1,calls[0]); assertEquals("verified",receipt.status());
		assertEquals("full-preflight-and-readback",receipt.validation());
		assertEquals(List.of(2),receipt.targetsVerified()); assertEquals("verified",receipt.readback());
		assertEquals(result,receipt.snapshot());
	}
	@Test void parsesBatchStrictly() {
		var document=batch(new LayoutBatch.Item(edit("prim2",null,null),edit("new",null,null)));
		assertEquals(document,Layout.parse(Layout.JSON.toJson(document),LayoutBatch.Document.class));
		assertThrows(IllegalArgumentException.class,()->Layout.parse(
			Layout.JSON.toJson(document).replace("\"items\"", "\"unexpected\": 1, \"items\""),LayoutBatch.Document.class));
	}
}
