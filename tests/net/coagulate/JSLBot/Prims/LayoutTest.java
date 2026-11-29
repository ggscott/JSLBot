package net.coagulate.JSLBot.Prims;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static net.coagulate.JSLBot.Prims.Layout.*;

class LayoutTest {
	static final String ROOT="00000000-0000-0000-0000-000000000001";
	static final String CHILD="00000000-0000-0000-0000-000000000002";
	static Prim prim(int link,String id) {
		return new Prim(link,id,link,"prim"+link,"",new Vec(0,0,0),new Rotation(0,0,0,1),
		                new Vec(1,1,1),PrimPackets.boxShape(),1,List.of(new Face(0,ROOT,new Vec(1,1,1),
		                1.0,0.0,false,1.0,1.0,0.0,0.0,0.0)),new Text("",new Vec(1,1,1),1),null,"");
	}
	static Snapshot snapshot() { return new Snapshot(1,ROOT,null,0,1,"expanded",1,2,List.of(prim(1,ROOT),prim(2,CHILD))); }
	@Test void roundTripAndNoImplicitRemoval() {
		assertEquals(snapshot(),parse(JSON.toJson(snapshot()),Snapshot.class));
		assertTrue(diff(snapshot(),new Document(1,ROOT,List.of())).isEmpty());
	}
	@Test void rejectUnknownFieldsInvalidNumbersAndIncompleteSnapshots() {
		assertThrows(IllegalArgumentException.class,()->parse("{\"version\":1,\"root\":\""+ROOT+"\",\"edits\":[],\"oops\":1}",Document.class));
		assertThrows(IllegalArgumentException.class,()->new Vec(Double.NaN,0,0));
		assertThrows(IllegalArgumentException.class,()->new Snapshot(1,ROOT,null,0,1,"",1,3,snapshot().prims()));
		assertThrows(IllegalArgumentException.class,()->new Snapshot(1,ROOT,null,0,1,"",1,2,List.of(prim(1,ROOT),prim(1,CHILD))));
	}
	@Test void rejectStaleIdentityAndRenumbering() {
		Edit rename=new Edit("update",2,ROOT,"new",null,null,null,null,null,null,null);
		assertThrows(IllegalArgumentException.class,()->diff(snapshot(),new Document(1,ROOT,List.of(rename))));
		Snapshot changed=new Snapshot(1,ROOT,null,0,1,"",1,2,List.of(prim(1,ROOT),prim(2,"00000000-0000-0000-0000-000000000003")));
		assertThrows(IllegalStateException.class,()->verifyProtected(snapshot(),changed));
	}
	@Test void constantsAllowAliasesButCheckCoverage() {
		checkConstants(snapshot(),"#define HUD_MAIN 1\n#define HUD_JOB 1\n#define HUD_CHILD 2");
		assertThrows(IllegalArgumentException.class,()->checkConstants(snapshot(),"#define HUD_MISSING 3"));
	}
	@Test void rejectDuplicateFieldsOverflowAndNonNumericCoordinates() {
		assertThrows(IllegalArgumentException.class,()->parse("{\"version\":1,\"version\":1,\"root\":\""+ROOT+"\",\"edits\":[]}",Document.class));
		assertThrows(IllegalArgumentException.class,()->parse("{\"x\":\"1\",\"y\":0,\"z\":0}",Vec.class));
		assertThrows(IllegalArgumentException.class,()->parse("{\"version\":4294967297,\"root\":\""+ROOT+"\",\"edits\":[]}",Document.class));
	}
	@Test void unchangedPartialFaceAndShapePatchesAreNotChanges() {
		Edit same=new Edit("update",2,CHILD,null,null,null,null,null,Map.of("vpathcurve",16),
		                   List.of(new Face(0,null,null,1.0,null,null,null,null,null,null,null)),null);
		assertTrue(diff(snapshot(),new Document(1,ROOT,List.of(same))).isEmpty());
		Edit invalid=new Edit("update",2,CHILD,"rename",null,null,null,null,null,
		                     List.of(new Face(1,null,null,1.0,null,null,null,null,null,null,null)),null);
		assertThrows(IllegalArgumentException.class,()->diff(snapshot(),new Document(1,ROOT,List.of(invalid))));
	}
}
