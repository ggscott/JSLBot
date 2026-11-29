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
	@Test void transportCountersExcludeUnrelatedPayloadsAndRejectWrongSourcesAndRegions() {
		Capture c=new Capture(LayoutTest.ROOT,TOKEN);
		String meta="JSLPRIM|"+TOKEN+"|meta|"+Layout.JSON.toJson(new Capture.Meta(LayoutTest.ROOT,LayoutTest.ROOT,31,1));
		c.receiveChat(LayoutTest.CHILD,"unrelated private chat",true,false,1);
		c.receiveChat(LayoutTest.ROOT,"private runtime debug text",true,false,6);
		c.receiveChat(LayoutTest.CHILD,meta,true,true,1);
		c.receiveChat(LayoutTest.ROOT,meta,false,true,1);
		String error=assertThrows(IllegalStateException.class,()->c.awaitMetadata(1)).getMessage();
		assertTrue(error.contains("rootChatUDP=1")); assertTrue(error.contains("rootDebug=1"));
		assertTrue(error.contains("rootChatLLSD=0")); assertTrue(error.contains("wrongSource=1"));
		assertTrue(error.contains("wrongRegion=1")); assertTrue(error.contains("matchingToken=0"));
		assertFalse(error.contains("private")); assertFalse(error.contains(TOKEN));
		assertNull(c.metadata());
		c.receiveChat(LayoutTest.ROOT.toUpperCase(java.util.Locale.ROOT),meta,true,true,1);
		assertEquals(1,c.awaitMetadata(1).count());
	}
	@Test void privateStartupRequiresAFreshReadyFrameAndDoesNotRetainItsNonceInDiagnostics() {
		Capture c=new Capture(LayoutTest.ROOT,TOKEN,true);
		String payload=Layout.JSON.toJson(new Capture.Meta(LayoutTest.ROOT,LayoutTest.ROOT,31,1));
		c.receiveChat(LayoutTest.ROOT,"JSLPRIM|old-compilation|ready|"+payload,true,false,8);
		String error=assertThrows(IllegalStateException.class,()->c.awaitMetadata(1)).getMessage();
		assertTrue(error.contains("startup/listener acknowledgement unavailable"));
		assertTrue(error.contains("rootOwnerSay=1")); assertTrue(error.contains("matchingToken=0"));
		assertFalse(error.contains(TOKEN)); assertFalse(error.contains("old-compilation"));
		c.receiveChat(LayoutTest.ROOT,"JSLPRIM|"+TOKEN+"|ready|"+payload,true,true,8);
		assertEquals(1,c.awaitMetadata(1).count());
		Capture probe=new Capture(LayoutTest.ROOT,TOKEN);
		probe.receiveChat(LayoutTest.ROOT,"JSLPRIM|"+TOKEN+"|ready|"+payload,true,false,8);
		assertThrows(IllegalStateException.class,()->probe.awaitMetadata(1));
		assertNull(probe.metadata());
	}
}
