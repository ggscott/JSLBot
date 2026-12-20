package net.coagulate.JSLBot.Render;

import net.coagulate.JSLBot.CAPS;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class CapsAssetSourceTest {
	static final String ID="E0000000-0000-4000-8000-000000000001";
	static final class Fake implements CapsAssetSource.Region {
		final Set<String> offered; final Map<String,CAPS.AssetBytes> answers=new HashMap<>(); final List<String> calls=new ArrayList<>();
		Fake(String... offered) { this.offered=new LinkedHashSet<>(Arrays.asList(offered)); }
		@Override public boolean offers(String capability) { return offered.contains(capability); }
		@Override public CAPS.AssetBytes get(String capability,String query,long offset,int length) {
			calls.add(capability+" "+query+" "+offset+"+"+length);
			return answers.getOrDefault(capability,new CAPS.AssetBytes(200,new byte[]{1,2,3},offset,""));
		}
	}
	@Test void prefersViewerAssetThenTheLegacyCapabilitiesAndNamesTheAssetKind() {
		Fake region=new Fake("GetMesh","GetMesh2","GetTexture");
		AssetSource.Response mesh=new CapsAssetSource(region).fetch(AssetSource.Kind.MESH,ID,5,10);
		assertEquals(AssetSource.Status.OK,mesh.status()); assertEquals(5,mesh.offset());
		assertEquals("GetMesh2 mesh_id="+ID.toLowerCase()+" 5+10",region.calls.get(0),"GetMesh2 before GetMesh");
		new CapsAssetSource(region).fetch(AssetSource.Kind.TEXTURE,ID,0,100);
		assertEquals("GetTexture texture_id="+ID.toLowerCase()+" 0+100",region.calls.get(1));
		Fake modern=new Fake("ViewerAsset","GetMesh2");
		new CapsAssetSource(modern).fetch(AssetSource.Kind.MESH,ID,0,1);
		assertTrue(modern.calls.get(0).startsWith("ViewerAsset "));
	}
	@Test void httpOutcomesMapToExplicitStatuses() {
		Map<Integer,AssetSource.Status> expected=Map.of(404,AssetSource.Status.NOT_FOUND,403,AssetSource.Status.DENIED,401,AssetSource.Status.DENIED,
			416,AssetSource.Status.ERROR,503,AssetSource.Status.UNAVAILABLE,0,AssetSource.Status.UNAVAILABLE);
		for (var entry: expected.entrySet()) {
			Fake region=new Fake("GetMesh2"); region.answers.put("GetMesh2",new CAPS.AssetBytes(entry.getKey(),new byte[0],0,""));
			AssetSource.Response response=new CapsAssetSource(region).fetch(AssetSource.Kind.MESH,ID,0,10);
			assertEquals(entry.getValue(),response.status(),"HTTP "+entry.getKey()); assertFalse(response.detail().contains("://"));
		}
	}
	@Test void transientFailureTriesTheNextOfferedCapabilityButADenialStops() {
		Fake region=new Fake("ViewerAsset","GetMesh2"); region.answers.put("ViewerAsset",new CAPS.AssetBytes(503,new byte[0],0,""));
		assertEquals(AssetSource.Status.OK,new CapsAssetSource(region).fetch(AssetSource.Kind.MESH,ID,0,10).status());
		assertEquals(2,region.calls.size());
		Fake denied=new Fake("ViewerAsset","GetMesh2"); denied.answers.put("ViewerAsset",new CAPS.AssetBytes(403,new byte[0],0,""));
		assertEquals(AssetSource.Status.DENIED,new CapsAssetSource(denied).fetch(AssetSource.Kind.MESH,ID,0,10).status());
		assertEquals(1,denied.calls.size(),"A denial is not retried through another capability");
	}
	@Test void missingCapabilitiesAndBadIdsAreExplicit() {
		assertEquals(AssetSource.Status.UNAVAILABLE,new CapsAssetSource(new Fake()).fetch(AssetSource.Kind.MESH,ID,0,10).status());
		assertEquals(AssetSource.Status.UNAVAILABLE,new CapsAssetSource((CAPS)null).fetch(AssetSource.Kind.TEXTURE,ID,0,10).status());
		assertThrows(IllegalArgumentException.class,()->new CapsAssetSource(new Fake("GetMesh2")).fetch(AssetSource.Kind.MESH,"../../etc/passwd",0,10));
	}
}
