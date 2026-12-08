package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class InventoryRezTest {
	static class Service extends InventoryHandoffTest.Service {
		final Map<Integer,ObjectUpdate_bObjectData> geometry=new HashMap<>();
		final Set<Integer> readOnlyAttachments=new HashSet<>();
		boolean rezReply=true,ambiguous,foreign,lateWear,missingGroup;
		Service(InventoryHandoffTest.Bot bot,Configuration config) { super(bot,config); }
		void update(int local,String uuid,int parent,int pcode,Layout.Vec position,Layout.Rotation rotation) {
			var data=new ObjectUpdate_bObjectData();
			data.vid=new U32(local); data.vfullid=new LLUUID(uuid); data.vparentid=new U32(parent);
			data.vpcode=new U8(pcode); data.vupdateflags=new U32(pcode==9&&parent==0?2:0);
			data.vscale=new LLVector3(.01f,.7f,.3f);
			ByteBuffer bytes=ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN);
			bytes.putFloat((float)position.x()).putFloat((float)position.y()).putFloat((float)position.z());
			bytes.position(36); bytes.putFloat((float)rotation.x()).putFloat((float)rotation.y()).putFloat((float)rotation.z());
			data.vobjectdata.value=bytes.array(); geometry.put(local,data);
			deliver(data);
		}
		void deliver(ObjectUpdate_bObjectData data) {
			client.region.getObject(data.vid.value).requested=true;
			var update=new ObjectUpdate(); update.bobjectdata=List.of(data);
			objects().objectUpdateUDPImmediate(new UDPEvent(client,client.region,update,"ObjectUpdate"));
		}
		void platform(int local,String uuid,int parent,Layout.Vec position,Layout.Rotation rotation) {
			update(local,uuid,parent,9,position,rotation);
			var data=geometry.get(local); data.vscale=new LLVector3(4,4,.2f);
			PrimPackets.shape(data,PrimPackets.boxShape()); data.vextraparams.value=new byte[]{0};
			deliver(data);
		}
		@Override protected void send(Regional region,Message message) {
			sent.add(message);
			if (message instanceof RequestMultipleObjects request) {
				for (var data:request.bobjectdata) {
					if (geometry.containsKey(data.vid.value)) { deliver(geometry.get(data.vid.value)); }
					else {
						ObjectData object=region.getObject(data.vid.value);
						int state=object.primState.attachmentState();
						root(object.fullid.toUUIDString(),object.id.value,((state&0xf0)>>4)|((state&15)<<4),
							HudReadTest.WEARER,object.attachmentItemId);
					}
				}
			}
			if (message instanceof ObjectSelect select) {
				for (var data:select.bobjectdata) {
					var properties=new ObjectProperties_bObjectData();
					properties.vobjectid=region.getObject(data.vobjectlocalid.value).fullid;
					properties.vownerid=new LLUUID(foreign?HudReadTest.OWNER:HudReadTest.WEARER);
					properties.vownermask=new U32(readOnlyAttachments.contains(data.vobjectlocalid.value)?0x8a000:0xe000);
					properties.vname=new Variable1(client.inventory.object.name());
					var reply=new ObjectProperties(); reply.bobjectdata=List.of(properties);
					objects().objectPropertiesUDPImmediate(new UDPEvent(client,region,reply,"ObjectProperties"));
				}
			}
			if (message instanceof AgentDataUpdateRequest&&!missingGroup) {
				var reply=new AgentDataUpdate(); reply.bagentdata.vagentid=client.getUUID();
				agentDataUpdateUDPImmediate(new UDPEvent(client,region,reply,"AgentDataUpdate"));
				if (lateWear) { root(InventoryHandoffTest.OFFER,42,38,HudReadTest.WEARER,InventoryHandoffTest.ITEM); }
			}
			if (message instanceof RezObject&&rezReply) {
				update(88,InventoryHandoffTest.COPY,0,9,new Layout.Vec(130,139,901.25),new Layout.Rotation(0,0,0,1));
				update(89,InventoryHandoffTest.OFFER,88,9,new Layout.Vec(0,.5,0),new Layout.Rotation(0,0,0,1));
				if (ambiguous) { update(90,HudReadTest.ROOT,0,9,new Layout.Vec(131,139,901),new Layout.Rotation(0,0,0,1)); }
			}
		}
		long rezCount() { return sent.stream().filter(p->p instanceof RezObject).count(); }
	}
	record Fixture(InventoryHandoffTest.Bot bot,Service service) {}
	static Fixture fixture() throws Exception {
		LLCATruster.doNotUse(); Configuration config=HudReadTest.config(); config.put("handoffTimeoutMillis","1200");
		InventoryHandoffTest.Bot bot=new InventoryHandoffTest.Bot(config);
		var prepare=Brain.class.getDeclaredMethod("prepare"); prepare.setAccessible(true); prepare.invoke(bot.brain());
		Service service=new Service(bot,config);
		service.update(7,HudReadTest.WEARER,0,47,new Layout.Vec(128,139,901),new Layout.Rotation(0,0,0,1));
		service.sent.clear(); return new Fixture(bot,service);
	}
	@Test void previewAndMissingConfirmationNeverRezAndCommandIsRegistered() throws Exception {
		var f=fixture();
		assertTrue(f.bot.brain().getCommands().contains("inventoryrezcommand"));
		assertTrue(f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,false,false).startsWith("Preview"));
		assertEquals(0,f.service.rezCount());
		assertThrows(IllegalArgumentException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,false));
		assertEquals(0,f.service.rezCount());
		assertThrows(IllegalArgumentException.class,()->f.service.inventoryRezCommand(null,InventoryHandoffTest.ITEM,null,null,null,null,null,"true","true"));
		assertThrows(IllegalArgumentException.class,()->f.service.inventoryRezCommand(null,InventoryHandoffTest.ITEM,"2",null,"130",null,null,null,null));
	}
	@Test void freshInventoryPermissionsAndWornOrLateWornSourcesAreRejected() throws Exception {
		var f=fixture();
		for (var item:List.of(InventoryHandoffTest.item(HudReadTest.OWNER,0xe000),
			InventoryHandoffTest.item(HudReadTest.WEARER,0x4000),InventoryHandoffTest.item(HudReadTest.WEARER,0x8000))) {
			f.bot.inventory.object=item;
			assertThrows(IllegalArgumentException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,true));
		}
		f.bot.inventory.object=InventoryHandoffTest.item(HudReadTest.WEARER,0xe000);
		f.service.root(InventoryHandoffTest.OFFER,42,38,HudReadTest.WEARER,InventoryHandoffTest.ITEM);
		assertTrue(assertThrows(IllegalArgumentException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,true)).getMessage().contains("currently worn"));
		f.bot.region.killObject(42); f.service.lateWear=true;
		assertThrows(IOException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,true));
		assertEquals(0,f.service.rezCount());
	}
	@Test void newStandaloneLinksetUsesFreshPropertiesDespiteZeroRawOwnerAndKeepsSource() throws Exception {
		var f=fixture();
		// Preserve another worn inventory-backed HUD, not the selected source.
		f.service.root(HudReadTest.ROOT,42,38,HudReadTest.WEARER,InventoryHandoffTest.OFFER);
		String result=f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,true);
		assertTrue(result.contains("NEW root "+InventoryHandoffTest.COPY));
		assertTrue(result.contains("local 88")); assertTrue(result.contains("links 2"));
		assertEquals(new LLUUID(),f.bot.region.getObject(88).updateOwner);
		assertEquals(HudReadTest.WEARER,f.bot.region.getObject(88).fullProperties.owner());
		assertTrue(f.bot.region.getObjects().contains(42));
		assertEquals(1,f.service.rezCount()); assertTrue(f.bot.inventory.queries>=3);
		assertFalse(f.service.sent.stream().anyMatch(m->m instanceof ObjectDetach||m instanceof RezScript||m instanceof DeRezObject));
	}
	@Test void rootItemSentinelAllowsPreviewAndRezWhileReadOnlyBodyAttachmentIsPreserved() throws Exception {
		var f=fixture();
		f.service.root(HudReadTest.ROOT,42,2,HudReadTest.WEARER,HudReadTest.ROOT.toLowerCase(Locale.ROOT));
		f.service.readOnlyAttachments.add(42);
		assertTrue(f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,false,false).startsWith("Preview"));
		assertEquals(0,f.service.rezCount());
		assertTrue(f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,true).contains("NEW root "+InventoryHandoffTest.COPY));
		ObjectData attachment=f.bot.region.getObject(42);
		assertEquals(new LLUUID(HudReadTest.ROOT),attachment.fullid);
		assertEquals(HudReadTest.ROOT.toLowerCase(Locale.ROOT),attachment.attachmentItemId);
		assertEquals(7,attachment.primState.parentId()); assertEquals(32,attachment.primState.attachmentState());
		assertEquals(0x8a000,attachment.fullProperties.ownerMask());
		assertEquals(1,f.service.rezCount());
		assertFalse(f.service.sent.stream().anyMatch(m->m instanceof ObjectDetach||m instanceof RezScript||m instanceof DeRezObject));
	}
	@Test void temporaryAttachmentDoesNotHideActualWornSourceEvenIfSourceEqualsRoot() throws Exception {
		for (boolean sentinel:List.of(false,true)) {
			var f=fixture();
			f.service.root(HudReadTest.ROOT,42,2,HudReadTest.WEARER,HudReadTest.ROOT);
			f.service.root(sentinel?InventoryHandoffTest.ITEM:InventoryHandoffTest.COPY,43,38,
				HudReadTest.WEARER,InventoryHandoffTest.ITEM.toLowerCase(Locale.ROOT));
			String failure=assertThrows(IllegalArgumentException.class,
				()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,true)).getMessage();
			assertTrue(failure.contains("currently worn")); assertEquals(0,f.service.rezCount());
			assertFalse(f.service.sent.stream().anyMatch(m->m instanceof ObjectDetach));
		}
	}
	@Test void missingOrZeroMappingIsNotClassifiedAsTemporary() throws Exception {
		for (String mapping:Arrays.asList(null,InventoryHandoffTest.HIDDEN_ASSET)) {
			var f=fixture();
			f.service.root(HudReadTest.ROOT,42,2,HudReadTest.WEARER,HudReadTest.ROOT);
			f.service.root(InventoryHandoffTest.COPY,43,4,HudReadTest.WEARER,mapping);
			String failure=assertThrows(IllegalStateException.class,
				()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,true)).getMessage();
			assertTrue(failure.contains("Attachment inventory mapping unavailable: "+InventoryHandoffTest.COPY));
			assertEquals(0,f.service.rezCount());
		}
	}
	@Test void temporaryMappingMustRemainKnownAndNotBecomeSourceBeforeSend() throws Exception {
		for (String mapping:Arrays.asList(null,InventoryHandoffTest.ITEM)) {
			var f=fixture();
			f.service.root(HudReadTest.ROOT,42,2,HudReadTest.WEARER,HudReadTest.ROOT);
			f.bot.inventory=new InventoryHandoffTest.FakeInventory(f.bot,HudReadTest.config()) {
				@Override public TaskInventory.Item refreshPrimItem(LLUUID id) throws IOException {
					TaskInventory.Item result=super.refreshPrimItem(id);
					if (queries==2) { f.service.root(HudReadTest.ROOT,42,2,HudReadTest.WEARER,mapping); }
					return result;
				}
			};
			String failure=assertThrows(IOException.class,
				()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,true)).getMessage();
			assertTrue(failure.contains(mapping==null?"mapping unavailable":"currently worn"));
			assertEquals(0,f.service.rezCount());
		}
	}
	@Test void timeoutsCountMismatchAmbiguityAndWrongOwnerRetainIdentitiesWithoutRetry() throws Exception {
		for (int mode=0;mode<4;mode++) {
			var f=fixture(); f.service.rezReply=mode!=0; f.service.ambiguous=mode==2; f.service.foreign=mode==3;
			int count=mode==1?3:2;
			String failure=assertThrows(IOException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,count,true,true)).getMessage();
			assertTrue(failure.contains(InventoryHandoffTest.ITEM)); assertTrue(failure.contains("do not retry blindly"));
			if (mode!=0) { assertTrue(failure.contains(InventoryHandoffTest.COPY)); }
			assertEquals(1,f.service.rezCount());
		}
	}
	@Test void seatedAvatarPlacementRefreshesAndRotatesSeatRelativeCoordinates() throws Exception {
		var f=fixture();
		double half=Math.sqrt(.5);
		f.service.update(8,InventoryHandoffTest.OFFER,0,9,new Layout.Vec(128,139,901),new Layout.Rotation(0,0,half,half));
		f.service.update(7,HudReadTest.WEARER,8,47,new Layout.Vec(1,0,0),new Layout.Rotation(0,0,0,1));
		String preview=f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,false,false);
		assertTrue(preview.contains("\"x\": 130.0")); assertTrue(preview.contains("\"y\": 140.0"));
		f.bot.region.killObject(8);
		assertThrows(IllegalStateException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,true));
		assertEquals(0,f.service.rezCount());
	}
	@Test void missingFreshGroupOrOutOfBoundsRayStopsBeforeRez() throws Exception {
		var f=fixture(); f.service.missingGroup=true;
		assertThrows(IllegalStateException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,true));
		assertThrows(IllegalArgumentException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,new Layout.Vec(255,139,900),2,true,true));
		assertEquals(0,f.service.rezCount());
	}
	@Test void finalInventoryReadCannotHideLinksetChangesOrAnotherNewRoot() throws Exception {
		for (boolean otherRoot:List.of(false,true)) {
			var f=fixture();
			f.bot.inventory=new InventoryHandoffTest.FakeInventory(f.bot,HudReadTest.config()) {
				@Override public TaskInventory.Item refreshPrimItem(LLUUID id) throws IOException {
					TaskInventory.Item result=super.refreshPrimItem(id);
					if (queries==3) {
						if (otherRoot) {
							f.service.update(90,HudReadTest.ROOT,0,9,new Layout.Vec(131,139,901),new Layout.Rotation(0,0,0,1));
						} else { f.bot.region.killObject(89); }
					}
					return result;
				}
			};
			String failure=assertThrows(IOException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,true,true)).getMessage();
			assertTrue(failure.contains(InventoryHandoffTest.COPY)); assertEquals(1,f.service.rezCount());
		}
	}
	@Test void surfacePreviewAndSingleRezTargetFreshExistingPlatformWithoutEditingIt() throws Exception {
		var f=fixture();
		f.service.platform(20,HudReadTest.ROOT,0,new Layout.Vec(130,139,900),new Layout.Rotation(0,0,0,1));
		var before=f.bot.region.getObject(20).primState;
		String preview=f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,HudReadTest.ROOT,false,false);
		assertTrue(preview.contains("verified box surface")); assertTrue(preview.contains("\"contact\""));
		assertEquals(0,f.service.rezCount());
		assertTrue(f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,HudReadTest.ROOT,true,true).contains("links 2"));
		var packet=(RezObject)f.service.sent.stream().filter(p->p instanceof RezObject).findFirst().orElseThrow();
		ByteBuffer wire=ByteBuffer.allocate(packet.size()); packet.writeBytes(wire); wire.flip();
		var decoded=new RezObject(); decoded.readBytes(wire);
		assertEquals(new LLUUID(HudReadTest.ROOT),decoded.brezdata.vraytargetid);
		assertEquals(901.1,decoded.brezdata.vraystart.z,.0001); assertEquals(899.1,decoded.brezdata.vrayend.z,.0001);
		assertEquals(0,decoded.brezdata.vbypassraycast.value); assertEquals(0,decoded.brezdata.vrayendisintersection.value);
		assertEquals(before.position(),f.bot.region.getObject(20).primState.position());
		assertEquals(before.scale(),f.bot.region.getObject(20).primState.scale()); assertEquals(1,f.service.rezCount());
		assertTrue(f.service.sent.stream().allMatch(m->m instanceof RequestMultipleObjects||m instanceof ObjectSelect||
			m instanceof ObjectDeselect||m instanceof AgentDataUpdateRequest||m instanceof RezObject));
	}
	@Test void surfaceRequiresKnownPlainGeometryAndStillRejectsWornSource() throws Exception {
		var f=fixture();
		assertThrows(IllegalArgumentException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,HudReadTest.ROOT,true,true));
		f.service.platform(20,HudReadTest.ROOT,0,new Layout.Vec(130,139,900),new Layout.Rotation(0,0,0,1));
		f.service.geometry.get(20).vextraparams.value=MigrationFingerprintTest.extra(0x20,1);
		assertThrows(IllegalArgumentException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,HudReadTest.ROOT,true,true));
		f.service.geometry.get(20).vextraparams.value=new byte[]{0};
		f.service.root(InventoryHandoffTest.COPY,42,38,HudReadTest.WEARER,InventoryHandoffTest.ITEM);
		assertTrue(assertThrows(IllegalArgumentException.class,
			()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,HudReadTest.ROOT,true,true)).getMessage().contains("currently worn"));
		assertEquals(0,f.service.rezCount());
	}
	@Test void changedSurfaceGeometryBeforeSendCannotUseStalePreview() throws Exception {
		for (boolean extra:List.of(false,true)) {
			var f=fixture();
			f.service.platform(20,HudReadTest.ROOT,0,new Layout.Vec(130,139,900),new Layout.Rotation(0,0,0,1));
			f.bot.inventory=new InventoryHandoffTest.FakeInventory(f.bot,HudReadTest.config()) {
				@Override public TaskInventory.Item refreshPrimItem(LLUUID id) throws IOException {
					TaskInventory.Item result=super.refreshPrimItem(id);
					if (queries==2) {
						if (extra) {
							f.service.geometry.get(20).vextraparams.value=MigrationFingerprintTest.extra(0x20,1);
							f.service.deliver(f.service.geometry.get(20));
						} else { f.service.platform(20,HudReadTest.ROOT,0,new Layout.Vec(130,139,900.1),new Layout.Rotation(0,0,0,1)); }
					}
					return result;
				}
			};
			assertThrows(IOException.class,()->f.service.rezInventory(InventoryHandoffTest.ITEM,null,2,HudReadTest.ROOT,true,true));
			assertEquals(0,f.service.rezCount());
		}
	}
}
