package net.coagulate.JSLBot.Handlers;

import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.*;
import net.coagulate.JSLBot.Packets.Types.LLUUID;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.*;

class InventoryUUIDTest {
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
