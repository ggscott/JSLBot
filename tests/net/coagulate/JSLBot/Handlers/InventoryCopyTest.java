package net.coagulate.JSLBot.Handlers;

import net.coagulate.JSLBot.*;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Block;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Packet;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class InventoryCopyTest {
	static final String OWNER="11111111-1111-1111-1111-111111111111",FOLDER="22222222-2222-2222-2222-222222222222";
	static final String ITEM="abcdefab-3333-3333-3333-333333333333",OTHER="44444444-4444-4444-4444-444444444444";
	static final LLUUID TX=new LLUUID("abcdefab-5555-5555-5555-555555555555");
	static Regional region(JSLBot bot,long handle) throws Exception {
		var constructor=Circuit.class.getDeclaredConstructor(JSLBot.class,String.class,int.class,Long.class,String.class);
		constructor.setAccessible(true); return constructor.newInstance(bot,"127.0.0.1",0,handle,null).regional();
	}
	static class Bot extends JSLBot {
		Regional region; LLUUID session=new LLUUID(OTHER); Message sent;
		Bot(Configuration config) throws Exception { super(config); region=region(this,1L); }
		@Override public LLUUID getUUID() { return new LLUUID(OWNER); }
		@Override public LLUUID getSession() { return session; }
		@Override public Regional getRegional() { return region; }
		@Override public void send(Message message,boolean reliable) { sent=message; }
	}
	static class Store extends Inventory {
		List<LLSDMap> items=List.of(),categories=List.of(); int folderReads,itemReads; LLSDMap itemReply;
		Store(Bot bot,Configuration config) { super(bot,config); }
		@Override protected LLSDMap requestPrimFolder(LLUUID id) {
			folderReads++; return InventoryUUIDTest.folderReply(FOLDER,items,categories);
		}
		@Override protected LLSDMap requestPrimItem(LLUUID id) {
			itemReads++; if (itemReply==null) { throw new AssertionError("Unexpected item fetch"); } return itemReply;
		}
	}
	record Fixture(Bot bot,Store store) {
		Inventory.CopyReceipt receipt() throws IOException {
			var receipt=store.beginCopy(TX,new LLUUID(FOLDER),"HUD","synthetic"); receipt.markSent(); return receipt;
		}
		void bulk(BulkUpdateInventory packet) throws IOException { store.bulkUpdateInventoryUDPImmediate(new UDPEvent(bot,bot.region,packet,"BulkUpdateInventory")); }
	}
	static Fixture fixture() throws Exception {
		LLCATruster.doNotUse(); Configuration config=new TransientConfiguration();
		config.put("firstname","Offline"); config.put("lastname","Copy"); config.put("handlers","CnC,Inventory"); config.put("CnC.authoriser","DenyAll");
		Bot bot=new Bot(config); Store store=new Store(bot,config); store.run();
		var folder=InventoryUUIDTest.category(FOLDER,OWNER,OWNER,"Objects"); folder.put("type_default",new LLSDInteger(6));
		store.readInventoryResponse(InventoryUUIDTest.folderReply(FOLDER,List.of(),List.of(folder))); return new Fixture(bot,store);
	}
	static void fields(Block block,String id) throws Exception {
		for (String[] pair:new String[][]{{"itemid",id},{"folderid",FOLDER},{"creatorid",OWNER},{"ownerid",OWNER},{"groupid",OWNER},{"assetid",OTHER}}) {
			block.getClass().getField("v"+pair[0]).set(block,new LLUUID(pair[1]));
		}
		for (String field:new String[]{"basemask","ownermask","nextownermask"}) { block.getClass().getField("v"+field).set(block,new U32(field.equals("nextownermask")?0x2000:0x7fffffff)); }
		((S8)block.getClass().getField("vtype").get(block)).value=6; ((S8)block.getClass().getField("vinvtype").get(block)).value=6;
		block.getClass().getField("vname").set(block,new Variable1("HUD")); block.getClass().getField("vdescription").set(block,new Variable1("synthetic"));
	}
	static BulkUpdateInventory bulk(String id,LLUUID tx) throws Exception {
		var packet=new BulkUpdateInventory(); packet.bagentdata.vagentid=new LLUUID(OWNER); packet.bagentdata.vtransactionid=tx;
		var item=new BulkUpdateInventory_bItemData(); fields(item,id); packet.bitemdata=List.of(item); return packet;
	}
	static LLSDMap item(String id) {
		var item=InventoryUUIDTest.objectMetadata(id,OWNER); item.put("parent_id",new LLSDUUID(new LLUUID(FOLDER)));
		item.put("name",new LLSDString("HUD")); item.put("desc",new LLSDString("synthetic")); return item;
	}
	@Test void agentAlertsUseTheSimulatorWarningLogOnlyForTheAddressedAgent() throws Exception {
		var f=fixture(); CnC cnc=(CnC)f.bot.getHandler("CnC");
		var logger=f.bot.getLogger("Handler.CnC"); var previous=logger.getLevel();
		List<String> messages=new ArrayList<>();
		var capture=new java.util.logging.Handler() {
			public void publish(java.util.logging.LogRecord record) {
				if (record.getLevel()==java.util.logging.Level.WARNING) { messages.add(record.getMessage()); }
			}
			public void flush() {}
			public void close() {}
		};
		logger.addHandler(capture); logger.setLevel(java.util.logging.Level.WARNING);
		try {
			AgentAlertMessage alert=new AgentAlertMessage();
			alert.bagentdata.vagentid=f.bot.getUUID(); alert.balertdata.vmessage=new Variable1("Inventory notice");
			cnc.agentAlertMessageUDPDelayed(wire(f,alert));
			alert.bagentdata.vagentid=new LLUUID(OTHER); cnc.agentAlertMessageUDPDelayed(wire(f,alert));
			var body=new LLSDMap(); var agent=new LLSDMap(); var data=new LLSDMap();
			agent.put("AgentID",new LLSDUUID(OWNER)); body.put("AgentData",agent);
			data.put("Message",new LLSDString("Inventory notice")); body.put("AlertData",data);
			cnc.agentAlertMessageXMLDelayed(new XMLEvent(f.bot,f.bot.region,body,"AgentAlertMessage"));
			String expected="Simulator "+f.bot.region.circuit()+" sends Alert, data message: Inventory notice";
			assertEquals(List.of(expected,expected),messages);
		} finally { logger.removeHandler(capture); logger.setLevel(previous); }
	}
	@Test void bothUdpMessagesCorrelateObservedMasksCacheItemAndOfferReturnsTheWireTransaction() throws Exception {
		for (boolean create:new boolean[]{false,true}) {
			var f=fixture();
			try (var receipt=f.receipt()) {
				if (create) {
					var packet=new UpdateCreateInventoryItem(); packet.bagentdata.vagentid=new LLUUID(OWNER); packet.bagentdata.vtransactionid=TX;
					packet.bagentdata.vsimapproved=new BOOL(); packet.bagentdata.vsimapproved.value=1;
					var item=new UpdateCreateInventoryItem_bInventoryData(); fields(item,ITEM); packet.binventorydata=List.of(item);
					f.store.updateCreateInventoryItemUDPImmediate(new UDPEvent(f.bot,f.bot.region,packet,"UpdateCreateInventoryItem"));
				} else { f.bulk(bulk(ITEM,TX)); f.bulk(bulk(ITEM,TX)); }
				assertEquals(ITEM,receipt.item().id().toLowerCase(Locale.ROOT)); assertEquals(0x2000,receipt.item().nextOwnerMask());
				assertEquals(0x2000,f.store.primItem(new LLUUID(ITEM)).nextOwnerMask()); assertEquals(1,f.store.folderReads);
				String result=f.store.inventorySendCommand(null,ITEM,OTHER);
				var offer=assertInstanceOf(ImprovedInstantMessage.class,f.bot.sent);
				assertTrue(result.contains("offerTransaction="+offer.bmessageblock.vid.toUUIDString()));
				assertTrue(result.contains("acceptance/delivery unverified")); assertEquals(new LLUUID(OTHER),offer.bmessageblock.vtoagentid);
				assertEquals(6,offer.bmessageblock.vbinarybucket.value[0]);
				assertArrayEquals(new LLUUID(ITEM).content().array(),Arrays.copyOfRange(offer.bmessageblock.vbinarybucket.value,1,17));
			}
			assertDoesNotThrow(()->{ try(var ignored=f.receipt()) {} },"Ticket cleanup");
		}
	}
	@Test void checkedOfferMetadataRejectsMissingMalformedPermissionMasksAndGroupObservation() throws Exception {
		for (String field:List.of("base_mask","owner_mask","next_owner_mask","is_owner_group")) {
			for (boolean malformed:new boolean[]{false,true}) {
				var f=fixture(); LLSDMap data=item(ITEM),permissions=(LLSDMap)data.get("permissions");
				if (malformed) { permissions.put(field,new LLSDString("unknown")); }
				else { permissions.keys().remove(field); }
				LLSDMap reply=new LLSDMap(); LLSDArray rows=new LLSDArray(); rows.add(data); reply.put("items",rows); f.store.itemReply=reply;
				if (field.equals("is_owner_group")&&!malformed) {
					assertEquals(OWNER,f.store.refreshOfferItem(new LLUUID(ITEM)).owner());
				} else { assertThrows(IOException.class,()->f.store.refreshOfferItem(new LLUUID(ITEM))); }
				assertEquals(1,f.store.itemReads); assertNull(f.bot.sent);
			}
		}
	}
	@Test void foreignAgentsRegionsTransactionsAndSessionDriftCannotBindACopy() throws Exception {
		var f=fixture();
		try (var receipt=f.receipt()) {
			var packet=bulk(ITEM,TX); packet.bagentdata.vagentid=new LLUUID(OTHER); f.bulk(packet);
			assertNull(receipt.item()); assertTrue(f.store.inventoryDetailCommand(null,ITEM).startsWith("1 -"));
			packet.bagentdata.vagentid=new LLUUID(OWNER);
			var other=region(f.bot,2L);
			f.store.bulkUpdateInventoryUDPImmediate(new UDPEvent(f.bot,other,packet,"BulkUpdateInventory")); assertNull(receipt.item());
			f.bulk(bulk(ITEM,new LLUUID(OTHER))); assertNull(receipt.item());
			f.store.items=List.of(item(ITEM));
			assertThrows(IOException.class,()->receipt.fallback(f.store.refreshAgentFolderItems(new LLUUID(FOLDER))));
			f.bot.session=LLUUID.random(); f.bulk(bulk(ITEM,TX)); assertThrows(IOException.class,receipt::item);
		}
	}
	@Test void multipleTransactionItemsFailClosed() throws Exception {
		var f=fixture();
		try(var receipt=f.receipt()) {
			f.bulk(bulk(ITEM,TX)); assertThrows(IOException.class,()->f.bulk(bulk(OTHER,TX)));
			String failure=assertThrows(IOException.class,receipt::item).getMessage();
			assertTrue(failure.contains("Ambiguous transaction items")); assertTrue(failure.contains(ITEM)); assertTrue(failure.contains(OTHER));
		}
	}
	@Test void ambiguousApprovalIsReconciledOffTheReceiverAndOnlyServiceDataCanBind() throws Exception {
		for (boolean xml:new boolean[]{false,true}) {
			var f=fixture();
			try (var receipt=f.receipt()) {
				var packet=new UpdateCreateInventoryItem(f.bot); packet.bagentdata.vtransactionid=TX;
				var block=new UpdateCreateInventoryItem_bInventoryData(); fields(block,ITEM); packet.binventorydata=List.of(block);
				var udp=new UDPEvent(f.bot,f.bot.region,packet,packet.getName());
				var body=new LLSDMap(); var agent=new LLSDMap(); var items=new LLSDArray();
				agent.put("AgentID",new LLSDUUID(OWNER)); agent.put("TransactionID",new LLSDUUID(TX));
				agent.put("SimApproved",new LLSDBoolean(false)); body.put("AgentData",agent);
				items.add(xmlItem()); body.put("InventoryData",items);
				var event=new XMLEvent(f.bot,f.bot.region,body,packet.getName());
				if (xml) { f.store.updateCreateInventoryItemXMLImmediate(event); }
				else { f.store.updateCreateInventoryItemUDPImmediate(udp); }
				assertNull(receipt.item()); assertEquals(0,f.store.itemReads);
				assertTrue(f.store.inventoryDetailCommand(null,ITEM).startsWith("1 -"));
				f.store.itemReply=new LLSDMap(); var rows=new LLSDArray(); f.store.itemReply.put("items",rows);
				if (xml) { f.store.updateCreateInventoryItemXMLDelayed(event); }
				else { f.store.updateCreateInventoryItemUDPDelayed(udp); }
				assertNull(receipt.item()); assertEquals(1,f.store.itemReads);
				rows.add(item(ITEM));
				if (xml) { f.store.updateCreateInventoryItemXMLDelayed(event); }
				else { f.store.updateCreateInventoryItemUDPDelayed(udp); }
				assertEquals(0xe000,receipt.item().nextOwnerMask()); assertEquals(2,f.store.itemReads);
			}
		}
	}
	@Test void bulkFoldersAreReflectedInTheCacheForUdpAndEventQueueEvenWithoutItems() throws Exception {
		var f=fixture();
		var packet=new BulkUpdateInventory(f.bot); var folder=new BulkUpdateInventory_bFolderData();
		folder.vfolderid=new LLUUID(OTHER); folder.vparentid=new LLUUID(FOLDER); folder.vtype.value=-1;
		folder.vname=new Variable1("New folder"); packet.bfolderdata=List.of(new BulkUpdateInventory_bFolderData(),folder);
		f.bulk(packet); f.store.requireOwnedFolder(folder.vfolderid);
		assertTrue(f.store.inventoryFoldersCommand(null).contains("New folder"));
		var body=new LLSDMap(); var agent=new LLSDMap(); var folders=new LLSDArray(); var row=new LLSDMap();
		agent.put("AgentID",new LLSDUUID(OWNER)); agent.put("TransactionID",new LLSDUUID(TX)); body.put("AgentData",agent);
		row.put("FolderID",new LLSDUUID(OTHER)); row.put("ParentID",new LLSDUUID(OWNER));
		row.put("Type",new LLSDInteger(-1)); row.put("Name",new LLSDString("Renamed")); folders.add(row); body.put("FolderData",folders);
		f.store.bulkUpdateInventoryXMLImmediate(new XMLEvent(f.bot,f.bot.region,body,"BulkUpdateInventory"));
		String cached=f.store.inventoryFoldersCommand(null);
		assertTrue(cached.contains("Renamed")); assertFalse(cached.contains("New folder"));
	}
	private static UDPEvent wire(Fixture f,Message message) {
		ByteBuffer data=ByteBuffer.allocate(10+message.size());
		data.put((byte)0x40).putInt(1).put((byte)0).putInt(0xffff0000|message.getId());
		message.writeBytes(data);
		Packet decoded=Packet.decode(data.flip());
		assertEquals(message.getClass(),decoded.message().getClass());
		return new UDPEvent(f.bot,f.bot.region,decoded.message(),message.getName());
	}
	@Test void genericBulkUsesRealVariableWidthsNotationAndAgentBinding() throws Exception {
		var f=fixture();
		String folder="{'folder_data':[{'category_id':u"+OTHER+",'parent_id':u"+FOLDER+",'name':'L\\'ami \\xc3\\xa9','type_default':i-1}]}";
		var small=new GenericMessage(f.bot); small.bmethoddata.vmethod=new Variable1("BulkUpdateInventory");
		var part=new GenericMessage_bParamList(); part.vparameter=new Variable1(folder); small.bparamlist=List.of(part);
		small.bagentdata.vagentid=new LLUUID(OTHER);
		f.store.genericMessageUDPImmediate(wire(f,small));
		assertFalse(f.store.inventoryFoldersCommand(null).contains("ami"));
		small.bagentdata.vagentid=f.bot.getUUID(); f.store.genericMessageUDPImmediate(wire(f,small));
		assertTrue(f.store.inventoryFoldersCommand(null).contains("ami \u00e9"));
		var large=new LargeGenericMessage(); large.bagentdata=small.bagentdata; large.bagentdata.vtransactionid=TX;
		large.bmethoddata=small.bmethoddata;
		var parameter=new LargeGenericMessage_bParamList(); large.bparamlist=List.of(parameter);
		String item="<? llsd/notation ?>\n{'item_data':[{'agent_id':u"+OWNER+",'item_id':u"+ITEM+",'parent_id':u"+FOLDER+",'asset_id':u"+OTHER+
			",'type':'object','inv_type':'object','flags':b(4)\"\0\0\0\u0001\",'created_at':i123,'name':'HUD','desc':'synthetic',"+
			"'permissions':{'creator_id':u"+OWNER+",'owner_id':u"+OWNER+",'group_id':u"+OWNER+",'is_owner_group':0,"+
			"'base_mask':i57344,'owner_mask':i57344,'next_owner_mask':i8192,'group_mask':i0,'everyone_mask':i0},"+
			"'sale_info':{'sale_type':'not','sale_price':i0}}]}\0";
		try (var receipt=f.receipt()) {
			parameter.vparameter=new Variable2(item.replace("'agent_id':u"+OWNER,"'agent_id':u"+OTHER).getBytes(StandardCharsets.UTF_8));
			assertThrows(IOException.class,()->f.store.largeGenericMessageUDPImmediate(wire(f,large)));
			assertNull(receipt.item());
			parameter.vparameter=new Variable2(item.getBytes(StandardCharsets.UTF_8));
			f.store.largeGenericMessageUDPImmediate(wire(f,large));
			assertEquals(1,receipt.item().flags()); assertEquals(0x2000,receipt.item().nextOwnerMask());
			assertEquals(0,f.store.itemReads);
		}
	}
	@Test void genericEventQueueAcceptsBinaryNotationAndRejectsMalformedInputBeforePublishing() throws Exception {
		var f=fixture(); var body=new LLSDMap(); var agent=new LLSDMap(); var method=new LLSDMap(); var param=new LLSDMap();
		body.put("AgentData",agent); agent.put("AgentID",new LLSDUUID(OWNER)); body.put("MethodData",method);
		method.put("Method",new LLSDString("BulkUpdateInventory")); body.put("ParamList",param);
		var event=new XMLEvent(f.bot,f.bot.region,body,"LargeGenericMessage");
		String data="{'folder_data':[{'category_id':u"+OTHER+",'parent_id':u"+FOLDER+",'name':'Inbox','type':i-1}]}";
		for (String invalid:List.of(data+"junk",data.replace("'type':i-1","'type':i-1,'type':i6"),"{'folder_data':b(250)\"a\"}")) {
			param.put("Parameter",new LLSDString(invalid));
			assertThrows(IOException.class,()->f.store.largeGenericMessageXMLImmediate(event));
			assertFalse(f.store.inventoryFoldersCommand(null).contains("Inbox"));
		}
		param.put("Parameter",new LLSDBinary(Base64.getEncoder().encodeToString(data.getBytes(StandardCharsets.UTF_8))));
		f.store.largeGenericMessageXMLImmediate(event);
		f.store.requireOwnedFolder(new LLUUID(OTHER));
	}
	@Test void folderFallbackRequiresOneNewMatchingItemAndPreservesExistingItemsWhileAllowingSubfolders() throws Exception {
		for (int scenario=0;scenario<4;scenario++) {
			var f=fixture(); f.store.items=List.of(item(OTHER));
			f.store.categories=List.of(InventoryUUIDTest.category("88888888-8888-8888-8888-888888888888",FOLDER,OWNER,"subfolder"));
			try(var receipt=f.receipt()) {
				f.store.items=switch(scenario) {
					case 0->List.of(item(OTHER),item(ITEM)); case 1->List.of(item(OTHER));
					case 2->List.of(item(ITEM)); default->List.of(item(OTHER),item(ITEM),item(OWNER));
				};
				var fetched=f.store.refreshAgentFolderItems(new LLUUID(FOLDER));
				if (scenario==0) { assertEquals(ITEM,receipt.fallback(fetched).id().toLowerCase(Locale.ROOT)); assertEquals("exclusive-folder-arrival",receipt.binding()); }
				else { assertThrows(IOException.class,()->receipt.fallback(fetched)); }
				assertEquals(2,f.store.folderReads);
				assertThrows(IOException.class,()->f.store.refreshPrimFolderItems(new LLUUID(FOLDER)),"Backup exclusivity remains strict");
			}
		}
	}
	@Test void fallbackDiagnosticsDistinguishAbsentMultipleAndForeignTransactions() throws Exception {
		for (int scenario=0;scenario<3;scenario++) {
			var f=fixture();
			try (var receipt=f.receipt()) {
				if (scenario==2) { f.bulk(bulk(ITEM,new LLUUID(OTHER))); }
				f.store.items=scenario==0?List.of():scenario==1?List.of(item(ITEM),item(OTHER)):List.of(item(ITEM));
				String error=assertThrows(IOException.class,()->receipt.fallback(f.store.refreshAgentFolderItems(new LLUUID(FOLDER)))).getMessage();
				assertTrue(error.contains(scenario==0?"arrival absent":scenario==1?"Multiple new folder candidates":"Foreign transaction"));
				if (scenario!=0) { assertTrue(error.contains(ITEM)); }
				if (scenario==1) { assertTrue(error.contains(OTHER)); }
				if (scenario==2) { assertTrue(error.contains(OTHER)); }
			}
		}
	}
	@Test void lateForeignTransactionForCorrelatedItemCannotBecomeSuccess() throws Exception {
		var f=fixture();
		try (var receipt=f.receipt()) {
			f.bulk(bulk(ITEM,TX)); assertNotNull(receipt.item());
			f.bulk(bulk(ITEM,new LLUUID(OTHER)));
			String error=assertThrows(IOException.class,receipt::item).getMessage();
			assertTrue(error.contains("Conflicting foreign transaction")); assertTrue(error.contains(ITEM)); assertTrue(error.contains(OTHER));
		}
	}
	static LLSDMap xmlItem() {
		var block=new LLSDMap();
		for (String[] pair:new String[][]{{"ItemID",ITEM},{"FolderID",FOLDER},{"CreatorID",OWNER},{"OwnerID",OWNER},{"GroupID",OWNER},{"AssetID",OTHER}}) {
			block.put(pair[0],new LLSDUUID(new LLUUID(pair[1])));
		}
		for (String field:new String[]{"BaseMask","OwnerMask","GroupMask","EveryoneMask","NextOwnerMask","Flags"}) {
			block.put(field,new LLSDBinary(field.equals("NextOwnerMask")?0x80000000:0xe000));
		}
		block.put("GroupOwned",new LLSDBoolean(false)); block.put("Type",new LLSDInteger(6)); block.put("InvType",new LLSDInteger(6));
		block.put("SaleType",new LLSDInteger(0)); block.put("SalePrice",new LLSDInteger(0)); block.put("CreationDate",new LLSDInteger(1));
		block.put("Name",new LLSDString("HUD")); block.put("Description",new LLSDString("synthetic")); return block;
	}
	@Test void eventQueueUsesBigEndianUnsignedMaskBitsAndRejectsUnknownPermissionFieldsBeforeCaching() throws Exception {
		for (boolean create:new boolean[]{false,true}) {
			var f=fixture();
			try(var receipt=f.receipt()) {
				var body=new LLSDMap(); var agent=new LLSDMap(); var agents=new LLSDArray(); var items=new LLSDArray();
				agent.put("AgentID",new LLSDUUID(new LLUUID(OWNER))); agent.put("TransactionID",new LLSDUUID(TX));
				agent.put("SimApproved",new LLSDBoolean(true)); agents.add(agent); body.put("AgentData",agents);
				var item=xmlItem(); items.add(item); body.put(create?"InventoryData":"ItemData",items);
				var event=new XMLEvent(f.bot,f.bot.region,body,create?"UpdateCreateInventoryItem":"BulkUpdateInventory");
				if (create) { f.store.updateCreateInventoryItemXMLImmediate(event); } else { f.store.bulkUpdateInventoryXMLImmediate(event); }
				assertEquals(0x80000000,receipt.item().nextOwnerMask()); assertEquals(0x80000000,f.store.primItem(new LLUUID(ITEM)).nextOwnerMask());
			}
		}
		var f=fixture();
		try(var receipt=f.receipt()) {
			var packet=bulk(ITEM,TX); packet.bitemdata.get(0).vnextownermask=null;
			assertThrows(IOException.class,()->f.bulk(packet)); assertThrows(IOException.class,receipt::item);
			assertTrue(f.store.inventoryDetailCommand(null,ITEM).startsWith("1 -"));
		}
	}
}
