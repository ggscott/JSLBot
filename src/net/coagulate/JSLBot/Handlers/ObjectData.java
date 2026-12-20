package net.coagulate.JSLBot.Handlers;

import net.coagulate.JSLBot.JSLBot;
import net.coagulate.JSLBot.Packets.Types.LLUUID;
import net.coagulate.JSLBot.Packets.Types.LLVector3;
import net.coagulate.JSLBot.Packets.Types.U32;
import net.coagulate.JSLBot.Packets.Types.U8;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * Stores data we know about an object.
 * Do not expect all data to be present unless you've requested it previously.
 *
 * @author Iain Price
 */

public class ObjectData {
	public record Properties(String name,String description,String owner,String group,String creator,String lastOwner,
	                         int ownerMask,int groupMask,int everyoneMask,String source,long receivedAt,Short inventorySerial,
	                         Integer baseMask,Integer nextOwnerMask) {
		public Properties(String name,String description,String owner,String group,String creator,String lastOwner,
		                  int ownerMask,int groupMask,int everyoneMask,String source,long receivedAt,Short inventorySerial) {
			this(name,description,owner,group,creator,lastOwner,ownerMask,groupMask,everyoneMask,source,receivedAt,inventorySerial,null,null);
		}
		public Properties(String name,String description,String owner,String group,String creator,String lastOwner,
		                  int ownerMask,int groupMask,int everyoneMask,String source,long receivedAt) {
			this(name,description,owner,group,creator,lastOwner,ownerMask,groupMask,everyoneMask,source,receivedAt,null,null,null);
		}
	}
	public volatile Properties properties;
	public volatile Properties fullProperties;
	public volatile long completePrimRevision;
	public volatile long fullPropertiesRevision;
	public volatile LLUUID updateOwner;
	public volatile String attachmentItemId;
	public volatile net.coagulate.JSLBot.Prims.PrimTracking.State primState;
	public volatile net.coagulate.JSLBot.Prims.PrimTracking.ExtraParams extraParams;
	/** Mesh/sculpt identity from the same extra parameters; null until a complete update has been decoded. */
	public volatile net.coagulate.JSLBot.Prims.PrimTracking.Sculpt sculpt;
	public volatile boolean noExtraParams;
	public volatile long propertiesAt;
	public volatile long completePrimAt;
	public volatile int ownerMask;
	public volatile int groupMask;
	public volatile int everyoneMask;
	public volatile String primError;
	public final     JSLBot    bot;
	@Nonnull public  U32       id;
	@Nullable public LLUUID    fullid;
	@Nullable public U8        clickaction;
	@Nullable public LLVector3 scale;
	@Nullable public U32       parentid;
	@Nullable public String    name;
	public           boolean   requested;
	@Nullable public String    description;
	@Nullable public LLUUID    owner;
	@Nullable public LLUUID    group;
	@Nullable public LLUUID    lastowner;
	public           boolean   agent;
	@Nonnull public  String    floattext="";
	public volatile  int       crc;
	public volatile  boolean   crcKnown;
	private          float     x        =-1;
	private          float     y        =-1;
	private          float     z        =-1;
	
	public ObjectData(final JSLBot bot,final int id) {
		this.bot=bot;
		this.id=new U32(id);
	}
	
	public ObjectData(final JSLBot bot,@Nonnull final U32 id) {
		this.bot=bot;
		this.id=id;
	}
	
	// ---------- INSTANCE ----------
	@Nullable
	public String toString() {
		@Nonnull String r="";
		r+="#"+id.value;
		r+="@<"+x+","+y+","+z+"> ";
		if (clickaction!=null) {
			r+=" onClick:"+clickaction;
		}
		if (scale!=null) {
			r+=" Size:"+scale;
		}
		if (parentid!=null) {
			r+=" Parent:"+parentid.value;
		}
		if (name!=null) {
			r+=" '"+name+"'";
		}
		if (description!=null) {
			r+=" ("+description+")";
		}
		if (owner!=null) {
			r+=" Owner:"+owner.toUUIDString()+"="+bot.getUserName(owner);
		}
		if (group!=null) {
			r+=" Group:"+group.toUUIDString()+"="+bot.getUserName(group);
		}
		if (lastowner!=null) {
			r+=" LastOwner:"+lastowner.toUUIDString()+"="+bot.getUserName(lastowner);
		}
		return r;
	}
	
	public void position(final float newx,final float newy,final float newz) {
		//System.out.println(newx+","+newy+","+newz);
		x=newx;
		y=newy;
		z=newz;
		if (fullid!=null&&bot!=null&&bot.getUUID()!=null) {
			if (fullid.equals(bot.getUUID())) {
				bot.setPos(x,y,z);
			}
		}
	}

	public float getX() { return x; }
	public float getY() { return y; }
	public float getZ() { return z; }
}
