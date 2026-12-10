package net.coagulate.JSLBot.Handlers;

import com.google.gson.JsonParser;
import net.coagulate.JSLBot.*;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.*;
import static net.coagulate.JSLBot.Handlers.InventoryCopyTest.*;
import static net.coagulate.JSLBot.Handlers.InventoryDeleteTest.ROOT;
import static net.coagulate.JSLBot.Handlers.InventoryDeleteTest.reply;
import static net.coagulate.JSLBot.Handlers.InventoryUUIDTest.*;
import static org.junit.jupiter.api.Assertions.*;

class OutfitInspectTest {
	static final String COF="cccccccc-1111-2222-3333-444444444444", LINK="aaaaaaaa-1111-2222-3333-444444444444";
	static final String LINK2="bbbbbbbb-1111-2222-3333-444444444444", ASSET="eeeeeeee-1111-2222-3333-444444444444";
	static LLSDMap cof(String id,String owner) {
		var f=category(id,ROOT,owner,"Not selected by name"); f.put("type_default",new LLSDInteger(46)); return f;
	}
	static LLSDMap link(String id,String target) {
		var row=item(id); row.put("type",new LLSDInteger(24)); row.put("name",new LLSDString("Alias"));
		row.put("parent_id",new LLSDString(COF)); row.put("asset_id",new LLSDString(target)); return row;
	}
	static class Store extends Inventory {
		LLSDMap folder=folderReply(COF,List.of(),List.of()),items=reply();
		Runnable duringRead=()->{};
		int folderReads,itemReads;
		Store(InventoryDeleteTest.Bot bot,Configuration config) { super(bot,config); }
		@Override protected LLSDMap requestPrimFolder(LLUUID id) {
			assertEquals(new LLUUID(COF),id); folderReads++; duringRead.run(); return folder;
		}
		@Override protected LLSDMap requestPrimItem(LLUUID id) { itemReads++; return items; }
	}
	static class Fixture {
		final InventoryDeleteTest.Fixture region;
		final InventoryDeleteTest.Bot bot;
		final Store store;
		final Prims prims;
		final CommandEvent event;
		Fixture(LLSDMap... categories) throws Exception {
			region=new InventoryDeleteTest.Fixture(); bot=region.bot;
			var settings=new TransientConfiguration(); settings.put("spacingMillis","100");
			store=new Store(bot,settings); bot.store=store; store.run();
			store.readInventoryResponse(folderReply(ROOT,List.of(),List.of(categories)));
			event=new CommandEvent(bot,bot.region,"outfitInspect",Map.of(),null); event.localConsole(true);
			prims=new Prims(bot,settings) {
				@Override protected void send(Regional r,Message packet) {
					if (packet instanceof RequestMultipleObjects) { region.attachment(ITEM); }
					else if (packet instanceof ObjectSelect) {
						var p=new ObjectProperties_bObjectData(); p.vobjectid=new LLUUID(OTHER); p.vownerid=bot.getUUID();
						p.vname=new Variable1("Alias"); p.vdescription=new Variable1("private-root-description");
						var data=new ObjectProperties(); data.bobjectdata=List.of(p);
						((Objects)bot.getHandler("Objects")).objectPropertiesUDPImmediate(new UDPEvent(bot,r,data,"ObjectProperties"));
					} else { assertInstanceOf(ObjectDeselect.class,packet); }
				}
			};
		}
	}

	@Test void matchesOnlyByExactInventoryIdentityAndReportsMissingTargetsWithoutPrivateMetadata() throws Exception {
		var f=new Fixture(cof(COF,OWNER)); f.region.attachment(ITEM);
		var target=item(ITEM); target.put("name",new LLSDString("Visor")); target.put("desc",new LLSDString("private-target-description"));
		target.put("asset_id",new LLSDString(ASSET));
		String noMatch=LLUUID.random().toUUIDString(),missing=LLUUID.random().toUUIDString(),wearable=LLUUID.random().toUUIDString();
		var clothing=item(wearable); clothing.put("type",new LLSDInteger(5)); clothing.put("name",new LLSDString("private-shirt"));
		// Target metadata may precede its link. Bundled rows outside the COF are not themselves members.
		f.store.folder=folderReply(COF,List.of(target,link(LINK,ITEM),link(LINK2,ITEM),link(LLUUID.random().toUUIDString(),noMatch),
			item(noMatch),link(LLUUID.random().toUUIDString(),missing),link(LLUUID.random().toUUIDString(),wearable),clothing),List.of());
		var folder=(LLSDMap)((LLSDArray)f.store.folder.get("folders")).get().get(0);
		folder.put("version",new LLSDInteger(3)); folder.put("descendents",new LLSDInteger(5));
		String json=f.prims.outfitInspectCommand(f.event);
		var report=JsonParser.parseString(json).getAsJsonObject(); var rows=report.getAsJsonArray("objectLinks");
		assertEquals(4,rows.size()); assertEquals(1,f.store.itemReads); assertEquals(1,f.store.folderReads);
		for (int i=0;i<2;i++) {
			var matched=rows.get(i).getAsJsonObject();
			assertTrue(matched.get("duplicateCofLinks").getAsBoolean()); assertEquals("Visor",matched.get("targetName").getAsString());
			assertEquals("matched",matched.get("wear").getAsString()); assertEquals(OTHER,matched.getAsJsonArray("matchingRoots").get(0).getAsString());
			assertTrue(ITEM.equalsIgnoreCase(matched.get("target").getAsString()));
		}
		assertEquals("no-observed-match",rows.get(2).getAsJsonObject().get("wear").getAsString());
		assertEquals("target-unavailable",rows.get(3).getAsJsonObject().get("resolution").getAsString());
		assertEquals("unknown",rows.get(3).getAsJsonObject().get("wear").getAsString());
		assertEquals(0,report.get("unmappedRoots").getAsInt()); assertEquals(3,report.get("folderVersion").getAsInt());
		assertFalse(json.contains("private-")); assertFalse(json.toLowerCase(Locale.ROOT).contains(ASSET)); assertNull(f.bot.sent);
	}
	@Test void bindsFolderAndConnectionAndRefusesStaleForeignOrAmbiguousReads() throws Exception {
		var f=new Fixture(cof(COF,OTHER)); assertThrows(IOException.class,()->f.prims.outfitInspectCommand(f.event)); assertEquals(0,f.store.folderReads);
		f.store.readInventoryResponse(folderReply(ROOT,List.of(),List.of(cof(COF,OWNER))));
		f.event.localConsole(false); assertThrows(IllegalArgumentException.class,()->f.prims.outfitInspectCommand(f.event)); assertEquals(0,f.store.folderReads);
		f.event.localConsole(true);
		f.store.folder=folderReply(FOLDER,List.of(),List.of()); assertThrows(IOException.class,()->f.prims.outfitInspectCommand(f.event));
		f.store.folder=folderReply(COF,List.of(item(OTHER)),List.of()); assertThrows(IOException.class,()->f.prims.outfitInspectCommand(f.event));
		var foreign=objectMetadata(ITEM,OTHER);
		f.store.folder=folderReply(COF,List.of(link(LINK,ITEM),foreign),List.of()); assertThrows(IOException.class,()->f.prims.outfitInspectCommand(f.event));
		f.store.folder=folderReply(COF,List.of(),List.of());
		var folder=(LLSDMap)((LLSDArray)f.store.folder.get("folders")).get().get(0); folder.put("version",new LLSDInteger(0));
		assertTrue(assertThrows(IOException.class,()->f.prims.outfitInspectCommand(f.event)).getMessage().contains("Stale"));
		f.store.duringRead=()->f.bot.session=LLUUID.random(); assertThrows(IllegalStateException.class,()->f.prims.outfitInspectCommand(f.event));
		f.store.readInventoryResponse(folderReply(ROOT,List.of(),List.of(cof(LINK,OWNER))));
		assertTrue(assertThrows(IOException.class,()->f.prims.outfitInspectCommand(f.event)).getMessage().contains("Ambiguous"));
	}
	@Test void missingBundleFetchesTheExactTargetOnceAndDoesNotReuseItAfterAFailedRead() throws Exception {
		var f=new Fixture(cof(COF,OWNER));
		f.store.folder=folderReply(COF,List.of(link(LINK,ITEM),link(LINK2,ITEM)),List.of());
		f.store.items=reply(item(ITEM));
		var outfit=f.store.readCurrentOutfit(()->{});
		assertEquals(2,outfit.entries().size()); assertEquals("HUD",outfit.entries().get(0).targetName()); assertEquals(1,f.store.itemReads);
		f.store.items=reply(item(OTHER));
		var stale=f.store.readCurrentOutfit(()->{}).entries().get(0); assertEquals(2,f.store.itemReads);
		assertEquals("target-read-unverified",stale.resolution()); assertNull(stale.targetName());
	}
	@Test void exactItemFetchAcceptsOnlyTheOwnedRequestedLinkAndItsSingleNamedCompanion() throws Exception {
		var f=new Fixture(cof(COF,OWNER)); var link=link(LINK,ITEM); var target=item(ITEM); LLUUID id=new LLUUID(LINK);
		for (LLSDMap valid:List.of(reply(link,target),reply(target,link))) {
			f.store.items=valid; var exact=f.store.refreshPrimItem(id);
			assertEquals(id.toUUIDString(),exact.id()); assertEquals(new LLUUID(ITEM).toUUIDString(),exact.asset()); assertEquals(24,exact.type());
			assertTrue(f.store.inventoryDetailCommand(null,ITEM).startsWith("1 -"),"Unrequested companion is not cached");
		}
		for (LLSDMap bad:List.of(reply(target),reply(link,item(OTHER)),reply(link,link),reply(link,target,target),
			reply(target,item(LINK)),reply(link,objectMetadata(ITEM,OTHER)))) {
			f.store.items=bad; assertThrows(IOException.class,()->f.store.refreshPrimItem(id));
		}
	}
	@Test void loginAddsOnlyResolvedOwnedObjectLinksOnceWithoutRequiringModifyCopyOrAnEmptyPoint() throws Exception {
		var f=new Fixture(cof(COF,OWNER));
		var target=item(ITEM); target.put("inv_type",new LLSDInteger(17));
		var perms=(LLSDMap)target.get("permissions"); perms.put("owner_mask",new LLSDInteger(0));
		String direct=LLUUID.random().toUUIDString(),group=LLUUID.random().toUUIDString(),missing=LLUUID.random().toUUIDString();
		var nonlink=item(direct); nonlink.put("parent_id",new LLSDString(COF));
		var groupItem=item(group); ((LLSDMap)groupItem.get("permissions")).put("is_owner_group",new LLSDBoolean(true));
		f.store.folder=folderReply(COF,List.of(link(LINK,ITEM),link(LINK2,ITEM),target,nonlink,
			link(LLUUID.random().toUUIDString(),group),groupItem,link(LLUUID.random().toUUIDString(),missing)),List.of());
		var plan=f.store.prepareLoginAdds(new net.coagulate.JSLBot.Prims.PrimPackets.Identity(OWNER,OTHER),()->{});
		assertEquals(Set.of(new LLUUID(ITEM).toUUIDString()),plan.adds().keySet()); assertEquals(3,plan.skipped().size());
		var p=plan.adds().values().iterator().next();
		assertEquals(1,p.bheaderdata.vtotalobjects.value); assertEquals(0,p.bheaderdata.vfirstdetachall.value);
		assertNotEquals(new LLUUID(),p.bheaderdata.vcompoundmsgid); assertEquals(1,p.bobjectdata.size());
		var row=p.bobjectdata.get(0); assertEquals(0x80,row.vattachmentpt.value&255);
		assertEquals(new LLUUID(ITEM),row.vitemid); assertEquals(new LLUUID(OWNER),row.vownerid); assertNull(f.bot.sent);
	}
}
