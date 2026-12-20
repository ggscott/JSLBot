package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import org.junit.jupiter.api.Test;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PacketInventoryTest {
	static PrimPackets.Identity identity() { return new PrimPackets.Identity(LayoutTest.ROOT,LayoutTest.CHILD); }
	@Test void singleDerezPacketIsZeroIndexedOnTheWireForEverySupportedDestination() {
		for(int destination:new int[]{1,4,6,9}) {
			var packet=PrimPackets.derez(identity(),42,destination,LayoutTest.CHILD);
			var wire=ByteBuffer.allocate(packet.size()); packet.writeBytes(wire); wire.flip();
			var decoded=new DeRezObject(); decoded.readBytes(wire);
			assertEquals(1,decoded.bagentblock.vpacketcount.value); assertEquals(0,decoded.bagentblock.vpacketnumber.value);
			assertEquals(destination,decoded.bagentblock.vdestination.value); assertEquals(packet.bagentblock.vtransactionid,decoded.bagentblock.vtransactionid);
			assertEquals(new LLUUID(LayoutTest.CHILD),decoded.bagentblock.vdestinationid); assertEquals(42,decoded.bobjectdata.get(0).vobjectlocalid.value);
		}
	}
	@Test void nextOwnerAndTakeCopyWirePacketsOnlyUseRequestedFieldsAndPreserveTheTransaction() {
		var packet=PrimPackets.nextOwner(identity(),List.of(42,43),0xe000);
		var wire=ByteBuffer.allocate(packet.size()); packet.writeBytes(wire); wire.flip();
		var decoded=new ObjectPermissions(); decoded.readBytes(wire);
		assertEquals(0,decoded.bheaderdata.voverride.value); assertEquals(2,decoded.bobjectdata.size());
		for(var data:decoded.bobjectdata) { assertEquals(0x10,data.vfield.value); assertEquals(1,data.vset.value); assertEquals(0xe000,data.vmask.value); }
		assertThrows(IllegalArgumentException.class,()->PrimPackets.nextOwner(identity(),List.of(42),0x80000));
		var copy=PrimPackets.derez(identity(),42,1,LayoutTest.CHILD);
		wire=ByteBuffer.allocate(copy.size()); copy.writeBytes(wire); wire.flip();
		var observed=new DeRezObject(); observed.readBytes(wire);
		assertEquals(1,observed.bagentblock.vdestination.value); assertEquals(copy.bagentblock.vtransactionid,observed.bagentblock.vtransactionid);
		assertEquals(new LLUUID(LayoutTest.CHILD),observed.bagentblock.vdestinationid);
	}
	@Test void stoppedCompiledItemRenameUsesExactInventoryIdentityWithoutAssetTransactionOrStartField() {
		var item=new TaskInventory.Item(LayoutTest.CHILD,LayoutTest.ROOT,LayoutTest.ROOT,LayoutTest.ROOT,
			LayoutTest.ROOT,LayoutTest.CHILD,0xe000,0xe000,0,0,0x80000,false,10,10,0,0,0,"HUD","saved state",123);
		UpdateTaskInventory packet=PrimPackets.taskMetadata(identity(),42,item);
		ByteBuffer wire=ByteBuffer.allocate(packet.size()); packet.writeBytes(wire); wire.flip();
		var decoded=new UpdateTaskInventory(); decoded.readBytes(wire);
		assertEquals(42,decoded.bupdatedata.vlocalid.value); assertEquals(0,decoded.bupdatedata.vkey.value);
		assertEquals(new LLUUID(item.id()),decoded.binventorydata.vitemid);
		assertEquals(new LLUUID(),decoded.binventorydata.vtransactionid);
		assertEquals("HUD",PrimTracking.string(decoded.binventorydata.vname.value));
		assertEquals(PrimPackets.crc(item),decoded.binventorydata.vcrc.value);
		assertEquals(item.nextOwnerMask(),decoded.binventorydata.vnextownermask.value);
	}
	static PrimTracking.State surface(int id,String uuid,int parent,Layout.Vec position,Layout.Rotation rotation) {
		return new PrimTracking.State(uuid,id,parent,9,0,0,position,rotation,new Layout.Vec(4,4,.2),
			PrimPackets.boxShape(),"",new Layout.Text("",new Layout.Vec(1,1,1),0),"",0);
	}
	@Test void surfaceRayUsesRotatedParentWorldCoordinatesAndRealTopContact() {
		double half=Math.sqrt(.5);
		var parent=surface(88,LayoutTest.ROOT,0,new Layout.Vec(128,139,900),new Layout.Rotation(0,0,half,half));
		var child=surface(89,LayoutTest.CHILD,88,new Layout.Vec(0,-2,0),new Layout.Rotation(0,0,0,1));
		var ray=InventoryRez.surfaceRay(new Layout.Vec(128,139,901),null,List.of(child,parent),true);
		assertEquals(LayoutTest.CHILD,ray.target()); assertEquals(130,ray.contact().x(),1e-9);
		assertEquals(139,ray.contact().y(),1e-9); assertEquals(900.1,ray.contact().z(),1e-9);
		assertEquals(901.1,ray.start().z(),1e-9); assertEquals(899.1,ray.end().z(),1e-9);
	}
	@Test void surfaceRayRejectsOffPlaneEdgeFarTiltedAndUnknownSurfaces() {
		var avatar=new Layout.Vec(128,139,901);
		var box=surface(88,LayoutTest.ROOT,0,new Layout.Vec(130,139,900),new Layout.Rotation(0,0,0,1));
		assertThrows(IllegalArgumentException.class,()->InventoryRez.surfaceRay(avatar,null,List.of(box),false));
		assertThrows(IllegalArgumentException.class,()->InventoryRez.surfaceRay(avatar,new Layout.Vec(130,139,900.102),List.of(box),true));
		assertThrows(IllegalArgumentException.class,()->InventoryRez.surfaceRay(avatar,new Layout.Vec(131.96,139,900.1),List.of(box),true));
		assertEquals(131.94,InventoryRez.surfaceRay(avatar,new Layout.Vec(131.94,139,900.1),List.of(box),true).contact().x());
		assertThrows(IllegalArgumentException.class,()->InventoryRez.surfaceRay(new Layout.Vec(120,139,901),new Layout.Vec(130,139,900.1),List.of(box),true));
		var tilted=surface(88,LayoutTest.ROOT,0,box.position(),new Layout.Rotation(0,.1,0,Math.sqrt(.99)));
		assertThrows(IllegalArgumentException.class,()->InventoryRez.surfaceRay(avatar,null,List.of(tilted),true));
		var attached=surface(88,LayoutTest.ROOT,7,box.position(),box.rotation());
		assertThrows(IllegalStateException.class,()->InventoryRez.surfaceRay(avatar,null,List.of(attached),true));
	}
	@Test void inventoryRezCopiesExactItemPermissionsAndCrcWithoutRemovingOrAttaching() {
		var item=new TaskInventory.Item(LayoutTest.CHILD,LayoutTest.ROOT,"00000000-0000-0000-0000-000000000000",
			LayoutTest.ROOT,LayoutTest.ROOT,LayoutTest.CHILD,0x7fffffff,0xe000,7,8,0x8000,false,6,6,256,0,0,"HUD","copy",123);
		var ray=InventoryRez.ray(new Layout.Vec(128,139,901),new Layout.Vec(130,139,900));
		RezObject packet=InventoryRez.packet(identity(),item,LayoutTest.CHILD,ray);
		ByteBuffer wire=ByteBuffer.allocate(packet.size()); packet.writeBytes(wire); wire.flip();
		RezObject decoded=new RezObject(); decoded.readBytes(wire);
		assertEquals(LayoutTest.CHILD.toUpperCase(Locale.ROOT),decoded.binventorydata.vitemid.toUUIDString());
		assertEquals(PrimPackets.crc(item),decoded.binventorydata.vcrc.value);
		assertEquals(0,decoded.brezdata.vremoveitem.value); assertEquals(1,decoded.brezdata.vrezselected.value);
		assertEquals(0,decoded.brezdata.vbypassraycast.value); assertEquals(0,decoded.brezdata.vrayendisintersection.value);
		assertEquals(new LLUUID(),decoded.brezdata.vfromtaskid); assertEquals(new LLUUID(),decoded.brezdata.vraytargetid);
		assertEquals(new LLUUID(),decoded.binventorydata.vtransactionid);
		assertEquals(256,decoded.brezdata.vitemflags.value); assertEquals(7,decoded.brezdata.vgroupmask.value);
		assertEquals(8,decoded.brezdata.veveryonemask.value); assertEquals(0x8000,decoded.brezdata.vnextownermask.value);
		assertEquals(903,decoded.brezdata.vraystart.z); assertEquals(900,decoded.brezdata.vrayend.z);
	}
	@Test void childTransformsUseUnlinkedMultipleUpdateAndCanonicalQuaternion() {
		Layout.Edit edit=new Layout.Edit("update",2,LayoutTest.CHILD,null,null,new Layout.Vec(1,2,3),
		                 new Layout.Rotation(0,0,-.6,-.8),new Layout.Vec(1,1,1),null,null,null);
		List<net.coagulate.JSLBot.Packets.Message> packets=PrimPackets.edit(identity(),42,edit,null,6);
		MultipleObjectUpdate packet=(MultipleObjectUpdate)packets.get(0);
		assertEquals(7,packet.bobjectdata.get(0).vtype.value);
		ByteBuffer raw=ByteBuffer.wrap(packet.bobjectdata.get(0).vdata.value).order(ByteOrder.LITTLE_ENDIAN);
		assertEquals(1,raw.getFloat()); assertEquals(2,raw.getFloat()); assertEquals(3,raw.getFloat());
		raw.position(20); assertEquals(.6,raw.getFloat(),1e-6);
		ByteBuffer wire=ByteBuffer.allocate(packet.size()); packet.writeBytes(wire);
		assertEquals(packet.size(),wire.position());
	}
	@Test void shapeRezTopologyDerezAndUtf8AreCompletePackets() {
		ObjectAdd rez=PrimPackets.rez(identity(),new Layout.Vec(5,6,7),new Layout.Rotation(0,0,0,1),
		              new Layout.Vec(1,1,1),null);
		assertEquals(9,rez.bobjectdata.vpcode.value); assertEquals(100,rez.bobjectdata.vpathscalex.value);
		ByteBuffer bytes=ByteBuffer.allocate(rez.size()); rez.writeBytes(bytes);
		ObjectLink link=(ObjectLink)PrimPackets.topology(identity(),List.of(42,43),true);
		assertEquals(42,link.bobjectdata.get(0).vobjectlocalid.value);
		DeRezObject delete=PrimPackets.derez(identity(),42,6,LayoutTest.ROOT);
		assertEquals(6,delete.bagentblock.vdestination.value); assertEquals(1,delete.bagentblock.vpacketcount.value);
		assertEquals("café",PrimTracking.string(PrimPackets.text("café").value));
		assertThrows(IllegalArgumentException.class,()->PrimPackets.text("x".repeat(255)));
	}
	@Test void rezPacketPreservesRequestedRayCoordinatesWithoutClaimingObservedCenter() {
		ObjectAdd packet=PrimPackets.rez(identity(),new Layout.Vec(130,139,902),new Layout.Rotation(0,0,0,1),
			new Layout.Vec(.25,.25,.25),null);
		ByteBuffer bytes=ByteBuffer.allocate(packet.size()); packet.writeBytes(bytes); bytes.flip();
		ObjectAdd decoded=new ObjectAdd(); decoded.readBytes(bytes);
		assertEquals(1,decoded.bobjectdata.vbypassraycast.value);
		assertEquals(0,decoded.bobjectdata.vrayendisintersection.value);
		assertEquals(130,decoded.bobjectdata.vrayend.x); assertEquals(139,decoded.bobjectdata.vrayend.y);
		assertEquals(902,decoded.bobjectdata.vrayend.z); assertEquals(.25,decoded.bobjectdata.vscale.z);
	}
	@Test void emptyAndEquipmentCommandNamesRoundTripAsExplicitObjectNameWrites() {
		for (String name:List.of("","Equipment.menu Weapon","Equipment.menu Armor","Equipment.menu Accessory")) {
			var edit=new Layout.Edit("update",1,LayoutTest.ROOT,name,null,null,null,null,null,null,null);
			var packets=PrimPackets.edit(identity(),42,edit,null,6);
			assertEquals(1,packets.size()); var packet=assertInstanceOf(ObjectName.class,packets.get(0));
			ByteBuffer wire=ByteBuffer.allocate(packet.size()); packet.writeBytes(wire); wire.flip();
			var decoded=new ObjectName(); decoded.readBytes(wire);
			assertEquals(42,decoded.bobjectdata.get(0).vlocalid.value);
			assertEquals(name,PrimTracking.string(decoded.bobjectdata.get(0).vname.value));
			assertEquals(0,decoded.bobjectdata.get(0).vname.value[name.length()]);
		}
	}
	@Test void negativeChannelRequestsPreserveUtf8WithinVariableOneLimit() {
		String text="é".repeat(127);
		ScriptDialogReply packet=PrimPackets.helperRequest(identity(),text);
		ByteBuffer bytes=ByteBuffer.allocate(packet.size()); packet.writeBytes(bytes); bytes.flip();
		ScriptDialogReply decoded=new ScriptDialogReply(); decoded.readBytes(bytes);
		assertEquals(text,PrimTracking.string(decoded.bdata.vbuttonlabel.value));
		assertEquals(255,decoded.bdata.vbuttonlabel.value.length);
		assertThrows(IllegalArgumentException.class,()->PrimPackets.helperRequest(identity(),"é".repeat(128)));
	}
	@Test void xferRequiresExactLengthAndAcceptsOutOfOrderDuplicates() {
		TaskInventory.Transfer t=new TaskInventory.Transfer();
		t.accept(0x80000001,new byte[]{3,4});
		t.accept(0x80000001,new byte[]{3,4});
		t.accept(0,ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN).putInt(4).put(new byte[]{1,2}).array());
		assertArrayEquals(new byte[]{1,2,3,4},t.await(1));
		TaskInventory.Transfer bad=new TaskInventory.Transfer();
		bad.accept(0x80000000,ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN).putInt(2).put((byte)1).array());
		assertThrows(IllegalStateException.class,()->bad.await(1));
	}
	private static String inventoryText() {
		return "inv_item 0\n{\nitem_id "+LayoutTest.CHILD+"\nparent_id "+LayoutTest.ROOT+
		            "\npermissions 0\n{\ncreator_id "+LayoutTest.ROOT+"\nowner_id "+LayoutTest.ROOT+
		            "\ngroup_id "+LayoutTest.ROOT+"\nbase_mask 0000ffff\nowner_mask 0000c000\n"+
		            "group_mask 00000000\neveryone_mask 00000000\nnext_owner_mask 00004000\n}\n"+
		            "asset_id "+LayoutTest.ROOT+"\ntype lsltext\ninv_type lsl\nflags 00000000\n"+
		            "sale_info 0\n{\nsale_type not\nsale_price 0\n}\nname helper|\ndesc read only|\ncreation_date 1\n}\n";
	}
	@Test void taskTypesUseIndependentViewerDictionaries() {
		record Pair(String asset,String inventory,int type,int invType) {}
		for (var pair:List.of(new Pair("animatn","animation",20,19),new Pair("gesture","gesture",21,20),
				new Pair("settings","settings",56,25),new Pair("material","material",57,26),
				new Pair("gltf","gltf",58,27),new Pair("glbin","glbin",59,28),new Pair("script","script",4,10))) {
			String text=inventoryText().replace("type lsltext\ninv_type lsl","type "+pair.asset()+"\ninv_type "+pair.inventory());
			var item=TaskInventory.parse(text).get(0);
			assertEquals(pair.type(),item.type()); assertEquals(pair.invType(),item.inventoryType());
			assertFalse(item.script());
		}
		assertThrows(IllegalArgumentException.class,()->TaskInventory.parse(inventoryText().replace("inv_type lsl","inv_type animatn")));
	}
	@Test void inventoryRetainsNestedPermissionsAndRejectsIncompleteItems() {
		String text=inventoryText();
		var item=TaskInventory.parse(text).get(0);
		assertTrue(item.script()); assertEquals("read only",item.description()); assertEquals(0xc000,item.ownerMask());
		RezScript packet=(RezScript)PrimPackets.taskAdd(identity(),42,item,false);
		assertEquals(0,packet.bupdateblock.venabled.value); assertEquals(item.ownerMask(),packet.binventoryblock.vownermask.value);
		ByteBuffer raw=ByteBuffer.allocate(packet.size()); packet.writeBytes(raw);
		assertEquals(packet.size(),raw.position());
		assertThrows(IllegalArgumentException.class,()->TaskInventory.parse(text.substring(0,text.length()-2)));
		for (String field:List.of("base_mask","owner_mask","group_mask","everyone_mask","next_owner_mask",
			"owner_id","group_id","sale_type","sale_price")) {
			String missing=text.replaceAll("(?m)^"+field+" [^\\n]*\\n","");
			assertThrows(IllegalArgumentException.class,()->TaskInventory.parse(missing),field+" must not default to private");
		}
		assertFalse(TaskInventory.parse(text).get(0).groupOwned(),"Legacy export omits false group ownership");
		assertThrows(IllegalArgumentException.class,()->TaskInventory.parse(text.replace("group_id ","group_owned unknown\ngroup_id ")));
		assertThrows(IllegalArgumentException.class,()->TaskInventory.parse(text.replace("group_mask 00000000","group_mask unknown")));
		assertThrows(IllegalArgumentException.class,()->TaskInventory.parse(text.replace("group_id ","group_owned\ngroup_id ")));
		assertThrows(IllegalArgumentException.class,()->TaskInventory.parse(text.replace("group_mask 00000000","group_mask 00008000\ngroup_mask 00000000")));
		assertThrows(IllegalArgumentException.class,()->TaskInventory.parse(text.replace("group_id ","group_owned 1\ngroup_owned 0\ngroup_id ")));
	}
}
