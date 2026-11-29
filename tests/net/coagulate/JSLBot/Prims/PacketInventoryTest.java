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
	@Test void rezCoordinatesAreDirectCentersNotSurfaceIntersections() {
		ObjectAdd packet=PrimPackets.rez(identity(),new Layout.Vec(130,139,902),new Layout.Rotation(0,0,0,1),
			new Layout.Vec(.25,.25,.25),null);
		ByteBuffer bytes=ByteBuffer.allocate(packet.size()); packet.writeBytes(bytes); bytes.flip();
		ObjectAdd decoded=new ObjectAdd(); decoded.readBytes(bytes);
		assertEquals(1,decoded.bobjectdata.vbypassraycast.value);
		assertEquals(0,decoded.bobjectdata.vrayendisintersection.value);
		assertEquals(130,decoded.bobjectdata.vrayend.x); assertEquals(139,decoded.bobjectdata.vrayend.y);
		assertEquals(902,decoded.bobjectdata.vrayend.z); assertEquals(.25,decoded.bobjectdata.vscale.z);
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
	@Test void inventoryRetainsNestedPermissionsAndRejectsIncompleteItems() {
		String text="inv_item 0\n{\nitem_id "+LayoutTest.CHILD+"\nparent_id "+LayoutTest.ROOT+
		            "\npermissions 0\n{\ncreator_id "+LayoutTest.ROOT+"\nowner_id "+LayoutTest.ROOT+
		            "\ngroup_id "+LayoutTest.ROOT+"\nbase_mask 0000ffff\nowner_mask 0000c000\n"+
		            "group_mask 00000000\neveryone_mask 00000000\nnext_owner_mask 00004000\n}\n"+
		            "asset_id "+LayoutTest.ROOT+"\ntype lsltext\ninv_type lsl\nflags 00000000\n"+
		            "sale_info 0\n{\nsale_type not\nsale_price 0\n}\nname helper|\ndesc read only|\ncreation_date 1\n}\n";
		var item=TaskInventory.parse(text).get(0);
		assertTrue(item.script()); assertEquals("read only",item.description()); assertEquals(0xc000,item.ownerMask());
		RezScript packet=(RezScript)PrimPackets.taskAdd(identity(),42,item,false);
		assertEquals(0,packet.bupdateblock.venabled.value); assertEquals(item.ownerMask(),packet.binventoryblock.vownermask.value);
		ByteBuffer raw=ByteBuffer.allocate(packet.size()); packet.writeBytes(raw);
		assertEquals(packet.size(),raw.position());
		assertThrows(IllegalArgumentException.class,()->TaskInventory.parse(text.substring(0,text.length()-2)));
	}
}
