package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.Packets.Messages.RezObject;
import net.coagulate.JSLBot.Packets.Types.*;
import java.util.*;

/** Copy-only viewer rez rays, including verified box-surface contacts. */
public final class InventoryRez {
	private InventoryRez() {}
	public record Ray(Layout.Vec start,Layout.Vec end,String target,Layout.Vec contact) {
		public Ray(Layout.Vec start,Layout.Vec end) { this(start,end,null,end); }
	}
	public static void copyableObject(TaskInventory.Item item,String agent) {
		InventoryHandoff.editableObject(item,agent);
		if ((item.ownerMask()&item.baseMask()&0x8000)==0) {
			throw new IllegalArgumentException("Inventory rez requires Copy and Modify; no-copy moves are not supported");
		}
	}
	public static Layout.Vec worldPosition(List<PrimTracking.State> chain) {
		if (chain.isEmpty()||chain.get(0).pcode()!=47) { throw new IllegalArgumentException("Avatar geometry required"); }
		return chainPosition(chain);
	}
	private static Layout.Vec chainPosition(List<PrimTracking.State> chain) {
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
	public static Ray surfaceRay(Layout.Vec avatar,Layout.Vec requested,List<PrimTracking.State> chain,boolean noExtraParams) {
		if (chain.isEmpty()||!noExtraParams||!chain.get(0).shape().equals(PrimPackets.boxShape())) {
			throw new IllegalArgumentException("Surface must be a verified uncut box without sculpt/mesh or other extra parameters");
		}
		for (var node:chain) {
			if (node.pcode()!=9||node.attachmentState()!=0) { throw new IllegalArgumentException("Surface must be in-world, not an avatar or attachment"); }
		}
		Layout.Vec center=chainPosition(chain),size=chain.get(0).scale();
		if (size.x()<=.1||size.y()<=.1||size.z()<=0) { throw new IllegalArgumentException("Surface box too small or invalid"); }
		Layout.Rotation rotation=chain.get(0).rotation();
		for (int i=1;i<chain.size();i++) { rotation=PrimTracking.worldRotation(chain.get(i).rotation(),rotation); }
		Layout.Vec normal=PrimTracking.rotate(rotation,new Layout.Vec(0,0,1));
		if (normal.z()<.999999) { throw new IllegalArgumentException("Surface box top must be horizontal and upward-facing"); }
		Layout.Vec top=new Layout.Vec(center.x()+normal.x()*size.z()/2,center.y()+normal.y()*size.z()/2,center.z()+normal.z()*size.z()/2);
		double x=requested==null?avatar.x()+2:requested.x(),y=requested==null?avatar.y():requested.y();
		double topZ=top.z()-(normal.x()*(x-top.x())+normal.y()*(y-top.y()))/normal.z();
		Layout.Vec contact=requested==null?new Layout.Vec(x,y,topZ):requested;
		Layout.Vec local=PrimTracking.rotate(new Layout.Rotation(-rotation.x(),-rotation.y(),-rotation.z(),rotation.w()),
			new Layout.Vec(contact.x()-center.x(),contact.y()-center.y(),contact.z()-center.z()));
		if (Math.abs(local.z()-size.z()/2)>.001||Math.abs(local.x())>size.x()/2-.05||Math.abs(local.y())>size.y()/2-.05) {
			throw new IllegalArgumentException("Contact must lie on the verified box top with at least 5cm edge clearance");
		}
		if (distance(avatar,contact)>5||Math.hypot(contact.x()-avatar.x(),contact.y()-avatar.y())<.5) {
			throw new IllegalArgumentException("Surface contact must be within 5m and at least 0.5m horizontally from the avatar");
		}
		Layout.Vec start=new Layout.Vec(contact.x(),contact.y(),contact.z()+1);
		Layout.Vec end=new Layout.Vec(contact.x(),contact.y(),contact.z()-1);
		for (var point:List.of(avatar,start,end)) { regionPoint(point); }
		return new Ray(start,end,InventoryHandoff.id(chain.get(0).uuid()),contact);
	}
	public static double distance(Layout.Vec a,Layout.Vec b) {
		return Math.sqrt(Math.pow(a.x()-b.x(),2)+Math.pow(a.y()-b.y(),2)+Math.pow(a.z()-b.z(),2));
	}
	public static Ray ray(Layout.Vec avatar,Layout.Vec requested) {
		Layout.Vec end=requested==null?new Layout.Vec(avatar.x()+2,avatar.y(),Math.max(0,avatar.z()-2)):requested;
		Layout.Vec start=new Layout.Vec(end.x(),end.y(),Math.min(4096,avatar.z()+2));
		for (var point:List.of(avatar,start,end)) { regionPoint(point); }
		if (distance(avatar,end)>5||end.z()>=start.z()) {
			throw new IllegalArgumentException("Ray end must be within 5m of the avatar and below the ray start");
		}
		return new Ray(start,end);
	}
	private static void regionPoint(Layout.Vec point) {
		if (point.x()<0||point.x()>=256||point.y()<0||point.y()>=256||point.z()<0||point.z()>4096) {
			throw new IllegalArgumentException("Inventory rez requires coordinates inside the current standard 256m region, Z 0..4096");
		}
	}
	public static RezObject packet(PrimPackets.Identity identity,TaskInventory.Item item,String group,Ray ray) {
		copyableObject(item,identity.agent());
		RezObject packet=new RezObject();
		packet.bagentdata.vagentid=new LLUUID(identity.agent()); packet.bagentdata.vsessionid=new LLUUID(identity.session());
		packet.bagentdata.vgroupid=new LLUUID(Layout.uuid(group));
		var data=packet.brezdata;
		data.vraystart=PrimPackets.vector(ray.start()); data.vrayend=PrimPackets.vector(ray.end());
		if (ray.target()!=null) { data.vraytargetid=new LLUUID(InventoryHandoff.id(ray.target())); }
		data.vbypassraycast=new U8(0); data.vrayendisintersection=PrimPackets.bool(false);
		data.vrezselected=PrimPackets.bool(true); data.vremoveitem=PrimPackets.bool(false);
		data.vitemflags=new U32(item.flags()); data.vgroupmask=new U32(item.groupMask());
		data.veveryonemask=new U32(item.everyoneMask()); data.vnextownermask=new U32(item.nextOwnerMask());
		PrimPackets.inventory(packet.binventorydata,item);
		packet.binventorydata.vtransactionid=new LLUUID();
		return packet;
	}
}
