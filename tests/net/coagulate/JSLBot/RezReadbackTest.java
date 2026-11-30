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
		String created=HudReadTest.ROOT,owner=HudReadTest.WEARER;
		Layout.Vec position,placementOffset=new Layout.Vec(0,0,0);
		boolean ignoreCorrection,changeSessionOnCorrection;
		int parent,lagAppearance;
		byte[] texture=new byte[0];
		Service(HudReadTest.OfflineBot bot,Configuration config) { super(bot,config); client=bot; }
		RezResult tracked(Layout.Edit edit) { return rezReindexPrim(edit,uuid->identified=uuid); }
		RezResult failedJournal(Layout.Edit edit) {
			return rezReindexPrim(edit,uuid->{ identified=uuid; throw new IllegalStateException("Journal write failed"); });
		}
		Layout.Prim configured(Layout.Edit edit,Layout.Snapshot snapshot) { return readConfiguredReindexPrim(created,edit,snapshot); }
		@Override protected void send(Regional region,Message message) {
			sent.add(message);
			if (message instanceof ObjectAdd add) {
				addition=add;
				position=new Layout.Vec(add.bobjectdata.vrayend.x+placementOffset.x(),add.bobjectdata.vrayend.y+placementOffset.y(),
					add.bobjectdata.vrayend.z+placementOffset.z()); update(false);
			}
			else if (message instanceof ObjectName label) { name=PrimTracking.string(label.bobjectdata.get(0).vname.value); labelled=true; }
			else if (message instanceof ObjectDescription label) { description=PrimTracking.string(label.bobjectdata.get(0).vdescription.value); labelled=true; }
			else if (message instanceof MultipleObjectUpdate correction) {
				assertEquals(created,identified,"Journal the candidate before any position correction");
				assertEquals(1,correction.bobjectdata.size());
				var data=correction.bobjectdata.get(0);
				assertEquals(42,data.vobjectlocalid.value); assertEquals(1,data.vtype.value,"Position only, never linked transforms");
				assertEquals(12,data.vdata.value.length);
				var bytes=ByteBuffer.wrap(data.vdata.value).order(ByteOrder.LITTLE_ENDIAN);
				if (!ignoreCorrection) { position=new Layout.Vec(bytes.getFloat(),bytes.getFloat(),bytes.getFloat()); }
				update(false);
				if (changeSessionOnCorrection) { client.session=LLUUID.random(); }
			}
			else if (message instanceof RequestMultipleObjects) {
				geometries++; update(labelled&&(lagGeometry-->0||mismatch!=null));
			} else if (message instanceof ObjectSelect) {
				properties++;
				var data=new ObjectProperties_bObjectData(); data.vobjectid=new LLUUID(created);
				data.vownerid=new LLUUID(owner); data.vcreatorid=new LLUUID(owner);
				data.vownermask=new U32(581632);
				boolean old=labelled&&lagProperties-->0;
				data.vname=new Variable1(old?"Object":name); data.vdescription=new Variable1(old?"":description);
				var reply=new ObjectProperties(); reply.bobjectdata=List.of(data);
				objects().objectPropertiesUDPImmediate(new UDPEvent(client,region,reply,"ObjectProperties"));
				if (labelled&&familyClobber) {
					var family=new ObjectPropertiesFamily(); family.bobjectdata.vobjectid=new LLUUID(created);
					family.bobjectdata.vownerid=new LLUUID(HudReadTest.WEARER); family.bobjectdata.vname=new Variable1("old family name");
					family.bobjectdata.vdescription=new Variable1("old family description");
					objects().objectPropertiesFamilyUDPImmediate(new UDPEvent(client,region,family,"ObjectPropertiesFamily"));
				}
			} else { assertInstanceOf(ObjectDeselect.class,message,"No topology, script writes, uploads or repeated edits"); }
		}
		net.coagulate.JSLBot.Handlers.Objects objects() { return (net.coagulate.JSLBot.Handlers.Objects)client.getHandler("Objects"); }
		void update(boolean wrong) {
			var data=new ObjectUpdate_bObjectData(); var source=addition.bobjectdata;
			data.vid=new U32(42); data.vfullid=new LLUUID(created); data.vpcode=new U8(9);
			data.vownerid=new LLUUID(HudReadTest.WEARER); data.vupdateflags=new U32(6);
			data.vparentid=new U32(parent);
			data.vtextureentry.value=lagAppearance-->0?new byte[47]:texture;
			data.vscale=wrong&&(mismatch==null||mismatch.equals("scale"))?new LLVector3(.5f,.5f,.5f):source.vscale;
			try {
				for (String field:PrimPackets.boxShape().keySet()) {
					data.getClass().getField(field).set(data,source.getClass().getField(field).get(source));
				}
			} catch (ReflectiveOperationException e) { throw new AssertionError(e); }
			double x=position.x(),y=position.y(),z=position.z();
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
			assertTrue(sent.stream().filter(p->p instanceof MultipleObjectUpdate).count()<=1);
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
	Layout.Snapshot linked(Service service) {
		service.client.region.getObject(41).requested=true;
		var rootData=new ObjectUpdate_bObjectData(); rootData.vid=new U32(41); rootData.vfullid=new LLUUID(HudReadTest.OWNER);
		rootData.vpcode=new U8(9); rootData.vownerid=new LLUUID(HudReadTest.WEARER); rootData.vscale=new LLVector3(1,1,1);
		rootData.vobjectdata.value=new byte[60];
		var rootUpdate=new ObjectUpdate(); rootUpdate.bobjectdata=List.of(rootData);
		service.objects().objectUpdateUDPImmediate(new UDPEvent(service.client,service.client.region,rootUpdate,"ObjectUpdate"));
		service.parent=41; service.texture=new byte[47]; service.update(false);
		var state=service.client.region.getObject(42).primState;
		var child=new Layout.Prim(2,service.created,42,service.name,service.description,state.position(),state.rotation(),
			state.scale(),state.shape(),6,new TextureEntry(service.texture).faces(6),state.text(),state.textureEntry(),"");
		var root=new Layout.Prim(1,HudReadTest.OWNER,41,"root","",new Layout.Vec(0,0,0),new Layout.Rotation(0,0,0,1),
			new Layout.Vec(1,1,1),state.shape(),6,child.faces(),child.text(),child.textureEntry(),"");
		return new Layout.Snapshot(1,HudReadTest.OWNER,null,0,service.client.region.handle(),"stopped",1,2,List.of(root,child));
	}
	Layout.Edit appearance(Service service) {
		var spec=spec(service.name);
		var face=new Layout.Face(4,HudReadTest.OWNER,new Layout.Vec(.35,.35,.35),1.0,0.0,true,1.0,1.0,0.0,0.0,0.0);
		var entry=new TextureEntry(new byte[47]); entry.patch(face,6); service.texture=entry.bytes();
		return new Layout.Edit("update",2,service.created,service.name,service.description,spec.position(),spec.rotation(),
			spec.scale(),null,List.of(face),null);
	}
	@Test void targetedConfiguredReadRetriesOnlyAppearanceAndKeepsActualParentAndFullLabels() {
		var service=fixture(); service.tracked(spec("")); var snapshot=linked(service); var edit=appearance(service);
		service.lagAppearance=1; service.familyClobber=true;
		int geometries=service.geometries,properties=service.properties,writes=service.sent.size();
		var measured=service.configured(edit,snapshot);
		assertEquals("",measured.name()); assertEquals(2,measured.link()); assertEquals(service.created,measured.uuid());
		assertEquals(geometries+2,service.geometries); assertEquals(properties+1,service.properties);
		assertEquals(HudReadTest.OWNER.toLowerCase(Locale.ROOT),measured.faces().get(4).texture());
		assertTrue(service.sent.subList(writes,service.sent.size()).stream().allMatch(p->
			p instanceof RequestMultipleObjects||p instanceof ObjectSelect||p instanceof ObjectDeselect));
	}
	@Test void targetedConfiguredReadFailsClosedOnPersistentAppearanceOrWrongParentOrOwnership() {
		for (int failure=0;failure<3;failure++) {
			var service=fixture(); service.tracked(spec("Equipment.menu Weapon")); var snapshot=linked(service);
			var edit=appearance(service); int writes=service.sent.size();
			if (failure==0) { service.lagAppearance=99; }
			if (failure==1) { service.parent=7; }
			if (failure==2) { service.owner=HudReadTest.OWNER; }
			assertThrows(IllegalStateException.class,()->service.configured(edit,snapshot));
			assertTrue(service.sent.subList(writes,service.sent.size()).stream().allMatch(p->
				p instanceof RequestMultipleObjects||p instanceof ObjectSelect||p instanceof ObjectDeselect));
		}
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
	@Test void allApprovedNamesAndPerPrimHalfHeightOffsetsAreCorrectedOnceAndReadBackExactly() {
		for (String name:List.of("","Equipment.menu Weapon","Equipment.menu Armor","Equipment.menu Accessory")) {
			var service=fixture(); var old=spec(name); double height=name.isEmpty()?.055:.036;
			var edit=new Layout.Edit(old.action(),old.link(),old.uuid(),name,old.description(),old.position(),old.rotation(),
				new Layout.Vec(.01,name.isEmpty()?.427:.036,height),null,null,null);
			service.placementOffset=new Layout.Vec(0,0,height/2);
			assertEquals(HudReadTest.ROOT,service.tracked(edit).uuid()); service.once();
			assertEquals(1,service.sent.stream().filter(p->p instanceof MultipleObjectUpdate).count());
			assertEquals(1,service.sent.stream().filter(p->p instanceof ObjectName).count());
			var object=service.client.region.getObject(42);
			assertEquals(name,object.fullProperties.name());
			assertEquals(edit.position().z(),object.primState.position().z(),.001);
			assertEquals(edit.scale().z(),object.primState.scale().z(),.000001);
		}
	}
	@Test void nonIdentityRotationWithLargerSurfaceLiftIsFoundAndPositionCorrectedWithoutRotatingOrRescaling() {
		var service=fixture(); var old=spec(""); double half=Math.sqrt(.5);
		var edit=new Layout.Edit(old.action(),old.link(),old.uuid(),old.name(),old.description(),old.position(),
			new Layout.Rotation(half,0,0,half),old.scale(),null,null,null);
		service.placementOffset=new Layout.Vec(0,0,.427/2);
		assertEquals(HudReadTest.ROOT,service.tracked(edit).uuid()); service.once();
		assertEquals(1,service.sent.stream().filter(p->p instanceof MultipleObjectUpdate).count());
		var actual=service.client.region.getObject(42).primState;
		assertEquals(edit.position().z(),actual.position().z(),.001); assertEquals(half,actual.rotation().x(),.000001);
		assertEquals(.427,actual.scale().y(),.000001);
	}
	@Test void defaultSimulatorHalfHeightForSmallPrimIsWithinDiscoveryBoundButNotFinalTolerance() {
		var service=fixture(); var old=spec("Equipment.menu Weapon");
		var edit=new Layout.Edit(old.action(),old.link(),old.uuid(),old.name(),old.description(),old.position(),old.rotation(),
			new Layout.Vec(.01,.036,.036),null,null,null);
		service.placementOffset=new Layout.Vec(0,0,.25);
		assertEquals(HudReadTest.ROOT,service.tracked(edit).uuid()); service.once();
		assertEquals(edit.position().z(),service.client.region.getObject(42).primState.position().z(),.001);
	}
	@Test void journalFailurePreventsPositionCorrectionAndLabelling() {
		var service=fixture(); service.placementOffset=new Layout.Vec(0,0,.0275);
		assertThrows(IllegalStateException.class,()->service.failedJournal(spec("")));
		assertEquals(HudReadTest.ROOT,service.identified);
		assertEquals(0,service.sent.stream().filter(p->p instanceof MultipleObjectUpdate||p instanceof ObjectName||p instanceof ObjectDescription).count());
	}
	@Test void ignoredPositionCorrectionFailsStrictlyWithoutRetryAndRetainsJournalIdentity() {
		var service=fixture(); service.placementOffset=new Layout.Vec(0,0,.0275); service.ignoreCorrection=true;
		String error=assertThrows(IllegalStateException.class,()->service.tracked(spec(""))).getMessage();
		assertTrue(error.contains("position expected=")&&error.contains("observed=")&&error.contains("retries: 2"),error);
		assertEquals(HudReadTest.ROOT,service.identified); service.once();
		assertEquals(1,service.sent.stream().filter(p->p instanceof MultipleObjectUpdate).count());
	}
	@Test void defaultNameCannotSatisfyExplicitEmptyNameVerification() {
		var service=fixture(); service.lagProperties=99;
		String error=assertThrows(IllegalStateException.class,()->service.tracked(spec(""))).getMessage();
		assertTrue(error.contains("name expected=\"\" observed=\"Object\""),error); service.once();
		assertEquals(0,service.sent.stream().filter(p->p instanceof MultipleObjectUpdate).count());
	}
	@Test void foreignCandidateAndSessionChangeCannotCauseFurtherParameterWrites() {
		var foreign=fixture(); foreign.placementOffset=new Layout.Vec(0,0,.0275); foreign.owner=HudReadTest.OWNER;
		assertThrows(IllegalStateException.class,()->foreign.tracked(spec("")));
		assertEquals(0,foreign.sent.stream().filter(p->p instanceof MultipleObjectUpdate||p instanceof ObjectName||p instanceof ObjectDescription).count());
		var changed=fixture(); changed.placementOffset=new Layout.Vec(0,0,.0275); changed.changeSessionOnCorrection=true;
		assertThrows(IllegalStateException.class,()->changed.tracked(spec("")));
		assertEquals(HudReadTest.ROOT,changed.identified);
		assertEquals(1,changed.sent.stream().filter(p->p instanceof MultipleObjectUpdate).count());
		assertEquals(0,changed.sent.stream().filter(p->p instanceof ObjectName||p instanceof ObjectDescription).count());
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
	static Layout.Edit emptyBackground() {
		var old=local();
		return new Layout.Edit(old.action(),old.link(),old.uuid(),"",old.description(),old.position(),old.rotation(),
			old.scale(),old.shape(),old.faces(),old.text());
	}
	@Test void oldStrayWithDifferentLabelsStillBlocksNewEmptyBackgroundByMeasuredPosition() {
		var service=fixture(); service.created="92A2F908-5FF9-37CE-D8AF-29700E24EB33";
		var old=spec("!!equip_bg");
		service.send(service.client.region,PrimPackets.rez(new PrimPackets.Identity(HudReadTest.WEARER,HudReadTest.ROOT),
			new Layout.Vec(130.34580994,139.49301147,900.265625),old.rotation(),old.scale(),null));
		service.name="!!equip_bg"; service.description="different old description";
		service.send(service.client.region,PrimPackets.select(new PrimPackets.Identity(HudReadTest.WEARER,HudReadTest.ROOT),42,true));
		service.sent.clear();
		String error=assertThrows(IllegalStateException.class,()->service.collisions(root(),emptyBackground())).getMessage();
		assertTrue(error.contains(service.created+" local:42"),error);
		assertTrue(service.sent.stream().allMatch(p->p instanceof RequestMultipleObjects||p instanceof ObjectSelect||p instanceof ObjectDeselect));
	}
	@Test void emptyNameDoesNotGloballyMatchUnrelatedUnlinkedBlankPrim() {
		var service=fixture(); var old=spec("");
		service.send(service.client.region,PrimPackets.rez(new PrimPackets.Identity(HudReadTest.WEARER,HudReadTest.ROOT),
			new Layout.Vec(20,30,40),old.rotation(),old.scale(),null));
		service.name=""; service.description="unrelated";
		service.send(service.client.region,PrimPackets.select(new PrimPackets.Identity(HudReadTest.WEARER,HudReadTest.ROOT),42,true));
		service.sent.clear(); service.collisions(root(),emptyBackground()); assertTrue(service.sent.isEmpty());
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
