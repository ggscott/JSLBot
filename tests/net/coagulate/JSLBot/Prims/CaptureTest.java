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
	static String summary(int sequence,int entered,int rejected) {
		return "JSLPRIMDIAG|"+TOKEN+"|"+Layout.JSON.toJsonTree(new Capture.ListenerSnapshot(
			LayoutTest.ROOT,sequence,-782190,true,entered,rejected,0,0,0,0,0,0)).toString();
	}
	@Test void compilationBoundCountersSeparateNoListenEntryFromRejectionWithoutProvingMetadata() throws Exception {
		Capture trace=new Capture(LayoutTest.ROOT,TOKEN,true);
		Capture probe=new Capture(LayoutTest.ROOT,"bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");
		probe.listenerTrace(trace);
		assertTrue(trace.receiveListenerSummary(LayoutTest.ROOT,summary(1,0,0),true,8));
		String error=assertThrows(IllegalStateException.class,()->probe.awaitMetadata(1)).getMessage();
		assertTrue(error.contains("frames=1")); assertTrue(error.contains("\"entered\":0"));
		assertTrue(error.contains("requestListen{entered=false"));
		assertFalse(error.contains(TOKEN)); assertNull(probe.metadata());
		assertTrue(trace.receiveListenerSummary(LayoutTest.ROOT,summary(2,1,1),true,8));
		assertTrue(trace.receiveListenerSummary(LayoutTest.ROOT,summary(1,0,0),true,8));
		error=assertThrows(IllegalStateException.class,()->probe.awaitMetadata(1)).getMessage();
		assertTrue(error.contains("frames=2")); assertTrue(error.contains("\"sourceRejected\":1"));
		assertTrue(error.contains("cumulative")); assertNull(probe.metadata());
		var receivedAt=Capture.class.getDeclaredField("listenerReceivedAt"); receivedAt.setAccessible(true);
		receivedAt.setLong(trace,System.nanoTime()-11_000_000_000L);
		assertTrue(assertThrows(IllegalStateException.class,()->probe.awaitMetadata(1)).getMessage().contains("fresh=false"));
	}
	@Test void requestStagesIdentifyRejectionButNeverBecomeSuccessfulMetadata() {
		for (String gate:List.of("source","owner","protocol","root","token","action")) {
			Capture probe=new Capture(LayoutTest.ROOT,TOKEN);
			probe.receiveChat(LayoutTest.ROOT,"JSLPRIM|"+TOKEN+"|listen|entered",true,false,8);
			probe.receiveChat(LayoutTest.ROOT,"JSLPRIM|"+TOKEN+"|listen|reject_"+gate,true,true,8);
			String error=assertThrows(IllegalStateException.class,()->probe.awaitMetadata(1)).getMessage();
			assertTrue(error.contains(gate+" check")); assertTrue(error.contains("entered=true"));
			assertTrue(error.contains("accepted=false")); assertNull(probe.metadata()); assertFalse(error.contains(TOKEN));
		}
		Capture probe=new Capture(LayoutTest.ROOT,TOKEN);
		probe.receiveChat(LayoutTest.ROOT,"JSLPRIM|"+TOKEN+"|listen|accepted",true,false,8);
		assertTrue(assertThrows(IllegalStateException.class,()->probe.awaitMetadata(1)).getMessage().contains("accepted=true"));
		assertNull(probe.metadata());
	}
	@Test void listenerFramesRequireExactSourceRegionNoncePrivacyAndStrictBoundedShape() {
		Capture trace=new Capture(LayoutTest.ROOT,TOKEN,true);
		Capture probe=new Capture(LayoutTest.ROOT,"bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"); probe.listenerTrace(trace);
		assertFalse(trace.receiveListenerSummary(LayoutTest.CHILD,summary(1,0,0),true,8));
		assertFalse(trace.receiveListenerSummary(LayoutTest.ROOT,summary(1,0,0),false,8));
		assertFalse(trace.receiveListenerSummary(LayoutTest.ROOT,summary(1,0,0).replace(TOKEN,"old"),true,8));
		assertFalse(trace.receiveListenerSummary(LayoutTest.ROOT,summary(1,0,0),true,1));
		assertFalse(trace.receiveListenerSummary(LayoutTest.ROOT,"JSLPRIMDIAG|"+TOKEN+"|{}",true,8));
		assertFalse(trace.receiveListenerSummary(LayoutTest.ROOT,summary(1,0,0).replace("\"entered\":0","\"entered\":\"0\""),true,8));
		assertFalse(trace.receiveListenerSummary(LayoutTest.ROOT,summary(1,0,0).replace("\"entered\":0","\"entered\":256"),true,8));
		assertFalse(trace.receiveListenerSummary(LayoutTest.ROOT,summary(1,0,0).replace("\"entered\":0","\"entered\":4294967296"),true,8));
		assertFalse(trace.receiveListenerSummary(LayoutTest.ROOT,summary(1,0,0).replace("\"active\":true","\"active\":\"true\""),true,8));
		String error=assertThrows(IllegalStateException.class,()->probe.awaitMetadata(1)).getMessage();
		assertTrue(error.contains("frames=0")); assertTrue(error.contains("unavailable (not a zero-entry result)"));
		assertTrue(error.contains("invalidFrames=6")); assertFalse(error.contains(TOKEN)); assertNull(probe.metadata());
		for (int type:new int[]{1,8}) {
			Capture request=new Capture(LayoutTest.ROOT,TOKEN);
			request.receiveChat(LayoutTest.CHILD,"JSLPRIM|"+TOKEN+"|listen|accepted",true,false,type);
			assertFalse(request.listenerStatus().contains("accepted=true"));
		}
		Capture request=new Capture(LayoutTest.ROOT,TOKEN);
		request.receiveChat(LayoutTest.ROOT,"JSLPRIM|"+TOKEN+"|listen|accepted",true,false,1);
		assertThrows(IllegalStateException.class,()->request.awaitMetadata(1)); assertNull(request.metadata());
	}
}
