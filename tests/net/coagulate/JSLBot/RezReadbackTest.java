package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import java.nio.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RezReadbackTest {
	static Layout.Edit spec(String name) {
		return new Layout.Edit("add",79,null,name,"HUD_EQUIP_BG",new Layout.Vec(130.345812,139.493019,900.238108),
			new Layout.Rotation(0,0,0,1),new Layout.Vec(.01,.427,.055),null,null,null);
	}
	static class Service extends Prims {
		final HudReadTest.OfflineBot client;
		final List<Message> sent=new ArrayList<>();
		ObjectAdd addition;
		String name="Object",description="";
		int properties,geometries,lagProperties,lagGeometry;
		boolean labelled,familyClobber;
		String mismatch;
		String identified;
		Service(HudReadTest.OfflineBot bot,Configuration config) { super(bot,config); client=bot; }
		RezResult tracked(Layout.Edit edit) { return rezReindexPrim(edit,uuid->identified=uuid); }
		@Override protected void send(Regional region,Message message) {
			sent.add(message);
			if (message instanceof ObjectAdd add) { addition=add; update(false); }
			else if (message instanceof ObjectName label) { name=PrimTracking.string(label.bobjectdata.get(0).vname.value); labelled=true; }
			else if (message instanceof ObjectDescription label) { description=PrimTracking.string(label.bobjectdata.get(0).vdescription.value); labelled=true; }
			else if (message instanceof RequestMultipleObjects) {
				geometries++; update(labelled&&(lagGeometry-->0||mismatch!=null));
			} else if (message instanceof ObjectSelect) {
				properties++;
				var data=new ObjectProperties_bObjectData(); data.vobjectid=new LLUUID(HudReadTest.ROOT);
				data.vownerid=new LLUUID(HudReadTest.WEARER); data.vcreatorid=new LLUUID(HudReadTest.WEARER);
				data.vownermask=new U32(581632);
				boolean old=labelled&&lagProperties-->0;
				data.vname=new Variable1(old?"Object":name); data.vdescription=new Variable1(old?"":description);
				var reply=new ObjectProperties(); reply.bobjectdata=List.of(data);
				objects().objectPropertiesUDPImmediate(new UDPEvent(client,region,reply,"ObjectProperties"));
				if (labelled&&familyClobber) {
					var family=new ObjectPropertiesFamily(); family.bobjectdata.vobjectid=new LLUUID(HudReadTest.ROOT);
					family.bobjectdata.vownerid=new LLUUID(HudReadTest.WEARER); family.bobjectdata.vname=new Variable1("old family name");
					family.bobjectdata.vdescription=new Variable1("old family description");
					objects().objectPropertiesFamilyUDPImmediate(new UDPEvent(client,region,family,"ObjectPropertiesFamily"));
				}
			} else { assertInstanceOf(ObjectDeselect.class,message,"No topology, script writes, uploads or repeated edits"); }
		}
		net.coagulate.JSLBot.Handlers.Objects objects() { return (net.coagulate.JSLBot.Handlers.Objects)client.getHandler("Objects"); }
		void update(boolean wrong) {
			var data=new ObjectUpdate_bObjectData(); var source=addition.bobjectdata;
			data.vid=new U32(42); data.vfullid=new LLUUID(HudReadTest.ROOT); data.vpcode=new U8(9);
			data.vownerid=new LLUUID(HudReadTest.WEARER); data.vupdateflags=new U32(6);
			data.vscale=wrong&&(mismatch==null||mismatch.equals("scale"))?new LLVector3(.5f,.5f,.5f):source.vscale;
			try {
				for (String field:PrimPackets.boxShape().keySet()) {
					data.getClass().getField(field).set(data,source.getClass().getField(field).get(source));
				}
			} catch (ReflectiveOperationException e) { throw new AssertionError(e); }
			double x=source.vrayend.x,y=source.vrayend.y,z=source.vrayend.z;
			if (wrong&&"position".equals(mismatch)) { x+=.05; }
			if (wrong&&"parentId".equals(mismatch)) { data.vparentid=new U32(7); }
			if (wrong&&"shape".equals(mismatch)) { data.vprofilehollow=new U16((short)1); }
			ByteBuffer transform=ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN);
			transform.putFloat((float)x).putFloat((float)y).putFloat((float)z); transform.position(36);
			transform.putFloat(wrong&&"rotation".equals(mismatch)?.5f:(float)source.vrotation.x);
			transform.putFloat((float)source.vrotation.y).putFloat((float)source.vrotation.z);
			data.vobjectdata.value=transform.array();
			client.region.getObject(42).requested=true;
			var reply=new ObjectUpdate(); reply.bobjectdata=List.of(data);
			objects().objectUpdateUDPImmediate(new UDPEvent(client,client.region,reply,"ObjectUpdate"));
		}
		void once() {
			assertEquals(1,sent.stream().filter(p->p instanceof ObjectAdd).count());
			assertEquals(1,sent.stream().filter(p->p instanceof ObjectDescription).count());
			assertTrue(sent.stream().filter(p->p instanceof ObjectName).count()<=1);
		}
		void collisions(Layout.Prim root,Layout.Edit edit) {
			var snapshot=new Layout.Snapshot(1,root.uuid(),null,0,1,"standalone",1,1,List.of(root));
			checkUnlinkedReindexAdditions(snapshot,List.of(new Layout.Change("add",79,null,null,edit.name(),edit)));
		}
	}
	Service fixture() {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); config.put("refreshTimeoutMillis","60");
		return new Service(new HudReadTest.OfflineBot(config),config);
	}
	@Test void freshButPreLabelPropertiesAreRerequestedWithoutRepeatingRezOrLabels() {
		var service=fixture(); service.lagProperties=1;
		assertEquals(HudReadTest.ROOT,service.tracked(spec("!!equip_bg")).uuid()); assertEquals(HudReadTest.ROOT,service.identified);
		assertEquals(3,service.properties); assertEquals(2,service.geometries); service.once();
	}
	@Test void geometryOnlyMismatchRerequestsOnlyGeometryAndKeepsTheExistingTolerance() {
		var service=fixture(); service.lagGeometry=1;
		assertFalse(service.rezPrim(spec("!!equip_bg"),true).preview());
		assertEquals(3,service.geometries); assertEquals(2,service.properties); service.once();
	}
	@Test void fullPropertiesRemainAuthoritativeDespiteLateFamilyMetadata() {
		var service=fixture(); service.familyClobber=true;
		assertFalse(service.rezPrim(spec("!!equip_bg"),true).preview()); service.once();
		assertEquals("old family name",service.client.region.getObject(42).name);
		assertEquals("!!equip_bg",service.client.region.getObject(42).fullProperties.name());
	}
	@Test void persistentLabelMismatchReportsExpectedObservedValuesAndRetainsCreatedIdentity() {
		var service=fixture(); service.lagProperties=99;
		String error=assertThrows(IllegalStateException.class,()->service.tracked(spec("!!equip_bg"))).getMessage();
		assertTrue(error.contains("name expected=\"!!equip_bg\" observed=\"Object\""));
		assertTrue(error.contains("description expected=\"HUD_EQUIP_BG\" observed=\"\"")); assertTrue(error.contains("retries: 2"));
		assertTrue(error.contains(HudReadTest.ROOT+" local:42")); assertEquals(HudReadTest.ROOT,service.identified); service.once();
	}
	@Test void persistentGeometryMismatchNamesEverySupportedFieldIncludingDefaultShape() {
		for (String field:List.of("scale","position","rotation","parentId","shape")) {
			var service=fixture(); service.mismatch=field;
			String error=assertThrows(IllegalStateException.class,()->service.rezPrim(spec("!!equip_bg"),true)).getMessage();
			assertTrue(error.contains((field.equals("shape")?"shape.vprofilehollow":field)+" expected="),error);
			assertTrue(error.contains(" observed=")); assertTrue(error.contains("retries: 2")); service.once();
		}
	}
	static Layout.Prim root() {
		List<Layout.Face> faces=new ArrayList<>();
		for (int i=0;i<6;i++) { faces.add(new Layout.Face(i,HudReadTest.OWNER,new Layout.Vec(1,1,1),1.0,0.0,false,1.0,1.0,0.0,0.0,0.0)); }
		return new Layout.Prim(1,HudReadTest.OWNER,99,"HUD","saved",new Layout.Vec(130.116608,139.110519,900.435608),
			new Layout.Rotation(0,0,0,1),new Layout.Vec(.01,.18,.04),PrimPackets.boxShape(),6,faces,null,null,"");
	}
	static Layout.Edit local() {
		return new Layout.Edit("add",79,null,"!!equip_bg","HUD_EQUIP_BG",new Layout.Vec(.229204,.3825,-.1975),
			new Layout.Rotation(0,0,0,1),new Layout.Vec(.01,.427,.055),null,null,null);
	}
	@Test void priorUnlabelledOrMovedLabelledLeftoverIsReadBackAndBlocksBeforeAnyWrites() {
		for (boolean moved:List.of(false,true)) {
			var service=fixture(); var edit=spec("!!equip_bg");
			service.send(service.client.region,PrimPackets.rez(new PrimPackets.Identity(HudReadTest.WEARER,HudReadTest.ROOT),
				moved?new Layout.Vec(20,30,40):edit.position(),edit.rotation(),edit.scale(),null));
			if (moved) { service.name="!!equip_bg"; service.send(service.client.region,PrimPackets.select(
				new PrimPackets.Identity(HudReadTest.WEARER,HudReadTest.ROOT),42,true)); }
			service.sent.clear();
			String error=assertThrows(IllegalStateException.class,()->service.collisions(root(),local())).getMessage();
			assertTrue(error.contains(HudReadTest.ROOT+" local:42")); assertTrue(error.contains("no adoption or automatic deletion"));
			assertTrue(service.sent.stream().allMatch(p->p instanceof RequestMultipleObjects||p instanceof ObjectSelect||p instanceof ObjectDeselect));
			assertNotNull(service.client.region.getObject(new LLUUID(HudReadTest.ROOT)));
		}
	}
	@Test void unrelatedFarPrimAndParentedSameNamePrimAreNotChangedByTheLeftoverGuard() {
		for (boolean parented:List.of(false,true)) {
			var service=fixture(); var edit=spec("!!equip_bg");
			service.send(service.client.region,PrimPackets.rez(new PrimPackets.Identity(HudReadTest.WEARER,HudReadTest.ROOT),
				new Layout.Vec(20,30,40),edit.rotation(),edit.scale(),null));
			if (parented) {
				service.name="!!equip_bg"; service.mismatch="parentId"; service.update(true);
				service.send(service.client.region,PrimPackets.select(new PrimPackets.Identity(HudReadTest.WEARER,HudReadTest.ROOT),42,true));
			}
			service.sent.clear(); service.collisions(root(),local()); assertTrue(service.sent.isEmpty());
		}
	}
}
