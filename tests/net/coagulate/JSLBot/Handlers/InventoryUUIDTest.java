package net.coagulate.JSLBot.Handlers;

import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.*;
import net.coagulate.JSLBot.Packets.Types.LLUUID;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class InventoryUUIDTest {
	@Test void folderCommandListsOnlyCachedAgentCategoriesWithCompleteMetadataAndNoRequests() throws Exception {
		LLCATruster.doNotUse();
		String owner="11111111-1111-1111-1111-111111111111",parent="22222222-2222-2222-2222-222222222222";
		String folder="33333333-3333-3333-3333-333333333333",other="44444444-4444-4444-4444-444444444444";
		Configuration config=new TransientConfiguration(); config.put("firstname","Offline"); config.put("lastname","Folders");
		config.put("handlers","CnC,Inventory"); config.put("CnC.authoriser","DenyAll");
		JSLBot bot=new JSLBot(config) {
			@Override public LLUUID getUUID() { return new LLUUID(owner); }
			@Override public Regional getRegional() { throw new AssertionError("Cached listing must not access a grid"); }
		};
		var prepare=Brain.class.getDeclaredMethod("prepare"); prepare.setAccessible(true); prepare.invoke(bot.brain());
		assertTrue(bot.brain().getCommands().contains("inventoryfolderscommand"));
		Inventory inventory=new Inventory(bot,config) {
			@Override protected LLSDMap requestPrimFolder(LLUUID id) { throw new AssertionError("No folder fetch"); }
			@Override protected LLSDMap requestPrimItem(LLUUID id) { throw new AssertionError("No item fetch"); }
		};
		var empty=com.google.gson.JsonParser.parseString(inventory.inventoryFoldersCommand(null)).getAsJsonObject();
		assertFalse(empty.get("complete").getAsBoolean()); assertEquals(0,empty.getAsJsonArray("folders").size());
		var objects=category(parent,owner,owner,"Objects"); objects.put("type_default",new LLSDInteger(6));
		inventory.readInventoryResponse(folderReply(parent,List.of(objectMetadata(owner,owner)),
			List.of(objects,category(folder,parent,owner,"Backups \"safe\""),category(other,parent,other,"Foreign"))));
		String first=inventory.inventoryFoldersCommand(null);
		var result=com.google.gson.JsonParser.parseString(first).getAsJsonObject().getAsJsonArray("folders");
		assertEquals(2,result.size(),"No items or foreign categories");
		var item=result.get(0).getAsJsonObject();
		assertEquals(java.util.Set.of("uuid","name","type_default","parent"),item.keySet());
		assertEquals(parent,item.get("uuid").getAsString()); assertEquals(6,item.get("type_default").getAsInt());
		var backup=result.get(1).getAsJsonObject();
		assertEquals(folder,backup.get("uuid").getAsString()); assertEquals(parent,backup.get("parent").getAsString());
		assertEquals(-1,backup.get("type_default").getAsInt()); assertEquals("Backups \"safe\"",backup.get("name").getAsString());
		assertEquals(first,inventory.inventoryFoldersCommand(null),"Listing does not change the cache");
	}
	static LLSDMap folderReply(String id,List<LLSDMap> items,List<LLSDMap> categories) {
		LLSDMap response=new LLSDMap(),folder=new LLSDMap(); LLSDArray folders=new LLSDArray(),data=new LLSDArray(),children=new LLSDArray();
		items.forEach(data::add); categories.forEach(children::add);
		folder.put("folder_id",new LLSDUUID(new LLUUID(id))); folder.put("items",data); folder.put("categories",children);
		folders.add(folder); response.put("folders",folders); return response;
	}
	static LLSDMap category(String id,String parent,String owner,String name) {
		LLSDMap c=new LLSDMap();
		c.put("category_id",new LLSDUUID(new LLUUID(id))); c.put("parent_id",new LLSDUUID(new LLUUID(parent)));
		c.put("agent_id",new LLSDUUID(new LLUUID(owner))); c.put("name",new LLSDString(name));
		c.put("type_default",new LLSDInteger(-1)); c.put("version",new LLSDInteger(1)); return c;
	}
	@Test void freshBackupFolderRequiresExactNewOwnedCategoryAndExclusiveOwnedItemsIncludingHiddenAssets() throws Exception {
		LLCATruster.doNotUse();
		String owner="11111111-1111-1111-1111-111111111111",parent="22222222-2222-2222-2222-222222222222";
		String folder="33333333-3333-3333-3333-333333333333",id="44444444-4444-4444-4444-444444444444";
		Configuration config=new TransientConfiguration(); config.put("firstname","Offline"); config.put("lastname","Folder");
		config.put("handlers","CnC,Inventory"); config.put("CnC.authoriser","DenyAll");
		JSLBot bot=new JSLBot(config) {
			@Override public LLUUID getUUID() { return new LLUUID(owner); }
			@Override public LLUUID getSession() { return new LLUUID(owner); }
			@Override public Regional getRegional() { return null; }
		};
		class Stub extends Inventory {
			LLSDMap response;
			Stub(JSLBot client,Configuration settings) { super(client,settings); }
			@Override protected LLSDMap requestPrimFolder(LLUUID requested) { return response; }
		}
		Stub inventory=new Stub(bot,config); inventory.run();
		inventory.readInventoryResponse(folderReply(parent,List.of(),List.of(category(parent,owner,owner,"parent"))));
		inventory.response=folderReply(parent,List.of(),List.of());
		assertFalse(inventory.verifyNewPrimFolder(new LLUUID(parent),new LLUUID(folder),"backups"));
		var child=category(folder,parent,owner,"backups");
		inventory.response=folderReply(parent,List.of(),List.of(child));
		assertTrue(inventory.verifyNewPrimFolder(new LLUUID(parent),new LLUUID(folder),"backups"));
		child.put("agent_id",new LLSDUUID(new LLUUID(id)));
		assertThrows(IOException.class,()->inventory.verifyNewPrimFolder(new LLUUID(parent),new LLUUID(folder),"backups"));
		child.put("agent_id",new LLSDUUID(new LLUUID(owner)));
		inventory.response=folderReply(parent,List.of(),List.of(child,child));
		assertThrows(IOException.class,()->inventory.verifyNewPrimFolder(new LLUUID(parent),new LLUUID(folder),"backups"));
		child.put("parent_id",new LLSDUUID(new LLUUID(id)));
		inventory.response=folderReply(parent,List.of(),List.of(child));
		assertThrows(IOException.class,()->inventory.verifyNewPrimFolder(new LLUUID(parent),new LLUUID(folder),"backups"));
		var item=objectMetadata(id,owner); item.put("parent_id",new LLSDUUID(new LLUUID(folder)));
		item.put("asset_id",new LLSDUUID(new LLUUID()));
		inventory.response=folderReply(folder,List.of(item),List.of());
		assertEquals("00000000-0000-0000-0000-000000000000",inventory.refreshPrimFolderItems(new LLUUID(folder)).get(0).asset());
		inventory.response=folderReply(parent,List.of(item),List.of());
		assertThrows(IOException.class,()->inventory.refreshPrimFolderItems(new LLUUID(folder)));
		inventory.response=folderReply(folder,List.of(item,item),List.of());
		assertThrows(IOException.class,()->inventory.refreshPrimFolderItems(new LLUUID(folder)));
		((LLSDMap)item.get("permissions")).put("owner_id",new LLSDUUID(new LLUUID(parent)));
		inventory.response=folderReply(folder,List.of(item),List.of());
		assertThrows(IOException.class,()->inventory.refreshPrimFolderItems(new LLUUID(folder)));
	}
	static LLSDMap objectMetadata(String id,String owner) {
		LLSDMap item=new LLSDMap(),permissions=new LLSDMap(),sale=new LLSDMap();
		for (String key:new String[]{"item_id","asset_id","parent_id"}) { item.put(key,new LLSDString(id)); }
		item.put("name",new LLSDString("delivered")); item.put("desc",new LLSDString(""));
		item.put("type",new LLSDInteger(6)); item.put("inv_type",new LLSDInteger(6));
		item.put("flags",new LLSDInteger(0)); item.put("created_at",new LLSDInteger(1));
		for (String key:new String[]{"creator_id","owner_id","group_id"}) { permissions.put(key,new LLSDString(owner)); }
		for (String key:new String[]{"base_mask","owner_mask","group_mask","everyone_mask","next_owner_mask"}) {
			permissions.put(key,new LLSDInteger(0xe000));
		}
		sale.put("sale_type",new LLSDInteger(0)); sale.put("sale_price",new LLSDInteger(0));
		item.put("permissions",permissions); item.put("sale_info",sale); return item;
	}
	@Test void targetedRefreshVerifiesReturnedIdentityAndOwnershipBeforePublishingDelivery() throws Exception {
		LLCATruster.doNotUse();
		String id="abcdefab-2222-3333-4444-555555555555",other="22222222-2222-3333-4444-555555555555";
		Configuration config=new TransientConfiguration();
		config.put("firstname","Offline"); config.put("lastname","Delivery");
		config.put("handlers","CnC,Inventory"); config.put("CnC.authoriser","DenyAll");
		class Bot extends JSLBot {
			LLUUID session=new LLUUID(other);
			Bot() { super(config); }
			@Override public LLUUID getUUID() { return new LLUUID(id); }
			@Override public LLUUID getSession() { return session; }
			@Override public Regional getRegional() { return null; } // CAPS transport is mocked below.
		}
		Bot bot=new Bot();
		class Stub extends Inventory {
			LLSDMap item; int calls; boolean changeSession;
			final Bot testClient;
			Stub(Bot client,Configuration settings) { super(client,settings); testClient=client; }
			@Override protected LLSDMap requestPrimItem(LLUUID requested) {
				calls++;
				if (changeSession) { testClient.session=LLUUID.random(); }
				LLSDMap reply=new LLSDMap(); LLSDArray items=new LLSDArray();
				if (item!=null) { items.add(item); } reply.put("items",items); return reply;
			}
		}
		Stub inventory=new Stub(bot,config); inventory.run(); // Synthetic empty download; no CAPS or bot login.
		inventory.item=objectMetadata(other,id);
		assertThrows(IOException.class,()->inventory.refreshPrimItem(new LLUUID(id)));
		assertTrue(inventory.inventoryDetailCommand(null,id).startsWith("1 -"));
		inventory.item=objectMetadata(id,other);
		assertThrows(IOException.class,()->inventory.refreshPrimItem(new LLUUID(id)));
		assertTrue(inventory.inventoryDetailCommand(null,id).startsWith("1 -"));
		inventory.item=objectMetadata(id,id);
		assertEquals("delivered",inventory.refreshPrimItem(new LLUUID(id)).name());
		assertTrue(inventory.inventoryDetailCommand(null,id).contains("delivered"));
		inventory.refreshPrimItem(new LLUUID(id)); assertEquals(4,inventory.calls);
		inventory.item.put("asset_id",new LLSDUUID(new LLUUID()));
		var hidden=inventory.refreshPrimItem(new LLUUID(id));
		assertEquals(new LLUUID().toUUIDString(),hidden.asset());
		assertEquals(new LLUUID(id).toUUIDString(),hidden.id());
		assertDoesNotThrow(()->net.coagulate.JSLBot.Prims.InventoryHandoff.editableObject(hidden,id));
		inventory.item=null;
		assertThrows(Inventory.ItemUnavailableException.class,()->inventory.refreshPrimItem(new LLUUID(id)));
		inventory.item=objectMetadata(id,id); inventory.changeSession=true;
		assertThrows(IOException.class,()->inventory.refreshPrimItem(new LLUUID(id)));
	}
	@Test void initialDownloadCachesMetadataBeforeReadinessAndThenAllowsLookup() throws Exception {
		LLCATruster.doNotUse();
		Configuration config=new TransientConfiguration();
		config.put("firstname","Offline"); config.put("lastname","Inventory");
		config.put("handlers","CnC,Inventory"); config.put("CnC.authoriser","DenyAll");
		JSLBot bot=new JSLBot(config);
		Inventory inventory=(Inventory)bot.getHandler("Inventory");
		String id="11111111-2222-3333-4444-555555555555";
		String parent="22222222-2222-3333-4444-555555555555";
		LLSDMap item=new LLSDMap(),permissions=new LLSDMap(),sale=new LLSDMap(),folder=new LLSDMap(),response=new LLSDMap();
		item.put("item_id",new LLSDString(id)); item.put("parent_id",new LLSDString(parent));
		item.put("asset_id",new LLSDString(id)); item.put("name",new LLSDString("fixture"));
		item.put("desc",new LLSDString("")); item.put("type",new LLSDInteger(10)); item.put("inv_type",new LLSDInteger(10));
		item.put("flags",new LLSDInteger(0)); item.put("created_at",new LLSDInteger(1));
		for (String key:new String[]{"creator_id","owner_id","group_id"}) { permissions.put(key,new LLSDString(id)); }
		for (String key:new String[]{"base_mask","owner_mask","group_mask","everyone_mask","next_owner_mask"}) {
			permissions.put(key,new LLSDInteger(0xe000));
		}
		sale.put("sale_type",new LLSDInteger(0)); sale.put("sale_price",new LLSDInteger(0));
		item.put("permissions",permissions); item.put("sale_info",sale);
		LLSDArray items=new LLSDArray(),folders=new LLSDArray();
		items.add(item); folder.put("items",items); folder.put("categories",new LLSDArray());
		folders.add(folder); response.put("folders",folders);
		assertTrue(inventory.inventoryDetailCommand(null,id).startsWith("2 -"));
		assertDoesNotThrow(()->inventory.readInventoryResponse(response));
		assertTrue(inventory.inventoryDetailCommand(null,id).startsWith("2 -"));
		// The synthetic final batch has no child folders, so closeout cannot issue a CAPS request.
		inventory.run();
		assertTrue(inventory.inventoryDetailCommand(null,id).contains("Name:fixture"));
		assertEquals("fixture",inventory.primItem(new LLUUID(id)).name());
		assertEquals(id,inventory.primItem(new LLUUID(id)).asset());
	}
	@Test void primMetadataAcceptsDevelopUuidRepresentationsButRejectsMalformedValues() throws Exception {
		String id="11111111-2222-3333-4444-555555555555";
		LLSDMap data=new LLSDMap();
		data.put("owner_id",new LLSDUUID(new LLUUID(id)));
		assertEquals(id,Inventory.primUUID(data,"owner_id"));
		data.put("owner_id",new LLSDString(id));
		assertEquals(id,Inventory.primUUID(data,"owner_id"));
		data.put("owner_id",new LLSDString(id.replace("-","")));
		assertEquals(id,Inventory.primUUID(data,"owner_id"));
		data.put("owner_id",new LLSDString("not-a-uuid"));
		assertThrows(IOException.class,()->Inventory.primUUID(data,"owner_id"));
	}
}
