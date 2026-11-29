package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.Packets.Types.LLUUID;
import java.nio.*;
import java.io.ByteArrayOutputStream;
import java.util.*;

/** Legacy texture entries contain independent default/exception streams for each face property. */
public final class TextureEntry {
	private static final int[] WIDTH={16,4,4,4,2,2,2,1,1,1};
	private final List<Field> fields=new ArrayList<>();
	private final byte[] suffix;
	private static final class Field {
		byte[] defaultValue;
		final Map<Integer,byte[]> faces=new TreeMap<>();
		byte[] get(int face) { return faces.getOrDefault(face,defaultValue).clone(); }
	}
	public TextureEntry(byte[] data) {
		try {
			ByteBuffer b=ByteBuffer.wrap(data);
			for (int width: WIDTH) {
				Field f=new Field(); f.defaultValue=new byte[width]; b.get(f.defaultValue);
				long mask;
				while ((mask=mask(b))!=0) {
					byte[] v=new byte[width]; b.get(v);
					for (int face=0;face<32;face++) { if ((mask&(1L<<face))!=0) { f.faces.put(face,v.clone()); } }
				}
				fields.add(f);
			}
			suffix=new byte[b.remaining()]; b.get(suffix);
		} catch (BufferUnderflowException e) { throw new IllegalArgumentException("Truncated texture entry",e); }
	}
	public List<Layout.Face> faces(int count) {
		if (count<1||count>32) { throw new IllegalArgumentException("Face count required"); }
		List<Layout.Face> result=new ArrayList<>();
		for (int face=0;face<count;face++) {
			byte[] c=get(1,face);
			result.add(new Layout.Face(face,new LLUUID(ByteBuffer.wrap(get(0,face))).toUUIDString(),
			           new Layout.Vec((255-(c[0]&255))/255.0,(255-(c[1]&255))/255.0,(255-(c[2]&255))/255.0),
			           (255-(c[3]&255))/255.0,(get(9,face)[0]&255)/255.0,(get(7,face)[0]&0x20)!=0,
			           real(2,face),real(3,face),shortValue(4,face)/32767.0,shortValue(5,face)/32767.0,
			           shortValue(6,face)/32768.0*(Math.PI*2)));
		}
		return List.copyOf(result);
	}
	public void patch(Layout.Face edit,int count) {
		int face=edit.face(); if (face>=count) { throw new IllegalArgumentException("Face outside measured prim"); }
		if (edit.texture()!=null) {
			ByteBuffer b=ByteBuffer.allocate(16); new LLUUID(edit.texture()).write(b); put(0,face,b.array());
		}
		if (edit.colour()!=null||edit.alpha()!=null) {
			byte[] c=get(1,face);
			if (edit.colour()!=null) {
				c[0]=inverted(edit.colour().x()); c[1]=inverted(edit.colour().y()); c[2]=inverted(edit.colour().z());
			}
			if (edit.alpha()!=null) { c[3]=inverted(edit.alpha()); }
			put(1,face,c);
		}
		if (edit.repeatU()!=null) { put(2,face,floatBytes(edit.repeatU())); }
		if (edit.repeatV()!=null) { put(3,face,floatBytes(edit.repeatV())); }
		if (edit.offsetU()!=null) { put(4,face,offset(edit.offsetU())); }
		if (edit.offsetV()!=null) { put(5,face,offset(edit.offsetV())); }
		if (edit.rotation()!=null) {
			double r=Math.IEEEremainder(edit.rotation(),Math.PI*2)/(Math.PI*2);
			put(6,face,shortBytes((short)Math.round(r*32768)));
		}
		if (edit.fullbright()!=null) {
			byte[] v=get(7,face); v[0]=(byte)((v[0]&~0x20)|(edit.fullbright()?0x20:0)); put(7,face,v);
		}
		if (edit.glow()!=null) { put(9,face,new byte[]{(byte)Math.round(edit.glow()*255)}); }
	}
	public byte[] bytes() {
		ByteArrayOutputStream out=new ByteArrayOutputStream();
		for (Field f: fields) {
			out.writeBytes(f.defaultValue);
			for (var entry: f.faces.entrySet()) {
				if (Arrays.equals(entry.getValue(),f.defaultValue)) { continue; }
				writeMask(out,1L<<entry.getKey()); out.writeBytes(entry.getValue());
			}
			out.write(0);
		}
		out.writeBytes(suffix); return out.toByteArray();
	}
	private byte[] get(int field,int face) { return fields.get(field).get(face); }
	private void put(int field,int face,byte[] bytes) { fields.get(field).faces.put(face,bytes); }
	private double real(int field,int face) { return ByteBuffer.wrap(get(field,face)).order(ByteOrder.LITTLE_ENDIAN).getFloat(); }
	private short shortValue(int field,int face) { return ByteBuffer.wrap(get(field,face)).order(ByteOrder.LITTLE_ENDIAN).getShort(); }
	private static byte inverted(double v) { return (byte)(255-Math.round(v*255)); }
	private static byte[] floatBytes(double value) {
		if (!Float.isFinite((float)value)) { throw new IllegalArgumentException("UV float overflow"); }
		return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat((float)value).array();
	}
	private static byte[] shortBytes(short value) { return ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value).array(); }
	private static byte[] offset(double value) {
		if (value< -1||value>1) { throw new IllegalArgumentException("UV offset must be -1..1"); }
		return shortBytes((short)Math.round(value*32767));
	}
	private static long mask(ByteBuffer b) {
		long result=0; int count=0,v;
		do {
			v=b.get()&255; result=(result<<7)|(v&127);
			if (++count>5||result>0xffffffffL) { throw new IllegalArgumentException("Invalid face mask"); }
		} while ((v&128)!=0);
		return result;
	}
	private static void writeMask(ByteArrayOutputStream out,long value) {
		int shift=0; while ((value>>(shift+7))!=0) { shift+=7; }
		for (;shift>=0;shift-=7) { out.write((int)((value>>shift)&127)|(shift>0?128:0)); }
	}
}
