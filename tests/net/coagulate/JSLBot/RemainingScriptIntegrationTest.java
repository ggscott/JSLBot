package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RemainingScriptIntegrationTest {
	static final String ROOT=HudReadTest.ROOT,CHILD=InventoryHandoffTest.COPY,ORIGINAL=InventoryHandoffTest.ITEM;
	static final String FOLDER=InventoryHandoffTest.FOLDER,EXP=ExperienceTest.EXP;
	static final byte[] SOURCE="default { state_entry() { } }".getBytes(StandardCharsets.UTF_8);
	@TempDir Path files;
	static TaskInventory.Item copy(TaskInventory.Item i,String id,String parent,String name,String description,String asset,int next) {
		return new TaskInventory.Item(id,parent,asset,i.creator(),i.owner(),i.group(),i.baseMask(),i.ownerMask(),i.groupMask(),
			i.everyoneMask(),next,i.groupOwned(),i.type(),i.inventoryType(),i.flags(),i.saleType(),i.salePrice(),name,description,i.creationDate());
	}
	static class Folder extends InventoryHandoffTest.FakeInventory {
		final List<TaskInventory.Item> backups=new ArrayList<>();
		Folder(JSLBot bot,Configuration config) { super(bot,config); }
		@Override public List<TaskInventory.Item> refreshPrimFolderItems(LLUUID id) {
			requireOwnedFolder(id); return List.copyOf(backups);
		}
	}
	static class Service extends HelperInstallTest.Service {
		final Folder folder; final String target; final int targetLocal; final String experience;
		int reads,authorizations,associations,childParent=42; boolean missingMetadata;
		final List<String> operations=new ArrayList<>();
		Service(InventoryHandoffTest.Bot bot,Configuration config,Folder folder,boolean child,boolean bound) {
			super(bot,config); this.folder=folder; target=child?CHILD:ROOT; targetLocal=child?43:42;
			experience=bound?EXP:Experience.ZERO; update(42,0,ROOT); if (child) { update(43,42,CHILD); }
			String name=child?"Floating text":"UI";
			var original=HelperInstallTest.script(ORIGINAL,name,0x8e000);
			items.add(copy(original,ORIGINAL,target,name,"private original description",Experience.ZERO,original.nextOwnerMask()));
		}
		void update(int local,int parent,String id) {
			client.region.getObject(local).requested=true;
			var data=new ObjectUpdate_bObjectData(); data.vid=new U32(local); data.vfullid=new LLUUID(id);
			data.vpcode=new U8(9); data.vparentid=new U32(parent); data.vownerid=new LLUUID(HudReadTest.WEARER);
			data.vscale=new LLVector3(1,1,1); data.vobjectdata.value=new byte[60];
			var packet=new ObjectUpdate(); packet.bobjectdata=List.of(data);
			objects().objectUpdateUDPImmediate(new UDPEvent(client,client.region,packet,"ObjectUpdate"));
		}
		@Override public List<TaskInventory.Item> taskList(String prim) {
			assertEquals(target.toLowerCase(Locale.ROOT),prim.toLowerCase(Locale.ROOT)); reads++; return List.copyOf(items);
		}
		@Override protected LLSDMap experienceRequest(Regional region,String capability,String suffix,LLSDMap body) {
			if (capability.equals("GetCreatorExperiences")) { authorizations++; return ExperienceTest.list(EXP); }
			assertEquals("GetMetadata",capability); associations++;
			assertEquals(new LLUUID(target),((LLSDUUID)body.get("object-id")).toLLUUID());
			String id=Experience.uuid(body.get("item-id"),false);
			assertTrue(items.stream().anyMatch(i->i.id().equalsIgnoreCase(id)));
			return missingMetadata?new LLSDMap():ExperienceTest.association(experience);
		}
		@Override protected void send(Regional region,Message packet) {
			if (packet instanceof RequestMultipleObjects refresh) {
				sent.add(packet);
				for (var requested:refresh.bobjectdata) {
					int local=requested.vid.value; assertTrue(local==42||local==targetLocal);
					update(local,local==42?0:childParent,local==42?ROOT:CHILD);
				}
			} else if (packet instanceof ObjectSelect select) {
				sent.add(packet);
				for (var entry:select.bobjectdata) {
					var object=region.getObject(entry.vobjectlocalid.value);
					var properties=new ObjectProperties_bObjectData(); properties.vobjectid=object.fullid;
					properties.vownerid=new LLUUID(HudReadTest.WEARER); properties.vbasemask=new U32(0xe000);
					properties.vownermask=new U32(0xe000); properties.vnextownermask=new U32(0xe000);
					var response=new ObjectProperties(); response.bobjectdata=List.of(properties);
					objects().objectPropertiesUDPImmediate(new UDPEvent(client,region,response,"ObjectProperties"));
				}
			} else if (packet instanceof MoveTaskInventory move) {
				sent.add(packet); operations.add("copy"); assertEquals(targetLocal,move.binventorydata.vlocalid.value);
				assertEquals(new LLUUID(ORIGINAL),move.binventorydata.vitemid);
				TaskInventory.Item old=items.get(0);
				folder.backups.add(copy(old,UUID.randomUUID().toString(),FOLDER,old.name(),old.description(),old.asset(),old.nextOwnerMask()));
			} else if (packet instanceof RezScript rez) {
				sent.add(packet); operations.add("create"); assertEquals(targetLocal,rez.bupdateblock.vobjectlocalid.value);
				assertEquals(0,rez.bupdateblock.venabled.value); assertEquals(1,folder.backups.size());
				var item=HelperInstallTest.script(UUID.randomUUID().toString(),PrimTracking.string(rez.binventoryblock.vname.value),0xe000);
				items.add(copy(item,item.id(),target,item.name(),PrimTracking.string(rez.binventoryblock.vdescription.value),item.asset(),item.nextOwnerMask()));
			} else if (packet instanceof RemoveTaskInventory remove) {
				sent.add(packet); operations.add("remove"); assertEquals(targetLocal,remove.binventorydata.vlocalid.value);
				assertEquals(new LLUUID(ORIGINAL),remove.binventorydata.vitemid); assertEquals(1,folder.backups.size());
				assertTrue(items.removeIf(i->new LLUUID(i.id()).equals(remove.binventorydata.vitemid)));
			} else if (packet instanceof UpdateTaskInventory update) {
				sent.add(packet); operations.add("install"); assertEquals(targetLocal,update.bupdatedata.vlocalid.value);
				assertEquals(new LLUUID(),update.binventorydata.vtransactionid);
				TaskInventory.Item old=items.get(0); assertEquals(new LLUUID(old.id()),update.binventorydata.vitemid);
				String name=PrimTracking.string(update.binventorydata.vname.value),description=PrimTracking.string(update.binventorydata.vdescription.value);
				var installed=copy(old,old.id(),old.parent(),name,description,old.asset(),update.binventorydata.vnextownermask.value);
				assertEquals(0xe000,installed.nextOwnerMask()&0xe000); assertEquals(PrimPackets.crc(installed),update.binventorydata.vcrc.value);
				items.set(0,installed);
			} else { super.send(region,packet); }
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap request,byte[] source) {
			operations.add("compile"); assertEquals(new LLUUID(target),((LLSDUUID)request.get("task_id")).toLLUUID());
			assertFalse(((LLSDBoolean)request.get("is_script_running")).get()); assertArrayEquals(SOURCE,source);
			if (experience.equals(Experience.ZERO)) { assertFalse(request.containsKey("experience")); }
			else { assertEquals(new LLUUID(EXP),((LLSDUUID)request.get("experience")).toLLUUID()); }
			String id=((LLSDUUID)request.get("item_id")).toLLUUID().toUUIDString();
			int index=0; while (!items.get(index).id().equalsIgnoreCase(id)) { index++; }
			var old=items.get(index); String asset=UUID.randomUUID().toString();
			items.set(index,copy(old,old.id(),old.parent(),old.name(),old.description(),asset,old.nextOwnerMask()));
			LLSDMap reply=new LLSDMap(); reply.put("state",new LLSDString("complete")); reply.put("compiled",new LLSDBoolean(true));
			reply.put("new_asset",new LLSDUUID(new LLUUID(asset))); return reply;
		}
	}
	Service fixture(boolean child,boolean bound) throws Exception {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); config.put("refreshTimeoutMillis","30");
		var bot=new InventoryHandoffTest.Bot(config); var folder=new Folder(bot,config); bot.inventory=folder;
		return new Service(bot,config,folder,child,bound);
	}
	RemainingScriptMigration.Plan plan(boolean child) {
		return new RemainingScriptMigration.Plan(ROOT,child?CHILD:ROOT,ORIGINAL,child?"Floating text":"UI",ScriptMigration.hash(SOURCE),FOLDER);
	}
	@Test void productionPacketsTargetOnlyTheExactPrimAndPreserveBoundOrUnboundExperience() throws Exception {
		for (boolean child:new boolean[]{false,true}) {
			Service s=fixture(child,!child); var plan=plan(child);
			var preview=Layout.JSON.fromJson(s.migrateRemainingScript(plan,SOURCE,false,false,false,null,null),RemainingScriptMigration.Preview.class);
			s.sent.clear(); s.reads=0;
			var result=Layout.JSON.fromJson(s.migrateRemainingScript(plan,SOURCE,true,true,true,preview.previewHash(),
				files.resolve(child?"child.jsonl":"root.jsonl")),RemainingScriptMigration.Recovery.class);
			assertTrue(result.complete()); assertEquals(child?Experience.ZERO:EXP.toLowerCase(Locale.ROOT),result.experience());
			assertEquals(List.of("copy","create","compile","remove","install"),s.operations);
			assertEquals(7,s.reads); assertEquals(5,s.sent.stream().filter(p->p instanceof GetScriptRunning).count());
			assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset||p instanceof ObjectLink||
				p instanceof MultipleObjectUpdate||p instanceof ObjectAdd));
			assertEquals(child?0:3,s.authorizations); assertEquals(5,s.associations);
		}
	}
	@Test void missingExperienceObservationOrForeignChildNeverMutates() throws Exception {
		Service s=fixture(true,false); s.missingMetadata=true;
		assertThrows(Exception.class,()->s.migrateRemainingScript(plan(true),SOURCE,false,false,false,null,null));
		assertTrue(s.operations.isEmpty());
		Service wrongParent=fixture(true,false); wrongParent.childParent=99;
		assertThrows(Exception.class,()->wrongParent.migrateRemainingScript(plan(true),SOURCE,false,false,false,null,null));
		assertTrue(wrongParent.operations.isEmpty());
	}
}
