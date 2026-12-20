package net.coagulate.JSLBot.Prims;

import java.io.ByteArrayOutputStream;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class TaskInventory {
	private TaskInventory() {}
	private static final Set<String> PERMISSION_FIELDS=Set.of("base_mask","owner_mask","group_mask","everyone_mask",
		"next_owner_mask","owner_id","group_id","group_owned","sale_type","sale_price");
	public record Item(String id,String parent,String asset,String creator,String owner,String group,
	                   int baseMask,int ownerMask,int groupMask,int everyoneMask,int nextOwnerMask,
	                   boolean groupOwned,int type,int inventoryType,int flags,int saleType,int salePrice,
	                   String name,String description,int creationDate) {
		public Item {
			Layout.uuid(id); Layout.uuid(parent); Layout.uuid(creator); Layout.uuid(owner); Layout.uuid(group);
			if (asset!=null) { Layout.uuid(asset); }
			Objects.requireNonNull(name); Objects.requireNonNull(description);
		}
		public boolean script() { return type==10&&inventoryType==10; }
	}
	public static List<Item> parse(String text) {
		if (!text.matches("(?s)\\s*inv_(object|item)\\b.*")) { throw new IllegalArgumentException("Invalid task inventory format"); }
		int braces=0;
		for (String line: text.split("\\r?\\n")) {
			if (line.trim().equals("{")) { braces++; }
			if (line.trim().equals("}")&&--braces<0) { throw new IllegalArgumentException("Unbalanced task inventory"); }
		}
		if (braces!=0) { throw new IllegalArgumentException("Truncated task inventory"); }
		List<Item> result=new ArrayList<>();
		Map<String,String> values=null;
		int depth=0;
		for (String raw: text.split("\\r?\\n")) {
			String line=raw.trim();
			if (line.isEmpty()) { continue; }
			if (line.startsWith("inv_item")) {
				if (values!=null) { throw new IllegalArgumentException("Nested task item"); }
				values=new HashMap<>(); depth=0; continue;
			}
			if (values==null) { continue; }
			if (line.equals("{")) { depth++; continue; }
			if (line.equals("}")) {
				if (--depth<0) { throw new IllegalArgumentException("Unbalanced task inventory"); }
				if (depth==0) { result.add(item(values)); values=null; }
				continue;
			}
			String[] pair=line.split("\\s+",2);
			if (PERMISSION_FIELDS.contains(pair[0])&&(pair.length!=2||values.containsKey(pair[0]))) {
				throw new IllegalArgumentException("Missing/ambiguous task inventory permission field "+pair[0]);
			}
			if (pair.length==2) { values.put(pair[0],pair[1].replaceFirst("\\|$","")); }
		}
		if (values!=null) { throw new IllegalArgumentException("Truncated task inventory"); }
		Set<String> ids=new HashSet<>();
		for (Item i: result) { if (!ids.add(i.id)) { throw new IllegalArgumentException("Duplicate inventory item"); } }
		return List.copyOf(result);
	}
	private static Item item(Map<String,String> v) {
		return new Item(required(v,"item_id"),required(v,"parent_id"),v.get("asset_id"),
		                required(v,"creator_id"),required(v,"owner_id"),required(v,"group_id"),
		                hex(v,"base_mask"),hex(v,"owner_mask"),hex(v,"group_mask"),hex(v,"everyone_mask"),
		                hex(v,"next_owner_mask"),groupOwned(v),
		                assetType(required(v,"type")),inventoryType(required(v,"inv_type")),hex(v,"flags"),
		                sale(required(v,"sale_type")),Integer.parseInt(required(v,"sale_price")),
		                required(v,"name"),required(v,"desc"),Integer.parseInt(required(v,"creation_date")));
	}
	private static String required(Map<String,String> values,String key) {
		String value=values.get(key);
		if (value==null) { throw new IllegalArgumentException("Task inventory missing "+key); }
		return value;
	}
	private static int hex(Map<String,String> v,String key) { return Integer.parseUnsignedInt(required(v,key),16); }
	private static boolean groupOwned(Map<String,String> v) {
		// Legacy viewer exports omit this field when false.
		String value=v.get("group_owned");
		if (value==null||value.equals("0")) { return false; }
		if (value.equals("1")) { return true; }
		throw new IllegalArgumentException("Unknown task inventory group ownership");
	}
	public static int assetType(String name) {
		return switch (name) {
			case "texture"->0; case "sound"->1; case "callcard"->2; case "landmark"->3;
			case "script"->4; case "clothing"->5; case "object"->6; case "notecard"->7; case "category"->8;
			case "lsltext","lsl"->10; case "lslbyte"->11; case "txtr_tga"->12; case "bodypart"->13;
			case "snd_wav"->17; case "img_tga"->18; case "jpeg"->19; case "animatn","animation"->20;
			case "gesture"->21; case "simstate"->22; case "link"->24; case "link_f"->25;
			case "widget"->40; case "person"->45; case "mesh"->49; case "settings"->56;
			case "material"->57; case "gltf"->58; case "glbin"->59;
			default->throw new IllegalArgumentException("Unsupported task asset type "+name);
		};
	}
	public static int inventoryType(String name) {
		return switch (name) {
			case "texture"->0; case "sound"->1; case "callcard"->2; case "landmark"->3;
			case "object"->6; case "notecard"->7; case "category"->8; case "root"->9;
			case "script","lsl","lsltext"->10; case "snapshot"->15; case "attach"->17;
			case "wearable"->18; case "animation"->19; case "gesture"->20; case "mesh"->22;
			case "widget"->23; case "person"->24; case "settings"->25; case "material"->26;
			case "gltf"->27; case "glbin"->28;
			default->throw new IllegalArgumentException("Unsupported task inventory type "+name);
		};
	}
	public static int sale(String name) {
		return switch (name) { case "not"->0; case "orig"->1; case "copy"->2; case "cntn"->3;
			default->throw new IllegalArgumentException("Unknown sale type "+name); };
	}
	public static final class Transfer {
		private final Map<Integer,byte[]> chunks=new TreeMap<>();
		private Integer expected,last;
		private String error;
		public synchronized void accept(int wirePacket,byte[] data) {
			try {
				int packet=wirePacket&0x7fffffff;
				if (packet>8192||data.length>1004) { throw new IllegalArgumentException("Oversized inventory transfer"); }
				if ((wirePacket&0x80000000)!=0) {
					if (last!=null&&last!=packet) { throw new IllegalArgumentException("Conflicting final Xfer packet"); }
					last=packet;
				}
				byte[] old=chunks.putIfAbsent(packet,data.clone());
				if (old!=null&&!Arrays.equals(old,data)) { throw new IllegalArgumentException("Conflicting Xfer duplicate"); }
				if (packet==0) {
					if (data.length<4) { throw new IllegalArgumentException("Missing Xfer length"); }
					expected=ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).getInt();
					if (expected<0||expected>4_000_000) { throw new IllegalArgumentException("Invalid inventory Xfer size"); }
				}
			} catch (IllegalArgumentException e) { error=e.getMessage(); }
			notifyAll();
		}
		public synchronized void abort(String reason) { error=reason; notifyAll(); }
		public synchronized byte[] await(long timeout) {
			long deadline=System.nanoTime()+timeout*1_000_000;
			while (error==null&&(expected==null||last==null||chunks.size()!=last+1)) {
				long left=deadline-System.nanoTime();
				if (left<=0) { throw new IllegalStateException("Task inventory Xfer timed out"); }
				try { wait(Math.max(1,left/1_000_000)); }
				catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Xfer interrupted",e); }
			}
			if (error!=null) { throw new IllegalStateException(error); }
			ByteArrayOutputStream out=new ByteArrayOutputStream();
			for (int i=0;i<=last;i++) {
				byte[] chunk=chunks.get(i);
				if (chunk==null) { throw new IllegalStateException("Missing Xfer chunk "+i); }
				out.write(chunk,i==0?4:0,chunk.length-(i==0?4:0));
			}
			if (out.size()!=expected) { throw new IllegalStateException("Inventory Xfer length mismatch"); }
			return out.toByteArray();
		}
	}
}
