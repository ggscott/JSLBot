package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.Packets.Block;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Pure packet construction, independently testable without a bot or grid login. */
public final class PrimPackets {
	private PrimPackets() {}
	public record Identity(String agent,String session) {
		public Identity { Layout.uuid(agent); Layout.uuid(session); }
	}
	public static List<Message> edit(Identity identity,int id,Layout.Edit edit,PrimTracking.State state,int faces) {
		List<Message> messages=new ArrayList<>();
		if (edit.name()!=null) {
			ObjectName packet=agent(new ObjectName(),identity);
			ObjectName_bObjectData data=new ObjectName_bObjectData(); data.vlocalid=new U32(id); data.vname=text(edit.name());
			packet.bobjectdata=List.of(data); messages.add(packet);
		}
		if (edit.description()!=null) {
			ObjectDescription packet=agent(new ObjectDescription(),identity);
			ObjectDescription_bObjectData data=new ObjectDescription_bObjectData();
			data.vlocalid=new U32(id); data.vdescription=text(edit.description()); packet.bobjectdata=List.of(data); messages.add(packet);
		}
		if (edit.position()!=null||edit.rotation()!=null||edit.scale()!=null) {
			MultipleObjectUpdate packet=agent(new MultipleObjectUpdate(),identity);
			MultipleObjectUpdate_bObjectData data=new MultipleObjectUpdate_bObjectData();
			data.vobjectlocalid=new U32(id);
			ByteBuffer buffer=ByteBuffer.allocate(36);
			int flags=0;
			if (edit.position()!=null) { flags|=1; vector(edit.position()).write(buffer); }
			if (edit.rotation()!=null) { flags|=2; rotation(edit.rotation()).write(buffer); }
			if (edit.scale()!=null) { flags|=4; vector(edit.scale()).write(buffer); }
			data.vtype=new U8(flags);
			data.vdata.value=Arrays.copyOf(buffer.array(),buffer.position());
			packet.bobjectdata=List.of(data); messages.add(packet);
		}
		if (edit.shape()!=null) {
			ObjectShape packet=agent(new ObjectShape(),identity);
			ObjectShape_bObjectData data=new ObjectShape_bObjectData(); data.vobjectlocalid=new U32(id);
			Map<String,Integer> shape=new HashMap<>(state.shape()); shape.putAll(edit.shape()); shape(data,shape);
			packet.bobjectdata=List.of(data); messages.add(packet);
		}
		if (edit.faces()!=null&&!edit.faces().isEmpty()) {
			TextureEntry entry=new TextureEntry(Base64.getDecoder().decode(state.textureEntry()));
			for (Layout.Face face: edit.faces()) { entry.patch(face,faces); }
			ObjectImage packet=agent(new ObjectImage(),identity);
			ObjectImage_bObjectData data=new ObjectImage_bObjectData(); data.vobjectlocalid=new U32(id);
			data.vmediaurl=text(state.mediaUrl()); data.vtextureentry=new Variable2(entry.bytes());
			packet.bobjectdata=List.of(data); messages.add(packet);
		}
		return List.copyOf(messages);
	}
	public static Message select(Identity identity,int id,boolean selected) {
		return select(identity,List.of(id),selected);
	}
	public static Message select(Identity identity,List<Integer> ids,boolean selected) {
		if (ids.isEmpty()||ids.size()>32) { throw new IllegalArgumentException("Select batch must contain 1..32 local IDs"); }
		if (selected) {
			ObjectSelect p=agent(new ObjectSelect(),identity);
			p.bobjectdata=ids.stream().map(id->{ var d=new ObjectSelect_bObjectData(); d.vobjectlocalid=new U32(id); return d; }).toList();
			return p;
		}
		ObjectDeselect p=agent(new ObjectDeselect(),identity);
		p.bobjectdata=ids.stream().map(id->{ var d=new ObjectDeselect_bObjectData(); d.vobjectlocalid=new U32(id); return d; }).toList();
		return p;
	}
	public static RequestObjectPropertiesFamily propertiesFamily(Identity identity,String uuid) {
		RequestObjectPropertiesFamily packet=agent(new RequestObjectPropertiesFamily(),identity);
		packet.bobjectdata.vobjectid=new LLUUID(Layout.uuid(uuid));
		packet.bobjectdata.vrequestflags=new U32(0);
		return packet;
	}
	public static ObjectAdd rez(Identity identity,Layout.Vec position,Layout.Rotation rotation,Layout.Vec scale,
	                            Map<String,Integer> parameters) {
		ObjectAdd packet=agent(new ObjectAdd(),identity);
		Map<String,Integer> shape=new HashMap<>(boxShape());
		if (parameters!=null) { shape.putAll(parameters); }
		shape(packet.bobjectdata,shape);
		packet.bobjectdata.vpcode=new U8(9); packet.bobjectdata.vmaterial=new U8(3);
		packet.bobjectdata.vaddflags=new U32(2);
		packet.bobjectdata.vscale=vector(scale); packet.bobjectdata.vrotation=rotation(rotation);
		packet.bobjectdata.vraystart=vector(position); packet.bobjectdata.vrayend=vector(position);
		packet.bobjectdata.vbypassraycast=new U8(1); packet.bobjectdata.vrayendisintersection=new U8(0);
		return packet;
	}
	public static ScriptDialogReply helperRequest(Identity identity,String message) {
		ScriptDialogReply packet=agent(new ScriptDialogReply(),identity);
		// Match the viewer's negative-channel chat route; no pending dialog is required.
		packet.bdata.vobjectid=new LLUUID(identity.agent());
		packet.bdata.vchatchannel=new S32(-782190); packet.bdata.vbuttonindex=new S32(0);
		packet.bdata.vbuttonlabel=text(message);
		return packet;
	}
	public static Map<String,Integer> boxShape() {
		Map<String,Integer> result=new HashMap<>();
		for (var field: ObjectShape_bObjectData.class.getDeclaredFields()) {
			if (!field.getName().equals("vobjectlocalid")) { result.put(field.getName(),0); }
		}
		result.put("vpathcurve",16); result.put("vprofilecurve",1);
		result.put("vpathscalex",100); result.put("vpathscaley",100);
		return Map.copyOf(result);
	}
	public static Message topology(Identity identity,List<Integer> rootFirst,boolean link) {
		if (rootFirst.isEmpty()||rootFirst.size()>255||new HashSet<>(rootFirst).size()!=rootFirst.size()) {
			throw new IllegalArgumentException("Topology requires 1..255 distinct local IDs");
		}
		if (link) {
			ObjectLink packet=agent(new ObjectLink(),identity);
			packet.bobjectdata=rootFirst.stream().map(id->{
				ObjectLink_bObjectData data=new ObjectLink_bObjectData(); data.vobjectlocalid=new U32(id); return data;
			}).toList(); return packet;
		}
		ObjectDelink packet=agent(new ObjectDelink(),identity);
		packet.bobjectdata=rootFirst.stream().map(id->{
			ObjectDelink_bObjectData data=new ObjectDelink_bObjectData(); data.vobjectlocalid=new U32(id); return data;
		}).toList(); return packet;
	}
	public static DeRezObject derez(Identity identity,int id,int destination,String folder) {
		if (!Set.of(1,4,6,9).contains(destination)) { throw new IllegalArgumentException("Unsupported derez destination"); }
		if (destination!=9) { Layout.uuid(folder); }
		DeRezObject packet=agent(new DeRezObject(),identity);
		packet.bagentblock.vdestination=new U8(destination);
		packet.bagentblock.vdestinationid=new LLUUID(folder); packet.bagentblock.vtransactionid=LLUUID.random();
		packet.bagentblock.vpacketcount=new U8(1); packet.bagentblock.vpacketnumber=new U8(0);
		DeRezObject_bObjectData data=new DeRezObject_bObjectData(); data.vobjectlocalid=new U32(id);
		packet.bobjectdata=List.of(data); return packet;
	}
	public static ObjectPermissions nextOwner(Identity identity,List<Integer> ids,int bits) {
		if (bits==0||(bits&~0xe000)!=0||ids.isEmpty()||ids.size()>32) { throw new IllegalArgumentException("Only Modify/Copy/Transfer additions on 1..32 prims supported"); }
		ObjectPermissions packet=agent(new ObjectPermissions(),identity); packet.bheaderdata.voverride=bool(false);
		packet.bobjectdata=new ArrayList<>();
		for (int id:ids) {
			ObjectPermissions_bObjectData data=new ObjectPermissions_bObjectData();
			data.vobjectlocalid=new U32(id); data.vfield=new U8(0x10); data.vset=new U8(1); data.vmask=new U32(bits);
			packet.bobjectdata.add(data);
		}
		return packet;
	}
	public static Message taskAdd(Identity identity,int id,TaskInventory.Item item,boolean enabled) {
		if (item.script()) {
			RezScript packet=agent(new RezScript(),identity); packet.bupdateblock.vobjectlocalid=new U32(id);
			packet.bupdateblock.venabled=bool(enabled); inventory(packet.binventoryblock,item); return packet;
		}
		UpdateTaskInventory packet=agent(new UpdateTaskInventory(),identity);
		packet.bupdatedata.vlocalid=new U32(id); packet.bupdatedata.vkey=new U8(0);
		inventory(packet.binventorydata,item); return packet;
	}
	public static RezScript newScript(Identity identity,int localId,String root,String name,String description,int creationDate) {
		String zero="00000000-0000-0000-0000-000000000000";
		TaskInventory.Item item=new TaskInventory.Item(zero,root,zero,identity.agent(),identity.agent(),zero,
			0x7fffffff,0x7fffffff,0,0,0x80000,false,10,10,0,0,0,name,description,creationDate);
		RezScript packet=agent(new RezScript(),identity);
		packet.bupdateblock.vobjectlocalid=new U32(localId); packet.bupdateblock.venabled=bool(false);
		inventory(packet.binventoryblock,item);
		packet.binventoryblock.vtransactionid=new LLUUID();
		return packet;
	}
	public static UpdateTaskInventory taskMetadata(Identity identity,int localId,TaskInventory.Item item) {
		UpdateTaskInventory packet=agent(new UpdateTaskInventory(),identity);
		packet.bupdatedata.vlocalid=new U32(localId); packet.bupdatedata.vkey=new U8(0);
		inventory(packet.binventorydata,item);
		packet.binventorydata.vtransactionid=new LLUUID();
		return packet;
	}
	static void inventory(Block target,TaskInventory.Item i) {
		set(target,"vitemid",new LLUUID(i.id())); set(target,"vfolderid",new LLUUID(i.parent()));
		set(target,"vcreatorid",new LLUUID(i.creator())); set(target,"vownerid",new LLUUID(i.owner()));
		set(target,"vgroupid",new LLUUID(i.group())); set(target,"vbasemask",new U32(i.baseMask()));
		set(target,"vownermask",new U32(i.ownerMask())); set(target,"vgroupmask",new U32(i.groupMask()));
		set(target,"veveryonemask",new U32(i.everyoneMask())); set(target,"vnextownermask",new U32(i.nextOwnerMask()));
		set(target,"vgroupowned",bool(i.groupOwned())); set(target,"vtransactionid",LLUUID.random());
		S8 type=new S8(); type.value=(byte)i.type(); S8 inv=new S8(); inv.value=(byte)i.inventoryType();
		set(target,"vtype",type); set(target,"vinvtype",inv); set(target,"vflags",new U32(i.flags()));
		set(target,"vsaletype",new U8(i.saleType())); set(target,"vsaleprice",new S32(i.salePrice()));
		set(target,"vname",text(i.name())); set(target,"vdescription",text(i.description()));
		set(target,"vcreationdate",new S32(i.creationDate())); set(target,"vcrc",new U32(crc(i)));
	}
	public static int crc(TaskInventory.Item i) {
		int result=i.ownerMask()+i.groupMask()+i.everyoneMask()+i.nextOwnerMask()+i.flags()+
		           i.inventoryType()+i.type()+i.creationDate()+i.salePrice()+i.saleType()*0x07073096;
		for (String id: List.of(Objects.requireNonNull(i.asset(),"Item asset is unknown"),i.parent(),i.id(),i.creator(),i.owner(),i.group())) {
			ByteBuffer b=new LLUUID(id).content(); b.flip(); b.order(ByteOrder.LITTLE_ENDIAN);
			for (int word=0;word<4;word++) { result+=b.getInt(); }
		}
		return result;
	}
	public static void shape(Block target,Map<String,Integer> values) {
		Set<String> expected=boxShape().keySet();
		if (!values.keySet().equals(expected)) { throw new IllegalArgumentException("Shape must supply exactly "+expected); }
		for (var entry: values.entrySet()) {
			try {
				Type type=(Type)target.getClass().getField(entry.getKey()).get(target);
				int max=type instanceof U16?65535:255;
				if (entry.getValue()<0||entry.getValue()>max) { throw new IllegalArgumentException("Shape field out of wire range"); }
				ByteBuffer bytes=ByteBuffer.allocate(type.size()).order(ByteOrder.LITTLE_ENDIAN);
				if (type.size()==1) { bytes.put((byte)(int)entry.getValue()); } else { bytes.putShort((short)(int)entry.getValue()); }
				bytes.flip(); type.read(bytes);
			} catch (ReflectiveOperationException e) { throw new IllegalStateException("Shape field mismatch",e); }
		}
	}
	public static LLVector3 vector(Layout.Vec value) {
		if (!Float.isFinite((float)value.x())||!Float.isFinite((float)value.y())||!Float.isFinite((float)value.z())) {
			throw new IllegalArgumentException("Vector exceeds wire float range");
		}
		return new LLVector3((float)value.x(),(float)value.y(),(float)value.z());
	}
	public static LLQuaternion rotation(Layout.Rotation value) {
		LLQuaternion result=new LLQuaternion(); float sign=value.w()<0?-1:1;
		result.x=(float)value.x()*sign; result.y=(float)value.y()*sign; result.z=(float)value.z()*sign; return result;
	}
	public static BOOL bool(boolean value) { BOOL result=new BOOL(); result.value=(byte)(value?1:0); return result; }
	public static Variable1 text(String value) {
		byte[] utf8=value.getBytes(StandardCharsets.UTF_8);
		if (utf8.length>254) { throw new IllegalArgumentException("Protocol string exceeds 254 UTF-8 bytes"); }
		Variable1 result=new Variable1(); result.value=Arrays.copyOf(utf8,utf8.length+1); return result;
	}
	private static <T extends Block & Message> T agent(T packet,Identity identity) {
		try {
			Block data=(Block)packet.getClass().getField("bagentdata").get(packet);
			set(data,"vagentid",new LLUUID(identity.agent)); set(data,"vsessionid",new LLUUID(identity.session));
			return packet;
		} catch (ReflectiveOperationException e) { throw new IllegalStateException("Packet agent block missing",e); }
	}
	private static void set(Block block,String field,Type value) {
		try { block.getClass().getField(field).set(block,value); }
		catch (ReflectiveOperationException e) { throw new IllegalStateException("Packet field missing "+field,e); }
	}
}
