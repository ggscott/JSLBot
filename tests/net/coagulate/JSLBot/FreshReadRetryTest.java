package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import org.junit.jupiter.api.Test;
import java.lang.reflect.InvocationTargetException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class FreshReadRetryTest {
	static class Service extends HudReadTest.TestPrims {
		final Map<Integer,Integer> requests=new HashMap<>(),selects=new HashMap<>();
		final Set<Integer> selected=new HashSet<>();
		int lostProperties,lostGeometry;
		boolean persistentProperties,ignoreRepeatedSelect=true;
		boolean manualDuringRead;
		boolean changeSession,changeIdentity;
		Service(HudReadTest.OfflineBot bot,Configuration config) { super(bot,config); }
		void update(int local) {
			client.region.getObject(local).requested=true;
			var data=new ObjectUpdate_bObjectData();
			data.vid=new U32(local); data.vfullid=new LLUUID(local==42?HudReadTest.ROOT:HudReadTest.OWNER);
			data.vpcode=new U8(9); data.vownerid=new LLUUID(owner); data.vscale=new LLVector3(1,1,1);
			data.vobjectdata.value=new byte[60];
			var reply=new ObjectUpdate(); reply.bobjectdata=List.of(data);
			((net.coagulate.JSLBot.Handlers.Objects)client.getHandler("Objects")).objectUpdateUDPImmediate(
				new UDPEvent(client,client.region,reply,"ObjectUpdate"));
		}
		@Override protected void send(Regional region,Message message) {
			sent.add(message);
			if (message instanceof RequestMultipleObjects request) {
				for (var d:request.bobjectdata) {
					requests.merge(d.vid.value,1,Integer::sum);
					if (d.vid.value==42&&lostGeometry-->0) { continue; }
					update(d.vid.value);
					if (d.vid.value==42&&changeSession) { client.session=LLUUID.random(); }
					if (d.vid.value==42&&changeIdentity) { region.getObject(42).fullid=new LLUUID(HudReadTest.OWNER); }
				}
			} else if (message instanceof ObjectSelect select) {
				for (var d:select.bobjectdata) {
					int local=d.vobjectlocalid.value; selects.merge(local,1,Integer::sum);
					boolean wasSelected=!selected.add(local);
					if (local==42&&manualDuringRead) { manualDuringRead=false; selectPrim(HudReadTest.ROOT,true); }
					if (local==42&&(persistentProperties||lostProperties-->0)) { continue; }
					if (wasSelected&&ignoreRepeatedSelect) { continue; }
					var data=new ObjectProperties_bObjectData();
					data.vobjectid=region.getObject(local).fullid; data.vownerid=new LLUUID(owner);
					data.vcreatorid=new LLUUID(creator); data.vownermask=new U32(581632);
					data.vname=new Variable1("LSCS"); data.vdescription=new Variable1("saved");
					var reply=new ObjectProperties(); reply.bobjectdata=List.of(data);
					((net.coagulate.JSLBot.Handlers.Objects)client.getHandler("Objects")).objectPropertiesUDPImmediate(
						new UDPEvent(client,region,reply,"ObjectProperties"));
				}
			} else if (message instanceof ObjectDeselect deselect) {
				for (var d:deselect.bobjectdata) { selected.remove(d.vobjectlocalid.value); }
			} else { fail("Read retry sent mutation: "+message.getClass().getSimpleName()); }
		}
		void refresh() throws Exception {
			var method=Prims.class.getDeclaredMethod("refresh",Regional.class,List.class); method.setAccessible(true);
			try { method.invoke(this,client.region,List.of(client.region.getObject(42),client.region.getObject(43))); }
			catch (InvocationTargetException failure) {
				if (failure.getCause() instanceof RuntimeException cause) { throw cause; }
				throw failure;
			}
		}
	}
	Service fixture() throws Exception {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); config.put("refreshTimeoutMillis","60");
		var bot=new HudReadTest.OfflineBot(config); var service=new Service(bot,config);
		service.update(42); service.update(43); return service;
	}
	@Test void lostPropertiesReplyRecyclesOnlyStaleTemporarySelectionAndKeepsOriginalFreshnessBaseline() throws Exception {
		var service=fixture(); service.lostProperties=1;
		long baseline=service.client.region.getObject(42).fullPropertiesRevision;
		service.refresh();
		assertEquals(Map.of(42,1,43,1),service.requests); assertEquals(Map.of(42,2,43,1),service.selects);
		assertTrue(service.client.region.getObject(42).fullPropertiesRevision>baseline);
		assertTrue(service.selected.isEmpty());
	}
	@Test void persistentLossFailsAfterTwoRetriesWithStaleIdentityDetailsAndRestoresTemporarySelections() throws Exception {
		var service=fixture(); service.persistentProperties=true;
		String error=assertThrows(IllegalStateException.class,service::refresh).getMessage();
		assertTrue(error.contains(HudReadTest.ROOT+" local:42"));
		assertTrue(error.contains("properties/ObjectProperties")); assertTrue(error.contains("retries: 2"));
		assertFalse(error.contains("prim (last full")); assertEquals(3,service.selects.get(42));
		assertEquals(1,service.selects.get(43)); assertEquals(1,service.requests.get(42));
		assertTrue(service.selected.isEmpty());
	}
	@Test void manualSelectionIsNeverDeselectedOnRetrySuccessOrFailure() throws Exception {
		for (boolean persistent:new boolean[]{false,true}) {
			var service=fixture(); service.ignoreRepeatedSelect=false;
			service.selectPrim(HudReadTest.ROOT,true); service.sent.clear(); service.selects.clear();
			service.lostProperties=1; service.persistentProperties=persistent;
			if (persistent) { assertThrows(IllegalStateException.class,service::refresh); } else { service.refresh(); }
			assertTrue(service.selected.contains(42));
			assertTrue(service.sent.stream().filter(p->p instanceof ObjectDeselect).map(p->(ObjectDeselect)p)
				.noneMatch(p->p.bobjectdata.stream().anyMatch(d->d.vobjectlocalid.value==42)));
			service.sent.clear(); service.lostProperties=0; service.persistentProperties=false; service.refresh();
			assertTrue(service.selected.contains(42),"Manual selection intent survives the failed operation");
		}
	}
	@Test void lostGeometryResendsOnlyGeometryAndNeverIntroducesMutationPackets() throws Exception {
		var service=fixture(); service.lostGeometry=1; service.refresh();
		assertEquals(Map.of(42,2,43,1),service.requests); assertEquals(Map.of(42,1,43,1),service.selects);
		assertTrue(service.sent.stream().allMatch(p->p instanceof RequestMultipleObjects||p instanceof ObjectSelect||p instanceof ObjectDeselect));
	}
	@Test void selectionMadeManualDuringReadIsNotRemovedByTemporaryCleanup() throws Exception {
		var service=fixture(); service.manualDuringRead=true; service.refresh();
		assertTrue(service.selected.contains(42));
		assertTrue(service.sent.stream().filter(p->p instanceof ObjectDeselect).map(p->(ObjectDeselect)p)
			.noneMatch(p->p.bobjectdata.stream().anyMatch(d->d.vobjectlocalid.value==42)));
	}
	@Test void sessionOrPrimIdentityChangeStopsTheReadBeforeFurtherPackets() throws Exception {
		for (boolean session:new boolean[]{false,true}) {
			var service=fixture(); service.changeSession=session; service.changeIdentity=!session;
			String error=assertThrows(IllegalStateException.class,service::refresh).getMessage();
			assertTrue(error.contains(session?"Login changed":"Prim identity changed"));
			assertEquals(1,service.sent.size()); assertInstanceOf(RequestMultipleObjects.class,service.sent.get(0));
		}
	}
}
