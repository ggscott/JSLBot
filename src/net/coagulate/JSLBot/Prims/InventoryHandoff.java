package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import java.util.*;

/** Offer provenance and attachment packet construction; no automatic inventory actions. */
public final class InventoryHandoff {
	private InventoryHandoff() {}
	public static String id(String value) {
		String id=Layout.uuid(value);
		if (id.equals("00000000-0000-0000-0000-000000000000")) { throw new IllegalArgumentException("Nonzero UUID required"); }
		return id;
	}
	public static void editableObject(TaskInventory.Item item,String agent) {
		if (!item.owner().equalsIgnoreCase(agent)||item.groupOwned()||item.type()!=6||
		    (item.inventoryType()!=6&&item.inventoryType()!=17)||(item.ownerMask()&item.baseMask()&0x4000)==0) {
			throw new IllegalArgumentException("A bot-owned, modifiable inventory object is required");
		}
		// Delivery and RezSingleAttachmentFromInv use item identity; asset IDs may be hidden.
		id(item.id());
	}
	public static int recipientBits(String permissions) {
		if (permissions==null) { throw new IllegalArgumentException("Explicit expected recipient permissions required"); }
		int bits=0;
		for (String permission:permissions.split(",",-1)) {
			bits|=switch(permission.trim().toLowerCase(Locale.ROOT)) {
				case "modify"->0x4000; case "copy"->0x8000; case "transfer"->0x2000;
				default->throw new IllegalArgumentException("Expected recipient permissions must be modify,copy,transfer");
			};
		}
		return bits;
	}
	public record RecipientRights(long expectedMask,long baseMask,long ownerMask,long nextOwnerMask,long effectiveRecipientMask,
	                              List<String> missingExpected,List<String> missingFromBase,List<String> missingFromOwner,
	                              List<String> missingFromNextOwner,List<String> missingSenderPrerequisites) {
		public boolean eligible() { return missingExpected.isEmpty()&&missingSenderPrerequisites.isEmpty(); }
	}
	private static List<String> permissionNames(int bits) {
		List<String> names=new ArrayList<>();
		if ((bits&0x4000)!=0) { names.add("modify"); }
		if ((bits&0x8000)!=0) { names.add("copy"); }
		if ((bits&0x2000)!=0) { names.add("transfer"); }
		return List.copyOf(names);
	}
	public static RecipientRights recipientRights(TaskInventory.Item item,String expectedItem,String agent,String recipient,int expected) {
		if (expected==0||(expected&~0xe000)!=0) { throw new IllegalArgumentException("Choose nonempty Modify/Copy/Transfer recipient bits only"); }
		String owner=id(agent),target=id(recipient),uuid=id(expectedItem);
		if (owner.equals(target)) { throw new IllegalArgumentException("Checked recipient must be an explicit other avatar UUID"); }
		if (item==null||!id(item.id()).equals(uuid)||!id(item.owner()).equals(owner)||item.groupOwned()||
		    item.type()!=6||(item.inventoryType()!=6&&item.inventoryType()!=17)) {
			throw new IllegalArgumentException("Checked offer requires the exact agent-owned nongroup inventory object (type 6, inventoryType 6/17); no offer sent");
		}
		id(item.parent());
		int sender=item.baseMask()&item.ownerMask(),effective=sender&item.nextOwnerMask();
		return new RecipientRights(Integer.toUnsignedLong(expected),Integer.toUnsignedLong(item.baseMask()),
			Integer.toUnsignedLong(item.ownerMask()),Integer.toUnsignedLong(item.nextOwnerMask()),Integer.toUnsignedLong(effective),
			permissionNames(expected&~effective),permissionNames(expected&~item.baseMask()),permissionNames(expected&~item.ownerMask()),
			permissionNames(expected&~item.nextOwnerMask()),permissionNames(0xa000&~sender));
	}
	public static ImprovedInstantMessage offer(PrimPackets.Identity identity,String item,String recipient,int type,String name,String senderName) {
		ImprovedInstantMessage packet=new ImprovedInstantMessage();
		packet.bagentdata.vagentid=new LLUUID(identity.agent()); packet.bagentdata.vsessionid=new LLUUID(identity.session());
		var data=packet.bmessageblock;
		data.vtoagentid=new LLUUID(recipient); data.vdialog=ImprovedInstantMessage.InstantMessageDialog.InventoryOffered.getValue();
		data.vfromagentname=new Variable1(senderName); data.vmessage=new Variable2(name); data.voffline=new U8(0);
		data.vposition=new LLVector3(0,0,0); data.vid=LLUUID.random();
		byte[] binary=new byte[17]; binary[0]=(byte)(type&255);
		System.arraycopy(new LLUUID(item).content().array(),0,binary,1,16); data.vbinarybucket=new Variable2(binary);
		return packet;
	}
	public static String attachmentItem(String values) {
		String result=null;
		for (String line: values.split("\\r?\\n")) {
			String[] parts=line.trim().split("\\s+",5);
			if (!parts[0].equals("AttachItemID")) { continue; }
			if (parts.length!=5||!parts[1].equals("STRING")||result!=null) {
				throw new IllegalArgumentException("Invalid/duplicate AttachItemID name-value");
			}
			result=Layout.uuid(parts[4]);
		}
		return "00000000-0000-0000-0000-000000000000".equals(result)?null:result;
	}
	public record Offer(String offer,String item,String sender,String name,String description,int type,int dialog,
	                    long receivedAt,boolean supported,String status,String detail) {}
	private static final class Entry {
		final Offer offer;
		final String session;
		final Object region;
		String status="pending",detail;
		Entry(Offer offer,String session,Object region) { this.offer=offer; this.session=session; this.region=region; }
		Offer view() { return new Offer(offer.offer(),offer.item(),offer.sender(),offer.name(),offer.description(),
			offer.type(),offer.dialog(),offer.receivedAt(),offer.supported(),status,detail==null?offer.detail():detail); }
	}
	public static final class Offers {
		private final Map<String,Entry> entries=new LinkedHashMap<>();
		private static final long LIFETIME=15*60*1000;
		public synchronized void clear() { entries.clear(); }
		public synchronized void receive(ImprovedInstantMessage message,String agent,String session,Object region,long now) {
			var data=message.bmessageblock;
			int dialog=data.vdialog.value&255;
			if (dialog!=4&&dialog!=9) { return; }
			if (!data.vtoagentid.toUUIDString().equalsIgnoreCase(agent)) { throw new IllegalArgumentException("Offer recipient is not the bot"); }
			byte[] bucket=data.vbinarybucket.value;
			int type=bucket.length==0?-1:bucket[0]&255;
			String item=null;
			if (dialog==4&&bucket.length==17) {
				item=id(new LLUUID(java.nio.ByteBuffer.wrap(Arrays.copyOfRange(bucket,1,17))).toUUIDString());
			}
			boolean supported=dialog==4&&item!=null&&type==6&&data.vfromgroup.value==0&&data.voffline.value==0;
			Offer offer=new Offer(id(data.vid.toUUIDString()),item,id(message.bagentdata.vagentid.toUUIDString()),
				PrimTracking.string(data.vfromagentname.value),PrimTracking.string(data.vmessage.value),type,dialog,now,supported,
				"pending",supported?"Explicit acceptance required":"Only online agent offers of one object with a 17-byte bucket are supported");
			Entry previous=entries.get(offer.offer());
			if (previous!=null) {
				if (!Objects.equals(previous.offer.item(),item)||!previous.offer.sender().equals(offer.sender())||
				    previous.offer.dialog()!=dialog||previous.offer.type()!=type) { throw new IllegalArgumentException("Changed duplicate offer"); }
				return;
			}
			entries.values().removeIf(e->now-e.offer.receivedAt()>LIFETIME);
			if (entries.size()>=64) { throw new IllegalStateException("Offer list full; offer not retained or accepted"); }
			entries.put(offer.offer(),new Entry(offer,id(session),region));
		}
		public synchronized List<Offer> list() { return entries.values().stream().map(Entry::view).toList(); }
		public synchronized Offer selected(String offer,String item,String session,Object region,long now) {
			Entry entry=entries.get(id(offer));
			if (entry==null) { throw new IllegalArgumentException("Offer unavailable; request a new offer"); }
			if (!entry.session.equals(id(session))||entry.region!=region||now-entry.offer.receivedAt()>LIFETIME) {
				throw new IllegalStateException("Offer expired or connection changed; request a new offer");
			}
			if (!entry.offer.supported()||!Objects.equals(entry.offer.item(),id(item))) { throw new IllegalArgumentException("Unsupported offer or selected item does not match"); }
			if (!entry.status.equals("pending")) { throw new IllegalStateException("Offer already submitted; inspect delivery instead of accepting again"); }
			return entry.view();
		}
		public synchronized Offer submit(String offer,String item,String session,Object region,long now) {
			Offer selected=selected(offer,item,session,region,now);
			entries.get(selected.offer()).status="acceptance-submitted";
			return selected;
		}
		public synchronized void finish(String offer,String status,String detail) {
			Entry entry=entries.get(id(offer));
			if (entry==null) { throw new IllegalStateException("Offer tracking changed during acceptance"); }
			entry.status=status; entry.detail=detail;
		}
	}
	public static ImprovedInstantMessage accept(PrimPackets.Identity identity,Offer offer,String folder) {
		ImprovedInstantMessage packet=new ImprovedInstantMessage();
		packet.bagentdata.vagentid=new LLUUID(identity.agent()); packet.bagentdata.vsessionid=new LLUUID(identity.session());
		packet.bmessageblock.vtoagentid=new LLUUID(offer.sender()); packet.bmessageblock.vid=new LLUUID(offer.offer());
		packet.bmessageblock.vdialog=new U8(5); packet.bmessageblock.vbinarybucket=new Variable2(new LLUUID(id(folder)).content().array());
		packet.bmessageblock.vmessage=new Variable2("");
		return packet;
	}
	public static RezSingleAttachmentFromInv attach(PrimPackets.Identity identity,TaskInventory.Item item,int point) {
		editableObject(item,identity.agent());
		if (point<31||point>38) { throw new IllegalArgumentException("Specify a HUD attachment point 31..38; default/body points are not supported"); }
		RezSingleAttachmentFromInv packet=new RezSingleAttachmentFromInv();
		packet.bagentdata.vagentid=new LLUUID(identity.agent()); packet.bagentdata.vsessionid=new LLUUID(identity.session());
		var d=packet.bobjectdata;
		d.vitemid=new LLUUID(item.id()); d.vownerid=new LLUUID(item.owner()); d.vattachmentpt=new U8(point|0x80);
		d.vitemflags=new U32(item.flags()); d.vgroupmask=new U32(item.groupMask()); d.veveryonemask=new U32(item.everyoneMask());
		d.vnextownermask=new U32(item.nextOwnerMask()); d.vname=PrimPackets.text(item.name()); d.vdescription=PrimPackets.text(item.description());
		return packet;
	}
	public static ObjectDetach detach(PrimPackets.Identity identity,int localId) {
		ObjectDetach packet=new ObjectDetach();
		packet.bagentdata.vagentid=new LLUUID(identity.agent()); packet.bagentdata.vsessionid=new LLUUID(identity.session());
		var data=new ObjectDetach_bObjectData(); data.vobjectlocalid=new U32(localId); packet.bobjectdata=List.of(data);
		return packet;
	}

	/** One independent compound per add, including when labels approach the wire string limit. */
	public static RezMultipleAttachmentsFromInv loginAdd(PrimPackets.Identity identity,TaskInventory.Item item) {
		if (item.groupOwned()||!item.owner().equalsIgnoreCase(identity.agent())||item.type()!=6||
		    (item.inventoryType()!=6&&item.inventoryType()!=17)) { throw new IllegalArgumentException("Expected agent-owned object item"); }
		var packet=new RezMultipleAttachmentsFromInv();
		packet.bagentdata.vagentid=new LLUUID(identity.agent()); packet.bagentdata.vsessionid=new LLUUID(identity.session());
		packet.bheaderdata.vcompoundmsgid=LLUUID.random(); packet.bheaderdata.vtotalobjects=new U8(1);
		packet.bheaderdata.vfirstdetachall.value=0;
		var d=new RezMultipleAttachmentsFromInv_bObjectData();
		d.vitemid=new LLUUID(id(item.id())); d.vownerid=new LLUUID(item.owner()); d.vattachmentpt=new U8(0x80);
		d.vitemflags=new U32(item.flags()); d.vgroupmask=new U32(item.groupMask()); d.veveryonemask=new U32(item.everyoneMask());
		d.vnextownermask=new U32(item.nextOwnerMask()); d.vname=PrimPackets.text(item.name()); d.vdescription=PrimPackets.text(item.description());
		packet.bobjectdata=List.of(d); return packet;
	}
}
