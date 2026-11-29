package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.Packets.Messages.RezObject;
import net.coagulate.JSLBot.Packets.Types.*;
import java.util.*;

/** Copy-only inventory rez using the viewer's ground-ray packet. */
public final class InventoryRez {
	private InventoryRez() {}
	public record Ray(Layout.Vec start,Layout.Vec end) {}
	public static void copyableObject(TaskInventory.Item item,String agent) {
		InventoryHandoff.editableObject(item,agent);
		if ((item.ownerMask()&item.baseMask()&0x8000)==0) {
			throw new IllegalArgumentException("Inventory rez requires Copy and Modify; no-copy moves are not supported");
		}
	}
	public static Layout.Vec worldPosition(List<PrimTracking.State> chain) {
		if (chain.isEmpty()||chain.get(0).pcode()!=47) { throw new IllegalArgumentException("Avatar geometry required"); }
		Layout.Vec point=chain.get(0).position();
		Set<Integer> seen=new HashSet<>();
		for (int i=0;i<chain.size();i++) {
			var node=chain.get(i);
			if (!seen.add(node.localId())||node.parentId()!=(i+1<chain.size()?chain.get(i+1).localId():0)) {
				throw new IllegalStateException("Avatar parent chain changed, incomplete or cyclic");
			}
			if (i>0) { point=PrimTracking.worldPosition(node,point); }
		}
		return point;
	}
	public static double distance(Layout.Vec a,Layout.Vec b) {
		return Math.sqrt(Math.pow(a.x()-b.x(),2)+Math.pow(a.y()-b.y(),2)+Math.pow(a.z()-b.z(),2));
	}
	public static Ray ray(Layout.Vec avatar,Layout.Vec requested) {
		Layout.Vec end=requested==null?new Layout.Vec(avatar.x()+2,avatar.y(),Math.max(0,avatar.z()-2)):requested;
		Layout.Vec start=new Layout.Vec(end.x(),end.y(),Math.min(4096,avatar.z()+2));
		for (var point:List.of(avatar,start,end)) {
			if (point.x()<0||point.x()>=256||point.y()<0||point.y()>=256||point.z()<0||point.z()>4096) {
				throw new IllegalArgumentException("Inventory rez requires coordinates inside the current standard 256m region, Z 0..4096");
			}
		}
		if (distance(avatar,end)>5||end.z()>=start.z()) {
			throw new IllegalArgumentException("Ray end must be within 5m of the avatar and below the ray start");
		}
		return new Ray(start,end);
	}
	public static RezObject packet(PrimPackets.Identity identity,TaskInventory.Item item,String group,Ray ray) {
		copyableObject(item,identity.agent());
		RezObject packet=new RezObject();
		packet.bagentdata.vagentid=new LLUUID(identity.agent()); packet.bagentdata.vsessionid=new LLUUID(identity.session());
		packet.bagentdata.vgroupid=new LLUUID(Layout.uuid(group));
		var data=packet.brezdata;
		data.vraystart=PrimPackets.vector(ray.start()); data.vrayend=PrimPackets.vector(ray.end());
		data.vbypassraycast=new U8(0); data.vrayendisintersection=PrimPackets.bool(false);
		data.vrezselected=PrimPackets.bool(true); data.vremoveitem=PrimPackets.bool(false);
		data.vitemflags=new U32(item.flags()); data.vgroupmask=new U32(item.groupMask());
		data.veveryonemask=new U32(item.everyoneMask()); data.vnextownermask=new U32(item.nextOwnerMask());
		PrimPackets.inventory(packet.binventorydata,item);
		packet.binventorydata.vtransactionid=new LLUUID();
		return packet;
	}
}
