package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.*;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class EditablePrimCopyTest {
	static final String ROOT=HudReadTest.ROOT,FOLDER="55555555-5555-5555-5555-555555555555",ITEM="66666666-6666-6666-6666-666666666666";
	static class Bot extends HudReadTest.OfflineBot {
		Store store;
		Bot(Configuration config) throws Exception { super(config); store=new Store(this,config); store.run(); store.seed(); }
		@Override public Handler getHandler(String name) { return name.equals("Inventory")&&store!=null?store:super.getHandler(name); }
	}
	static class Store extends Inventory {
		int reads; List<LLSDMap> items=List.of();
		Store(JSLBot bot,Configuration config) { super(bot,config); }
		void seed() throws Exception {
			var method=Inventory.class.getDeclaredMethod("readInventoryResponse",LLSDMap.class); method.setAccessible(true);
			var category=new LLSDMap(); category.put("category_id",new LLSDUUID(new LLUUID(FOLDER)));
			category.put("parent_id",new LLSDUUID(new LLUUID(HudReadTest.WEARER))); category.put("agent_id",new LLSDUUID(new LLUUID(HudReadTest.WEARER)));
			category.put("name",new LLSDString("Objects")); category.put("type_default",new LLSDInteger(6)); category.put("version",new LLSDInteger(1));
			var response=folder(); ((LLSDArray)((LLSDMap)((LLSDArray)response.get("folders")).get().get(0)).get("categories")).add(category);
			method.invoke(this,response);
		}
		LLSDMap folder() {
			var response=new LLSDMap(); var folder=new LLSDMap(); var folders=new LLSDArray(); var entries=new LLSDArray();
			items.forEach(entries::add); folder.put("folder_id",new LLSDUUID(new LLUUID(FOLDER))); folder.put("items",entries);
			folder.put("categories",new LLSDArray()); folders.add(folder); response.put("folders",folders); return response;
		}
		@Override protected LLSDMap requestPrimFolder(LLUUID id) { reads++; return folder(); }
		@Override protected LLSDMap requestPrimItem(LLUUID id) { throw new AssertionError("No unsolicited item fetch"); }
	}
	static class Service extends Prims {
		final Bot client; final List<Message> sent=new ArrayList<>(); final Map<Integer,Integer> next=new HashMap<>();
		final Map<Integer,LLUUID> observedUpdateOwners=new HashMap<>();
		int count,ownerMask=0xe000,cap=0xe000,groupMask=7,lateConflict;
		boolean attached,foreign,incomplete,unknown,reply=true,removeOriginal,changeSession,loseAfterPermissions;
		boolean loseReadback,driftGroup,driftLocal;
		DeRezObject copied;
		Service(Bot bot,Configuration config,int count) { super(bot,config); client=bot; this.count=count; for(int i=1;i<=count;i++) { next.put(100+i,0x80000); update(100+i); properties(100+i); } }
		String uuid(int id) { return id==101?ROOT:String.format("00000000-0000-0000-0000-%012d",id); }
		net.coagulate.JSLBot.Handlers.Objects objects() { return (net.coagulate.JSLBot.Handlers.Objects)client.getHandler("Objects"); }
		void update(int id) {
			var data=new ObjectUpdate_bObjectData(); data.vid=new U32(id); data.vfullid=new LLUUID(uuid(id)); data.vpcode=new U8(9);
			data.vparentid=new U32(id==101?(attached?7:0):101); data.vstate=new U8(attached&&id==101?0x62:0);
			data.vownerid=observedUpdateOwners.containsKey(id)?java.util.Objects.requireNonNullElse(observedUpdateOwners.get(id),new LLUUID()):
				new LLUUID(foreign?HudReadTest.OWNER:HudReadTest.WEARER); data.vupdateflags=new U32(2);
			data.vscale=new LLVector3(1,1,1); data.vobjectdata.value=new byte[60]; data.vpathcurve=new U8(16); data.vprofilecurve=new U8(1);
			data.vtextureentry=new Variable2(new byte[47]); client.region.getObject(id).requested=true;
			var packet=new ObjectUpdate(); packet.bobjectdata=List.of(data); objects().objectUpdateUDPImmediate(new UDPEvent(client,client.region,packet,"ObjectUpdate"));
			if(observedUpdateOwners.containsKey(id)&&observedUpdateOwners.get(id)==null) { client.region.getObject(id).updateOwner=null; }
		}
		void properties(int id) {
			var data=new ObjectProperties_bObjectData(); data.vobjectid=new LLUUID(uuid(id));
			data.vownerid=new LLUUID(foreign?HudReadTest.OWNER:HudReadTest.WEARER); data.vbasemask=unknown?null:new U32(0x7fffffff);
			data.vownermask=new U32(ownerMask); data.vgroupmask=new U32(groupMask); data.veveryonemask=new U32(8); data.vnextownermask=unknown?null:new U32(next.get(id));
			data.vname=new Variable1("HUD"); data.vdescription=new Variable1("synthetic");
			var packet=new ObjectProperties(); packet.bobjectdata=List.of(data); objects().objectPropertiesUDPImmediate(new UDPEvent(client,client.region,packet,"ObjectProperties"));
		}
		@Override public synchronized Layout.Snapshot captureHUD(String root,String state) {
			List<Layout.Prim> members=new ArrayList<>();
			for(int i=1;i<=count;i++) {
				int id=100+i;
				primReadCommand(new CommandEvent(client,client.region,"primRead",Map.of(),null),uuid(id));
				ObjectData object=client.region.getObject(id); var p=object.primState;
				List<Layout.Face> faces=new ArrayList<>();
				for(int face=0;face<6;face++) { faces.add(new Layout.Face(face,ROOT,new Layout.Vec(1,1,1),1.,0.,false,1.,1.,0.,0.,0.)); }
				members.add(new Layout.Prim(i,p.uuid().toLowerCase(Locale.ROOT),id,"HUD","synthetic",p.position(),p.rotation(),p.scale(),PrimPackets.boxShape(),6,faces,p.text(),null,null));
			}
			if(incomplete) { members.remove(members.size()-1); }
			if(driftLocal) { client.region.getObject(102).id.value=999; }
			return new Layout.Snapshot(1,ROOT.toLowerCase(Locale.ROOT),null,0,client.region.handle(),"synthetic",1,members.size(),members);
		}
		@Override protected void send(Regional region,Message message) {
			sent.add(message);
			if(message instanceof RequestMultipleObjects packet) { for(var data:packet.bobjectdata) { update(data.vid.value); } }
			if(message instanceof ObjectSelect packet&&!loseAfterPermissions) {
				for(var data:packet.bobjectdata) { properties(data.vobjectlocalid.value); }
				if(copied!=null&&lateConflict!=0) {
					var extra=new BulkUpdateInventory_bItemData(); extra.vitemid=new LLUUID(lateConflict==1?"88888888-8888-8888-8888-888888888888":ITEM);
					extra.vfolderid=new LLUUID(FOLDER); extra.vcreatorid=new LLUUID(HudReadTest.WEARER); extra.vownerid=new LLUUID(HudReadTest.WEARER);
					extra.vbasemask=new U32(0x7fffffff); extra.vownermask=new U32(0xe000); extra.vnextownermask=new U32(0x8000);
					extra.vtype.value=6; extra.vinvtype.value=6; extra.vname=new Variable1("HUD"); extra.vdescription=new Variable1("synthetic");
					var conflict=new BulkUpdateInventory(); conflict.bagentdata.vagentid=new LLUUID(HudReadTest.WEARER);
					conflict.bagentdata.vtransactionid=lateConflict==1?copied.bagentblock.vtransactionid:LLUUID.random(); conflict.bitemdata=List.of(extra);
					var event=new UDPEvent(client,region,conflict,"BulkUpdateInventory");
					if(lateConflict==1) { assertThrows(IOException.class,()->client.store.bulkUpdateInventoryUDPImmediate(event)); }
					else { assertDoesNotThrow(()->client.store.bulkUpdateInventoryUDPImmediate(event)); }
				}
			}
			if(message instanceof ObjectPermissions packet) {
				for(var data:packet.bobjectdata) { next.compute(data.vobjectlocalid.value,(id,old)->old|(data.vmask.value&cap)); }
				if(changeSession) { client.session=LLUUID.random(); }
				if(loseReadback) { loseAfterPermissions=true; }
				if(driftGroup) { groupMask=9; }
			}
			if(message instanceof DeRezObject packet) {
				copied=packet;
				if(removeOriginal) { client.region.killObject(101); }
				if(changeSession) { client.session=LLUUID.random(); }
				if(reply) {
					var item=new BulkUpdateInventory_bItemData(); item.vitemid=new LLUUID(ITEM); item.vfolderid=new LLUUID(FOLDER);
					item.vcreatorid=new LLUUID(HudReadTest.WEARER); item.vownerid=new LLUUID(HudReadTest.WEARER);
					item.vbasemask=new U32(0x7fffffff); item.vownermask=new U32(0xe000); item.vnextownermask=new U32(0x2000);
					item.vtype.value=6; item.vinvtype.value=6; item.vname=new Variable1("HUD"); item.vdescription=new Variable1("synthetic");
					var response=new BulkUpdateInventory(); response.bagentdata.vagentid=new LLUUID(HudReadTest.WEARER);
					response.bagentdata.vtransactionid=packet.bagentblock.vtransactionid; response.bitemdata=List.of(item);
					try { client.store.bulkUpdateInventoryUDPImmediate(new UDPEvent(client,region,response,"BulkUpdateInventory")); }
					catch(IOException e) { throw new IllegalStateException(e); }
				}
			}
		}
	}
	record Fixture(Bot bot,Service service) {}
	static Fixture fixture(int members) throws Exception {
		LLCATruster.doNotUse(); Configuration config=HudReadTest.config(); config.put("handoffTimeoutMillis","50");
		Bot bot=new Bot(config); var prepare=Brain.class.getDeclaredMethod("prepare"); prepare.setAccessible(true); prepare.invoke(bot.brain());
		return new Fixture(bot,new Service(bot,config,members));
	}
	static List<Message> mutations(Service service) {
		return service.sent.stream().filter(m->!(m instanceof RequestMultipleObjects||m instanceof ObjectSelect||m instanceof ObjectDeselect)).toList();
	}
	@Test void wholeLinksetPermissionPreviewIsReadOnlyAndExecuteChunksOnlyAdditiveNextOwnerPackets() throws Exception {
		var f=fixture(82);
		var preview=com.google.gson.JsonParser.parseString(f.service.addNextOwner(ROOT,0xe000,false,false)).getAsJsonObject();
		assertTrue(preview.get("preview").getAsBoolean()); assertEquals(82,preview.getAsJsonArray("prims").size()); assertTrue(mutations(f.service).isEmpty());
		f.service.sent.clear();
		var result=com.google.gson.JsonParser.parseString(f.service.addNextOwner(ROOT,0xe000,true,true)).getAsJsonObject();
		assertEquals("verified",result.get("status").getAsString()); var packets=mutations(f.service);
		assertEquals(3,packets.size()); assertEquals(List.of(32,32,18),packets.stream().map(m->((ObjectPermissions)m).bobjectdata.size()).toList());
		for(var message:packets) {
			var packet=(ObjectPermissions)message; assertEquals(0,packet.bheaderdata.voverride.value);
			for(var data:packet.bobjectdata) { assertEquals(0x10,data.vfield.value); assertEquals(1,data.vset.value); assertEquals(0xe000,data.vmask.value); }
		}
		for(var row:result.getAsJsonArray("prims")) { assertEquals(0x80000,row.getAsJsonObject().get("before").getAsInt()); assertEquals(0x8e000,row.getAsJsonObject().get("after").getAsInt()); }
	}
	@Test void capsAreExplicitAndUnknownOwnershipAttachmentsIncompleteMembershipAndMissingConfirmationFailClosed() throws Exception {
		var capped=fixture(2); capped.service.cap=0x2000;
		var result=com.google.gson.JsonParser.parseString(capped.service.addNextOwner(ROOT,0xe000,true,true)).getAsJsonObject();
		assertEquals("partial-simulator-capped",result.get("status").getAsString());
		assertEquals(0xc000,result.getAsJsonArray("prims").get(0).getAsJsonObject().get("missingRequestedBits").getAsInt());
		for(int scenario=0;scenario<5;scenario++) {
			var f=fixture(2);
			switch(scenario) { case 0->f.service.unknown=true; case 1->f.service.foreign=true; case 2->f.service.attached=true; case 3->f.service.incomplete=true; default->f.service.ownerMask=0xa000; }
			assertThrows(IllegalStateException.class,()->f.service.addNextOwner(ROOT,0xe000,true,true));
			assertTrue(mutations(f.service).isEmpty());
		}
		var f=fixture(1); assertThrows(IllegalArgumentException.class,()->f.service.addNextOwner(ROOT,0xe000,true,false));
		assertTrue(f.service.sent.isEmpty()); assertThrows(IllegalArgumentException.class,()->f.service.addNextOwner(ROOT,0x80000,true,true));
	}
	@Test void permissionSessionDriftStopsFurtherChunksWithoutRetriesOrOtherMutations() throws Exception {
		var f=fixture(82); f.service.changeSession=true;
		assertThrows(IllegalStateException.class,()->f.service.addNextOwner(ROOT,0xe000,true,true));
		assertEquals(1,mutations(f.service).size()); assertInstanceOf(ObjectPermissions.class,mutations(f.service).get(0));
		var shifted=fixture(2); shifted.service.driftLocal=true;
		assertThrows(IllegalStateException.class,()->shifted.service.addNextOwner(ROOT,0xe000,true,true));
		assertTrue(mutations(shifted.service).isEmpty());
	}
	@Test void lostPermissionReadbacksAndUnrelatedMaskDriftFailWithoutMutationRetries() throws Exception {
		for(boolean lost:new boolean[]{true,false}) {
			var f=fixture(2); f.service.loseReadback=lost; f.service.driftGroup=!lost;
			String error=assertThrows(IllegalStateException.class,()->f.service.addNextOwner(ROOT,0xe000,true,true)).getMessage();
			assertTrue(error.contains("not fully verified")); assertTrue(error.contains(lost?"properties/ObjectProperties":"unrelated masks"));
			assertEquals(1,mutations(f.service).size()); assertInstanceOf(ObjectPermissions.class,mutations(f.service).get(0));
		}
	}
	@Test void takeCopyNeedsOnlyExecuteCorrelatesActualMasksAndFreshlyVerifiesOriginalWithoutChangingScripts() throws Exception {
		var f=fixture(1);
		assertTrue(f.service.derezPrim(ROOT,"copy",FOLDER,false,false).startsWith("Preview")); assertTrue(f.service.sent.isEmpty());
		var result=com.google.gson.JsonParser.parseString(f.service.derezPrim(ROOT,"copy",FOLDER,true,false)).getAsJsonObject();
		assertEquals("copy-item-observed-original-preserved",result.get("status").getAsString()); assertEquals(ITEM,result.get("item").getAsString().toLowerCase(Locale.ROOT));
		assertEquals(0x2000,result.get("nextOwnerMask").getAsInt()); assertEquals(1,f.bot.store.reads);
		assertEquals(1,mutations(f.service).size()); var packet=(DeRezObject)mutations(f.service).get(0);
		assertEquals(1,packet.bagentblock.vdestination.value); assertEquals(new LLUUID(FOLDER),packet.bagentblock.vdestinationid);
		assertEquals(packet.bagentblock.vtransactionid.toUUIDString(),result.get("transaction").getAsString());
		assertNotNull(f.bot.region.getObject(new LLUUID(ROOT)));
		assertEquals(2,f.service.sent.stream().filter(m->m instanceof RequestMultipleObjects).count());
	}
	@Test void takeValidatesFolderBeforeSendingAndReturnsTheObservedItemAfterDisappearance() throws Exception {
		var invalid=fixture(1);
		assertThrows(IllegalArgumentException.class,()->invalid.service.derezPrim(ROOT,"take",HudReadTest.OWNER,true,true));
		assertTrue(mutations(invalid.service).isEmpty());
		var f=fixture(1); f.service.removeOriginal=true;
		var result=com.google.gson.JsonParser.parseString(f.service.derezPrim(ROOT,"take",FOLDER,true,true)).getAsJsonObject();
		assertEquals("root-disappeared-item-observed",result.get("status").getAsString());
		assertEquals(ITEM,result.get("item").getAsString().toLowerCase(Locale.ROOT));
		assertEquals("transaction",result.get("binding").getAsString());
		assertNull(f.bot.region.getObject(new LLUUID(ROOT)));
		assertEquals(1,mutations(f.service).size());
		var packet=assertInstanceOf(DeRezObject.class,mutations(f.service).get(0));
		assertEquals(4,packet.bagentblock.vdestination.value);
		assertEquals(packet.bagentblock.vtransactionid.toUUIDString(),result.get("transaction").getAsString());
	}
	@Test void takeDisappearanceWithoutArrivalFailsClosedWithoutRetry() throws Exception {
		var f=fixture(1); f.service.removeOriginal=true; f.service.reply=false;
		String error=assertThrows(IllegalStateException.class,()->f.service.derezPrim(ROOT,"take",FOLDER,true,true)).getMessage();
		assertTrue(error.contains("disappearance verified but inventory arrival unverified"));
		assertTrue(error.contains("arrival absent")); assertTrue(error.contains("never auto-retry"));
		assertEquals(1,mutations(f.service).size());
	}
	@Test void directPrimSetAcceptsUuidCaseAndRejectsMismatchesInPreviewAndBeforeWriting() throws Exception {
		var f=fixture(1);
		var edit=new Layout.Edit("update",1,ROOT.toLowerCase(Locale.ROOT),"HUD",null,null,null,null,null,null,null);
		assertTrue(f.service.setPrim(ROOT,edit,false).startsWith("Preview")); assertTrue(mutations(f.service).isEmpty());
		assertEquals("Prim properties read back and verified",f.service.setPrim(ROOT,edit,true));
		assertEquals(1,mutations(f.service).size()); assertInstanceOf(ObjectName.class,mutations(f.service).get(0));
		f.service.sent.clear();
		var wrong=new Layout.Edit("update",1,HudReadTest.OWNER,"HUD",null,null,null,null,null,null,null);
		assertThrows(IllegalArgumentException.class,()->f.service.setPrim(ROOT,wrong,false));
		assertThrows(IllegalArgumentException.class,()->f.service.setPrim(ROOT,wrong,true));
		assertTrue(mutations(f.service).isEmpty());
		assertTrue(f.service.setPrim("local:101",edit,false).startsWith("Preview"));
	}
	@Test void lostCopyResponseMissingOriginalAndSessionDriftRemainUnknownWithExactlyOneCopyRequest() throws Exception {
		for(int scenario=0;scenario<3;scenario++) {
			var f=fixture(1); if(scenario==0) { f.service.reply=false; } else if(scenario==1) { f.service.removeOriginal=true; } else { f.service.changeSession=true; }
			String error=assertThrows(IOException.class,()->f.service.takeCopy(ROOT,FOLDER,true)).getMessage();
			assertTrue(error.contains("outcome unknown")); assertTrue(error.contains("transaction=")); assertTrue(error.contains("never auto-retry"));
			assertEquals(1,mutations(f.service).size()); assertInstanceOf(DeRezObject.class,mutations(f.service).get(0));
			assertEquals(scenario==0?2:1,f.bot.store.reads);
		}
	}
	@Test void copyRejectsNonCopyForeignAttachedAndNonUuidTargetsBeforeMutation() throws Exception {
		for(int scenario=0;scenario<3;scenario++) {
			var f=fixture(1); if(scenario==0) { f.service.ownerMask=0x6000; } else if(scenario==1) { f.service.foreign=true; } else { f.service.attached=true; }
			assertThrows(IllegalStateException.class,()->f.service.takeCopy(ROOT,FOLDER,true)); assertTrue(mutations(f.service).isEmpty());
		}
		var f=fixture(1); assertThrows(IllegalArgumentException.class,()->f.service.takeCopy("local:101",FOLDER,true)); assertTrue(f.service.sent.isEmpty());
	}
	@Test void copyWithoutOwnerModifyIsAllowedButLateAmbiguityOrPermissionDriftCannotBecomeSuccess() throws Exception {
		var permitted=fixture(1); permitted.service.ownerMask=0xa000;
		assertDoesNotThrow(()->permitted.service.takeCopy(ROOT,FOLDER,true));
		for(int conflict:new int[]{1,2}) {
			var f=fixture(1); f.service.lateConflict=conflict;
			String error=assertThrows(IOException.class,()->f.service.takeCopy(ROOT,FOLDER,true)).getMessage();
			assertTrue(error.contains("outcome unknown")); assertEquals(1,mutations(f.service).size());
		}
	}
	@Test void missingOrZeroUpdateOwnerAllowsFullPropertyOwnedPermissionPreviewAndExecutionForRootAndChildren() throws Exception {
		for(int id:new int[]{101,102}) {
			for(LLUUID observation:new LLUUID[]{null,new LLUUID()}) {
				var f=fixture(2); f.service.observedUpdateOwners.put(id,observation);
				var preview=com.google.gson.JsonParser.parseString(f.service.addNextOwner(ROOT,0xe000,false,false)).getAsJsonObject();
				assertTrue(preview.get("preview").getAsBoolean()); assertTrue(mutations(f.service).isEmpty());
				var result=com.google.gson.JsonParser.parseString(f.service.addNextOwner(ROOT,0xe000,true,true)).getAsJsonObject();
				assertEquals("verified",result.get("status").getAsString());
				assertEquals(1,mutations(f.service).size()); assertInstanceOf(ObjectPermissions.class,mutations(f.service).get(0));
				ObjectData target=f.bot.region.getObject(id);
				assertEquals(observation,target.updateOwner);
				assertTrue(target.fullProperties.owner().equalsIgnoreCase(HudReadTest.WEARER));
				assertEquals("ObjectProperties",target.fullProperties.source());
			}
		}
	}
	@Test void missingOrZeroUpdateOwnerAllowsTakeCopyAndOriginalReadbackWithAffirmativeFullProperties() throws Exception {
		for(LLUUID observation:new LLUUID[]{null,new LLUUID()}) {
			var f=fixture(1); f.service.observedUpdateOwners.put(101,observation);
			var result=com.google.gson.JsonParser.parseString(f.service.takeCopy(ROOT,FOLDER,true)).getAsJsonObject();
			assertEquals("copy-item-observed-original-preserved",result.get("status").getAsString());
			assertEquals(1,mutations(f.service).size()); assertInstanceOf(DeRezObject.class,mutations(f.service).get(0));
			assertEquals(observation,f.bot.region.getObject(101).updateOwner);
			assertTrue(f.bot.region.getObject(101).fullProperties.owner().equalsIgnoreCase(HudReadTest.WEARER));
		}
	}
	@Test void explicitConflictingUpdateOwnerStillRejectsPermissionRootChildAndTakeCopyBeforeMutation() throws Exception {
		for(int id:new int[]{101,102}) {
			var f=fixture(2); f.service.observedUpdateOwners.put(id,new LLUUID(HudReadTest.OWNER));
			assertThrows(IllegalStateException.class,()->f.service.addNextOwner(ROOT,0xe000,false,false));
			assertTrue(mutations(f.service).isEmpty());
			assertTrue(f.bot.region.getObject(id).fullProperties.owner().equalsIgnoreCase(HudReadTest.WEARER));
		}
		var f=fixture(1); f.service.observedUpdateOwners.put(101,new LLUUID(HudReadTest.OWNER));
		assertThrows(IllegalStateException.class,()->f.service.takeCopy(ROOT,FOLDER,true));
		assertTrue(mutations(f.service).isEmpty());
		assertTrue(f.bot.region.getObject(101).fullProperties.owner().equalsIgnoreCase(HudReadTest.WEARER));
	}
}
