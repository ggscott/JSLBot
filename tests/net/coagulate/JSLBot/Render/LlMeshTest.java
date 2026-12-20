package net.coagulate.JSLBot.Render;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.*;

import static net.coagulate.JSLBot.Render.RenderFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class LlMeshTest {
	static final String ID="d0000000-0000-4000-8000-000000000001";
	static LlMesh.Result load(byte[] asset,String lod) {
		MockAssets assets=new MockAssets(); assets.meshes.put(ID,asset); return LlMesh.load(assets,ID,lod);
	}
	@Test void decodesEveryFaceWithQuantisedPositionsNormalsAndUvs() {
		LlMesh.Result result=load(asset(box()),"high_lod");
		assertEquals(LlMesh.Status.OK,result.status(),result.detail());
		assertEquals("high_lod",result.mesh().lod()); assertEquals(6,result.mesh().faces().size()); assertEquals(12,result.mesh().triangles());
		LlMesh.Face plusY=result.mesh().faces().get(PY);
		assertEquals(PY,plusY.index()); assertEquals(4,plusY.vertices()); assertFalse(plusY.normalsGenerated());
		for (int v=0;v<4;v++) {
			assertEquals(.5,plusY.positions()[v*3+1],1e-4,"Every +Y face vertex sits on y=+0.5");
			assertEquals(1,plusY.normals()[v*3+1],1e-3); assertEquals(0,plusY.normals()[v*3],1e-3);
		}
		assertArrayEquals(new float[]{0,0,1,0,1,1,0,1},plusY.uvs(),1e-4f);
	}
	@Test void honoursThePositionDomainInsteadOfAssumingAUnitCube() {
		Sub sub=new Sub(new float[]{-2,-2,-2,1.5f,-2,-2,1.5f,1.5f,1.5f},null,null,new int[]{0,1,2});
		var mesh=asset(new LinkedHashMap<>(Map.of("high_lod",block(List.of(sub),-2,1.5))),Map.of());
		LlMesh.Face face=load(mesh,"high_lod").mesh().faces().get(0);
		assertEquals(-2,face.positions()[0],1e-3); assertEquals(1.5,face.positions()[3],1e-3); assertEquals(1.5,face.positions()[8],1e-3);
	}
	@Test void generatesNormalsWhenTheAssetHasNoneAndSaysSo() {
		Sub flat=new Sub(new float[]{-.5f,-.5f,0,.5f,-.5f,0,.5f,.5f,0},null,null,new int[]{0,1,2});
		LlMesh.Result result=load(asset(List.of(flat)),"high_lod");
		LlMesh.Face face=result.mesh().faces().get(0);
		assertTrue(face.normalsGenerated()); assertEquals(1,face.normals()[2],1e-5);
		assertTrue(result.notes().stream().anyMatch(n->n.contains("normals generated")));
	}
	@Test void fallsBackToAnotherLodAndRecordsIt() {
		byte[] asset=asset(new LinkedHashMap<>(Map.of("low_lod",block(box(),-.5,.5))),Map.of());
		LlMesh.Result result=load(asset,"high_lod");
		assertEquals(LlMesh.Status.OK,result.status()); assertEquals("low_lod",result.mesh().lod());
		assertTrue(result.notes().stream().anyMatch(n->n.contains("high_lod")&&n.contains("low_lod")));
	}
	@Test void largeHeadersAndBlocksBeyondTheFirstRangeAreFetchedByRange() {
		Random random=new Random(7); List<Sub> faces=new ArrayList<>(); int count=3000;
		float[] positions=new float[count*3]; int[] indices=new int[count];
		for (int i=0;i<positions.length;i++) { positions[i]=random.nextFloat()-.5f; }
		for (int i=0;i<count;i++) { indices[i]=i; }
		faces.add(new Sub(positions,null,null,indices));
		Map<String,Object> extra=Map.of("padding","x".repeat(6000));
		byte[] asset=asset(new LinkedHashMap<>(Map.of("high_lod",block(faces,-.5,.5))),extra);
		MockAssets assets=new MockAssets(); assets.meshes.put(ID,asset);
		LlMesh.Result result=LlMesh.load(assets,ID,"high_lod");
		assertEquals(LlMesh.Status.OK,result.status(),result.detail()); assertEquals(1000,result.mesh().triangles());
		assertTrue(assets.requests.stream().anyMatch(r->r.endsWith(" 0+16384")),"Header grown after the first range was too short: "+assets.requests);
		assertTrue(assets.requests.stream().anyMatch(r->!r.contains(" 0+")),"Block fetched by its own range: "+assets.requests);
	}
	@Test void aServerThatIgnoresRangesStillWorks() {
		MockAssets assets=new MockAssets(); assets.ignoreRanges=true; assets.meshes.put(ID,asset(box()));
		assertEquals(LlMesh.Status.OK,LlMesh.load(assets,ID,"high_lod").status());
	}
	@Test void faceWithoutGeometryIsCountedNotInvented() {
		List<Sub> subs=new ArrayList<>(box().subList(0,1)); subs.add(null); subs.add(box().get(2));
		LlMesh.Mesh mesh=load(asset(subs),"high_lod").mesh();
		assertEquals(1,mesh.emptyFaces()); assertEquals(List.of(0,2),mesh.faces().stream().map(LlMesh.Face::index).toList());
	}
	@Test void riggedMeshIsReportedUnsupportedNotRenderedStatically() {
		assertEquals(LlMesh.Status.UNSUPPORTED,load(asset(new LinkedHashMap<>(Map.of("high_lod",block(box(),-.5,.5))),Map.of("skin",Map.of("joint_names",List.of("mPelvis")))),"high_lod").status());
		Map<String,Object> weighted=new LinkedHashMap<>();
		weighted.put("Position",new byte[6]); weighted.put("TriangleList",new byte[6]); weighted.put("Weights",new byte[4]);
		byte[] block=deflate(llsd(List.of(weighted)));
		LlMesh.Result result=load(asset(new LinkedHashMap<>(Map.of("high_lod",block)),Map.of()),"high_lod");
		assertEquals(LlMesh.Status.UNSUPPORTED,result.status()); assertTrue(result.detail().contains("skin weights"));
	}
	@Test void malformedAssetsAreRejectedWithTheReasonAndNeverPartiallyDecoded() {
		byte[] good=asset(box());
		assertEquals(LlMesh.Status.MALFORMED,load(Arrays.copyOf(good,good.length-20),"high_lod").status(),"truncated block");
		byte[] garbage=asset(new LinkedHashMap<>(Map.of("high_lod","this is not zlib data at all".getBytes(StandardCharsets.UTF_8))),Map.of());
		assertEquals(LlMesh.Status.MALFORMED,load(garbage,"high_lod").status());
		Sub outside=new Sub(new float[]{0,0,0,1,0,0,0,1,0},null,null,new int[]{0,1,7});
		assertEquals(LlMesh.Status.MALFORMED,load(asset(List.of(outside)),"high_lod").status(),"index outside vertices");
		byte[] notMap=("<? LLSD/Binary ?>\n").getBytes(StandardCharsets.US_ASCII);
		byte[] list=llsd(List.of(1)); byte[] all=new byte[notMap.length+list.length];
		System.arraycopy(notMap,0,all,0,notMap.length); System.arraycopy(list,0,all,notMap.length,list.length);
		assertEquals(LlMesh.Status.MALFORMED,load(all,"high_lod").status());
		assertEquals(LlMesh.Status.MALFORMED,load("random bytes".getBytes(StandardCharsets.UTF_8),"high_lod").status());
	}
	@Test void headerWithoutAnyVisualLodIsEmpty() {
		assertEquals(LlMesh.Status.EMPTY,load(asset(new LinkedHashMap<>(),Map.of("physics_convex",Map.of("offset",0,"size",4))),"high_lod").status());
	}
	@Test void regionRefusalsKeepTheirMeaning() {
		for (var entry: Map.of(AssetSource.Status.NOT_FOUND,LlMesh.Status.NOT_FOUND,AssetSource.Status.DENIED,LlMesh.Status.DENIED,
		     AssetSource.Status.UNAVAILABLE,LlMesh.Status.UNAVAILABLE).entrySet()) {
			MockAssets assets=new MockAssets(); assets.meshes.put(ID,asset(box())); assets.refusals.put(ID,entry.getKey());
			assertEquals(entry.getValue(),LlMesh.load(assets,ID,"high_lod").status());
		}
		assertThrows(IllegalArgumentException.class,()->LlMesh.load(new MockAssets(),ID,"ultra_lod"));
	}
}
