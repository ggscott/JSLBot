package net.coagulate.JSLBot.Prims;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class CaptureTest {
	static final String TOKEN="aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
	@Test void sourceTokenCompletenessAndOutOfOrderChunks() {
		Capture c=new Capture(LayoutTest.ROOT,TOKEN);
		var p=LayoutTest.prim(1,LayoutTest.ROOT);
		String json=Layout.JSON.toJson(new Capture.Probe(1,p.uuid(),p.name(),p.description(),p.position(),
		                    p.rotation(),p.scale(),p.faceCount(),p.faces(),p.text()));
		assertFalse(c.accept(LayoutTest.CHILD,"JSLPRIM|"+TOKEN+"|meta|{}"));
		assertFalse(c.accept(LayoutTest.ROOT,"JSLPRIM|wrong|meta|{}"));
		assertTrue(c.accept(LayoutTest.ROOT,"JSLPRIM|"+TOKEN+"|meta|"+
		                    Layout.JSON.toJson(new Capture.Meta(LayoutTest.ROOT,LayoutTest.ROOT,31,1))));
		int mid=json.length()/2;
		c.accept(LayoutTest.ROOT,"JSLPRIM|"+TOKEN+"|data|1|1|2|"+json.substring(mid));
		assertThrows(IllegalStateException.class,()->c.await(1));
		c.accept(LayoutTest.ROOT,"JSLPRIM|"+TOKEN+"|data|1|0|2|"+json.substring(0,mid));
		assertEquals(List.of(LayoutTest.ROOT),c.await(10).stream().map(Capture.Probe::uuid).toList());
	}
	@Test void conflictingChunksFailRatherThanProduceSnapshot() {
		Capture c=new Capture(LayoutTest.ROOT,TOKEN);
		c.accept(LayoutTest.ROOT,"JSLPRIM|"+TOKEN+"|data|1|0|1|one");
		c.accept(LayoutTest.ROOT,"JSLPRIM|"+TOKEN+"|data|1|0|1|two");
		assertThrows(IllegalStateException.class,()->c.await(1));
	}
}
