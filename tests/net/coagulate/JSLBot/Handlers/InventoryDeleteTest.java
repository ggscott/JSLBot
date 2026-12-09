package net.coagulate.JSLBot.Handlers;

import net.coagulate.JSLBot.*;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.IOException;
import java.util.*;
import java.util.function.IntFunction;
import static net.coagulate.JSLBot.Handlers.InventoryCopyTest.*;
import static net.coagulate.JSLBot.Handlers.InventoryUUIDTest.*;
import static org.junit.jupiter.api.Assertions.*;

class InventoryDeleteTest {
	static final String ROOT="88888888-0000-0000-0000-000000000001",TRASH="88888888-0000-0000-0000-000000000002";
	static final String CHILD="88888888-0000-0000-0000-000000000003";
	static class Bot extends InventoryCopyTest.Bot {
		Inventory store;
		Bot(Configuration config) throws Exception { super(config); }
		@Override public Handler getHandler(String name) { return name.equals("Inventory")&&store!=null?store:super.getHandler(name); }
		@Override public LLUUID getInventoryRoot() { return new LLUUID(ROOT); }
	}
	static LLSDMap reply(LLSDMap... items) {
		var response=new LLSDMap(); var rows=new LLSDArray();
		for (var item:items) { rows.add(item); }
		response.put("items",rows); return response;
	}
	static LLSDMap moved() {
		var item=item(ITEM); item.put("parent_id",new LLSDString(TRASH)); return item;
	}
	static LLSDMap trash(String id,String owner) {
		var folder=category(id,ROOT,owner,"Trash"); folder.put("type_default",new LLSDInteger(14)); return folder;
	}
	static class Store extends Inventory {
		int reads;
		IntFunction<LLSDMap> response=n->reply(item(ITEM));
		Store(Bot bot,Configuration config) { super(bot,config); }
		@Override protected LLSDMap requestPrimItem(LLUUID id) {
			assertEquals(new LLUUID(ITEM),id); return response.apply(++reads);
		}
		String children(String folder) throws Exception {
			var dump=Inventory.class.getDeclaredMethod("inventoryDump",LLUUID.class,String.class);
			dump.setAccessible(true); return (String)dump.invoke(this,new LLUUID(folder),"");
		}
	}
	static class Fixture {
		final Bot bot;
		final Store store;
		final Prims prims;
		final List<MoveInventoryItem> sent=new ArrayList<>();
		Fixture(int timeout,boolean complete,LLSDMap... folders) throws Exception {
			LLCATruster.doNotUse();
			var config=new TransientConfiguration();
			config.put("handlers","CnC,Inventory,Objects,Prims"); config.put("CnC.authoriser","DenyAll");
			config.put("firstname","Offline"); config.put("lastname","Delete"); config.put("handoffTimeoutMillis",Integer.toString(timeout));
			bot=new Bot(config); store=new Store(bot,config); bot.store=store;
			if (complete) { store.run(); } // Empty offline bootstrap; install fixture data afterwards.
			var categories=new ArrayList<>(List.of(folders)); categories.add(category(FOLDER,ROOT,OWNER,"Objects"));
			store.readInventoryResponse(folderReply(ROOT,List.of(item(ITEM)),categories));
			var avatar=bot.region.getObject(7); avatar.agent=true; avatar.fullid=bot.getUUID();
			prims=new Prims(bot,config) {
				@Override protected void send(Regional region,Message message) {
					assertSame(bot.getRegional(),region); sent.add(assertInstanceOf(MoveInventoryItem.class,message));
				}
			};
		}
		Fixture(boolean complete,LLSDMap... folders) throws Exception { this(25,complete,folders); }
		Fixture() throws Exception { this(true,trash(TRASH,OWNER)); }
		String execute() throws IOException { return prims.inventoryDeleteCommand(null,ITEM,"true","true"); }
		void attachment(String item) {
			var data=new ObjectUpdate_bObjectData(); data.vid=new U32(8); data.vfullid=new LLUUID(OTHER); data.vpcode=new U8(9);
			data.vparentid=new U32(7); data.vscale=new LLVector3(1,1,1); data.vobjectdata.value=new byte[60];
			data.vnamevalue=new Variable2(item==null?"":"AttachItemID STRING RW SV "+item);
			var packet=new ObjectUpdate(); packet.bobjectdata=List.of(data);
			bot.region.getObject(8).requested=true;
			((Objects)bot.getHandler("Objects")).objectUpdateUDPImmediate(new UDPEvent(bot,bot.region,packet,"ObjectUpdate"));
		}
	}

	@Test void previewIsDefaultConfirmationAloneNeverMovesAndSelectorsAreStrict() throws Exception {
		var f=new Fixture();
		var prepare=Brain.class.getDeclaredMethod("prepare"); prepare.setAccessible(true); prepare.invoke(f.bot.brain());
		assertTrue(f.bot.brain().getCommands().contains("inventorydeletecommand"));
		for (String confirm:new String[]{null,"true"}) {
			String preview=f.prims.inventoryDeleteCommand(null,ITEM,null,confirm);
			for (String detail:List.of("Preview",ITEM.toUpperCase(Locale.ROOT),"HUD",FOLDER,TRASH)) { assertTrue(preview.contains(detail)); }
		}
		for (String invalid:new String[]{null,"HUD","name:HUD",ITEM+","+OTHER,new LLUUID().toUUIDString(),"1-2-3-4-5"}) {
			assertThrows(IllegalArgumentException.class,()->f.prims.deleteInventory(invalid,true,true));
		}
		assertThrows(IllegalArgumentException.class,()->f.prims.inventoryDeleteCommand(null,ITEM,"true",null));
		assertThrows(IllegalArgumentException.class,()->f.prims.inventoryDeleteCommand(null,ITEM,"yes","true"));
		assertThrows(IllegalArgumentException.class,()->f.prims.inventoryDeleteCommand(null,ITEM,"true","yes"));
		assertEquals(2,f.store.reads); assertTrue(f.sent.isEmpty());
	}

	@Test void movesOneUnwornNoCopyObjectWithoutRenamingThenReparentsBothCacheIndexes() throws Exception {
		var f=new Fixture(2000,true,trash(TRASH,OWNER));
		f.attachment(CHILD);
		f.store.response=n->{
			var metadata=n<3?item(ITEM):moved(); // First readback still reports the old parent.
			((LLSDMap)metadata.get("permissions")).put("owner_mask",new LLSDInteger(0));
			return reply(metadata);
		};
		assertTrue(f.store.children(FOLDER).contains("-HUD"));
		assertTrue(f.execute().startsWith("Confirmed:")); assertEquals(3,f.store.reads);
		assertEquals(1,f.sent.size()); var move=f.sent.get(0);
		assertEquals(f.bot.getUUID(),move.bagentdata.vagentid); assertEquals(f.bot.session,move.bagentdata.vsessionid);
		assertEquals(1,move.bagentdata.vstamp.value); assertEquals(1,move.binventorydata.size());
		var row=move.binventorydata.get(0); assertEquals(new LLUUID(ITEM),row.vitemid);
		assertEquals(new LLUUID(TRASH),row.vfolderid); assertEquals(0,row.vnewname.value.length);
		assertFalse(f.store.children(FOLDER).contains("-HUD")); assertTrue(f.store.children(TRASH).contains("-HUD"));
		assertEquals(TRASH,f.store.primItem(new LLUUID(ITEM)).parent());
		assertEquals(new LLUUID(ITEM).toUUIDString()+" : HUD",f.store.inventoryFindCommand(null,"HUD"));
		assertThrows(IllegalArgumentException.class,f::execute); assertEquals(1,f.sent.size());
	}

	@Test void requiresCompletedBootstrapAnItemAndExactlyOneOwnedSystemTrash() throws Exception {
		var incomplete=new Fixture(false,trash(TRASH,OWNER));
		assertThrows(IllegalStateException.class,incomplete::execute); assertEquals(0,incomplete.store.reads);
		assertTrue(incomplete.sent.isEmpty());
		for (var f:List.of(new Fixture(true),new Fixture(true,trash(TRASH,OTHER)),
				new Fixture(true,trash(TRASH,OWNER),trash(CHILD,OWNER)))) {
			assertThrows(IllegalStateException.class,f::execute); assertTrue(f.sent.isEmpty());
		}
		var f=new Fixture();
		assertThrows(IOException.class,()->f.prims.deleteInventory(FOLDER,true,true)); assertEquals(0,f.store.reads);
		f.store.readInventoryResponse(folderReply(TRASH,List.of(),List.of(category(CHILD,TRASH,OWNER,"Nested"))));
		var nested=item(ITEM); nested.put("parent_id",new LLSDString(CHILD)); f.store.response=n->reply(nested);
		assertThrows(IllegalArgumentException.class,f::execute);
		nested.put("parent_id",new LLSDString(OTHER)); assertThrows(IllegalStateException.class,f::execute);
		assertTrue(f.sent.isEmpty());
	}

	@ParameterizedTest @ValueSource(ints={24,25,5,13,8,99})
	void refusesLinksFoldersWearablesAndUnknownTypes(int type) throws Exception {
		var f=new Fixture(); var source=item(ITEM); source.put("type",new LLSDInteger(type)); f.store.response=n->reply(source);
		assertThrows(IllegalArgumentException.class,f::execute); assertTrue(f.sent.isEmpty());
	}
	@Test void refusesUnknownUnownedMismatchedAmbiguousAndUnconfirmedItemsWithoutUsingCachedFallback() throws Exception {
		var f=new Fixture(); var foreign=item(ITEM);
		((LLSDMap)foreign.get("permissions")).put("owner_id",new LLSDString(OTHER));
		for (var response:List.of(reply(foreign),reply(item(OTHER)),reply(),new LLSDMap(),reply(item(ITEM),item(ITEM)))) {
			f.store.response=n->response; assertThrows(IOException.class,f::execute);
		}
		var source=item(ITEM); f.store.response=n->reply(source);
		for (Atomic groupFlag:List.of(new LLSDBoolean(true),new LLSDString("unknown"))) {
			((LLSDMap)source.get("permissions")).put("is_owner_group",groupFlag);
			assertThrows(IllegalArgumentException.class,f::execute);
		}
		assertTrue(f.sent.isEmpty());
	}
	@Test void refusesWornOrUnmappedObjectsAndUnknownAvatarTrackingButAllowsNonWearableNotecard() throws Exception {
		var f=new Fixture(); f.attachment(ITEM); assertThrows(IllegalArgumentException.class,f::execute);
		f.attachment(null); assertThrows(IllegalStateException.class,f::execute);
		f.bot.region.killObject(8); f.bot.region.getObject(9); assertThrows(IllegalStateException.class,f::execute);
		f.bot.region.killObject(7); assertThrows(IllegalStateException.class,f::execute);
		assertTrue(f.sent.isEmpty());
		f.store.response=n->{ var note=item(ITEM); note.put("type",new LLSDInteger(7)); note.put("inv_type",new LLSDInteger(7)); return reply(note); };
		assertTrue(f.prims.deleteInventory(ITEM,false,false).startsWith("Preview"));
	}
	@Test void unchangedParentTimesOutAndMissingWrongOrForeignReadbackNeverProvesDeletion() throws Exception {
		for (var response:List.of(reply(item(ITEM)),reply(),reply(item(OTHER)),new LLSDMap())) {
			var f=new Fixture(); f.store.response=n->n==1?reply(item(ITEM)):response;
			var error=assertThrows(IOException.class,f::execute);
			assertTrue(error.getMessage().contains("unverified")); assertTrue(error.getMessage().contains("inventoryInspect"));
			assertEquals(1,f.sent.size()); assertTrue(f.store.children(TRASH).isEmpty());
		}
		var f=new Fixture(); var foreign=moved(); ((LLSDMap)foreign.get("permissions")).put("owner_id",new LLSDString(OTHER));
		f.store.response=n->n==1?reply(item(ITEM)):reply(foreign);
		assertTrue(assertThrows(IOException.class,f::execute).getMessage().contains("unverified"));
		assertEquals(1,f.sent.size()); assertTrue(f.store.children(TRASH).isEmpty());
	}
	@Test void refusesConnectionChangesBeforeSendOrDuringReadbackAndDoesNotPublishStaleParent() throws Exception {
		for (int changeAt:List.of(1,2)) {
			for (boolean changeSession:List.of(true,false)) {
				var f=new Fixture(); var elsewhere=region(f.bot,2L);
				f.store.response=n->{
					if (n==changeAt) {
						if (changeSession) { f.bot.session=LLUUID.random(); } else { f.bot.region=elsewhere; }
					}
					return reply(n==1?item(ITEM):moved());
				};
				var failure=assertThrows(IOException.class,f::execute); assertTrue(failure.getMessage().contains("Connection changed"));
				assertEquals(changeAt-1,f.sent.size()); assertTrue(f.store.children(TRASH).isEmpty());
			}
		}
	}
}
