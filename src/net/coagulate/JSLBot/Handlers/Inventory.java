package net.coagulate.JSLBot.Handlers;

import net.coagulate.JSLBot.CommandEvent;
import net.coagulate.JSLBot.Configuration;
import net.coagulate.JSLBot.Handler;
import net.coagulate.JSLBot.JSLBot;
import net.coagulate.JSLBot.JSLBot.CmdHelp;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Messages.ImprovedInstantMessage;
import net.coagulate.JSLBot.Packets.Types.*;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.io.IOException;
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
	
	
	public Inventory(@Nonnull final JSLBot bot,final Configuration config) {
		super(bot,config);
	}
	
	// ---------- INSTANCE ----------
	@Override
	public void loggedIn() {
		inventorytree.clear();
		inventory.clear();
		inventorycomplete=false;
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
			@Nonnull final Iterator<LLUUID> i=downloadqueue.iterator();
			@Nonnull final Set<LLUUID> download=new HashSet<>(downloadqueue);
			downloadqueue.clear();
			try {
				fetchInventory(download);
			} catch (@Nonnull final IOException e) {
				log.log(SEVERE,"Inventory download gave IO exception",e);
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
		InventoryAtom previous;
		synchronized(inventory) {
			previous=inventory.put(id,item);
		}
		if (previous instanceof InventoryItem old&&!old.parent.equals(parent)) {
			synchronized(inventorytree) {
				Set<LLUUID> children=inventorytree.get(old.parent);
				if (children!=null) { children.remove(id); }
			}
		}
		addInventoryChild(parent,id);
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
			inventory.put(id,new InventoryCategory(type,agentid,id,parentid,name,version));
		}
		addInventoryChild(parentid,id);
	}
	
	private void addInventoryChild(final LLUUID parentid,final LLUUID id) {
		synchronized(inventorytree) {
			Set<LLUUID> children=inventorytree.get(parentid);
			if (children==null) {
				children=new HashSet<>();
			}
			children.add(id);
			inventorytree.put(parentid,children);
		}
	}
	
	@Nonnull
	@CmdHelp(description="Dump inventory map to the console")
	public String inventoryDumpCommand(final CommandEvent event) {
		synchronized(inventorytree) {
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
		sendInventory(invitem,targetuuid);
		return "0 - Inventory transfer message sent";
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
		@Nonnull final ImprovedInstantMessage im=new ImprovedInstantMessage(bot);
		im.bmessageblock.vtoagentid=target;
		im.bmessageblock.vdialog=ImprovedInstantMessage.InstantMessageDialog.InventoryOffered.getValue();
		im.bmessageblock.vfromagentname=new Variable1(bot.getUsername());
		im.bmessageblock.vmessage=new Variable2(item.name);
		im.bmessageblock.voffline=new U8(0);
		im.bmessageblock.vposition=new LLVector3(0,0,0);
		//im.bmessageblock.vregionid=circuit().getRegionUUID();
		im.bmessageblock.vid=LLUUID.random();
		final byte[] binary=new byte[17];
		binary[0]=(byte)(item.type&0xff);
		System.arraycopy(item.id.content().array(),0,binary,1,16);
		im.bmessageblock.vbinarybucket=new Variable2(binary);
		bot.send(im,true);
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
	}

		public net.coagulate.JSLBot.Prims.TaskInventory.Item primItem(LLUUID id) throws IOException {
			InventoryItem item=inventoryFind(id);
			if (item==null||item.metadata==null) {
				item=cachePrimResponse(id,requestPrimItem(id));
			}
			LLSDMap data=item.metadata,p=(LLSDMap)data.get("permissions"),sale=(LLSDMap)data.get("sale_info");
			if (p==null||sale==null) { throw new IOException("Agent inventory permission/sale metadata missing"); }
			return new net.coagulate.JSLBot.Prims.TaskInventory.Item(id.toUUIDString(),item.parent.toUUIDString(),
			       item.assetid.toUUIDString(),primUUID(p,"creator_id"),primUUID(p,"owner_id"),
			       primUUID(p,"group_id"),integer(p,"base_mask"),integer(p,"owner_mask"),integer(p,"group_mask"),
			       integer(p,"everyone_mask"),integer(p,"next_owner_mask"),
			       p.get("is_owner_group") instanceof LLSDBoolean b&&b.get(),item.type,item.invtype,integer(data,"flags"),
			       integer(sale,"sale_type"),integer(sale,"sale_price"),item.name,item.desc,integer(data,"created_at"));
		}
	public static class ItemUnavailableException extends IOException {
			public ItemUnavailableException(String message) { super(message); }
	}
	public net.coagulate.JSLBot.Prims.TaskInventory.Item refreshPrimItem(LLUUID id) throws IOException {
			net.coagulate.JSLBot.Prims.InventoryHandoff.id(id.toUUIDString());
			inventoryFind(id); // Preserve the initial-download readiness gate.
			LLUUID session=bot.getSession();
			var region=bot.getRegional();
			LLSDMap response=requestPrimItem(id);
			if (!session.equals(bot.getSession())||region!=bot.getRegional()) { throw new IOException("Connection changed during inventory refresh"); }
			cachePrimResponse(id,response);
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
			if (found.get().size()!=1||!(found.get().get(0) instanceof LLSDMap data)) { throw new IOException("Unexpected inventory item response"); }
			if (!id.equals(new LLUUID(primUUID(data,"item_id")))) { throw new IOException("FetchInventory2 returned a different item; cache unchanged"); }
			if (!(data.get("permissions") instanceof LLSDMap permissions)||
			    !bot.getUUID().equals(new LLUUID(primUUID(permissions,"owner_id")))) {
				throw new IOException("Returned inventory item is not owned by the bot; cache unchanged");
			}
			return processItem(id,new LLUUID(primUUID(data,"parent_id")),data.get("name").toString(),
				new LLUUID(primUUID(data,"asset_id")),integer(data,"type"),integer(data,"inv_type"),data.get("desc").toString(),data);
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
		if (!((LLSDArray)folder.get("categories")).get().isEmpty()) { throw new IOException("Backup folder contains unexpected subfolders"); }
		return List.copyOf(result);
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
