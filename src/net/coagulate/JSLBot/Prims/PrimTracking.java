package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;

import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class PrimTracking {
	private PrimTracking() {}
	public enum RotationEncoding { FULL, COMPRESSED, TERSE, UNKNOWN }
	public record State(String uuid,int localId,int parentId,int pcode,int attachmentState,int flags,
	                    Layout.Vec position,Layout.Rotation rotation,Layout.Vec scale,
	                    Map<String,Integer> shape,String textureEntry,Layout.Text text,String mediaUrl,
	                    long updatedAt,RotationEncoding rotationEncoding) {
		public State(String uuid,int localId,int parentId,int pcode,int attachmentState,int flags,
		             Layout.Vec position,Layout.Rotation rotation,Layout.Vec scale,Map<String,Integer> shape,
		             String textureEntry,Layout.Text text,String mediaUrl,long updatedAt) {
			this(uuid,localId,parentId,pcode,attachmentState,flags,position,rotation,scale,shape,textureEntry,text,mediaUrl,
				updatedAt,RotationEncoding.UNKNOWN);
		}
	}
	public static Layout.Vec worldPosition(State parent,Layout.Vec local) {
		Layout.Vec rotated=rotate(parent.rotation(),local);
		return new Layout.Vec(parent.position().x()+rotated.x(),parent.position().y()+rotated.y(),parent.position().z()+rotated.z());
	}
	public static Layout.Vec rotate(Layout.Rotation q,Layout.Vec local) {
		double tx=2*(q.y()*local.z()-q.z()*local.y()),ty=2*(q.z()*local.x()-q.x()*local.z()),tz=2*(q.x()*local.y()-q.y()*local.x());
		return new Layout.Vec(local.x()+q.w()*tx+q.y()*tz-q.z()*ty,
		                      local.y()+q.w()*ty+q.z()*tx-q.x()*tz,
		                      local.z()+q.w()*tz+q.x()*ty-q.y()*tx);
	}
	public static Layout.Rotation worldRotation(Layout.Rotation a,Layout.Rotation b) {
		return new Layout.Rotation(a.w()*b.x()+a.x()*b.w()+a.y()*b.z()-a.z()*b.y(),
		                           a.w()*b.y()-a.x()*b.z()+a.y()*b.w()+a.z()*b.x(),
		                           a.w()*b.z()+a.x()*b.y()-a.y()*b.x()+a.z()*b.w(),
		                           a.w()*b.w()-a.x()*b.x()-a.y()*b.y()-a.z()*b.z());
	}

	public static State full(ObjectUpdate_bObjectData data) {
		ByteBuffer b=ByteBuffer.wrap(data.vobjectdata.value).order(ByteOrder.LITTLE_ENDIAN);
		if (b.remaining()==76) { b.position(16); }
		else if (b.remaining()!=60) { throw new IllegalArgumentException("Unsupported full transform length "+b.remaining()); }
		Layout.Vec position=vec(b); b.position(b.position()+24);
		Layout.Rotation rotation=rotation(b);
		byte[] c=data.vtextcolor.values;
		return new State(data.vfullid.toUUIDString(),data.vid.value,data.vparentid.value,data.vpcode.value&255,
		                 data.vstate.value&255,data.vupdateflags.value,position,rotation,
		                 vector(data.vscale),shape(data),Base64.getEncoder().encodeToString(data.vtextureentry.value),
		                 new Layout.Text(string(data.vtext.value),new Layout.Vec((c[0]&255)/255.0,(c[1]&255)/255.0,
		                 (c[2]&255)/255.0),(255-(c[3]&255))/255.0),string(data.vmediaurl.value),System.currentTimeMillis(),
		                 RotationEncoding.FULL);
	}
	public record ExtraParams(String sha256,List<Integer> types) {
		public ExtraParams { types=List.copyOf(types); }
	}
	public static ExtraParams extraParams(byte[] raw) {
		ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
		ExtraParams result=b.hasRemaining()?readExtraParams(b):new ExtraParams(ScriptMigration.hash(raw),List.of());
		if (b.hasRemaining()) { throw new IllegalArgumentException("Trailing extra parameter bytes"); }
		return result;
	}
	private static ExtraParams readExtraParams(ByteBuffer b) {
		int start=b.position(),count=b.get()&255;
		List<Integer> types=new ArrayList<>();
		for (int i=0;i<count;i++) { types.add(b.getShort()&65535); skip(b,b.getInt()); }
		return new ExtraParams(ScriptMigration.hash(Arrays.copyOfRange(b.array(),start,b.position())),types);
	}
	public record Compressed(State state,String nameValues,boolean noExtraParams,ExtraParams extraParams,Sculpt sculpt) {
		public Compressed(State state,String nameValues) { this(state,nameValues,false,null,null); }
		public Compressed(State state,String nameValues,boolean noExtraParams) { this(state,nameValues,noExtraParams,null,null); }
		public Compressed(State state,String nameValues,boolean noExtraParams,ExtraParams extraParams) { this(state,nameValues,noExtraParams,extraParams,null); }
	}
	/**
	 * Mesh/sculpt identity from the sculpt (0x30, or its legacy mesh alias 0x60 that viewers treat identically), extended
	 * mesh (0x70) and flexible (0x10) extra parameters.
	 * {@code asset} is null for an ordinary parametric prim.
	 */
	public record Sculpt(String asset,int type,boolean animatedMesh,boolean flexible) {
		public boolean mesh() { return asset!=null&&(type&7)==5; }
		public boolean sculpted() { return asset!=null&&(type&7)!=5&&(type&7)!=0; }
	}
	public static Sculpt sculpt(byte[] raw) {
		ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
		if (!b.hasRemaining()) { return new Sculpt(null,0,false,false); }
		int count=b.get()&255; String asset=null; int type=0; boolean animated=false,flexible=false;
		for (int i=0;i<count;i++) {
			int id=b.getShort()&65535,length=b.getInt();
			if (length<0||length>b.remaining()) { throw new IllegalArgumentException("Invalid extra parameter length"); }
			int end=b.position()+length;
			if (id==0x10) { flexible=true; }
			else if ((id==0x30||id==0x60)&&length>=17) { asset=new LLUUID(b).toUUIDString(); type=b.get()&255; }
			else if (id==0x70&&length>=4) { animated=(b.getInt()&1)!=0; }
			b.position(end);
		}
		return new Sculpt(asset,type,animated,flexible);
	}
	public static State compressed(ObjectUpdateCompressed_bObjectData data) { return decodeCompressed(data).state(); }
	public static Compressed decodeCompressed(ObjectUpdateCompressed_bObjectData data) {
		ByteBuffer b=ByteBuffer.wrap(data.vdata.value).order(ByteOrder.LITTLE_ENDIAN);
		String uuid=new LLUUID(b).toUUIDString(); int id=b.getInt(),pcode=b.get()&255,state=b.get()&255;
		b.getInt(); b.get(); b.get();
		Layout.Vec scale=vec(b),position=vec(b); Layout.Rotation rotation=rotation(b);
		int flags=b.getInt(); new LLUUID(b);
		if ((flags&0x80)!=0) { skip(b,12); }
		int parent=(flags&0x20)!=0?b.getInt():0;
		if ((flags&2)!=0) { skip(b,1); }
		else if ((flags&1)!=0) { skip(b,b.get()&255); }
		Layout.Text text=new Layout.Text("",new Layout.Vec(1,1,1),1);
		if ((flags&4)!=0) {
			String value=zero(b);
			text=new Layout.Text(value,new Layout.Vec((b.get()&255)/255.0,(b.get()&255)/255.0,
			                     (b.get()&255)/255.0),(255-(b.get()&255))/255.0);
		}
		String media=(flags&0x200)!=0?zero(b):"";
		if ((flags&8)!=0) { skip(b,86); }
		int extraStart=b.position();
		ExtraParams extras=readExtraParams(b);
		Sculpt sculpt=sculpt(Arrays.copyOfRange(b.array(),extraStart,b.position()));
		if ((flags&0x10)!=0) { skip(b,25); }
		String nameValues=(flags&0x100)!=0?zero(b):null;
		Map<String,Integer> shape=new LinkedHashMap<>();
		shape.put("vpathcurve",b.get()&255);
		shape.put("vpathbegin",b.getShort()&65535); shape.put("vpathend",b.getShort()&65535);
		for (String key: List.of("vpathscalex","vpathscaley","vpathshearx","vpathsheary","vpathtwist",
		     "vpathtwistbegin","vpathradiusoffset","vpathtaperx","vpathtapery","vpathrevolutions","vpathskew")) {
			shape.put(key,b.get()&255);
		}
		shape.put("vprofilecurve",b.get()&255);
		for (String key: List.of("vprofilebegin","vprofileend","vprofilehollow")) { shape.put(key,b.getShort()&65535); }
		int length=b.getInt();
		if (length<0||length>b.remaining()) { throw new IllegalArgumentException("Invalid texture length"); }
		byte[] texture=new byte[length]; b.get(texture);
		return new Compressed(new State(uuid,id,parent,pcode,state,data.vupdateflags.value,position,rotation,scale,Map.copyOf(shape),
		                 Base64.getEncoder().encodeToString(texture),text,media,System.currentTimeMillis(),RotationEncoding.COMPRESSED),nameValues,
		                 extras.types().isEmpty(),extras,sculpt);
	}
	public static State terse(State old,byte[] raw,byte[] texture) {
		if (old==null) { return null; }
		if (raw.length!=44&&raw.length!=60) { throw new IllegalArgumentException("Unsupported terse transform length "+raw.length); }
		ByteBuffer b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
		b.getInt(); int state=b.get()&255; boolean avatar=b.get()!=0;
		if (raw.length!=(avatar?60:44)) { throw new IllegalArgumentException("Terse avatar/transform length mismatch"); }
		if (avatar) { skip(b,16); }
		Layout.Vec pos=vec(b); skip(b,12);
		double x=packed(b),y=packed(b),z=packed(b),w=packed(b);
		double norm=Math.sqrt(x*x+y*y+z*z+w*w);
		if (norm==0) { throw new IllegalArgumentException("Invalid terse quaternion"); }
		Layout.Rotation rotation=new Layout.Rotation(x/norm,y/norm,z/norm,w/norm);
		return new State(old.uuid,old.localId,old.parentId,old.pcode,state,old.flags,pos,rotation,old.scale,
		                 old.shape,texture.length>4?Base64.getEncoder().encodeToString(Arrays.copyOfRange(texture,4,texture.length)):
		                 old.textureEntry,old.text,old.mediaUrl,System.currentTimeMillis(),RotationEncoding.TERSE);
	}
	private static double packed(ByteBuffer b) { return (b.getShort()&65535)/65535.0*2-1; }
	private static void skip(ByteBuffer b,int count) {
		if (count<0||count>b.remaining()) { throw new IllegalArgumentException("Truncated prim update"); }
		b.position(b.position()+count);
	}
	public static Layout.Vec vector(LLVector3 v) { return new Layout.Vec(v.x,v.y,v.z); }
	private static Layout.Vec vec(ByteBuffer b) { return new Layout.Vec(b.getFloat(),b.getFloat(),b.getFloat()); }
	private static Layout.Rotation rotation(ByteBuffer b) {
		double x=b.getFloat(),y=b.getFloat(),z=b.getFloat(),norm=x*x+y*y+z*z;
		if (!Double.isFinite(norm)||norm>1.001) { throw new IllegalArgumentException("Invalid wire quaternion"); }
		if (norm>1) { double n=Math.sqrt(norm); x/=n; y/=n; z/=n; }
		return new Layout.Rotation(x,y,z,Math.sqrt(Math.max(0,1-x*x-y*y-z*z)));
	}
	private static String zero(ByteBuffer b) {
		int start=b.position();
		while (b.hasRemaining()) {
			if (b.get()==0) {
				byte[] bytes=new byte[b.position()-start-1]; int end=b.position();
				b.position(start); b.get(bytes); b.position(end); return string(bytes);
			}
		}
		throw new IllegalArgumentException("Unterminated update string");
	}
	public static String string(byte[] bytes) {
		int end=0; while (end<bytes.length&&bytes[end]!=0) { end++; }
		return new String(bytes,0,end,StandardCharsets.UTF_8);
	}
	public static Map<String,Integer> shape(ObjectUpdate_bObjectData source) {
		Map<String,Integer> result=new LinkedHashMap<>();
		for (var field: ObjectShape_bObjectData.class.getDeclaredFields()) {
			if ("vobjectlocalid".equals(field.getName())) { continue; }
			try {
				Object value=source.getClass().getField(field.getName()).get(source);
				if (value instanceof U8 v) { result.put(field.getName(),v.value&255); }
				else if (value instanceof U16 v) { result.put(field.getName(),v.value&65535); }
				else { throw new IllegalStateException("Unsupported shape type"); }
			} catch (ReflectiveOperationException e) { throw new IllegalStateException("Shape packet mismatch",e); }
		}
		return Map.copyOf(result);
	}
}
