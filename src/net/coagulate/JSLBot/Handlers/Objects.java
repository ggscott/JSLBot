package net.coagulate.JSLBot.Handlers;

import net.coagulate.JSLBot.*;
import net.coagulate.JSLBot.JSLBot.CmdHelp;
import net.coagulate.JSLBot.JSLBot.Param;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static net.coagulate.JSLBot.Handlers.Objects.CompressedFlags.*;

/**
 * Processes messages and commands about objects within the world
 *
 * @author Iain Price
 */
public class Objects extends Handler {
	
	public Objects(@Nonnull final JSLBot bot,final Configuration config) {
		super(bot,config);
	}
	
	// ---------- INSTANCE ----------
	public void objectUpdateUDPImmediate(@Nonnull final UDPEvent event) {
		@Nonnull final ObjectUpdate data=(ObjectUpdate)event.body();
		// and request more info too
		//System.out.println(data.dump());
		for (@Nonnull final ObjectUpdate_bObjectData obj: data.bobjectdata) {
			final ObjectData od=event.region().getObject(obj.vid.value);
			od.id=obj.vid;
			od.fullid=obj.vfullid;
			od.crc=obj.vcrc.value;
			od.crcKnown=true;
			od.clickaction=obj.vclickaction;
			od.parentid=obj.vparentid;
			od.agent=(obj.vpcode.value&255)==47;
			od.updateOwner=obj.vownerid;
			try {
				od.attachmentItemId=net.coagulate.JSLBot.Prims.InventoryHandoff.attachmentItem(
					net.coagulate.JSLBot.Prims.PrimTracking.string(obj.vnamevalue.value));
				od.primState=net.coagulate.JSLBot.Prims.PrimTracking.full(obj);
				od.extraParams=net.coagulate.JSLBot.Prims.PrimTracking.extraParams(obj.vextraparams.value);
				od.sculpt=net.coagulate.JSLBot.Prims.PrimTracking.sculpt(obj.vextraparams.value);
				od.noExtraParams=od.extraParams.types().isEmpty();
				od.completePrimAt=od.primState.updatedAt();
				od.primError=null;
				od.scale=obj.vscale;
				od.position((float)od.primState.position().x(),(float)od.primState.position().y(),(float)od.primState.position().z());
				od.completePrimRevision++;
			} catch (IllegalArgumentException|java.nio.BufferUnderflowException e) {
				od.primState=null;
				od.extraParams=null;
				od.sculpt=null;
				od.noExtraParams=false;
				od.completePrimAt=0;
				od.primError=e.getMessage();
				log.log(java.util.logging.Level.WARNING,"Cannot decode complete prim "+obj.vid.value,e);
			}
			event.region().animations().observeObject(od);
			//if (od.name!=null) { System.out.println("Updating object "+od.name); } else { System.out.println("Updating who knows what"); }
			//System.out.println(obj.vnamevalue.toString());
			if (!od.requested) {
				@Nonnull final RequestObjectPropertiesFamily reqobjs=net.coagulate.JSLBot.Prims.PrimPackets.propertiesFamily(
					new net.coagulate.JSLBot.Prims.PrimPackets.Identity(bot.getUUID().toUUIDString(),bot.getSession().toUUIDString()),
					obj.vfullid.toUUIDString());
				od.requested=true;
				event.region().circuit().send(reqobjs,true);
			}
		}
	}
	
	public void killObjectUDPImmediate(@Nonnull final UDPEvent event) {
		@Nonnull final KillObject killobject=(KillObject)event.body();
		final List<KillObject_bObjectData> killlist=killobject.bobjectdata;
		event.region().animations().beforeObjectsRemoved(killlist);
		for (@Nonnull final KillObject_bObjectData kill: killlist) {
			
			final ObjectData object=event.region().getObject(kill.vid.value);
			//if (object.name!=null) { System.out.println("Killing object "+object.name); } else { System.out.println("Killing who knows what"); }
			
			event.region().killObject(kill.vid.value);
		}
	}
	
	public void objectPropertiesFamilyUDPImmediate(@Nonnull final UDPEvent event) {
		@Nonnull final ObjectPropertiesFamily object=(ObjectPropertiesFamily)event.body();
		final ObjectData ourobj=event.region().getObject(object.bobjectdata.vobjectid);
		if (ourobj==null) {
			log.warning("Object properties for unknown UUID "+object.bobjectdata.vobjectid);
			return;
		}
		if (Debug.TRACKNEWOBJECTS) {
			if (ourobj.name==null||(!ourobj.name.equals(object.bobjectdata.vname.toString()))) {
				log.finer("New object named "+object.bobjectdata.vname+" in region "+event.region().getName());
			}
		}
		var d=object.bobjectdata;
		storeProperties(ourobj,new ObjectData.Properties(net.coagulate.JSLBot.Prims.PrimTracking.string(d.vname.value),
			net.coagulate.JSLBot.Prims.PrimTracking.string(d.vdescription.value),d.vownerid.toUUIDString(),d.vgroupid.toUUIDString(),
			null,d.vlastownerid.toUUIDString(),d.vownermask.value,d.vgroupmask.value,d.veveryonemask.value,
			"ObjectPropertiesFamily",System.currentTimeMillis()),false);
		
	}
	
	public void improvedTerseObjectUpdateUDPImmediate(@Nonnull final UDPEvent event) {
		@Nonnull final ImprovedTerseObjectUpdate msg=(ImprovedTerseObjectUpdate)event.body();
		for (@Nonnull final ImprovedTerseObjectUpdate_bObjectData obj: msg.bobjectdata) {
			@Nonnull final byte[] data=obj.vdata.value; // this is not well documented, but based on code...
			//System.out.println("ITOU data length: "+data.length);
			@Nonnull final ByteBuffer buffer=ByteBuffer.wrap(data);
			@Nonnull final U32 id=new U32(buffer);
			final ObjectData object=event.region().getObject(id.value);
			//if (object.name!=null) { System.out.println("TerseUpdating object "+object.name); } else { System.out.println("TerseUpdating who knows what"); }
			@Nonnull final U8 state=new U8(buffer);
			@Nonnull final U8 notavatar=new U8(buffer);
			final boolean avatar=notavatar.value!=0;
			// collision plane here (?)
			if (avatar) {
				new U32(buffer);
				new U32(buffer);
				new U32(buffer);
				new U32(buffer);
			}
			@Nonnull final F32 x=new F32();
			x.read(buffer);
			@Nonnull final F32 y=new F32();
			y.read(buffer);
			@Nonnull final F32 z=new F32();
			z.read(buffer);
			//System.out.println("ID:"+id.value+" - "+object.name+" - "+region.hasObject(id.value)+" "+x.value+","+y.value+","+z.value);
			// 3*16bit vel
			// 3*16bit acceleration
			// 4*16bit rotation
			// 3*16bit rotation
			// none of which we care about :P
			object.agent=avatar;
			object.position(x.value,y.value,z.value);
			try {
				object.primState=net.coagulate.JSLBot.Prims.PrimTracking.terse(object.primState,obj.vdata.value,obj.vtextureentry.value);
			} catch (IllegalArgumentException|java.nio.BufferUnderflowException e) {
				object.primError=e.getMessage();
				object.primState=null;
				log.log(java.util.logging.Level.WARNING,"Cannot decode terse prim "+id.value,e);
			}
			//System.out.println(object.toString());
		}
	}
	
	@Nonnull
	@CmdHelp(description="List all objects to the console (debugging only)")
	public String objectListCommand(@Nonnull final CommandEvent command) {
		@Nonnull final Regional region=command.region();
		for (final Integer id: region.getObjects()) {
			System.out.println(region.getObject(id));
		}
		return "Dumped to console because so many.";
	}
	
	@Nonnull
	@CmdHelp(description="List all unparented (root) objects to the console (debugging only)")
	public String objectRootsCommand(@Nonnull final CommandEvent command) {
		@Nonnull final Regional region=command.region();
		for (final Integer id: region.getObjects()) {
			final ObjectData o=region.getObject(id);
			if (o.parentid==null||o.parentid.value==0) {
				System.out.println(o);
			}
		}
		return "Dumped to console because so many.";
	}
	
	@Nonnull
	@CmdHelp(description="Find an object by a name fragment")
	public String objectFindCommand(@Nonnull final CommandEvent command,
	                                @Nonnull @Param(name="name", description="Fragment of a name to search for")
	                                String name) {
		@Nonnull final Regional region=command.region();
		@Nullable ObjectData best=null;
		name=name.toLowerCase();
		for (final Integer id: region.getObjects()) {
			final ObjectData check=region.getObject(id);
			if (check.parentid==null||check.parentid.value==0) {
				if (check.name!=null) {
					if (check.name.toLowerCase().contains(name)) {
						best=check;
					}
				}
			}
		}
		if (best==null) {
			return "No such object found";
		}
		return name+"->"+best;
	}
	
	public void objectUpdateCachedUDPImmediate(@Nonnull final UDPEvent event) {
		@Nonnull final ObjectUpdateCached objectUpdateCached=(ObjectUpdateCached)event.body();
		@Nonnull final RequestMultipleObjects request=new RequestMultipleObjects();
		request.bagentdata.vagentid=bot.getUUID();
		request.bagentdata.vsessionid=bot.getSession();
		request.bobjectdata=new ArrayList<>();
		for (@Nonnull final ObjectUpdateCached_bObjectData data: objectUpdateCached.bobjectdata) {
			final int id=data.vid.value;
			final int crc=data.vcrc.value;
			if (!event.region().hasObject(id)||!event.region().getObject(id).crcKnown||
			    event.region().getObject(id).crc!=crc) {
				if (event.region().hasObject(id)) { event.region().getObject(id).crcKnown=false; }
				if (Debug.TRACKNEWOBJECTS) {
					log.finer("Cached update to unknown object "+id+" in region "+event.region().getName());
				}
				@Nonnull final RequestMultipleObjects_bObjectData reqod=new RequestMultipleObjects_bObjectData();
				reqod.vcachemisstype=new U8(0);
				reqod.vid=data.vid;
				request.bobjectdata.add(reqod);
			}
		}
		if (!request.bobjectdata.isEmpty()) {
			requestCachedUpdates(event.region(),request);
		}
	}
	protected void requestCachedUpdates(Regional region,RequestMultipleObjects request) {
		region.circuit().send(request,true);
	}
	
	public void objectUpdateCompressedUDPImmediate(@Nonnull final UDPEvent event) {
		@Nonnull final ObjectUpdateCompressed ouc=(ObjectUpdateCompressed)event.body();
		@Nonnull final Regional region=event.region();
		for (@Nonnull final ObjectUpdateCompressed_bObjectData data: ouc.bobjectdata) {
			try {
				final var decoded=net.coagulate.JSLBot.Prims.PrimTracking.decodeCompressed(data);
				final net.coagulate.JSLBot.Prims.PrimTracking.State state=decoded.state();
				final ObjectData object=region.getObject(state.localId());
				if (object.fullid==null||!object.fullid.toUUIDString().equalsIgnoreCase(state.uuid())) { object.attachmentItemId=null; }
				if (decoded.nameValues()!=null) { object.attachmentItemId=net.coagulate.JSLBot.Prims.InventoryHandoff.attachmentItem(decoded.nameValues()); }
				object.primState=state;
				object.extraParams=decoded.extraParams();
				object.sculpt=decoded.sculpt();
				object.noExtraParams=decoded.noExtraParams();
				object.completePrimAt=state.updatedAt();
				object.primError=null;
				object.fullid=new LLUUID(state.uuid());
				object.parentid=new U32(state.parentId());
				// Retain compressed header properties used by existing object consumers.
				ByteBuffer header=ByteBuffer.wrap(data.vdata.value).order(java.nio.ByteOrder.LITTLE_ENDIAN);
				object.crc=header.getInt(22);
				object.crcKnown=true;
				object.clickaction=new U8(data.vdata.value[27]);
				header.position(68); object.owner=new LLUUID(header);
				object.updateOwner=object.owner;
				object.agent=state.pcode()==47;
				region.animations().observeObject(object);
				object.scale=new LLVector3((float)state.scale().x(),(float)state.scale().y(),(float)state.scale().z());
				object.position((float)state.position().x(),(float)state.position().y(),(float)state.position().z());
				object.floattext=state.text().value();
				object.completePrimRevision++;
			} catch (IllegalArgumentException|java.nio.BufferUnderflowException e) {
				if (data.vdata.value.length>=20) {
					ByteBuffer header=ByteBuffer.wrap(data.vdata.value).order(java.nio.ByteOrder.LITTLE_ENDIAN);
					int id=header.getInt(16);
					if (region.hasObject(id)) {
						ObjectData object=region.getObject(id);
						object.primState=null; object.extraParams=null; object.sculpt=null; object.noExtraParams=false;
						object.completePrimAt=0; object.primError=e.getMessage();
						if (object.fullid!=null&&object.parentid!=null) { region.animations().observeObject(object); }
					}
				}
				log.log(java.util.logging.Level.WARNING,"Cannot decode compressed prim",e);
			}
		}
	}

	public void objectPropertiesUDPImmediate(@Nonnull final UDPEvent event) {
		for (ObjectProperties_bObjectData data: ((ObjectProperties)event.body()).bobjectdata) {
			ObjectData object=event.region().getObject(data.vobjectid);
			if (object==null) { continue; }
			storeProperties(object,new ObjectData.Properties(net.coagulate.JSLBot.Prims.PrimTracking.string(data.vname.value),
				net.coagulate.JSLBot.Prims.PrimTracking.string(data.vdescription.value),data.vownerid.toUUIDString(),
				data.vgroupid.toUUIDString(),data.vcreatorid.toUUIDString(),data.vlastownerid.toUUIDString(),
				data.vownermask.value,data.vgroupmask.value,data.veveryonemask.value,"ObjectProperties",System.currentTimeMillis(),
				data.vinventoryserial==null?null:data.vinventoryserial.value,
				data.vbasemask==null?null:data.vbasemask.value,data.vnextownermask==null?null:data.vnextownermask.value),true);
		}
	}
	private static void storeProperties(ObjectData object,ObjectData.Properties data,boolean full) {
		synchronized(object) {
			object.name=data.name(); object.description=data.description();
			object.owner=new LLUUID(data.owner()); object.group=new LLUUID(data.group()); object.lastowner=new LLUUID(data.lastOwner());
			object.ownerMask=data.ownerMask(); object.groupMask=data.groupMask(); object.everyoneMask=data.everyoneMask();
			object.propertiesAt=data.receivedAt(); object.properties=data;
			if (full) { object.fullProperties=data; object.fullPropertiesRevision++; }
		}
	}
	
	@Nullable
	@CmdHelp(description="Lookup or request a prim by UUID")
	public String objectUUIDCommand(@Nonnull final CommandEvent command,
	                                @Param(name="uuid", description="Prim UUID") final String uuid) {
		@Nonnull final Regional region=command.region();
		@Nonnull final LLUUID lluuid=new LLUUID(uuid);
		@Nullable final ObjectData od=region.getObject(lluuid);
		if (od==null) {
			return "Object not found by UUID";
		}
		return od.toString();
	}
	
	@Nonnull
	@CmdHelp(description="Lookup or request a prim by local id")
	public String objectGetCommand(@Nonnull final CommandEvent command,
	                               @Nonnull @Param(name="localid", description="Local prim id (32 bit int)")
	                               final String localid) {
		@Nonnull final Regional region=command.region();
		final int id=Integer.parseInt(localid);
		if (region.hasObject(id)) {
			return "Exists as "+region.getObject(id).name;
		}
		@Nonnull final RequestMultipleObjects request=new RequestMultipleObjects();
		request.bagentdata.vagentid=bot.getUUID();
		request.bagentdata.vsessionid=bot.getSession();
		request.bobjectdata=new ArrayList<>();
		@Nonnull final RequestMultipleObjects_bObjectData reqod=new RequestMultipleObjects_bObjectData();
		reqod.vcachemisstype=new U8(0);
		reqod.vid=new U32(id);
		request.bobjectdata.add(reqod);
		bot.send(request,true);
		return "Sent request to simulator";
	}
	
	@Nonnull
	@CmdHelp(description="Preview/explicitly return a rezzed prim by UUID or localid through the safe Prims module")
	public String objectReturnCommand(@Nonnull final CommandEvent command,
	                                  @Nullable @Param(name="primuuid", description="UUID of prim to return")
	                                  final String primuuid,
	                                  @Nullable @Param(name="localid", description="LocalID of prim to return")
	                                  final String localid,
	                                  @Param(name="execute",description="Explicit true to return, otherwise preview") final String execute,
	                                  @Param(name="confirmDelete",description="Explicit true destructive-operation confirmation") final String confirm) {
		if (primuuid==null&&localid==null) { throw new IllegalArgumentException("Supply primuuid or localid"); }
		String selector=primuuid!=null?primuuid:"local:"+Integer.toUnsignedString(Integer.parseUnsignedInt(localid));
		return ((Prims)bot.getHandler("Prims")).primDerezCommand(command,selector,"return",null,execute,confirm);
	}
	
	public enum CompressedFlags {
		NONE(0x00),
		SCRACHPAD(0x01),
		TREE(0x02),
		TEXT(0x04),
		PARTICLES(0x08),
		SOUND(0x10),
		PARENT(0x20),
		TEXTUREANIM(0x40),
		ANGULARVEL(0x80),
		NAMEVALUE(0x100),
		MEDIAURL(0x200);
		private final int id;
		
		CompressedFlags(final int id) {
			this.id=id;
		}
		
		// ---------- INSTANCE ----------
		public int getValue() {
			return id;
		}
	}
}
