package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class InventoryHandoffTest {
	static final String ITEM="AAAAAAAA-1111-2222-3333-444444444444";
	static final String OFFER="BBBBBBBB-1111-2222-3333-444444444444";
	static final String FOLDER="CCCCCCCC-1111-2222-3333-444444444444";
	static final String COPY="DDDDDDDD-1111-2222-3333-444444444444";
	static final String HIDDEN_ASSET="00000000-0000-0000-0000-000000000000";
	static TaskInventory.Item item(String owner,int mask) {
		return item(owner,mask,ITEM);
	}
	static TaskInventory.Item item(String owner,int mask,String asset) {
		return new TaskInventory.Item(ITEM,FOLDER,asset,owner,owner,ITEM,mask,mask,0,0,mask,false,
			6,6,0,0,0,"HUD copy","Editable working copy",1);
	}
	static ImprovedInstantMessage offer(int dialog) {
		var message=new ImprovedInstantMessage();
		message.bagentdata.vagentid=new LLUUID(HudReadTest.OWNER);
		message.bmessageblock.vtoagentid=new LLUUID(HudReadTest.WEARER);
		message.bmessageblock.vid=new LLUUID(OFFER); message.bmessageblock.vdialog=new U8(dialog);
		message.bmessageblock.vfromagentname=new Variable1("Owner"); message.bmessageblock.vmessage=new Variable2("HUD copy");
		byte[] bucket=new byte[17]; bucket[0]=6; new LLUUID(ITEM).write(ByteBuffer.wrap(bucket,1,16));
		message.bmessageblock.vbinarybucket=new Variable2(bucket);
		return message;
	}
	static class Bot extends HudReadTest.OfflineBot {
		FakeInventory inventory;
		Bot(Configuration config) { super(config); inventory=new FakeInventory(this,config); }
		@Override public Handler getHandler(String name) {
			return name.equals("Inventory")&&inventory!=null?inventory:super.getHandler(name);
		}
	}
	static class FakeInventory extends Inventory {
		TaskInventory.Item object=item(HudReadTest.WEARER,0xe000);
		int missing,queries;
		boolean unavailable;
		Runnable onRefresh;
		FakeInventory(JSLBot bot,Configuration config) { super(bot,config); }
		@Override public TaskInventory.Item refreshPrimItem(LLUUID id) throws IOException {
			queries++;
			if(onRefresh!=null) { onRefresh.run(); }
			if (unavailable||missing-->0) { throw new ItemUnavailableException("not delivered"); }
			assertEquals(ITEM,id.toUUIDString()); return object;
		}
		@Override public TaskInventory.Item refreshOfferItem(LLUUID id) throws IOException { return refreshPrimItem(id); }
		@Override public TaskInventory.Item checkedOfferItem(LLUUID id) { assertEquals(ITEM,id.toUUIDString()); return object; }
		@Override public LLUUID folderForType(int type) { return new LLUUID(FOLDER); }
		@Override public void requireOwnedFolder(LLUUID id) {
			if (!id.equals(new LLUUID(FOLDER))) { throw new IllegalArgumentException("wrong folder"); }
		}
	}
	static class Service extends Prims {
		final Bot client;
		final List<Message> sent=new ArrayList<>();
		boolean attachReply=true,detachReply=true,missingItemMapping,removeOriginal,changeSession;
		int resultPoint=37;
		int ownerMask=0xe000,skipPropertiesAt=-1,skipGeometryAt=-1;
		String privateMetadata="";
		Service(Bot bot,Configuration config) { super(bot,config); client=bot; }
		void root(String uuid,int local,int point,String owner,String item) {
			var object=client.region.getObject(local); object.requested=true;
			var data=new ObjectUpdate_bObjectData();
			data.vid=new U32(local); data.vfullid=new LLUUID(uuid); data.vpcode=new U8(9); data.vparentid=new U32(7);
			data.vstate=new U8(((point&15)<<4)|((point&0xf0)>>4)); data.vownerid=new LLUUID(owner);
			data.vscale=new LLVector3(1,1,1); data.vobjectdata.value=new byte[60];
			data.vnamevalue=new Variable2((item==null?"":"AttachItemID STRING RW SV "+item)+"\n"+privateMetadata);
			var packet=new ObjectUpdate(); packet.bobjectdata=List.of(data);
			objects().objectUpdateUDPImmediate(new UDPEvent(client,client.region,packet,"ObjectUpdate"));
		}
		net.coagulate.JSLBot.Handlers.Objects objects() { return (net.coagulate.JSLBot.Handlers.Objects)client.getHandler("Objects"); }
		@Override protected void send(Regional region,Message message) {
			sent.add(message);
			if (message instanceof RequestMultipleObjects request) {
				for (var d:request.bobjectdata) {
					if (d.vid.value==skipGeometryAt) { continue; }
					ObjectData o=region.getObject(d.vid.value);
					root(o.fullid.toUUIDString(),o.id.value,(o.primState.attachmentState()&15)*16+(o.primState.attachmentState()>>4),
						o.updateOwner.toUUIDString(),o.attachmentItemId);
				}
			}
			if (message instanceof ObjectSelect select) {
				for (var d:select.bobjectdata) {
					if (d.vobjectlocalid.value==skipPropertiesAt) { continue; }
					ObjectData o=region.getObject(d.vobjectlocalid.value);
					var p=new ObjectProperties_bObjectData(); p.vobjectid=o.fullid; p.vownerid=o.updateOwner;
					p.vownermask=new U32(ownerMask); p.vname=new Variable1(o.id.value==42?"LSCS":"HUD copy");
					p.vdescription=new Variable1(privateMetadata);
					var reply=new ObjectProperties(); reply.bobjectdata=List.of(p);
					objects().objectPropertiesUDPImmediate(new UDPEvent(client,region,reply,"ObjectProperties"));
				}
			}
			if (message instanceof RezSingleAttachmentFromInv&&attachReply) {
				if (removeOriginal) { region.killObject(42); }
				root(COPY,88,resultPoint,HudReadTest.WEARER,missingItemMapping?null:ITEM);
			}
			if (message instanceof ObjectDetach detach&&detachReply) { region.killObject(detach.bobjectdata.get(0).vobjectlocalid.value); }
			if (message instanceof RezSingleAttachmentFromInv&&changeSession) { client.session=LLUUID.random(); }
		}
	}
	record Fixture(Bot bot,Service service) {}
	private static CommandEvent attachments(Fixture f) {
		CommandEvent event=new CommandEvent(f.bot,f.bot.region,"attachments",Map.of(),null);
		event.localConsole(true); return event;
	}
	static Fixture fixture() throws Exception {
		LLCATruster.doNotUse(); Configuration config=HudReadTest.config(); config.put("handoffTimeoutMillis","500");
		Bot bot=new Bot(config);
		var prepare=Brain.class.getDeclaredMethod("prepare"); prepare.setAccessible(true); prepare.invoke(bot.brain());
		Service service=new Service(bot,config);
		ObjectData avatar=bot.region.getObject(7); avatar.agent=true; avatar.fullid=new LLUUID(HudReadTest.WEARER);
		service.root(HudReadTest.ROOT,42,38,HudReadTest.OWNER,null);
		return new Fixture(bot,service);
	}
	@Test void attachmentDiagnosticRefreshesOnlyDirectWornRootsAndOmitsPrivateFields() throws Exception {
		Fixture f=fixture();
		assertTrue(f.bot.brain().getCommands().contains("attachmentscommand"));
		assertTrue(Prims.needsWorker("attachmentsCommand"));
		f.service.ownerMask=0x2000; // No Modify; observation does not require it.
		f.service.privateMetadata="Config STRING RW SV PRIVATE-HUD-SETTING";
		f.service.root(COPY,-3,2,HudReadTest.WEARER,ITEM);
		f.service.root(HudReadTest.ROOT,42,38,HudReadTest.OWNER,OFFER);
		for (int[] other:List.of(new int[]{10,0},new int[]{11,10},new int[]{12,-3})) {
			ObjectData o=f.bot.region.getObject(other[0]); o.fullid=LLUUID.random(); o.parentid=new U32(other[1]);
			o.agent=other[0]==10;
		}
		String result=f.service.attachmentsCommand(attachments(f));
		assertFalse(result.contains("PRIVATE-HUD-SETTING")); assertFalse(result.contains("STRING RW SV"));
		var report=com.google.gson.JsonParser.parseString(result).getAsJsonObject();
		assertTrue(report.get("complete").getAsBoolean()); assertTrue(report.get("observedAtMillis").getAsLong()>0);
		var roots=report.getAsJsonArray("roots"); assertEquals(2,roots.size());
		var skull=roots.get(0).getAsJsonObject(); var hud=roots.get(1).getAsJsonObject();
		assertEquals(Set.of("rootUuid","localId","parentId","attachmentPoint","pointName","name","attachmentItemId",
			"geometryFresh","propertiesFresh","issues"),skull.keySet());
		assertEquals("Skull",skull.get("pointName").getAsString()); assertEquals(2,skull.get("attachmentPoint").getAsInt());
		assertEquals(COPY,skull.get("rootUuid").getAsString()); assertEquals(Integer.toUnsignedLong(-3),skull.get("localId").getAsLong());
		assertEquals(7,skull.get("parentId").getAsLong()); assertEquals("HUD copy",skull.get("name").getAsString());
		assertEquals(ITEM.toLowerCase(Locale.ROOT),skull.get("attachmentItemId").getAsString());
		assertTrue(skull.get("geometryFresh").getAsBoolean()); assertTrue(skull.get("propertiesFresh").getAsBoolean());
		assertEquals(38,hud.get("attachmentPoint").getAsInt()); assertEquals(HudReadTest.ROOT,hud.get("rootUuid").getAsString());
		assertTrue(f.service.sent.stream().allMatch(m->m instanceof RequestMultipleObjects||m instanceof ObjectSelect||m instanceof ObjectDeselect));
		assertEquals(0,f.bot.inventory.queries);
	}
	@Test void attachmentDiagnosticReportsPartialReadbackAndNeverSubstitutesStaleOrRootIds() throws Exception {
		Fixture f=fixture(); f.service.root(COPY,43,2,HudReadTest.WEARER,COPY);
		f.service.skipPropertiesAt=43; f.service.skipGeometryAt=42;
		f.bot.region.getObject(43).name="STALE-NAME";
		f.bot.region.getObject(42).attachmentItemId=ITEM; // Stale without refreshed geometry.
		f.bot.region.getObject(99); // Unresolved parentage, not a confirmed attachment.
		String result=f.service.attachmentsCommand(attachments(f));
		var report=com.google.gson.JsonParser.parseString(result).getAsJsonObject();
		assertFalse(report.get("complete").getAsBoolean()); assertFalse(result.contains("STALE-NAME")); assertFalse(result.contains(ITEM));
		assertTrue(report.get("issues").toString().contains("Unknown parentage")); assertTrue(report.get("issues").toString().contains("refresh incomplete"));
		var rows=report.getAsJsonArray("roots"); assertEquals(2,rows.size());
		var skull=rows.get(0).getAsJsonObject(); var hud=rows.get(1).getAsJsonObject();
		assertTrue(skull.get("geometryFresh").getAsBoolean()); assertFalse(skull.get("propertiesFresh").getAsBoolean());
		assertTrue(skull.get("attachmentItemId").isJsonNull()); assertTrue(skull.get("name").isJsonNull());
		assertTrue(hud.get("attachmentPoint").isJsonNull()); assertTrue(hud.get("attachmentItemId").isJsonNull());
		assertFalse(hud.get("geometryFresh").getAsBoolean()); assertTrue(hud.get("propertiesFresh").getAsBoolean());
	}
	@Test void attachmentDiagnosticDoesNotClaimAnEmptyOrUnverifiedOutfit() throws Exception {
		Fixture f=fixture(); CommandEvent event=attachments(f); event.localConsole(false);
		assertThrows(IllegalArgumentException.class,()->f.service.attachmentsCommand(event)); assertTrue(f.service.sent.isEmpty());
		event.localConsole(true);
		var missing=com.google.gson.JsonParser.parseString(f.service.attachmentsCommand(event)).getAsJsonObject();
		assertTrue(missing.getAsJsonArray("roots").get(0).getAsJsonObject().get("attachmentItemId").isJsonNull());
		assertFalse(missing.get("complete").getAsBoolean());
		f.bot.region.killObject(42);
		var empty=com.google.gson.JsonParser.parseString(f.service.attachmentsCommand(event)).getAsJsonObject();
		assertFalse(empty.get("complete").getAsBoolean()); assertEquals(0,empty.getAsJsonArray("roots").size());
		f.bot.region.killObject(7);
		assertTrue(assertThrows(IllegalStateException.class,()->f.service.attachmentsCommand(event)).getMessage().contains("avatar unavailable"));
	}
	@Test void inspectionRefreshesNoModifyNoCopyMetadataWithoutWeakeningEditableObjectGuard() throws Exception {
		Fixture f=fixture();
		assertTrue(f.bot.brain().getCommands().contains("inventoryinspectcommand"));
		f.bot.inventory.object=new TaskInventory.Item(ITEM,FOLDER,HIDDEN_ASSET,HudReadTest.OWNER,HudReadTest.WEARER,COPY,
			0x7fffffff,0x80000,7,0x80000000,0x80000,false,6,6,0x80000100,1,123,"Restricted object","inspection only",1700000000);
		var data=com.google.gson.JsonParser.parseString(f.service.inventoryInspectCommand(null,ITEM)).getAsJsonObject();
		assertEquals(ITEM,data.get("item").getAsString()); assertEquals(FOLDER,data.get("folder").getAsString());
		assertEquals(HIDDEN_ASSET,data.get("asset").getAsString()); assertEquals(6,data.get("type").getAsInt()); assertEquals(6,data.get("inventoryType").getAsInt());
		assertEquals("Restricted object",data.get("name").getAsString()); assertEquals("inspection only",data.get("description").getAsString());
		assertEquals(0x7fffffffL,data.get("baseMask").getAsLong()); assertEquals(0x80000L,data.get("ownerMask").getAsLong());
		assertEquals(0x80000L,data.get("nextOwnerMask").getAsLong()); assertEquals(2147483648L,data.get("everyoneMask").getAsLong());
		assertEquals(7,data.get("groupMask").getAsInt()); assertEquals(2147483904L,data.get("flags").getAsLong());
		assertEquals(1700000000,data.get("creationDate").getAsInt()); assertEquals(1,f.bot.inventory.queries);
		assertThrows(IllegalArgumentException.class,()->f.service.inventoryObject(ITEM));
		f.bot.inventory.object=item(HudReadTest.WEARER,0x2000);
		var changed=com.google.gson.JsonParser.parseString(f.service.inventoryInspectCommand(null,ITEM)).getAsJsonObject();
		assertEquals("HUD copy",changed.get("name").getAsString()); assertEquals(0x2000,changed.get("ownerMask").getAsInt());
		assertEquals(3,f.bot.inventory.queries); assertTrue(f.service.sent.isEmpty());
	}
	@Test void inspectionReportsInventoryLinkMetadataWithoutFollowingItOrRequiringObjectType() throws Exception {
		Fixture f=fixture();
		f.bot.inventory.object=new TaskInventory.Item(ITEM,FOLDER,COPY,HudReadTest.WEARER,HudReadTest.WEARER,ITEM,
			0x80000,0x80000,0,0,0x80000,false,24,24,0,0,0,"Inventory link","target UUID only",2);
		var data=com.google.gson.JsonParser.parseString(f.service.inventoryInspectCommand(null,ITEM)).getAsJsonObject();
		assertEquals(24,data.get("type").getAsInt()); assertEquals(24,data.get("inventoryType").getAsInt());
		assertEquals(COPY,data.get("asset").getAsString()); assertEquals(1,f.bot.inventory.queries); assertTrue(f.service.sent.isEmpty());
		assertThrows(IllegalArgumentException.class,()->f.service.inventoryObject(ITEM));
	}
	@Test void inspectionRejectsForeignOwnershipAndConnectionDriftAndDoesNotRetryFailedMetadataReads() throws Exception {
		Fixture f=fixture(); f.bot.inventory.object=item(HudReadTest.OWNER,0);
		assertThrows(IOException.class,()->f.service.inspectInventory(ITEM)); assertEquals(1,f.bot.inventory.queries);
		f.bot.inventory.object=item(HudReadTest.WEARER,0); f.bot.inventory.onRefresh=()->f.bot.session=LLUUID.random();
		assertThrows(IllegalStateException.class,()->f.service.inspectInventory(ITEM)); assertEquals(2,f.bot.inventory.queries);
		f.bot.inventory.onRefresh=null; f.bot.inventory.unavailable=true;
		assertThrows(Inventory.ItemUnavailableException.class,()->f.service.inspectInventory(ITEM));
		assertEquals(3,f.bot.inventory.queries); assertTrue(f.service.sent.isEmpty());
	}
	static TaskInventory.Item rightsItem(int base,int owner,int next) {
		var item=item(HudReadTest.WEARER,owner,HIDDEN_ASSET);
		return new TaskInventory.Item(item.id(),item.parent(),item.asset(),item.creator(),item.owner(),item.group(),
			base,owner,item.groupMask(),item.everyoneMask(),next,false,item.type(),item.inventoryType(),item.flags(),
			item.saleType(),item.salePrice(),item.name(),item.description(),item.creationDate());
	}
	static com.google.gson.JsonObject checked(Fixture f,int bits,boolean execute,boolean confirm) throws IOException {
		return com.google.gson.JsonParser.parseString(f.service.sendInventoryChecked(ITEM,HudReadTest.OWNER,bits,execute,confirm)).getAsJsonObject();
	}
	@Test void checkedOfferRejectsObservedMoveOnlyInventoryDespiteFullSenderPrimStyleMasks() throws Exception {
		Fixture f=fixture(); f.bot.inventory.object=rightsItem(581632,581632,524288);
		var result=checked(f,0xe000,true,true); var rights=result.getAsJsonObject("rights");
		assertEquals("rejected",result.get("status").getAsString()); assertFalse(result.get("eligible").getAsBoolean());
		assertEquals(524288,rights.get("nextOwnerMask").getAsInt());
		assertEquals(List.of("modify","copy","transfer"),rights.getAsJsonArray("missingExpected").asList().stream().map(com.google.gson.JsonElement::getAsString).toList());
		assertEquals(rights.get("missingExpected"),rights.get("missingFromNextOwner"));
		assertTrue(result.get("detail").getAsString().contains("not in-world prim editing rights"));
		assertEquals(1,f.bot.inventory.queries); assertTrue(f.service.sent.isEmpty()); assertTrue(result.get("offerTransaction").isJsonNull());
	}
	@Test void checkedOfferRequiresEveryExpectedBitInBaseOwnerAndNextAndSenderCopyTransfer() throws Exception {
		for (int field=0;field<3;field++) {
			Fixture f=fixture(); f.bot.inventory.object=rightsItem(field==0?0xa000:0xe000,field==1?0xa000:0xe000,field==2?0xa000:0xe000);
			var result=checked(f,0xe000,true,true);
			assertEquals("rejected",result.get("status").getAsString());
			assertEquals("modify",result.getAsJsonObject("rights").getAsJsonArray(
				field==0?"missingFromBase":field==1?"missingFromOwner":"missingFromNextOwner").get(0).getAsString());
			assertTrue(f.service.sent.isEmpty());
		}
		Fixture f=fixture(); f.bot.inventory.object=rightsItem(0x4000,0x4000,0xe000);
		var result=checked(f,0x4000,true,true); var rights=result.getAsJsonObject("rights");
		assertTrue(rights.getAsJsonArray("missingExpected").isEmpty());
		assertEquals(List.of("copy","transfer"),rights.getAsJsonArray("missingSenderPrerequisites").asList().stream().map(com.google.gson.JsonElement::getAsString).toList());
		assertEquals("rejected",result.get("status").getAsString()); assertTrue(f.service.sent.isEmpty());
	}
	@Test void checkedOfferPreviewAndConfirmationUseFreshExactItemAndReportOnlySubmissionNotDelivery() throws Exception {
		Fixture f=fixture(); f.bot.inventory.object=rightsItem(-1,-1,0xe000);
		assertTrue(f.bot.brain().getCommands().contains("inventorysendcheckedcommand"));
		var preview=checked(f,0xe000,false,false); assertEquals("preview",preview.get("status").getAsString());
		assertEquals(4294967295L,preview.getAsJsonObject("rights").get("baseMask").getAsLong()); assertTrue(f.service.sent.isEmpty());
		assertThrows(IllegalArgumentException.class,()->checked(f,0xe000,true,false));
		var result=checked(f,0xe000,true,true); assertEquals(3,f.bot.inventory.queries); assertEquals(1,f.service.sent.size());
		assertEquals("offer-submitted-recipient-unverified",result.get("status").getAsString());
		ImprovedInstantMessage packet=(ImprovedInstantMessage)f.service.sent.get(0);
		ByteBuffer bytes=ByteBuffer.allocate(packet.size()); packet.writeBytes(bytes); bytes.flip();
		var wire=new ImprovedInstantMessage(); wire.readBytes(bytes);
		assertEquals(new LLUUID(HudReadTest.OWNER),wire.bmessageblock.vtoagentid);
		assertEquals(new LLUUID(HudReadTest.WEARER),wire.bagentdata.vagentid); assertEquals(f.bot.session,wire.bagentdata.vsessionid);
		assertEquals(result.get("offerTransaction").getAsString(),wire.bmessageblock.vid.toUUIDString()); assertEquals(4,wire.bmessageblock.vdialog.value);
		assertEquals(6,wire.bmessageblock.vbinarybucket.value[0]);
		assertArrayEquals(new LLUUID(ITEM).content().array(),Arrays.copyOfRange(wire.bmessageblock.vbinarybucket.value,1,17));
		assertTrue(result.get("detail").getAsString().contains("contents"));
		assertEquals(HIDDEN_ASSET,f.bot.inventory.object.asset(),"No asset/source lookup needed or performed");
	}
	@Test void checkedOfferDoesNotSendWhenPermissionsIdentityOrConnectionChangeOnFinalRefresh() throws Exception {
		for (int scenario=0;scenario<3;scenario++) {
			Fixture f=fixture(); final int change=scenario;
			f.bot.inventory.onRefresh=()->{
				if (f.bot.inventory.queries==2) {
					if (change==0) { f.bot.inventory.object=rightsItem(0xe000,0xe000,0x80000); }
					else if (change==1) { f.bot.inventory.object=item(HudReadTest.WEARER,0xe000,COPY); }
					else { f.bot.session=LLUUID.random(); }
				}
			};
			if (scenario==2) { assertThrows(IllegalStateException.class,()->checked(f,0xe000,true,true)); }
			else { assertEquals("rejected",checked(f,0xe000,true,true).get("status").getAsString()); }
			assertEquals(2,f.bot.inventory.queries); assertTrue(f.service.sent.isEmpty());
		}
	}
	@Test void checkedOfferRejectsForeignWrongItemLinksScriptsInvalidRecipientsAndUnknownMetadataWithoutRetry() throws Exception {
		for (int scenario=0;scenario<6;scenario++) {
			Fixture f=fixture(); var i=f.bot.inventory.object;
			f.bot.inventory.object=new TaskInventory.Item(scenario==0?COPY:i.id(),i.parent(),i.asset(),i.creator(),
				scenario==1?HudReadTest.OWNER:i.owner(),i.group(),i.baseMask(),i.ownerMask(),i.groupMask(),i.everyoneMask(),i.nextOwnerMask(),
				scenario==4,scenario==2?24:scenario==3?10:6,scenario==2||scenario==5?24:scenario==3?10:6,
				i.flags(),i.saleType(),i.salePrice(),i.name(),i.description(),i.creationDate());
			assertThrows(IllegalArgumentException.class,()->checked(f,0xe000,true,true)); assertTrue(f.service.sent.isEmpty());
		}
		Fixture f=fixture();
		for (String target:List.of(HIDDEN_ASSET,HudReadTest.WEARER,"Lasher2")) {
			assertThrows(IllegalArgumentException.class,()->f.service.sendInventoryChecked(ITEM,target,0xe000,true,true));
		}
		for (int bits:new int[]{0,0x80000}) { assertThrows(IllegalArgumentException.class,()->checked(f,bits,true,true)); }
		assertThrows(IllegalArgumentException.class,()->InventoryHandoff.recipientBits("modify,unknown"));
		f.bot.inventory.unavailable=true; assertThrows(IOException.class,()->checked(f,0xe000,true,true));
		assertEquals(1,f.bot.inventory.queries); assertTrue(f.service.sent.isEmpty());
	}
	@Test void offersArePassiveSelectedConfirmedAndDeliveryIsRefreshedBeforeAnyAttach() throws Exception {
		Fixture f=fixture();
		assertTrue(f.bot.brain().getCommands().containsAll(Set.of("inventoryofferscommand","inventoryacceptcommand",
			"inventoryitemcommand","primattachcommand","primdetachcommand")));
		f.service.improvedInstantMessageUDPImmediate(new UDPEvent(f.bot,f.bot.region,offer(4),"ImprovedInstantMessage"));
		assertTrue(f.service.sent.isEmpty()); assertEquals(1,f.service.pendingInventoryOffers().size());
		assertTrue(f.service.acceptInventory(OFFER,ITEM,FOLDER,false,false).startsWith("Preview"));
		assertThrows(IllegalArgumentException.class,()->f.service.acceptInventory(OFFER,COPY,FOLDER,true,true));
		assertThrows(IllegalArgumentException.class,()->f.service.acceptInventory(OFFER,ITEM,FOLDER,true,false));
		assertTrue(f.service.sent.isEmpty());
		f.bot.inventory.missing=1;
		assertTrue(f.service.acceptInventory(OFFER,ITEM,FOLDER,true,true).contains("HUD copy"));
		assertTrue(f.bot.inventory.queries>=2); assertEquals("delivered",f.service.pendingInventoryOffers().get(0).status());
		assertEquals(1,f.service.sent.size());
		ImprovedInstantMessage response=(ImprovedInstantMessage)f.service.sent.get(0);
		assertEquals(OFFER,response.bmessageblock.vid.toUUIDString()); assertEquals(5,response.bmessageblock.vdialog.value);
		assertArrayEquals(new LLUUID(FOLDER).content().array(),response.bmessageblock.vbinarybucket.value);
		assertThrows(IllegalStateException.class,()->f.service.acceptInventory(OFFER,ITEM,FOLDER,true,true));
		f.service.improvedInstantMessageUDPImmediate(new UDPEvent(f.bot,f.bot.region,offer(4),"ImprovedInstantMessage"));
		assertEquals("delivered",f.service.pendingInventoryOffers().get(0).status());
		assertFalse(Layout.JSON.toJson(f.service.pendingInventoryOffers()).contains(f.bot.session.toUUIDString()));
	}
	@Test void taskOffersExpiryAndConnectionDriftCannotBeAccepted() {
		var offers=new InventoryHandoff.Offers(); Object region=new Object();
		offers.receive(offer(9),HudReadTest.WEARER,HudReadTest.ROOT,region,0);
		assertFalse(offers.list().get(0).supported());
		assertThrows(IllegalArgumentException.class,()->offers.selected(OFFER,ITEM,HudReadTest.ROOT,region,1));
		offers.clear(); offers.receive(offer(4),HudReadTest.WEARER,HudReadTest.ROOT,region,0);
		assertThrows(IllegalStateException.class,()->offers.selected(OFFER,ITEM,HudReadTest.ROOT,new Object(),1));
		assertThrows(IllegalStateException.class,()->offers.selected(OFFER,ITEM,COPY,region,1));
		assertThrows(IllegalStateException.class,()->offers.selected(OFFER,ITEM,HudReadTest.ROOT,region,16*60*1000));
	}
	@Test void hiddenAssetDoesNotInvalidateConfirmedDeliveryOrIndependentItemRefresh() throws Exception {
		Fixture f=fixture(); f.bot.inventory.object=item(HudReadTest.WEARER,0xe000,HIDDEN_ASSET);
		f.service.improvedInstantMessageUDPImmediate(new UDPEvent(f.bot,f.bot.region,offer(4),"ImprovedInstantMessage"));
		assertTrue(f.service.acceptInventory(OFFER,ITEM,FOLDER,true,true).contains("HUD copy"));
		assertEquals("delivered",f.service.pendingInventoryOffers().get(0).status());
		TaskInventory.Item refreshed=f.service.inventoryObject(ITEM);
		assertEquals(ITEM,refreshed.id()); assertEquals(HIDDEN_ASSET,refreshed.asset());
		assertEquals(2,f.bot.inventory.queries);
		assertEquals(1,f.service.sent.size()); assertInstanceOf(ImprovedInstantMessage.class,f.service.sent.get(0));
		assertThrows(IllegalStateException.class,()->f.service.acceptInventory(OFFER,ITEM,FOLDER,true,true));
	}
	@Test void hiddenAssetAttachUsesItemIdentityAndPreservesExistingHud() throws Exception {
		Fixture f=fixture(); f.bot.inventory.object=item(HudReadTest.WEARER,0xe000,HIDDEN_ASSET);
		assertTrue(f.service.attachInventory(ITEM,37,true,true,false).contains("Attachment verified"));
		var packet=(RezSingleAttachmentFromInv)f.service.sent.stream().filter(m->m instanceof RezSingleAttachmentFromInv).findFirst().orElseThrow();
		assertEquals(ITEM,packet.bobjectdata.vitemid.toUUIDString());
		assertEquals(37|0x80,packet.bobjectdata.vattachmentpt.value&255);
		assertTrue(f.bot.region.hasObject(42)); assertTrue(f.bot.region.hasObject(88));
		assertFalse(f.service.sent.stream().anyMatch(m->m instanceof ObjectDetach));
	}
	@Test void attachRejectsOccupiedUnsafeMissingForeignAndUnconfirmedCopiesWithoutDetach() throws Exception {
		Fixture f=fixture();
		assertThrows(IllegalArgumentException.class,()->f.service.attachInventory(ITEM,38,true,true,false));
		assertThrows(IllegalArgumentException.class,()->f.service.attachInventory(ITEM,0,true,true,false));
		assertThrows(IllegalArgumentException.class,()->f.service.attachInventory(ITEM,37,true,false,false));
		f.bot.inventory.unavailable=true;
		assertThrows(IOException.class,()->f.service.attachInventory(ITEM,37,true,true,false));
		f.bot.inventory.unavailable=false; f.bot.inventory.object=item(HudReadTest.OWNER,0xe000,HIDDEN_ASSET);
		assertThrows(IllegalArgumentException.class,()->f.service.attachInventory(ITEM,37,true,true,false));
		f.bot.inventory.object=item(HudReadTest.WEARER,0x8000,HIDDEN_ASSET);
		assertThrows(IllegalArgumentException.class,()->f.service.attachInventory(ITEM,37,true,true,false));
		assertFalse(f.service.sent.stream().anyMatch(m->m instanceof RezSingleAttachmentFromInv||m instanceof ObjectDetach));
	}
	@Test void attachCorrelatesItemMappingAndPreservesExistingForeignHud() throws Exception {
		Fixture f=fixture();
		assertTrue(f.service.attachInventory(ITEM,37,true,true,false).contains("Attachment verified"));
		assertTrue(f.bot.region.hasObject(42)); assertTrue(f.bot.region.hasObject(88));
		var packet=(RezSingleAttachmentFromInv)f.service.sent.stream().filter(m->m instanceof RezSingleAttachmentFromInv).findFirst().orElseThrow();
		assertEquals(37|0x80,packet.bobjectdata.vattachmentpt.value&255);
		assertEquals(ITEM,packet.bobjectdata.vitemid.toUUIDString());
		assertFalse(f.service.sent.stream().anyMatch(m->m instanceof ObjectDetach));
	}
	@Test void failedDeliveryIsNotAutoRetriedOrAttachedAndNoCopyNeedsExtraConsent() throws Exception {
		Fixture f=fixture(); f.bot.inventory.unavailable=true;
		f.service.improvedInstantMessageUDPImmediate(new UDPEvent(f.bot,f.bot.region,offer(4),"ImprovedInstantMessage"));
		assertTrue(assertThrows(IOException.class,()->f.service.acceptInventory(OFFER,ITEM,FOLDER,true,true)).getMessage().contains("Do not accept again blindly"));
		assertEquals("delivery-unverified",f.service.pendingInventoryOffers().get(0).status());
		assertThrows(IllegalStateException.class,()->f.service.acceptInventory(OFFER,ITEM,FOLDER,true,true));
		assertTrue(f.bot.region.hasObject(42));
		assertFalse(f.service.sent.stream().anyMatch(m->m instanceof RezSingleAttachmentFromInv));
		Fixture noCopy=fixture(); noCopy.bot.inventory.object=item(HudReadTest.WEARER,0x4000);
		assertThrows(IllegalArgumentException.class,()->noCopy.service.attachInventory(ITEM,37,true,true,false));
		assertTrue(noCopy.service.attachInventory(ITEM,37,true,true,true).contains("Attachment verified"));
	}
	@Test void attachmentFailuresDoNotAutoDetachRetryOrHidePartialState() throws Exception {
		for (int mode=0;mode<3;mode++) {
			Fixture f=fixture();
			f.service.missingItemMapping=mode==0; f.service.removeOriginal=mode==1; f.service.changeSession=mode==2;
			assertTrue(assertThrows(IllegalStateException.class,()->f.service.attachInventory(ITEM,37,true,true,false)).getMessage().contains("No automatic detach/retry"));
			assertEquals(1,f.service.sent.stream().filter(m->m instanceof RezSingleAttachmentFromInv).count());
			assertFalse(f.service.sent.stream().anyMatch(m->m instanceof ObjectDetach));
		}
	}
	@Test void foreignDetachRequiresReplacementAndSeparateConfirmationAndNeverAttaches() throws Exception {
		Fixture f=fixture();
		f.bot.inventory.unavailable=true;
		assertThrows(IOException.class,()->f.service.detachAttachment(HudReadTest.ROOT,ITEM,true,true,true));
		f.bot.inventory.unavailable=false;
		assertThrows(IllegalArgumentException.class,()->f.service.detachAttachment(HudReadTest.ROOT,ITEM,true,false,true));
		assertThrows(IllegalArgumentException.class,()->f.service.detachAttachment(HudReadTest.ROOT,ITEM,true,true,false));
		assertTrue(f.bot.region.hasObject(42));
		assertTrue(f.service.detachAttachment(HudReadTest.ROOT,ITEM,true,true,true).contains("owner must reissue"));
		assertFalse(f.bot.region.hasObject(42));
		assertEquals(1,f.service.sent.stream().filter(m->m instanceof ObjectDetach).count());
		assertFalse(f.service.sent.stream().anyMatch(m->m instanceof RezSingleAttachmentFromInv));
	}
	@Test void temporaryDetachDoesNotReadBackRootOrMissingInventoryIdentity() throws Exception {
		for (String originalItem:new String[]{HudReadTest.ROOT.toLowerCase(Locale.ROOT),null}) {
			Fixture f=fixture();
			f.service.root(HudReadTest.ROOT,42,38,HudReadTest.WEARER,originalItem);
			String preview=f.service.detachAttachment(HudReadTest.ROOT,ITEM,false,false,false);
			String result=f.service.detachAttachment(HudReadTest.ROOT,ITEM,true,true,false);
			assertTrue(result.contains("Detachment verified"));
			assertTrue(result.contains("not returned to inventory"));
			assertTrue(preview.contains("original inventory item=none"));
			assertTrue(preview.contains("temporary"));
			assertEquals(2,f.bot.inventory.queries); // Preview and execution only refresh the replacement.
			assertFalse(f.bot.region.hasObject(42));
			assertEquals(1,f.service.sent.stream().filter(m->m instanceof ObjectDetach).count());
			assertFalse(f.service.sent.stream().anyMatch(m->m instanceof RezSingleAttachmentFromInv));
		}
	}
	@Test void ownedInventoryBackedDetachStillRefreshesOriginalInventoryItem() throws Exception {
		Fixture f=fixture(); f.service.root(HudReadTest.ROOT,42,38,HudReadTest.WEARER,ITEM);
		String result=f.service.detachAttachment(HudReadTest.ROOT,ITEM,true,true,false);
		assertTrue(result.contains("Detachment verified"));
		assertTrue(result.contains("original inventory item="+ITEM.toLowerCase(Locale.ROOT)));
		assertEquals(2,f.bot.inventory.queries); // Replacement before detach, original item afterward.
		assertFalse(f.bot.region.hasObject(42));
		assertFalse(f.service.sent.stream().anyMatch(m->m instanceof RezSingleAttachmentFromInv));
	}
	@Test void detachedResultTimeoutReportsRecoveryAndLeavesCurrentHudAlone() throws Exception {
		Fixture f=fixture(); f.service.detachReply=false;
		String error=assertThrows(IOException.class,()->f.service.detachAttachment(HudReadTest.ROOT,ITEM,true,true,true)).getMessage();
		assertTrue(error.contains("replacement item="+ITEM)); assertTrue(error.contains("no attach/retry/rollback"));
		assertTrue(f.bot.region.hasObject(42));
	}
}
