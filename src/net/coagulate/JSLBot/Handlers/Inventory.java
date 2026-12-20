package net.coagulate.JSLBot.Handlers;

import net.coagulate.JSLBot.CommandEvent;
import net.coagulate.JSLBot.Configuration;
import net.coagulate.JSLBot.Handler;
import net.coagulate.JSLBot.JSLBot;
import net.coagulate.JSLBot.JSLBot.CmdHelp;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Messages.ImprovedInstantMessage;
import net.coagulate.JSLBot.Packets.Messages.BulkUpdateInventory;
import net.coagulate.JSLBot.Packets.Messages.GenericMessage;
import net.coagulate.JSLBot.Packets.Messages.LargeGenericMessage;
import net.coagulate.JSLBot.Packets.Messages.RezMultipleAttachmentsFromInv;
import net.coagulate.JSLBot.Packets.Messages.UpdateCreateInventoryItem;
import net.coagulate.JSLBot.Packets.Block;
import net.coagulate.JSLBot.UDPEvent;
import net.coagulate.JSLBot.XMLEvent;
import net.coagulate.JSLBot.Regional;
import net.coagulate.JSLBot.Prims.TaskInventory;
import net.coagulate.JSLBot.Prims.InventoryHandoff;
import net.coagulate.JSLBot.Prims.PrimPackets;
import net.coagulate.JSLBot.Prims.PrimTracking;
import net.coagulate.JSLBot.Packets.Types.*;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.google.gson.GsonBuilder;

import static java.util.logging.Level.SEVERE;

/**
 * Manage the inventory.
 *
 * @author Iain Price
 */
public class Inventory extends Handler implements Runnable {
	
	private final Map<LLUUID,Set<LLUUID>>   inventorytree=new HashMap<>();
			// parent id -> set of descendants - items OR folders
	private final Map<LLUUID,InventoryAtom> inventory    =new HashMap<>();
	private final Set<LLUUID>               downloadqueue=new HashSet<>();
	private volatile boolean                inventorycomplete;
	private final Map<String,CopyReceipt> copyReceipts=new java.util.concurrent.ConcurrentHashMap<>();
	
	
	public Inventory(@Nonnull final JSLBot bot,final Configuration config) {
		super(bot,config);
	}
	
	// ---------- INSTANCE ----------
	@Override
	public void loggedIn() {
		copyReceipts.clear();
		synchronized(inventory) {
			inventorycomplete=false;
			inventorytree.clear();
			inventory.clear();
		}
		downloadqueue.add(bot.getInventoryRoot());
		@Nonnull final Thread t=new Thread(this);
		t.setName("Inventory download thread");
		log.fine("Inventory download initiated.");
		t.start();
	}
	
	/**
	 * Start the inventory downloader thread.
	 */
	@Override
	public void run() {
		while (!downloadqueue.isEmpty()) {
			@Nonnull final Set<LLUUID> download=new HashSet<>(downloadqueue);
			downloadqueue.clear();
			try {
				fetchInventory(download);
			} catch (@Nonnull final IOException e) {
				log.log(SEVERE,"Inventory download incomplete",e);
				return;
			}
			if (inventorytree.isEmpty()) {
				log.fine("Inventory download complete - there is no inventory (?)");
				break;
			}
			final int percent=
					(int)(Math.round((100.0*inventorytree.size())/(inventorytree.size()+downloadqueue.size())));
			log.fine("Inventory download: ["+percent+"%] "+inventorytree.size()+" branches complete, "+
			         downloadqueue.size()+" to go ("+inventory.size()+" elements)");
		}
		log.info("Inventory download complete");
		inventorycomplete=true;
	}
	
	@SuppressWarnings("ConstantConditions")
	private void fetchInventory(@Nonnull final Set<LLUUID> uuids) throws IOException {
		final boolean debugqueries=false;
		@Nonnull final LLSDMap outer=new LLSDMap();
		@Nonnull final LLSD document=new LLSD(outer);
		@Nonnull final LLSDArray array=new LLSDArray();
		outer.put("folders",array);
		// "a body containing a map, with one key - "folders", whose value is an array of maps, each with one key, "folder_id", containing the caterogy you want info about
		// sounds fun
		
		if (debugqueries) {
			System.out.println("Querying "+uuids.size()+" uuids");
		}
		for (final LLUUID uuid: uuids) {
			@Nonnull final LLSDMap map=new LLSDMap();
			map.put("fetch_items",new LLSDBoolean(true));
			map.put("fetch_folders",new LLSDBoolean(true));
			map.put("folder_id",new LLSDUUID(uuid));
			array.add(map);
		}
		
		@Nullable final LLSDMap result=bot.getCAPS().invokeCAPS("FetchInventoryDescendents2","",document);
		readInventoryResponse(result);
	}

	void readInventoryResponse(final LLSDMap result) {
		final boolean debugqueries=false;
		@Nonnull final Set<LLUUID> query=new HashSet<>();
		@Nonnull final LLSDArray folders=(LLSDArray)result.get("folders");
		if (debugqueries) {
			System.out.println("Outer array:"+folders.get().size());
		}
		for (final Atomic a: folders.get()) {
			@Nonnull final LLSDMap innermap=(LLSDMap)a;
			@Nonnull final LLSDArray inneritems=(LLSDArray)innermap.get("items");
			if (debugqueries) {
				System.out.println("Inner items:"+inneritems.get().size());
			}
			for (final Atomic itemmap: inneritems.get()) {
				@Nonnull final LLSDMap item=(LLSDMap)itemmap;
				 // GS DEBUG 
				 //System.out.println("item_id type: " + 
                 //  (item.get("item_id") != null ? item.get("item_id").getClass() : "null"));
				 // Safely extract item_id
				Object itemIdObj = item.get("item_id");
				final LLUUID itemId;
				if (itemIdObj instanceof LLSDUUID) {
					itemId = ((LLSDUUID) itemIdObj).toLLUUID();
				} else if (itemIdObj instanceof LLSDString) {
					itemId = new LLUUID(((LLSDString) itemIdObj).toString());
				} else {
					throw new ClassCastException("Unexpected type for item_id: " +
												 (itemIdObj != null ? itemIdObj.getClass() : "null"));
				}
				//final LLUUID itemId=((LLSDUUID)item.get("item_id")).toLLUUID();
				//System.out.println("parent_id type: " + 
                //  (item.get("parent_id") != null ? item.get("parent_id").getClass() : "null"));
				 // Safely extract parent_id
				Object parentIdObj = item.get("parent_id");
				final LLUUID parentId;
				if (parentIdObj instanceof LLSDUUID) {
					parentId = ((LLSDUUID) parentIdObj).toLLUUID();
				} else if (parentIdObj instanceof LLSDString) {
					parentId = new LLUUID(((LLSDString) parentIdObj).toString());
				} else {
					throw new ClassCastException("Unexpected type for parent_id: " +
												 (parentIdObj != null ? parentIdObj.getClass() : "null"));
				}
				//final LLUUID parentId=((LLSDUUID)item.get("parent_id")).toLLUUID();
				final String name=item.get("name").toString();
				//GSDEBUG
				//System.out.println("asset_id type: " + 
                //   (item.get("asset_id") != null ? item.get("asset_id").getClass() : "null"));
				 // Safely extract asset_id
				Object assetIdObj = item.get("asset_id");
				final LLUUID assetId;
				if (assetIdObj instanceof LLSDUUID) {
					assetId = ((LLSDUUID) assetIdObj).toLLUUID();
				} else if (assetIdObj instanceof LLSDString) {
					assetId = new LLUUID(((LLSDString) assetIdObj).toString());
				} else {
					throw new ClassCastException("Unexpected type for asset_id: " +
												 (assetIdObj != null ? assetIdObj.getClass() : "null"));
				}
				//final LLUUID assetId=((LLSDUUID)item.get("asset_id")).toLLUUID();
				final int type=((LLSDInteger)(item.get("type"))).get();
				final int invType=((LLSDInteger)(item.get("inv_type"))).get();
				final String desc=item.get("desc").toString();
				processItem(itemId,parentId,name,assetId,type,invType,desc,item);
			}
			@Nonnull final LLSDArray innercategories=(LLSDArray)innermap.get("categories");
			if (debugqueries) {
				System.out.println("Inner categories:"+innercategories.get().size());
			}
			for (final Atomic categorymap: innercategories.get()) {
				@Nonnull final LLSDMap category=(LLSDMap)categorymap;
				//System.out.println("---------------");
				//for (String s:item.keys()) { System.out.println(s+"="+item.get(s).toString()); }
				//System.out.println(category.toXML());
				query.add(new LLUUID(category.get("category_id").toString()));
				final int typeDefault=((LLSDInteger)(category.get("type_default"))).get();

				 // GS DEBUG 

				// Safely extract agent_id
				Object agentIdObj = category.get("agent_id");
				final LLUUID agentId;
				if (agentIdObj instanceof LLSDUUID) {
					agentId = ((LLSDUUID) agentIdObj).toLLUUID();
				} else if (agentIdObj instanceof LLSDString) {
					agentId = new LLUUID(((LLSDString) agentIdObj).toString());
				} else {
					throw new ClassCastException("Unexpected type for agent_id: " +
													(agentIdObj != null ? agentIdObj.getClass() : "null"));
				}
				// Safely extract category_id
				Object categoryIdObj = category.get("category_id");
				final LLUUID categoryId;
				if (categoryIdObj instanceof LLSDUUID) {
					categoryId = ((LLSDUUID) categoryIdObj).toLLUUID();
				} else if (categoryIdObj instanceof LLSDString) {
					categoryId = new LLUUID(((LLSDString) categoryIdObj).toString());
				} else {
					throw new ClassCastException("Unexpected type for category_id: " +
													(categoryIdObj != null ? categoryIdObj.getClass() : "null"));
				}

				// Safely extract parent_id
				Object parentIdObj = category.get("parent_id");
				final LLUUID parentId;
				if (parentIdObj instanceof LLSDUUID) {
					parentId = ((LLSDUUID) parentIdObj).toLLUUID();
				} else if (parentIdObj instanceof LLSDString) {
					parentId = new LLUUID(((LLSDString) parentIdObj).toString());
				} else {
					throw new ClassCastException("Unexpected type for parent_id: " +
													(parentIdObj != null ? parentIdObj.getClass() : "null"));
				}
				//final LLUUID agentId=((LLSDUUID)(category.get("agent_id"))).toLLUUID();
				//final LLUUID categoryId=((LLSDUUID)(category.get("category_id"))).toLLUUID();
				//final LLUUID parentId=((LLSDUUID)(category.get("parent_id"))).toLLUUID();

				//End GS DEBUG
				final String name=category.get("name").toString();
				final int version=((LLSDInteger)(category.get("version"))).get();
				processCategory(typeDefault,agentId,categoryId,parentId,name,version);
			}
		}
		if (query.isEmpty()) {
			if (debugqueries) {
				System.out.println("No new queries to generate");
			}
		} else {
			if (debugqueries) {
				System.out.println("Generated new queries:"+query.size());
			}
			downloadqueue.addAll(query);
		}
	}
	
	private InventoryItem processItem(final LLUUID id,
	                         final LLUUID parent,
	                         final String name,
	                         final LLUUID assetid,
	                         final int type,
	                         final int invtype,
	                         final String desc,
	                         final LLSDMap metadata) {
		InventoryItem item=new InventoryItem(id,parent,name,desc,assetid,type,invtype);
		item.metadata=metadata;
		synchronized(inventory) {
			InventoryAtom previous=inventory.put(id,item);
			if (previous instanceof InventoryItem old&&!old.parent.equals(parent)) {
				Set<LLUUID> children=inventorytree.get(old.parent);
				if (children!=null) { children.remove(id); }
			}
			addInventoryChild(parent,id);
		}
		return item;
	}
	
	// ----- Internal Instance -----
	private void processCategory(final int type,
	                             final LLUUID agentid,
	                             final LLUUID id,
	                             final LLUUID parentid,
	                             final String name,
	                             final int version) {
		synchronized(inventory) {
			if (inventory.get(id) instanceof InventoryCategory old&&!java.util.Objects.equals(old.parentid,parentid)) {
				Set<LLUUID> children=inventorytree.get(old.parentid);
				if (children!=null) { children.remove(id); }
			}
			inventory.put(id,new InventoryCategory(type,agentid,id,parentid,name,version));
			addInventoryChild(parentid,id);
		}
	}
	
	private void addInventoryChild(final LLUUID parentid,final LLUUID id) {
		inventorytree.computeIfAbsent(parentid,key->new HashSet<>()).add(id);
	}
	
	@Nonnull
	@CmdHelp(description="Dump inventory map to the console")
	public String inventoryDumpCommand(final CommandEvent event) {
		synchronized(inventory) {
			@Nonnull String map="";
			map=map+inventoryDump(bot.getInventoryRoot(),"");
			System.out.println(map);
			return "Dumped to console.";
		}
	}

	private record CachedFolder(String uuid,String name,int type_default,String parent) {}
	@Nonnull
	@CmdHelp(description="List cached agent-owned folders with UUID, name, type_default and parent; no fetch or writes")
	public String inventoryFoldersCommand(final CommandEvent event) {
		List<CachedFolder> folders;
		boolean complete;
		synchronized(inventory) {
			folders=inventory.values().stream().filter(a->a instanceof InventoryCategory).map(a->(InventoryCategory)a)
				.filter(c->bot.getUUID().equals(c.agentid)).sorted(Comparator.comparing(c->c.id.toUUIDString()))
				.map(c->new CachedFolder(c.id.toUUIDString(),c.name,c.type,c.parentid==null?null:c.parentid.toUUIDString())).toList();
			complete=inventorycomplete;
		}
		return new GsonBuilder().serializeNulls().create().toJson(Map.of("complete",complete,"folders",folders));
	}
	
	@Nonnull
	@CmdHelp(description="Find an item by name")
	public String inventoryFindCommand(final CommandEvent event,
	                                   @Nonnull @JSLBot.Param(description="Substring of item name to find", name="name")
	                                   final String name) {
		synchronized(inventory) {
			if (!inventorycomplete) {
				return "2 - Inventory download is not yet complete";
			}
			StringBuilder output=new StringBuilder();
			if (name==null) {
				return "1 - No search name supplied";
			}
			for (final Map.Entry<LLUUID,InventoryAtom> entry: inventory.entrySet()) {
				final InventoryAtom atom=entry.getValue();
				if (atom instanceof final InventoryItem item) {
					if (item.name==null) {
						System.out.println("An item has a null name (?)");
					}
					if (item.name.toLowerCase().contains(name.toLowerCase())) {
						if (!output.toString().isBlank()) {
							output.append("\n");
						}
						output.append(entry.getKey().toUUIDString()).append(" : ").append(item.name);
					}
				}
			}
			if (output.toString().isBlank()) {
				output=new StringBuilder("1 - No items found containing that substring");
			}
			return output.toString();
		}
	}
	
	@Nonnull
	@CmdHelp(description="Send an inventory item to a recipient")
	public String inventorySendCommand(final CommandEvent event,
	                                   @Nonnull @JSLBot.Param(description="UUID of item to send", name="item")
	                                   final String item,
	                                   @Nonnull
	                                   @JSLBot.Param(description="UUID of avatar to send item to", name="target")
	                                   final String target) {
		if (!inventorycomplete) {
			return "2 - Inventory download is not yet complete";
		}
		final LLUUID itemuuid=new LLUUID(item);
		final LLUUID targetuuid=new LLUUID(target);
		final InventoryItem invitem=inventoryFind(itemuuid);
		if (invitem==null) {
			return "1 - Could not find item by that UUID";
		}
		LLUUID transaction=sendInventoryOffer(invitem,targetuuid);
		return "0 - Inventory transfer message sent; offerTransaction="+transaction.toUUIDString()+
			"; recipient acceptance/delivery unverified";
	}
	
	private InventoryItem inventoryFind(@Nonnull final LLUUID uuid) {
		if (!inventorycomplete) {
			throw new IllegalStateException("Unable to search inventory, not yet completed initial download");
		}
		synchronized(inventory) {
			InventoryAtom atom=inventory.get(uuid);
			return atom instanceof InventoryItem item?item:null;
		}
	}
	
	/**
	 * Send an inventory item to a target UUID.
	 * <p>
	 * This is implemented as an instant message over the primary circuit.
	 *
	 * @param item   InventoryItem of item to send
	 * @param target UUID of avatar to receive item
	 */
	public void sendInventory(@Nonnull final InventoryItem item,@Nonnull final LLUUID target) {
		sendInventoryOffer(item,target);
	}
	private LLUUID sendInventoryOffer(final InventoryItem item,final LLUUID target) {
		final ImprovedInstantMessage im=net.coagulate.JSLBot.Prims.InventoryHandoff.offer(
			new net.coagulate.JSLBot.Prims.PrimPackets.Identity(bot.getUUID().toUUIDString(),bot.getSession().toUUIDString()),
			item.id.toUUIDString(),target.toUUIDString(),item.type,item.name,bot.getUsername());
		bot.send(im,true);
		return im.bmessageblock.vid;
	}
	
	/**
	 * Send an inventory item to a target UUID.
	 * <p>
	 * This is implemented as an instant message over the primary circuit.
	 *
	 * @param itemuuid UUID of item to send
	 * @param target   UUID of avatar to receive item
	 */
	public void sendInventory(@Nonnull final LLUUID itemuuid,@Nonnull final LLUUID target) {
		final InventoryItem item=inventoryFind(itemuuid);
		if (item==null) {
			throw new NullPointerException("Unable to resolve UUID "+itemuuid.toUUIDString());
		}
		sendInventory(item,target);
	}
	
	private void fetchInventory(final LLUUID uuid) throws IOException {
		@Nonnull final Set<LLUUID> uuids=new HashSet<>();
		uuids.add(uuid);
		fetchInventory(uuids);
	}
	
	@Nonnull
	@CmdHelp(description="Dump item data by inventory UUID (see inventoryFind)")
	public String inventoryDetailCommand(final CommandEvent event,
	                                     @Nonnull @JSLBot.Param(description="UUID of item to report on", name="uuid")
	                                     final String uuid) {
		if (!inventorycomplete) {
			return "2 - Inventory download is not yet complete";
		}
		if (uuid==null) {
			return "1 - No UUID supplied";
		}
		final LLUUID lluuid=new LLUUID(uuid);
		final InventoryItem item=inventoryFind(lluuid);
		if (item==null) {
			return "1 - Could not find object by uuid "+lluuid.toUUIDString();
		}
		return item.id.toUUIDString()+"\nName:"+item.name+"\nAssetID:"+item.assetid.toUUIDString()+"\nDescription: "+
		       item.desc+"\nType: "+item.invtype+"/"+item.type;
	}
	
	@Nonnull
	private String inventoryDump(final LLUUID parent,final String prefix) {
		@Nonnull final StringBuilder ret=new StringBuilder();
		final Set<LLUUID> children=inventorytree.get(parent);
		if (children==null||children.isEmpty()) {
			return "";
		}
		for (final LLUUID item: children) {
			ret.append(prefix);
			final InventoryAtom child=inventory.get(item);
			if (child instanceof @Nonnull final InventoryCategory i) {
				ret.append(i.name).append("\n");
				ret.append(inventoryDump(i.id,prefix+"  "));
			}
			if (child instanceof @Nonnull final InventoryItem i) {
				ret.append("-").append(i.name).append(" [").append(i.desc).append("]\n");
			}
		}
		return ret.toString();
	}
	
	public static class InventoryAtom {
	}
	
	public static class InventoryItem extends InventoryAtom {
		public volatile LLSDMap metadata;
		final LLUUID id;
		final LLUUID parent;
		final String name;
		final String desc;
		final LLUUID assetid;
		final int    type;
		final int    invtype;
		
		private InventoryItem(final LLUUID id,
		                      final LLUUID parent,
		                      final String name,
		                      final String desc,
		                      final LLUUID assetid,
		                      final int type,
		                      final int invtype) {
			this.id=id;
			this.parent=parent;
			this.name=name;
			this.desc=desc;
			this.assetid=assetid;
			this.type=type;
			this.invtype=invtype;
		}

		void requireTrashEligible() {
			Atomic groupOwned=((LLSDMap)metadata.get("permissions")).get("is_owner_group");
			if (groupOwned!=null&&(!(groupOwned instanceof LLSDBoolean flag)||flag.get())) {
				throw new IllegalArgumentException("Group-owned item or invalid ownership metadata; no delete");
			}
			if (type==24||type==25) { throw new IllegalArgumentException("Inventory links are not deleted or followed"); }
			if (type==5||type==13||invtype==18) { throw new IllegalArgumentException("Cannot verify wearable clothing/body parts are unworn"); }
			// Only recognized item types. Never infer that a folder or an unknown type is unworn.
			boolean supported=switch (type) {
				case 0 -> invtype==0||invtype==15; // texture or snapshot
				case 1,2,3,7,10 -> invtype==type; // sound, calling card, landmark, notecard, LSL
				case 6 -> invtype==6||invtype==17; // object or attachment
				case 20 -> invtype==19; // animation
				case 49 -> invtype==22; // mesh
				case 56,57,58,59 -> invtype==type-31; // settings, material, glTF
				default -> false;
			};
			if (!supported) { throw new IllegalArgumentException("Unsupported or ambiguous inventory item type "+type+"/"+invtype); }
		}
	}

	public TaskInventory.Item primItem(LLUUID id) throws IOException {
		InventoryItem item=inventoryFind(id);
		if (item==null||item.metadata==null) {
			item=cachePrimResponse(id,requestPrimItem(id));
		}
		return primItemDetails(item);
	}
	private static TaskInventory.Item primItemDetails(InventoryItem item) throws IOException {
		LLSDMap data=item.metadata,p=(LLSDMap)data.get("permissions"),sale=(LLSDMap)data.get("sale_info");
		if (p==null||sale==null) { throw new IOException("Agent inventory permission/sale metadata missing"); }
		return new TaskInventory.Item(item.id.toUUIDString(),item.parent.toUUIDString(),
		       item.assetid.toUUIDString(),primUUID(p,"creator_id"),primUUID(p,"owner_id"),
		       primUUID(p,"group_id"),integer(p,"base_mask"),integer(p,"owner_mask"),integer(p,"group_mask"),
		       integer(p,"everyone_mask"),integer(p,"next_owner_mask"),
		       p.get("is_owner_group") instanceof LLSDBoolean b&&b.get(),item.type,item.invtype,integer(data,"flags"),
		       integer(sale,"sale_type"),integer(sale,"sale_price"),item.name,item.desc,integer(data,"created_at"));
	}
	public static class ItemUnavailableException extends IOException {
			public ItemUnavailableException(String message) { super(message); }
	}
	public TaskInventory.Item refreshPrimItem(LLUUID id) throws IOException {
		return primItemDetails(refreshInventoryItem(id));
	}
	InventoryItem refreshInventoryItem(LLUUID id) throws IOException {
		net.coagulate.JSLBot.Prims.InventoryHandoff.id(id.toUUIDString());
		synchronized(inventory) {
			if (!inventorycomplete) { throw new IllegalStateException("Inventory download incomplete"); }
			if (inventory.get(id) instanceof InventoryCategory) { throw new IOException("UUID identifies an inventory folder, not an item"); }
		}
		LLUUID session=bot.getSession();
		var region=bot.getRegional();
		LLSDMap response=requestPrimItem(id);
		synchronized(inventory) {
			if (session==null||!session.equals(bot.getSession())||region!=bot.getRegional()||!inventorycomplete) { throw new IOException("Connection changed during inventory refresh"); }
			if (inventory.get(id) instanceof InventoryCategory) { throw new IOException("Inventory item/category identity collision"); }
			return cachePrimResponse(id,response);
		}
	}
	public TaskInventory.Item refreshOfferItem(LLUUID id) throws IOException {
		refreshPrimItem(id); return checkedOfferItem(id);
	}
	public TaskInventory.Item checkedOfferItem(LLUUID id) throws IOException {
		InventoryItem cached=inventoryFind(id);
		if (cached==null||cached.metadata==null||!(cached.metadata.get("permissions") instanceof LLSDMap permissions)) {
			throw new IOException("Checked offer permission metadata unknown; no offer sent");
		}
		Atomic groupOwned=permissions.get("is_owner_group");
		if (groupOwned!=null&&!(groupOwned instanceof LLSDBoolean)) {
			throw new IOException("Checked offer group ownership observation invalid; no offer sent");
		}
		// An absent group flag is compatible with affirmative ownership by the authenticated agent.
		return primItem(id);
	}
	protected LLSDMap requestPrimItem(LLUUID id) throws IOException {
			LLSDMap request=new LLSDMap(),entry=new LLSDMap();
			entry.put("item_id",new LLSDUUID(id)); entry.put("owner_id",new LLSDUUID(bot.getUUID()));
			LLSDArray items=new LLSDArray(); items.add(entry); request.put("items",items);
			return bot.getCAPS().invokeCAPS("FetchInventory2","",new LLSD(request));
	}
	private InventoryItem cachePrimResponse(LLUUID id,LLSDMap reply) throws IOException {
			if (reply==null||!(reply.get("items") instanceof LLSDArray found)) { throw new IOException("Invalid FetchInventory2 response"); }
			if (found.get().isEmpty()) { throw new ItemUnavailableException("Inventory item not delivered/available: "+id.toUUIDString()); }
			LLSDMap data=null;
			LLUUID companion=null;
			for (Atomic raw:found.get()) {
				if (!(raw instanceof LLSDMap row)) { throw new IOException("Malformed FetchInventory2 item"); }
				requireAgentItem(row);
				LLUUID returned=new LLUUID(primUUID(row,"item_id"));
				if (id.equals(returned)&&data==null) { data=row; }
				else if (!id.equals(returned)&&companion==null) { companion=returned; }
				else { throw new IOException("Unexpected/duplicate inventory item response; cache unchanged"); }
			}
			// A link fetch may also carry its target, in either order. Never cache or substitute the companion.
			if (data==null||companion!=null&&(integer(data,"type")!=24||companion.equals(new LLUUID())||
			    !companion.equals(new LLUUID(primUUID(data,"asset_id"))))) {
				throw new IOException("FetchInventory2 returned a different item; cache unchanged");
			}
			if (!(data.get("name") instanceof LLSDString name)||!(data.get("desc") instanceof LLSDString desc)) {
				throw new IOException("Returned inventory item is missing labels; cache unchanged");
			}
			return processItem(id,new LLUUID(primUUID(data,"parent_id")),name.toString(),
				new LLUUID(primUUID(data,"asset_id")),integer(data,"type"),integer(data,"inv_type"),desc.toString(),data);
	}
	private void requireAgentItem(LLSDMap row) throws IOException {
		if (!(row.get("permissions") instanceof LLSDMap permissions)||
		    !bot.getUUID().equals(new LLUUID(primUUID(permissions,"owner_id")))) {
			throw new IOException("Returned inventory item is not owned by the bot; cache unchanged");
		}
	}

	private InventoryCategory currentOutfitFolder() throws IOException {
		synchronized(inventory) {
			if (!inventorycomplete) { throw new IOException("Inventory download incomplete; Current Outfit unknown"); }
			LLUUID root=bot.getInventoryRoot();
			if (root==null||root.equals(new LLUUID())) { throw new IOException("Inventory root unavailable"); }
			InventoryCategory cof=null;
			for (InventoryAtom atom:inventory.values()) {
				if (atom instanceof InventoryCategory folder&&folder.type==46&&bot.getUUID().equals(folder.agentid)) {
					if (cof!=null||!folder.parentid.equals(root)||folder.id.equals(root)||folder.id.equals(new LLUUID())) {
						throw new IOException("Ambiguous or invalid system Current Outfit folder");
					}
					cof=folder;
				}
			}
			if (cof==null) { throw new IOException("Bot-owned system Current Outfit folder unavailable"); }
			return cof;
		}
	}
	record OutfitEntry(String link,String target,String linkName,String targetName,String resolution) {}
	record Outfit(String folder,Integer version,long observedAtMillis,List<OutfitEntry> entries) {}
	private record OutfitTarget(int type,String name,String status,LLSDMap data) {
		OutfitTarget(String failure) { this(-1,null,failure,null); }
	}

	public boolean downloadComplete() { return inventorycomplete; }
	public record LoginAdds(Map<String,RezMultipleAttachmentsFromInv> adds,List<String> skipped) {}
	public LoginAdds prepareLoginAdds(PrimPackets.Identity identity,Runnable checkConnection) throws IOException {
		Map<String,LLSDMap> targets=new HashMap<>();
		var outfit=readCurrentOutfit(checkConnection,targets);
		Map<String,RezMultipleAttachmentsFromInv> adds=new LinkedHashMap<>();
		Set<String> seen=new HashSet<>();
		List<String> skipped=new ArrayList<>();
		for (var entry:outfit.entries()) {
			if (entry.link()==null||!entry.resolution().equals("resolved")) {
				skipped.add((entry.link()==null?entry.target():entry.link())+":"+entry.resolution()); continue;
			}
			if (!seen.add(entry.target())) { continue; }
			try {
				var item=metadataItem(targets.get(entry.target()),false);
				if (!item.id().equalsIgnoreCase(entry.target())) { throw new IOException("Target changed"); }
				adds.put(entry.target(),InventoryHandoff.loginAdd(identity,item));
			} catch (IOException|IllegalArgumentException e) { skipped.add(entry.target()+":invalid-or-unavailable-object"); }
		}
		checkConnection.run();
		return new LoginAdds(Collections.unmodifiableMap(adds),List.copyOf(skipped));
	}

	Outfit readCurrentOutfit(Runnable checkConnection) throws IOException {
		return readCurrentOutfit(checkConnection,null);
	}
	private Outfit readCurrentOutfit(Runnable checkConnection,Map<String,LLSDMap> objectTargets) throws IOException {
		checkConnection.run();
		InventoryCategory cof=currentOutfitFolder();
		LLSDMap response;
		try { response=requestPrimFolder(cof.id); }
		catch (IOException e) { throw new IOException("Current Outfit folder request failed; no fresh listing"); }
		checkConnection.run();
		LLSDMap folder=exactPrimFolder(cof.id,response);
		long observedAt=System.currentTimeMillis();
		long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
		if (folder.get("owner_id")!=null&&!bot.getUUID().equals(new LLUUID(primUUID(folder,"owner_id")))) {
			throw new IOException("Current Outfit folder reply owner mismatch");
		}
		Map<String,LLSDMap> direct=new LinkedHashMap<>(),bundled=new HashMap<>();
		Set<String> ids=new HashSet<>(),linked=new HashSet<>();
		for (Atomic raw:((LLSDArray)folder.get("items")).get()) {
			if (!(raw instanceof LLSDMap row)) { throw new IOException("Malformed Current Outfit item"); }
			String id=primUUID(row,"item_id");
			if (!ids.add(id)||new LLUUID(id).equals(new LLUUID())) { throw new IOException("Ambiguous Current Outfit item identity"); }
			requireAgentItem(row);
			if (cof.id.equals(new LLUUID(primUUID(row,"parent_id")))) {
				direct.put(id,row);
				if (integer(row,"type")==24) { linked.add(primUUID(row,"asset_id")); }
			} else { bundled.put(id,row); }
		}
		if (!linked.containsAll(bundled.keySet())) { throw new IOException("Unexpected nonmember in Current Outfit reply"); }
		Integer version=folder.get("version")==null?null:integer(folder,"version");
		int subfolders=0;
		for (Atomic category:((LLSDArray)folder.get("categories")).get()) {
			if (!(category instanceof LLSDMap row)) { throw new IOException("Malformed Current Outfit subfolder"); }
			if (cof.id.equals(new LLUUID(primUUID(row,"parent_id")))) { subfolders++; }
		}
		if (version!=null&&(version<0||version<cof.version)) {
			throw new IOException("Stale Current Outfit version "+version+" (cached "+cof.version+")");
		}
		if (folder.get("descendents")!=null) {
			int expected=integer(folder,"descendents"),actual=direct.size()+subfolders;
			if (expected!=actual) { throw new IOException("Incomplete Current Outfit listing: expected "+expected+" direct members, received "+actual); }
		}
		Map<String,OutfitTarget> targets=new HashMap<>();
		List<OutfitEntry> entries=new ArrayList<>();
		for (var member:direct.entrySet()) {
			String id=member.getKey(); LLSDMap row=member.getValue(); int type=integer(row,"type");
			if (type!=24&&type!=6) { continue; } // Do not traverse folder links or report non-object direct members.
			if (!(row.get("name") instanceof LLSDString name)) { throw new IOException("Missing Current Outfit item name"); }
			if (type==6) { entries.add(new OutfitEntry(null,id,null,name.toString(),"direct-object")); continue; }
			String target=primUUID(row,"asset_id");
			OutfitTarget resolved=targets.get(target);
			if (resolved==null) {
				checkConnection.run();
				resolved=resolveOutfitTarget(new LLUUID(target),bundled.getOrDefault(target,direct.get(target)),deadline);
				targets.put(target,resolved);
			}
			String status=switch (resolved.type()) {
				case 6 -> "resolved";
				case 24,25 -> "nested-link-not-followed";
				case -1 -> resolved.status().equals("resolved")?"unknown-target-type":resolved.status();
				default -> null;
			};
			if (status!=null) {
				entries.add(new OutfitEntry(id,target,name.toString(),resolved.name(),status));
				if (objectTargets!=null&&resolved.type()==6) { objectTargets.put(target,resolved.data()); }
			}
		}
		checkConnection.run();
		var current=currentOutfitFolder();
		if (!current.id.equals(cof.id)||current.version!=cof.version) { throw new IOException("Current Outfit folder changed during inspection"); }
		return new Outfit(cof.id.toUUIDString(),version,observedAt,List.copyOf(entries));
	}
	private OutfitTarget resolveOutfitTarget(LLUUID id,LLSDMap included,long deadline) throws IOException {
		if (id.equals(new LLUUID())) { return new OutfitTarget("missing-target-id"); }
		if (included!=null) {
			if (!(included.get("name") instanceof LLSDString label)) { throw new IOException("Missing bundled target name"); }
			return new OutfitTarget(integer(included,"type"),label.toString(),"resolved",included);
		}
		if (System.nanoTime()-deadline>=0) { return new OutfitTarget("target-read-budget-expired"); }
		try {
			InventoryItem exact=refreshInventoryItem(id);
			return new OutfitTarget(exact.type,exact.name,"resolved",exact.metadata);
		} catch (ItemUnavailableException e) { return new OutfitTarget("target-unavailable"); }
		catch (IOException e) { return new OutfitTarget("target-read-unverified"); }
	}
	/** Resolve only the authenticated agent's system Trash. Reject stale or already trashed sources. */
	LLUUID trashDestination(InventoryItem source) {
		synchronized(inventory) {
			if (!inventorycomplete||inventory.get(source.id)!=source) { throw new IllegalStateException("Inventory changed during delete preflight"); }
			LLUUID root=bot.getInventoryRoot(),agent=bot.getUUID(),trash=null;
			if (root==null||root.equals(new LLUUID())) { throw new IllegalStateException("Inventory root unavailable"); }
			for (InventoryAtom atom:inventory.values()) {
				if (atom instanceof InventoryCategory folder&&folder.type==14&&agent.equals(folder.agentid)) {
					if (trash!=null||!folder.parentid.equals(root)||folder.id.equals(root)||folder.id.equals(new LLUUID())) {
						throw new IllegalStateException("Ambiguous or invalid system Trash folder");
					}
					trash=folder.id;
				}
			}
			if (trash==null) { throw new IllegalStateException("Bot-owned system Trash folder unavailable"); }
			Set<LLUUID> seen=new HashSet<>();
			for (LLUUID parent=source.parent;!parent.equals(root);) {
				if (parent.equals(trash)) { throw new IllegalArgumentException("Item is already in Trash; permanent deletion is not supported"); }
				if (!seen.add(parent)||!(inventory.get(parent) instanceof InventoryCategory folder)||!agent.equals(folder.agentid)) {
					throw new IllegalStateException("Cannot verify item's bot-owned folder path");
				}
				parent=folder.parentid;
			}
			return trash;
		}
	}
	public void requireOwnedFolder(LLUUID id) {
			inventoryFind(id);
			synchronized(inventory) {
				if (!(inventory.get(id) instanceof InventoryCategory folder)||!folder.agentid.equals(bot.getUUID())||
				    (folder.type!=6&&folder.type!=-1)) {
					throw new IllegalArgumentException("Choose a cached bot-owned Objects/custom inventory folder");
				}
			}
	}
	protected LLSDMap requestPrimFolder(LLUUID id) throws IOException {
		LLSDMap request=new LLSDMap(),folder=new LLSDMap(); LLSDArray folders=new LLSDArray();
		folder.put("folder_id",new LLSDUUID(id)); folder.put("fetch_items",new LLSDBoolean(true));
		folder.put("owner_id",new LLSDUUID(bot.getUUID())); folder.put("sort_order",new LLSDInteger(0));
		folder.put("fetch_folders",new LLSDBoolean(true)); folders.add(folder); request.put("folders",folders);
		return bot.getCAPS().invokeCAPS("FetchInventoryDescendents2","",new LLSD(request));
	}
	private LLSDMap exactPrimFolder(LLUUID id,LLSDMap response) throws IOException {
		if (response==null||!(response.get("folders") instanceof LLSDArray folders)||folders.get().size()!=1||
		    !(folders.get().get(0) instanceof LLSDMap folder)||!id.equals(new LLUUID(primUUID(folder,"folder_id")))||
		    !(folder.get("items") instanceof LLSDArray)||!(folder.get("categories") instanceof LLSDArray)) {
			throw new IOException("Exact inventory folder response unavailable");
		}
		return folder;
	}
	public List<net.coagulate.JSLBot.Prims.TaskInventory.Item> refreshPrimFolderItems(LLUUID id) throws IOException {
		return refreshFolderItems(id,true);
	}
	public List<TaskInventory.Item> refreshAgentFolderItems(LLUUID id) throws IOException {
		return refreshFolderItems(id,false);
	}
	private List<TaskInventory.Item> refreshFolderItems(LLUUID id,boolean exclusive) throws IOException {
		requireOwnedFolder(id); LLUUID session=bot.getSession(); var region=bot.getRegional();
		LLSDMap response=requestPrimFolder(id),folder=exactPrimFolder(id,response);
		if (!session.equals(bot.getSession())||region!=bot.getRegional()) { throw new IOException("Connection changed during folder refresh"); }
		readInventoryResponse(response);
		List<net.coagulate.JSLBot.Prims.TaskInventory.Item> result=new ArrayList<>(); Set<String> seen=new HashSet<>();
		for (Atomic raw:((LLSDArray)folder.get("items")).get()) {
			if (!(raw instanceof LLSDMap item)) { throw new IOException("Malformed folder item"); }
			LLUUID uuid=new LLUUID(primUUID(item,"item_id"));
			var value=primItem(uuid);
			if (!value.parent().equalsIgnoreCase(id.toUUIDString())||!value.owner().equalsIgnoreCase(bot.getUUID().toUUIDString())||
			    !seen.add(value.id().toLowerCase(Locale.ROOT))) { throw new IOException("Ambiguous/unowned folder item binding"); }
			result.add(value);
		}
		if (exclusive&&!((LLSDArray)folder.get("categories")).get().isEmpty()) { throw new IOException("Backup folder contains unexpected subfolders"); }
		return List.copyOf(result);
	}
	public final class CopyReceipt implements AutoCloseable {
		private final String transaction,name,description,agent,session;
		private final LLUUID folder;
		private final Regional region;
		private final Set<String> prior,priorFolder;
		private final Map<String,Set<String>> foreign=new HashMap<>();
		private final Map<String,TaskInventory.Item> arrived=new HashMap<>();
		private boolean sent;
		private String failure,binding="transaction";
		private CopyReceipt(LLUUID transaction,LLUUID folder,String name,String description,List<TaskInventory.Item> baseline) {
			this.transaction=transaction.toUUIDString().toLowerCase(Locale.ROOT); this.folder=folder; this.name=name; this.description=description;
			agent=bot.getUUID().toUUIDString(); session=bot.getSession().toUUIDString(); region=bot.getRegional();
			priorFolder=new HashSet<>(); for (TaskInventory.Item item:baseline) { priorFolder.add(item.id().toLowerCase(Locale.ROOT)); }
			prior=new HashSet<>(priorFolder);
			synchronized(inventory) { for (LLUUID id:inventory.keySet()) { prior.add(id.toUUIDString().toLowerCase(Locale.ROOT)); } }
		}
		private boolean current() {
			return region==bot.getRegional()&&bot.getSession()!=null&&session.equalsIgnoreCase(bot.getSession().toUUIDString())&&
				bot.getUUID()!=null&&agent.equalsIgnoreCase(bot.getUUID().toUUIDString());
		}
		public synchronized void markSent() {
			if (!current()) { throw new IllegalStateException("Connection changed before inventory receipt"); }
			sent=true;
		}
		private void validate(TaskInventory.Item item) throws IOException {
			if (prior.contains(item.id().toLowerCase(Locale.ROOT))||!item.parent().equalsIgnoreCase(folder.toUUIDString())||
			    !item.owner().equalsIgnoreCase(agent)||item.groupOwned()||item.type()!=6||item.inventoryType()!=6||
			    !item.name().equals(name)||!item.description().equals(description)) {
				throw new IOException("Inventory item identity/owner/folder/type/name binding unavailable; candidate="+item.id());
			}
		}
		private synchronized void observe(String tx,TaskInventory.Item item) throws IOException {
			if (!sent||!current()) { return; }
			if (!transaction.equalsIgnoreCase(tx)) {
				if (!tx.equals("00000000-0000-0000-0000-000000000000")&&item.parent().equalsIgnoreCase(folder.toUUIDString())) {
					foreign.computeIfAbsent(item.id().toLowerCase(Locale.ROOT),ignored->new TreeSet<>()).add(tx.toLowerCase(Locale.ROOT));
				}
				return;
			}
			try {
				validate(item);
				TaskInventory.Item previous=arrived.putIfAbsent(item.id().toLowerCase(Locale.ROOT),item);
				if (arrived.size()>1||previous!=null&&!previous.equals(item)) {
					throw new IOException("Ambiguous transaction items; candidates="+new TreeSet<>(arrived.keySet()));
				}
			} catch (IOException e) { failure=e.getMessage(); throw e; }
		}
		public synchronized TaskInventory.Item item() throws IOException {
			if (!current()) { throw new IOException("Connection changed during inventory receipt"); }
			if (failure!=null) { throw new IOException(failure); }
			for (String id:arrived.keySet()) {
				if (foreign.containsKey(id)) {
					throw new IOException("Conflicting foreign transaction(s) for candidate "+id+": "+foreign.get(id));
				}
			}
			return arrived.isEmpty()?null:arrived.values().iterator().next();
		}
		public synchronized TaskInventory.Item fallback(List<TaskInventory.Item> items) throws IOException {
			TaskInventory.Item correlated=item(); if (correlated!=null) { return correlated; }
			Set<String> now=new HashSet<>(); List<TaskInventory.Item> added=new ArrayList<>();
			for (TaskInventory.Item item:items) {
				String id=item.id().toLowerCase(Locale.ROOT); now.add(id);
				if (!prior.contains(id)) { added.add(item); }
			}
			List<String> candidates=added.stream().map(value->value.id().toLowerCase(Locale.ROOT)).sorted().toList();
			if (!now.containsAll(priorFolder)) { throw new IOException("Folder baseline changed; candidates="+candidates); }
			if (added.isEmpty()) { throw new IOException("Folder arrival absent; candidates=[]"); }
			if (added.size()>1) {
				Map<String,Set<String>> conflicts=new TreeMap<>();
				for (String id:candidates) { if (foreign.containsKey(id)) { conflicts.put(id,foreign.get(id)); } }
				throw new IOException("Multiple new folder candidates; candidates="+candidates+"; foreign transactions="+conflicts);
			}
			String id=candidates.get(0);
			if (foreign.containsKey(id)) {
				throw new IOException("Foreign transaction(s) for candidate "+id+": "+foreign.get(id));
			}
			validate(added.get(0)); binding="exclusive-folder-arrival";
			arrived.put(added.get(0).id().toLowerCase(Locale.ROOT),added.get(0)); return added.get(0);
		}
		public String binding() { return binding; }
		public synchronized void close() { sent=false; copyReceipts.remove(transaction,this); }
	}
	public CopyReceipt beginCopy(LLUUID transaction,LLUUID folder,String name,String description) throws IOException {
		requireOwnedFolder(folder); LLUUID session=bot.getSession(); Regional region=bot.getRegional();
		List<TaskInventory.Item> baseline=refreshAgentFolderItems(folder);
		if (region!=bot.getRegional()||!session.equals(bot.getSession())) { throw new IOException("Connection changed during take-copy preflight"); }
		CopyReceipt receipt=new CopyReceipt(transaction,folder,name,description,baseline);
		if (copyReceipts.putIfAbsent(receipt.transaction,receipt)!=null) { throw new IOException("Copy transaction already active"); }
		return receipt;
	}
	public void bulkUpdateInventoryUDPImmediate(UDPEvent event) throws IOException {
		BulkUpdateInventory packet=(BulkUpdateInventory)event.body();
		if (!currentUpdate(event.region(),packet.bagentdata.vagentid)) { return; }
		List<InventoryCategory> folders=new ArrayList<>();
		if (packet.bfolderdata!=null) {
			for (var block:packet.bfolderdata) {
				if (!block.vfolderid.equals(new LLUUID())) {
					folders.add(new InventoryCategory(block.vtype.value,packet.bagentdata.vagentid,block.vfolderid,
						block.vparentid,PrimTracking.string(block.vname.value),-1));
				}
			}
		}
		inventoryUpdate(packet.bagentdata.vtransactionid,packet.bitemdata,folders);
	}
	private boolean currentUpdate(Regional region,LLUUID agent) {
		return region==bot.getRegional()&&agent!=null&&agent.equals(bot.getUUID());
	}
	public void updateCreateInventoryItemUDPImmediate(UDPEvent event) throws IOException {
		UpdateCreateInventoryItem packet=(UpdateCreateInventoryItem)event.body();
		if (!currentUpdate(event.region(),packet.bagentdata.vagentid)||packet.bagentdata.vsimapproved.value==0) { return; }
		inventoryUpdate(packet.bagentdata.vtransactionid,packet.binventorydata,List.of());
	}
	// Service reads must not block the circuit or EventQueue receive threads.
	public void updateCreateInventoryItemUDPDelayed(UDPEvent event) throws IOException {
		UpdateCreateInventoryItem packet=(UpdateCreateInventoryItem)event.body();
		if (!currentUpdate(event.region(),packet.bagentdata.vagentid)||packet.bagentdata.vsimapproved.value!=0) { return; }
		reconcileCreation(packet.bagentdata.vtransactionid.toUUIDString(),packet.binventorydata==null?List.of():
			packet.binventorydata.stream().map(block->block.vitemid).toList());
	}
	public void bulkUpdateInventoryXMLImmediate(XMLEvent event) throws IOException {
		inventoryUpdateXML(event,"ItemData",false);
	}
	public void updateCreateInventoryItemXMLImmediate(XMLEvent event) throws IOException {
		inventoryUpdateXML(event,"InventoryData",true);
	}
	public void updateCreateInventoryItemXMLDelayed(XMLEvent event) throws IOException {
		if (event.region()!=bot.getRegional()||!(event.body() instanceof LLSDMap body)) { return; }
		LLSDMap agent=body.singleBlock("AgentData");
		if (!(agent.get("SimApproved") instanceof LLSDBoolean approved)||approved.get()||
			!bot.getUUID().equals(new LLUUID(primUUID(agent,"AgentID")))) { return; }
		List<LLUUID> ids=new ArrayList<>();
		for (LLSDMap row:rows(body,"InventoryData")) { ids.add(new LLUUID(primUUID(row,"ItemID"))); }
		reconcileCreation(primUUID(agent,"TransactionID"),ids);
	}
	private void reconcileCreation(String transaction,List<LLUUID> ids) throws IOException {
		Set<LLUUID> candidates=new LinkedHashSet<>(ids);
		candidates.remove(new LLUUID());
		if (candidates.isEmpty()) {
			log.warning("Inventory creation approval ambiguous; no item ID to verify, outcome unknown");
			return;
		}
		log.warning("Inventory creation approval ambiguous; verifying against inventory service");
		for (LLUUID id:candidates) {
			try {
				TaskInventory.Item item=refreshPrimItem(id);
				for (CopyReceipt receipt:copyReceipts.values()) { receipt.observe(transaction,item); }
			} catch (ItemUnavailableException e) {
				log.warning("Inventory creation still unobserved; outcome unknown");
			}
		}
	}
	private static List<LLSDMap> rows(LLSDMap body,String key) throws IOException {
		if (!body.containsKey(key)) { return List.of(); }
		if (!(body.get(key) instanceof LLSDArray blocks)) { throw new IOException("Invalid inventory array: "+key); }
		List<LLSDMap> result=new ArrayList<>();
		for (Atomic node:blocks) {
			if (!(node instanceof LLSDMap block)) { throw new IOException("Invalid inventory block: "+key); }
			result.add(block);
		}
		return result;
	}
	public void genericMessageUDPImmediate(UDPEvent event) throws IOException {
		GenericMessage packet=(GenericMessage)event.body();
		if (!currentUpdate(event.region(),packet.bagentdata.vagentid)||
			!"BulkUpdateInventory".equals(PrimTracking.string(packet.bmethoddata.vmethod.value))) { return; }
		if (packet.bparamlist==null||packet.bparamlist.size()!=1) { throw new IOException("Expected one bulk inventory parameter"); }
		genericBulk(packet.bagentdata.vtransactionid.toUUIDString(),packet.bparamlist.get(0).vparameter.value);
	}
	public void largeGenericMessageUDPImmediate(UDPEvent event) throws IOException {
		LargeGenericMessage packet=(LargeGenericMessage)event.body();
		if (!currentUpdate(event.region(),packet.bagentdata.vagentid)||
			!"BulkUpdateInventory".equals(PrimTracking.string(packet.bmethoddata.vmethod.value))) { return; }
		if (packet.bparamlist==null||packet.bparamlist.size()!=1) { throw new IOException("Expected one bulk inventory parameter"); }
		genericBulk(packet.bagentdata.vtransactionid.toUUIDString(),packet.bparamlist.get(0).vparameter.value);
	}
	public void largeGenericMessageXMLImmediate(XMLEvent event) throws IOException { genericMessageXMLImmediate(event); }
	public void genericMessageXMLImmediate(XMLEvent event) throws IOException {
		if (event.region()!=bot.getRegional()||!(event.body() instanceof LLSDMap body)) { return; }
		LLSDMap agent=body.singleBlock("AgentData");
		if (!bot.getUUID().equals(new LLUUID(primUUID(agent,"AgentID")))||
			!"BulkUpdateInventory".equals(PrimTracking.string(genericBytes(body.singleBlock("MethodData").get("Method"))))) { return; }
		String tx=agent.containsKey("TransactionID")?primUUID(agent,"TransactionID"):new LLUUID().toUUIDString();
		genericBulk(tx,genericBytes(body.singleBlock("ParamList").get("Parameter")));
	}
	private static byte[] genericBytes(Atomic value) throws IOException {
		if (value instanceof LLSDString text) { return text.toString().getBytes(StandardCharsets.UTF_8); }
		if (value instanceof LLSDBinary binary) {
			try { return binary.toByte(); }
			catch (IllegalArgumentException e) { throw new IOException("Invalid generic inventory binary",e); }
		}
		throw new IOException("Missing generic inventory parameter");
	}
	private List<InventoryCategory> bulkFolders(LLSDMap body,boolean generic) throws IOException {
		List<InventoryCategory> folders=new ArrayList<>();
		for (LLSDMap row:rows(body,generic?"folder_data":"FolderData")) {
			String key=generic?(row.containsKey("category_id")?"category_id":"folder_id"):"FolderID";
			LLUUID id=new LLUUID(primUUID(row,key));
			if (id.equals(new LLUUID())) { continue; }
			if (row.containsKey("agent_id")&&!bot.getUUID().equals(new LLUUID(primUUID(row,"agent_id")))) {
				throw new IOException("Foreign inventory folder");
			}
			LLUUID parent=new LLUUID(primUUID(row,generic?"parent_id":"ParentID"));
			if (!(row.get(generic?"name":"Name") instanceof LLSDString name)) { throw new IOException("Missing inventory folder name"); }
			int type=integer(row,generic?(row.containsKey("type_default")?"type_default":"type"):"Type");
			int version=row.containsKey("version")?integer(row,"version"):-1;
			folders.add(new InventoryCategory(type,bot.getUUID(),id,parent,name.toString(),version));
		}
		return folders;
	}
	private void genericBulk(String transaction,byte[] parameter) throws IOException {
		LLSDMap body=LLSDNotation.parseMap(parameter);
		if (!body.containsKey("item_data")&&!body.containsKey("folder_data")) { throw new IOException("Missing generic bulk data"); }
		List<LLSDMap> items=new ArrayList<>();
		for (LLSDMap item:rows(body,"item_data")) {
			if (!bot.getUUID().equals(new LLUUID(primUUID(item,"agent_id")))) { throw new IOException("Foreign generic inventory item"); }
			if (new LLUUID(primUUID(item,"item_id")).equals(new LLUUID())) { continue; }
			requireAgentItem(item);
			if (!(item.get("permissions") instanceof LLSDMap permissions)||!(item.get("sale_info") instanceof LLSDMap sale)) {
				throw new IOException("Incomplete generic inventory metadata");
			}
			if (!permissions.containsKey("is_owner_group")) { permissions.put("is_owner_group",new LLSDBoolean(false)); }
			for (String mask:List.of("base_mask","owner_mask","group_mask","everyone_mask","next_owner_mask")) {
				permissions.put(mask,new LLSDInteger(inventoryWireInteger(permissions,mask)));
			}
			item.put("flags",new LLSDInteger(inventoryWireInteger(item,"flags")));
			try {
				if (item.get("type") instanceof LLSDString type) { item.put("type",new LLSDInteger(TaskInventory.assetType(type.toString()))); }
				if (item.get("inv_type") instanceof LLSDString type) { item.put("inv_type",new LLSDInteger(TaskInventory.inventoryType(type.toString()))); }
				if (sale.get("sale_type") instanceof LLSDString type) { sale.put("sale_type",new LLSDInteger(TaskInventory.sale(type.toString()))); }
			} catch (IllegalArgumentException e) { throw new IOException("Invalid generic inventory type",e); }
			if (!item.containsKey("asset_id")&&item.containsKey("shadow_id")) {
				primUUID(item,"shadow_id");
				item.put("asset_id",new LLSDUUID());
			}
			items.add(item);
		}
		publishInventoryItems(transaction,items,bulkFolders(body,true));
	}
	private void inventoryUpdateXML(XMLEvent event,String itemBlock,boolean approvalRequired) throws IOException {
		if (event.region()!=bot.getRegional()) { return; }
		if (!(event.body() instanceof LLSDMap body)) { throw new IOException("Inventory EventQueue body unavailable"); }
		LLSDMap agent=body.singleBlock("AgentData");
		if (!bot.getUUID().equals(new LLUUID(primUUID(agent,"AgentID")))) { return; }
		String transaction=primUUID(agent,"TransactionID"); CopyReceipt receipt=copyReceipts.get(transaction.toLowerCase(Locale.ROOT));
		try {
			if (approvalRequired) {
				if (!(agent.get("SimApproved") instanceof LLSDBoolean approved)) { throw new IOException("Inventory creation approval missing"); }
				if (!approved.get()) { return; }
			}
			if (!body.containsKey(itemBlock)&&(approvalRequired||!body.containsKey("FolderData"))) {
				throw new IOException("Inventory EventQueue blocks unavailable");
			}
			List<LLSDMap> items=new ArrayList<>();
			for (LLSDMap block:rows(body,itemBlock)) { items.add(inventoryMetadataXML(block)); }
			publishInventoryItems(transaction,items,approvalRequired?List.of():bulkFolders(body,false));
		} catch (IOException e) {
			if (receipt!=null&&receipt.current()) {
				synchronized(receipt) { if (receipt.failure==null) { receipt.failure="Invalid inventory EventQueue response"; } }
			}
			throw e;
		}
	}
	private static int inventoryWireInteger(LLSDMap map,String field) throws IOException {
		if (map.get(field) instanceof LLSDInteger value) { return value.get(); }
		if (map.get(field) instanceof LLSDBinary value) {
			try {
				byte[] bytes=value.toByte();
				if (bytes.length==4) { return java.nio.ByteBuffer.wrap(bytes).getInt(); }
			} catch (IllegalArgumentException e) { throw new IOException("Invalid inventory EventQueue binary integer: "+field,e); }
		}
		throw new IOException("Inventory EventQueue integer unavailable: "+field);
	}
	private static LLSDMap inventoryMetadataXML(LLSDMap block) throws IOException {
		LLSDMap item=new LLSDMap(),permissions=new LLSDMap(),sale=new LLSDMap();
		for (String[] pair:new String[][]{{"item_id","ItemID"},{"parent_id","FolderID"},{"asset_id","AssetID"}}) {
			item.put(pair[0],new LLSDUUID(new LLUUID(primUUID(block,pair[1]))));
		}
		for (String[] pair:new String[][]{{"creator_id","CreatorID"},{"owner_id","OwnerID"},{"group_id","GroupID"}}) {
			permissions.put(pair[0],new LLSDUUID(new LLUUID(primUUID(block,pair[1]))));
		}
		for (String[] pair:new String[][]{{"base_mask","BaseMask"},{"owner_mask","OwnerMask"},{"group_mask","GroupMask"},
		                                {"everyone_mask","EveryoneMask"},{"next_owner_mask","NextOwnerMask"}}) {
			permissions.put(pair[0],new LLSDInteger(inventoryWireInteger(block,pair[1])));
		}
		if (!(block.get("GroupOwned") instanceof LLSDBoolean groupOwned)) { throw new IOException("Inventory EventQueue GroupOwned unknown"); }
		permissions.put("is_owner_group",new LLSDBoolean(groupOwned.get()));
		for (String[] pair:new String[][]{{"name","Name"},{"desc","Description"}}) {
			if (!(block.get(pair[1]) instanceof LLSDString text)) { throw new IOException("Inventory EventQueue label unavailable"); }
			item.put(pair[0],new LLSDString(text.toString()));
		}
		for (String[] pair:new String[][]{{"type","Type"},{"inv_type","InvType"},{"flags","Flags"},{"created_at","CreationDate"}}) {
			item.put(pair[0],new LLSDInteger(inventoryWireInteger(block,pair[1])));
		}
		sale.put("sale_type",new LLSDInteger(inventoryWireInteger(block,"SaleType")));
		sale.put("sale_price",new LLSDInteger(inventoryWireInteger(block,"SalePrice")));
		item.put("permissions",permissions); item.put("sale_info",sale); return item;
	}
	private void inventoryUpdate(LLUUID transaction,List<? extends Block> blocks,List<InventoryCategory> folders) throws IOException {
		CopyReceipt receipt=copyReceipts.get(transaction.toUUIDString().toLowerCase(Locale.ROOT));
		try {
			List<LLSDMap> items=new ArrayList<>();
			if (blocks!=null) { for (Block block:blocks) { items.add(inventoryMetadata(block)); } }
			publishInventoryItems(transaction.toUUIDString(),items,folders);
		} catch (IOException e) {
			if (receipt!=null&&receipt.current()) {
				synchronized(receipt) { if (receipt.failure==null) { receipt.failure="Invalid inventory response"; } }
			}
			throw e;
		}
	}
	private void publishInventoryItems(String transaction,List<LLSDMap> items,List<InventoryCategory> folders) throws IOException {
		Set<LLUUID> categories=new HashSet<>();
		for (InventoryCategory folder:folders) {
			if (!categories.add(folder.id)||folder.id.equals(folder.parentid)) { throw new IOException("Invalid bulk folder identity"); }
		}
		List<TaskInventory.Item> decoded=new ArrayList<>();
		for (LLSDMap data:items) {
			TaskInventory.Item item=metadataItem(data);
			if (!new LLUUID(item.id()).equals(new LLUUID())&&!item.owner().equalsIgnoreCase(bot.getUUID().toUUIDString())) { throw new IOException("Unowned inventory update"); }
			decoded.add(item);
		}
		synchronized(inventory) {
			for (LLUUID id:categories) {
				if (inventory.get(id) instanceof InventoryItem) { throw new IOException("Inventory folder/item identity collision"); }
			}
			for (TaskInventory.Item item:decoded) {
				LLUUID id=new LLUUID(item.id());
				if (categories.contains(id)||inventory.get(id) instanceof InventoryCategory) { throw new IOException("Inventory item/category identity collision"); }
			}
			for (InventoryCategory folder:folders) {
				int version=folder.version;
				if (version<0&&inventory.get(folder.id) instanceof InventoryCategory old) { version=old.version; }
				processCategory(folder.type,folder.agentid,folder.id,folder.parentid,folder.name,version);
			}
		}
		int index=0;
		for (LLSDMap data:items) {
			TaskInventory.Item item=decoded.get(index++);
			LLUUID id=new LLUUID(primUUID(data,"item_id"));
			if (id.equals(new LLUUID())) { continue; }
			LLSDMap response=new LLSDMap(); LLSDArray array=new LLSDArray(); array.add(data); response.put("items",array);
			cachePrimResponse(id,response);
			for (CopyReceipt receipt:copyReceipts.values()) { receipt.observe(transaction,item); }
		}
	}
	private static TaskInventory.Item metadataItem(LLSDMap data) throws IOException {
		return metadataItem(data,true);
	}
	private static TaskInventory.Item metadataItem(LLSDMap data,boolean requireGroupFlag) throws IOException {
		if (!(data.get("permissions") instanceof LLSDMap p)||!(data.get("sale_info") instanceof LLSDMap sale)||
		    ((requireGroupFlag||p.get("is_owner_group")!=null)&&!(p.get("is_owner_group") instanceof LLSDBoolean))||
		    !(data.get("name") instanceof LLSDString name)||!(data.get("desc") instanceof LLSDString description)) {
			throw new IOException("Inventory update permissions/sale/labels unavailable");
		}
		return new TaskInventory.Item(new LLUUID(primUUID(data,"item_id")).toUUIDString(),new LLUUID(primUUID(data,"parent_id")).toUUIDString(),
			new LLUUID(primUUID(data,"asset_id")).toUUIDString(),
			primUUID(p,"creator_id"),primUUID(p,"owner_id"),primUUID(p,"group_id"),integer(p,"base_mask"),integer(p,"owner_mask"),
			integer(p,"group_mask"),integer(p,"everyone_mask"),integer(p,"next_owner_mask"),p.get("is_owner_group") instanceof LLSDBoolean g&&g.get(),
			integer(data,"type"),integer(data,"inv_type"),integer(data,"flags"),integer(sale,"sale_type"),integer(sale,"sale_price"),
			name.toString(),description.toString(),integer(data,"created_at"));
	}
	private static Object wireField(Block block,String name) throws IOException {
		try { Object value=block.getClass().getField("v"+name).get(block); if (value!=null) { return value; } }
		catch (ReflectiveOperationException e) { throw new IOException("Inventory packet field unavailable: "+name,e); }
		throw new IOException("Inventory packet field missing: "+name);
	}
	private static LLSDMap inventoryMetadata(Block block) throws IOException {
		LLSDMap item=new LLSDMap(),permissions=new LLSDMap(),sale=new LLSDMap();
		for (String[] pair:new String[][]{{"item_id","itemid"},{"parent_id","folderid"},{"asset_id","assetid"}}) {
			item.put(pair[0],new LLSDUUID((LLUUID)wireField(block,pair[1])));
		}
		for (String field:new String[]{"creator","owner","group"}) { permissions.put(field+"_id",new LLSDUUID((LLUUID)wireField(block,field+"id"))); }
		for (String field:new String[]{"base","owner","group","everyone","nextowner"}) {
			permissions.put(field.equals("nextowner")?"next_owner_mask":field+"_mask",new LLSDInteger(((U32)wireField(block,field+"mask")).value));
		}
		permissions.put("is_owner_group",new LLSDBoolean(((BOOL)wireField(block,"groupowned")).value!=0));
		item.put("name",new LLSDString(net.coagulate.JSLBot.Prims.PrimTracking.string(((Variable1)wireField(block,"name")).value)));
		item.put("desc",new LLSDString(net.coagulate.JSLBot.Prims.PrimTracking.string(((Variable1)wireField(block,"description")).value)));
		item.put("type",new LLSDInteger(((S8)wireField(block,"type")).value)); item.put("inv_type",new LLSDInteger(((S8)wireField(block,"invtype")).value));
		item.put("flags",new LLSDInteger(((U32)wireField(block,"flags")).value)); item.put("created_at",new LLSDInteger(((S32)wireField(block,"creationdate")).value));
		sale.put("sale_type",new LLSDInteger(((U8)wireField(block,"saletype")).value)); sale.put("sale_price",new LLSDInteger(((S32)wireField(block,"saleprice")).value));
		item.put("permissions",permissions); item.put("sale_info",sale); return item;
	}
	public boolean verifyNewPrimFolder(LLUUID parent,LLUUID id,String name) throws IOException {
		requireOwnedFolder(parent); LLUUID session=bot.getSession(); var region=bot.getRegional();
		LLSDMap response=requestPrimFolder(parent),folder=exactPrimFolder(parent,response);
		if (!session.equals(bot.getSession())||region!=bot.getRegional()) { throw new IOException("Connection changed during folder verification"); }
		int matches=0;
		for (Atomic raw:((LLSDArray)folder.get("categories")).get()) {
			if (!(raw instanceof LLSDMap category)) { throw new IOException("Malformed folder category"); }
			if (!id.equals(new LLUUID(primUUID(category,"category_id")))) { continue; }
			if (!parent.equals(new LLUUID(primUUID(category,"parent_id")))||
			    !bot.getUUID().equals(new LLUUID(primUUID(category,"agent_id")))||
			    !name.equals(category.get("name").toString())||integer(category,"type_default")!=-1) {
				throw new IOException("New backup folder identity/owner mismatch");
			}
			matches++;
		}
		if (matches>1) { throw new IOException("Ambiguous new backup folder"); }
		if (matches==0) { return false; }
		readInventoryResponse(response); requireOwnedFolder(id); return true;
	}
	private static int integer(LLSDMap map,String key) throws IOException {
		if (!(map.get(key) instanceof LLSDInteger value)) { throw new IOException("Inventory metadata missing "+key); }
		return value.get();
	}
	static String primUUID(LLSDMap map,String key) throws IOException {
		if (map.get(key) instanceof LLSDUUID value) { return value.toLLUUID().toUUIDString(); }
		if (map.get(key) instanceof LLSDString value) {
			String id=value.toString();
			try {
				if (!id.matches("[0-9a-fA-F]{32}")) { net.coagulate.JSLBot.Prims.Layout.uuid(id); }
				return new LLUUID(id).toUUIDString();
			} catch (IllegalArgumentException e) { throw new IOException("Invalid inventory UUID "+key,e); }
		}
		throw new IOException("Inventory metadata missing UUID "+key);
	}
	
	public LLUUID folderForType(int type) {
		if (!inventorycomplete) { throw new IllegalStateException("Inventory download incomplete"); }
		synchronized(inventory) {
			return inventory.values().stream().filter(a->a instanceof InventoryCategory)
			                .map(a->(InventoryCategory)a).filter(c->c.type==type).map(c->c.id).findFirst()
			                .orElseThrow(()->new IllegalArgumentException("Inventory folder type "+type+" unavailable"));
		}
	}
	public static class InventoryCategory extends InventoryAtom {
		public final int    type;
		public final LLUUID agentid;
		public final LLUUID id;
		public final LLUUID parentid;
		public final String name;
		public final int    version;
		
		public InventoryCategory(final int type,
		                         final LLUUID agentid,
		                         final LLUUID id,
		                         final LLUUID parentid,
		                         final String name,
		                         final int version) {
			this.type=type;
			this.agentid=agentid;
			this.id=id;
			this.parentid=parentid;
			this.name=name;
			this.version=version;
		}
	}
}
