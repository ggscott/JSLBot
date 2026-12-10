package net.coagulate.JSLBot.Prims;

import org.junit.jupiter.api.Test;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import java.nio.*;
import java.io.ByteArrayOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class CodecTest {
	static byte[] texture() {
		ByteArrayOutputStream b=new ByteArrayOutputStream();
		int[] widths={16,4,4,4,2,2,2,1,1,1};
		for (int i=0;i<widths.length;i++) {
			byte[] value=new byte[widths[i]];
			if (i==2||i==3) { value=ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(1).array(); }
			b.writeBytes(value); b.write(0);
		}
		b.writeBytes(new byte[]{1,2,3}); return b.toByteArray();
	}
	@Test void texturePatchPreservesOtherFacesAndSuffix() {
		TextureEntry t=new TextureEntry(texture());
		var before=t.faces(6);
		t.patch(new Layout.Face(1,null,null,.5,.25,true,2.0,null,null,null,null),6);
		TextureEntry read=new TextureEntry(t.bytes());
		assertEquals(before.get(0),read.faces(6).get(0));
		assertTrue(read.faces(6).get(1).fullbright());
		assertEquals(.5,read.faces(6).get(1).alpha(),.005);
		assertEquals(2,read.faces(6).get(1).repeatU());
		byte[] encoded=t.bytes();
		assertArrayEquals(new byte[]{1,2,3},java.util.Arrays.copyOfRange(encoded,encoded.length-3,encoded.length));
		assertThrows(IllegalArgumentException.class,()->new TextureEntry(new byte[2]));
	}
	@Test void fullTransformRetainsPositionRotationAndShape() {
		ObjectUpdate_bObjectData p=new ObjectUpdate_bObjectData();
		p.vfullid=new LLUUID(LayoutTest.ROOT); p.vid=new U32(42); p.vpcode=new U8(9);
		ByteBuffer b=ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN);
		b.putFloat(1).putFloat(2).putFloat(3); b.position(36); b.putFloat(0).putFloat(0).putFloat(0);
		p.vobjectdata.value=b.array(); p.vscale=new LLVector3(1,1,1); p.vtextureentry=new Variable2(texture());
		p.vprofilehollow=new U16((short)256);
		p.vtext=new Variable1("status"); p.vtextcolor.values[0]=(byte)255;
		p.vtextcolor.values[2]=(byte)128; p.vtextcolor.values[3]=(byte)64;
		var state=PrimTracking.full(p);
		assertEquals(PrimTracking.RotationEncoding.FULL,state.rotationEncoding());
		assertEquals(new Layout.Vec(1,2,3),state.position());
		assertEquals(new Layout.Rotation(0,0,0,1),state.rotation());
		assertEquals(256,state.shape().get("vprofilehollow"));
		assertEquals("status",state.text().value()); assertEquals(191/255.0,state.text().alpha());
		p.vobjectdata.value=new byte[3];
		assertThrows(IllegalArgumentException.class,()->PrimTracking.full(p));
	}
	@Test void compressedTextColourAndExtrasDoNotShiftShapeOrTextures() {
		ByteBuffer b=ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
		new LLUUID(LayoutTest.ROOT).write(b);
		b.putInt(42).put((byte)9).put((byte)0x13).putInt(0).put((byte)0).put((byte)0);
		b.putFloat(1).putFloat(1).putFloat(1);
		b.putFloat(2).putFloat(3).putFloat(4);
		b.putFloat(0).putFloat(0).putFloat(0);
		b.putInt(0x20|4|0x200|0x10|0x100); new LLUUID().write(b); b.putInt(7);
		b.put(new byte[]{'h','i',0,(byte)255,0,(byte)128,(byte)64});
		b.put(new byte[]{'u',0});
		b.put((byte)1).putShort((short)0x10).putInt(3).put(new byte[]{1,2,3});
		b.put(new byte[25]).put(new byte[]{'n',0});
		b.put((byte)16).putShort((short)0).putShort((short)0).put(new byte[11]);
		b.put((byte)1).putShort((short)0).putShort((short)0).putShort((short)256);
		byte[] texture=texture(); b.putInt(texture.length).put(texture);
		ObjectUpdateCompressed_bObjectData packet=new ObjectUpdateCompressed_bObjectData();
		packet.vdata.value=java.util.Arrays.copyOf(b.array(),b.position());
		var state=PrimTracking.compressed(packet);
		assertEquals(PrimTracking.RotationEncoding.COMPRESSED,state.rotationEncoding());
		assertEquals(7,state.parentId()); assertEquals("hi",state.text().value());
		assertEquals(191/255.0,state.text().alpha()); assertEquals("u",state.mediaUrl());
		assertEquals(256,state.shape().get("vprofilehollow"));
		assertArrayEquals(texture,java.util.Base64.getDecoder().decode(state.textureEntry()));
	}
	@Test void tersePackedQuaternionPreservesFullState() {
		var old=new PrimTracking.State(LayoutTest.ROOT,42,7,9,0,4,new Layout.Vec(0,0,0),new Layout.Rotation(0,0,0,1),
			new Layout.Vec(1,1,1),java.util.Map.of("vpathcurve",16),
			java.util.Base64.getEncoder().encodeToString(texture()),new Layout.Text("label",new Layout.Vec(1,1,1),1),"",1);
		ByteBuffer b=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
		b.putInt(42).put((byte)0x13).put((byte)0).putFloat(3).putFloat(4).putFloat(5).put(new byte[12]);
		b.putShort((short)32768).putShort((short)32768).putShort((short)32768).putShort((short)65535).put(new byte[6]);
		var got=PrimTracking.terse(old,b.array(),new byte[0]);
		assertEquals(PrimTracking.RotationEncoding.TERSE,got.rotationEncoding());
		assertEquals(new Layout.Vec(3,4,5),got.position()); assertEquals(0x13,got.attachmentState());
		assertEquals(1,got.rotation().w(),.0001);
		assertEquals(old.shape(),got.shape()); assertEquals(old.text(),got.text()); assertEquals(old.textureEntry(),got.textureEntry());
		assertThrows(IllegalArgumentException.class,()->PrimTracking.terse(old,new byte[2],new byte[0]));
	}
}
