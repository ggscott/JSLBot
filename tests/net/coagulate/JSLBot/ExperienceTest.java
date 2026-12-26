package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Packet;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.*;
import java.nio.ByteBuffer;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ExperienceTest {
	static final String ROOT=HudReadTest.ROOT,ORIGINAL=HelperInstallTest.SCRIPT,NEW=InventoryHandoffTest.OFFER;
	static final String EXP=InventoryHandoffTest.COPY,ASSET=InventoryHandoffTest.ITEM,NAME="JSLExpTest_State_01";
	static final String SOURCE="default { state_entry() { llOwnerSay(\"private-compile-test-literal\"); } }";
	static final String PRIVATE="private-description-configuration-literal";
	static LLSDMap list(String... ids) {
		LLSDMap result=new LLSDMap(); LLSDArray rows=new LLSDArray();
		for (String id:ids) { rows.add(new LLSDUUID(new LLUUID(id))); }
		result.put("experience_ids",rows); return result;
	}
	static LLSDMap association(String id) {
		LLSDMap result=new LLSDMap(); result.put("experience",new LLSDUUID(new LLUUID(id))); return result;
	}
	static LLSDMap info(String id) {
		LLSDMap result=new LLSDMap(),row=new LLSDMap(); LLSDArray rows=new LLSDArray();
		row.put("public_id",new LLSDUUID(new LLUUID(id))); row.put("name",new LLSDString("Public HUD Experience"));
		row.put("properties",new LLSDInteger(0)); row.put("private_id",new LLSDString(PRIVATE));
		row.put("description",new LLSDString(PRIVATE)); rows.add(row); result.put("experience_keys",rows); return result;
	}
	static TaskInventory.Item copy(TaskInventory.Item i,String asset,String description,int group) {
		return new TaskInventory.Item(i.id(),i.parent(),asset,i.creator(),i.owner(),i.group(),i.baseMask(),i.ownerMask(),
			group,i.everyoneMask(),i.nextOwnerMask(),i.groupOwned(),i.type(),i.inventoryType(),i.flags(),
			i.saleType(),i.salePrice(),i.name(),description,i.creationDate());
	}
	static class Service extends StoppedScriptUploadTest.Service {
		LLSDMap authorization=list(EXP);
		boolean missingMetadata,unbound,wrongAssociation,ambiguous,lostCreate,unsafePermissions,compileError,started,driftOriginal,hidden;
		boolean runningOriginal,startAfterCompile,changeSession,malformedCompileResponse;
		boolean runtime,cappedPermission;
		String runtimeName="LSHUD_EquipPanel";
		boolean requireReadContext;
		int batchedInventoryReads,forcedInventoryReads,operationEntries;
		final Set<Object> readContexts=Collections.newSetFromMap(new IdentityHashMap<>());
		int authorizationReads,withdrawAt,metadataReads,creates;
		Service(InventoryHandoffTest.Bot bot,Configuration config) { super(bot,config); }
		Object readContext() {
			try {
				var field=Prims.class.getDeclaredField("readOperation"); field.setAccessible(true);
				return ((ThreadLocal<?>)field.get(this)).get();
			} catch (ReflectiveOperationException e) { throw new AssertionError(e); }
		}
		Object contextField(Object context,String name) {
			try { var field=context.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(context); }
			catch (ReflectiveOperationException e) { throw new AssertionError(e); }
		}
		@Override protected <T> T operationReads(java.util.function.Supplier<T> action) {
			operationEntries++; return super.operationReads(action);
		}
		@Override public List<TaskInventory.Item> taskList(String selector) {
			if (requireReadContext) {
				Object context=readContext(); assertNotNull(context,"Entire Experience command must enter operationReads before any inventory read");
				assertEquals(ROOT.toLowerCase(Locale.ROOT),contextField(context,"mutableInventoryRoot"),"Changing root must never reuse inventory");
				readContexts.add(context);
				if (contextField(context,"batch")!=null) { batchedInventoryReads++; }
				if (Boolean.TRUE.equals(contextField(context,"forceInventory"))) {
					assertNotNull(contextField(context,"batch"),"Final inventory audit must also have fresh batched prim properties");
					forcedInventoryReads++;
				}
			}
			return super.taskList(selector);
		}
		@Override public boolean scriptRunning(String root,String item) {
			if (item.equalsIgnoreCase(InventoryHandoffTest.FOLDER)) { return true; }
			if (item.equalsIgnoreCase(ORIGINAL)) { return runningOriginal; }
			return item.equalsIgnoreCase(NEW)&&started;
		}
		@Override protected LLSDMap experienceRequest(Regional region,String capability,String suffix,LLSDMap body) {
			assertSame(client.region,region);
			if (capability.equals("GetCreatorExperiences")) {
				assertNull(body); assertEquals("",suffix); authorizationReads++;
				return withdrawAt>0&&authorizationReads>=withdrawAt?list():authorization;
			}
			if (capability.equals("GetExperienceInfo")) {
				assertNull(body); assertEquals("id/?page_size=1&public_id="+EXP.toLowerCase(Locale.ROOT),suffix); return info(EXP);
			}
			assertEquals("GetMetadata",capability); assertEquals("",suffix); metadataReads++;
			assertEquals(new LLUUID(ROOT),((LLSDUUID)body.get("object-id")).toLLUUID());
			assertEquals(1,((LLSDArray)body.get("fields")).get().size());
			assertEquals("experience",((LLSDArray)body.get("fields")).get().get(0).toString());
			String item=Experience.uuid(body.get("item-id"),false);
			assertTrue(item.equals(ORIGINAL.toLowerCase(Locale.ROOT))||item.equals(NEW.toLowerCase(Locale.ROOT)));
			return missingMetadata?new LLSDMap():association(unbound?Experience.ZERO:
				item.equals(NEW.toLowerCase(Locale.ROOT))&&wrongAssociation?ROOT:EXP);
		}
		@Override protected void send(Regional region,Message message) {
			if (runtime&&message instanceof UpdateTaskInventory update) {
				sent.add(message);
				int index=-1;
				for (int n=0;n<items.size();n++) {
					if (new LLUUID(items.get(n).id()).equals(update.binventorydata.vitemid)) { index=n; break; }
				}
				assertTrue(index>=0); var old=items.get(index);
				int next=cappedPermission?old.nextOwnerMask():update.binventorydata.vnextownermask.value;
				items.set(index,new TaskInventory.Item(old.id(),old.parent(),old.asset(),old.creator(),old.owner(),old.group(),
					old.baseMask(),old.ownerMask(),old.groupMask(),old.everyoneMask(),next,old.groupOwned(),
					old.type(),old.inventoryType(),old.flags(),old.saleType(),old.salePrice(),old.name(),old.description(),old.creationDate()));
				return;
			}
			if (!(message instanceof RezScript rez)) { super.send(region,message); return; }
			sent.add(message); creates++;
			assertEquals(0,rez.bupdateblock.venabled.value); assertEquals(42,rez.bupdateblock.vobjectlocalid.value);
			String expected=runtime?runtimeName:NAME;
			assertEquals(expected,PrimTracking.string(rez.binventoryblock.vname.value));
			assertTrue(items.stream().anyMatch(i->i.id().equalsIgnoreCase(ORIGINAL)));
			if (lostCreate) { return; }
			var item=HelperInstallTest.script(NEW,expected,0x7fffffff);
			items.add(copy(item,item.asset(),PrimTracking.string(rez.binventoryblock.vdescription.value),unsafePermissions?0x8000:0));
			if (ambiguous) { items.add(HelperInstallTest.script(ASSET,expected,0x7fffffff)); }
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap body,byte[] bytes) throws IOException {
			uploads++; request=body;
			assertEquals(SOURCE,new String(bytes,java.nio.charset.StandardCharsets.UTF_8));
			assertEquals(ROOT.toLowerCase(Locale.ROOT),Experience.uuid(body.get("task_id"),false));
			assertEquals(NEW.toLowerCase(Locale.ROOT),Experience.uuid(body.get("item_id"),false));
			assertEquals(EXP.toLowerCase(Locale.ROOT),Experience.uuid(body.get("experience"),false));
			assertFalse(body.containsKey("experience_id"),"Official viewer uses experience, not experience_id");
			assertFalse(((LLSDBoolean)body.get("is_script_running")).get());
			assertEquals("mono",body.get("target").toString());
			if (compileError) { throw new IOException("compiler echoed "+SOURCE+" "+PRIVATE+" C:\\private\\built.lsl"); }
			if (malformedCompileResponse) { throw new AssertionError("LLSD parser echoed "+SOURCE+" "+PRIVATE); }
			for (int n=0;n<items.size();n++) {
				if (items.get(n).id().equalsIgnoreCase(NEW)) {
					items.set(n,copy(items.get(n),hidden?Experience.ZERO:ASSET,items.get(n).description(),0));
				}
			}
			if (driftOriginal) { items.set(0,copy(items.get(0),ASSET,PRIVATE,0)); }
			if (startAfterCompile) { started=true; }
			if (changeSession) { client.session=LLUUID.random(); }
			LLSDMap result=new LLSDMap(); result.put("compiled",new LLSDBoolean(true)); result.put("state",new LLSDString("complete"));
			result.put("new_asset",new LLSDUUID(new LLUUID(ASSET))); return result;
		}
	}
	static class WireService extends Prims implements AutoCloseable {
		static final int WIRE_REPLY_TIMEOUT_MILLIS=2000;
		final Service model;
		final DatagramSocket receiver,sender;
		final List<Message> wire=new ArrayList<>();
		final List<Long> sendTimes=new ArrayList<>();
		final List<Packet.Transmission> observed=new ArrayList<>();
		boolean creating,loseGuardProperties,nestedStateRead,failGuard;
		java.util.function.IntPredicate delayStateReply=n->false;
		int stateRequests;
		boolean delayedStateReply;
		String lateChange;
		int guardInventoryReads;
		WireService(Service model) throws Exception {
			this(model,90);
		}
		WireService(Service model,int refreshTimeoutMillis) throws Exception {
			super(model.client,wireConfig(refreshTimeoutMillis)); this.model=model;
			receiver=new DatagramSocket(0,InetAddress.getLoopbackAddress()); receiver.setSoTimeout(WIRE_REPLY_TIMEOUT_MILLIS);
			sender=new DatagramSocket() {
				@Override public void send(DatagramPacket packet) throws IOException {
					sendTimes.add(System.nanoTime());
					super.send(packet);
				}
			};
			Circuit circuit=new Circuit(model.client,"127.0.0.1",receiver.getLocalPort(),1L,null);
			field(circuit,Circuit.class,"socket",sender);
			field(circuit,Circuit.class,"address",new InetSocketAddress(InetAddress.getLoopbackAddress(),receiver.getLocalPort()));
			field(model.client.region,Regional.class,"circuit",circuit);
		}
		static Configuration wireConfig(int refreshTimeoutMillis) throws Exception {
			Configuration config=HudReadTest.config(); config.put("spacingMillis","100");
			config.put("refreshTimeoutMillis",Integer.toString(refreshTimeoutMillis)); return config;
		}
		static void field(Object object,Class<?> type,String name,Object value) throws Exception {
			var field=type.getDeclaredField(name); field.setAccessible(true); field.set(object,value);
		}
		Object local(String name) throws Exception {
			var field=Prims.class.getDeclaredField(name); field.setAccessible(true); return ((ThreadLocal<?>)field.get(this)).get();
		}
		@Override protected void send(Regional region,Message message) {
			boolean previous=creating;
			try {
				if (message instanceof RezScript) {
					creating=true;
					try {
						var field=Prims.class.getDeclaredField("sendObserver"); field.setAccessible(true);
						@SuppressWarnings("unchecked") var observer=(ThreadLocal<java.util.function.Consumer<Packet.Transmission>>)field.get(this);
						observer.set(observed::add);
					} catch (ReflectiveOperationException e) { throw new AssertionError(e); }
				}
				super.send(region,message);
				if (message instanceof GetScriptRunning&&!delayedStateReply&&delayStateReply.test(++stateRequests)) {
					try { Thread.sleep(200); }
					catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
					delayedStateReply=true;
				}
				DatagramPacket datagram=new DatagramPacket(new byte[8192],8192);
				receiver.receive(datagram);
				Message received=Packet.decode(ByteBuffer.wrap(datagram.getData(),0,datagram.getLength())).message();
				assertEquals(message.getClass(),received.getClass()); wire.add(received);
				if (creating&&loseGuardProperties&&message instanceof ObjectSelect) { loseGuardProperties=false; return; }
				if (message instanceof GetScriptRunning query) {
					model.sent.add(message);
					ScriptRunningReply reply=new ScriptRunningReply(); reply.bscript.vobjectid=query.bscript.vobjectid;
					reply.bscript.vitemid=query.bscript.vitemid;
					reply.bscript.vrunning=PrimPackets.bool(model.scriptRunning(ROOT,query.bscript.vitemid.toUUIDString()));
					scriptRunningReplyUDPImmediate(new UDPEvent(model.client,region,reply,"ScriptRunningReply"));
				} else { model.send(region,message); }
			} catch (IOException e) { throw new AssertionError(e); }
			finally {
				creating=previous;
				if (message instanceof RezScript) {
					try {
						var field=Prims.class.getDeclaredField("sendObserver"); field.setAccessible(true);
						((ThreadLocal<?>)field.get(this)).remove();
					} catch (ReflectiveOperationException e) { throw new AssertionError(e); }
				}
			}
		}
		@Override public List<TaskInventory.Item> taskList(String root) {
			RequestTaskInventory request=new RequestTaskInventory();
			request.bagentdata.vagentid=model.client.getUUID(); request.bagentdata.vsessionid=model.client.getSession();
			request.binventorydata.vlocalid=new U32(42); send(model.client.region,request);
			if (creating) {
				guardInventoryReads++;
				if (nestedStateRead) { assertFalse(scriptRunning(ROOT,ORIGINAL)); }
				if (failGuard) { throw new StackOverflowError(SOURCE+" "+PRIVATE); }
				if ("collision".equals(lateChange)) { model.items.add(HelperInstallTest.script(NEW,NAME,0x7fffffff)); }
				if ("session".equals(lateChange)) { model.client.session=LLUUID.random(); }
				if ("identity".equals(lateChange)) { model.client.region.getObject(42).fullid=new LLUUID(ASSET); }
				if ("owner".equals(lateChange)) {
					model.root(ROOT,42,0,HudReadTest.OWNER,null);
					model.send(model.client.region,PrimPackets.select(new PrimPackets.Identity(
						model.client.getUUID().toUUIDString(),model.client.getSession().toUUIDString()),42,true));
				}
			}
			return model.taskList(root);
		}
		@Override public Capture.Meta probeHelper(String root) { return model.probeHelper(root); }
		@Override protected LLSDMap experienceRequest(Regional region,String capability,String suffix,LLSDMap body) throws IOException {
			return model.experienceRequest(region,capability,suffix,body);
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap body,byte[] source) throws IOException {
			return model.uploadTaskScript(region,body,source);
		}
		TaskInventory.Item stage() throws Exception {
			var getConnection=Prims.class.getDeclaredMethod("connection"); getConnection.setAccessible(true);
			Object connection=getConnection.invoke(this);
			var stage=Prims.class.getDeclaredMethod("stagePrivateStoppedScript",connection.getClass(),String.class,String.class,String.class);
			stage.setAccessible(true);
			try { return (TaskInventory.Item)stage.invoke(this,connection,ROOT,NAME,"JSLBot private stopped Experience compile test"); }
			catch (InvocationTargetException e) {
				if (e.getCause() instanceof RuntimeException failure) { throw failure; }
				if (e.getCause() instanceof java.lang.Error failure) { throw failure; }
				throw e;
			}
		}
		@Override public void close() { sender.close(); receiver.close(); }
	}
	Service fixture() throws Exception {
		LLCATruster.doNotUse(); Configuration config=HudReadTest.config(); config.put("refreshTimeoutMillis","30");
		var bot=new InventoryHandoffTest.Bot(config); var service=new Service(bot,config);
		service.root(ROOT,42,0,HudReadTest.WEARER,null);
		service.items.add(copy(HelperInstallTest.script(ORIGINAL,"HUD",565248),Experience.ZERO,PRIVATE,0));
		service.items.add(HelperInstallTest.script(InventoryHandoffTest.FOLDER,"JSLPrimCapture",0x7fffffff));
		return service;
	}
	String execute(Service s) throws IOException { return s.createExperienceTest(ROOT,ORIGINAL,EXP,NAME,SOURCE,true,true); }
	Service runtimeFixture() throws Exception {
		Service s=fixture(); s.runtime=true;
		var i=s.items.get(0);
		s.items.set(0,new TaskInventory.Item(i.id(),i.parent(),i.asset(),i.creator(),i.owner(),i.group(),
			i.baseMask(),i.ownerMask(),i.groupMask(),i.everyoneMask(),0x8e000,i.groupOwned(),i.type(),
			i.inventoryType(),i.flags(),i.saleType(),i.salePrice(),i.name(),i.description(),i.creationDate()));
		return s;
	}
	@Test void runtimeCreatePreservesOriginalsAndVerifiesPermissionsAndExperience() throws Exception {
		Service s=runtimeFixture(); var originals=List.copyOf(s.items);
		assertTrue(s.createRuntimeScript(ROOT,ORIGINAL,EXP,null,false,false).contains("preview-new-stopped-runtime"));
		var result=Layout.JSON.fromJson(s.createRuntimeScript(ROOT,ORIGINAL,EXP,SOURCE,true,true),Prims.ExperienceTestResult.class);
		assertTrue(result.complete()); assertTrue(result.stopped());
		assertEquals("compiled-stopped-runtime-permissions-experience-verified",result.phase());
		assertEquals(originals,s.items.subList(0,2)); assertEquals(0x8e000,s.items.get(2).nextOwnerMask());
		assertEquals(0,s.items.get(2).groupMask()); assertEquals(0,s.items.get(2).everyoneMask());
		assertEquals(1,s.creates); assertEquals(1,s.uploads);
		assertThrows(IOException.class,()->s.createRuntimeScript(ROOT,ORIGINAL,EXP,SOURCE,true,true));
	}
	@Test void runtimeCreateAllowsExplicitNamesAndPreservesDefault() throws Exception {
		Service s=runtimeFixture();
		var preview=Layout.JSON.fromJson(s.createRuntimeScript(ROOT,ORIGINAL,EXP,null,false,false),Prims.ExperienceTestResult.class);
		assertEquals("LSHUD_EquipPanel",preview.name());
		for (String name:new String[]{"LSHUD_EquipPanelData","LSHUD_Bestiary","LSHUD_MainPanel","LSHUD_MainPanelData"}) {
			Service selected=runtimeFixture(); selected.runtimeName=name;
			var console=new CommandEvent(selected.client,selected.client.region,"primRuntimeScriptCreate",Map.of(),null);
			console.localConsole(true);
			var commandPreview=Layout.JSON.fromJson(selected.primRuntimeScriptCreateCommand(console,ROOT,ORIGINAL,EXP,"unused",null,null,name),
				Prims.ExperienceTestResult.class);
			assertEquals(name,commandPreview.name());
			preview=Layout.JSON.fromJson(selected.createRuntimeScript(ROOT,ORIGINAL,EXP,name,null,false,false),Prims.ExperienceTestResult.class);
			assertEquals(name,preview.name());
			var originals=List.copyOf(selected.items);
			var result=Layout.JSON.fromJson(selected.createRuntimeScript(ROOT,ORIGINAL,EXP,name,SOURCE,true,true),Prims.ExperienceTestResult.class);
			assertTrue(result.complete()); assertTrue(result.stopped()); assertEquals(name,result.name());
			assertEquals(originals,selected.items.subList(0,2)); assertEquals(0x8e000,selected.items.get(2).nextOwnerMask());
			assertEquals(1,selected.creates); assertEquals(1,selected.uploads);
			assertThrows(IOException.class,()->selected.createRuntimeScript(ROOT,ORIGINAL,EXP,name,SOURCE,true,true));
		}
		Service invalid=runtimeFixture();
		for (String name:new String[]{null,"","LSHUD_EquipPaneldata","LSHUD_bestiary","LSHUD_Bestiary ","LSHUD_Bestiary2",
		                              "LSHUD_Mainpanel","LSHUD_MainPanelData2","Other","JSLExpTest_data"}) {
			assertThrows(IOException.class,()->invalid.createRuntimeScript(ROOT,ORIGINAL,EXP,name,SOURCE,true,true));
		}
		assertEquals(0,invalid.creates); assertEquals(0,invalid.uploads);
	}
	@Test void dataCreateUsesSameStoppedAndExperienceGuards() throws Exception {
		Service running=runtimeFixture(); running.runningOriginal=true;
		assertThrows(IOException.class,()->running.createRuntimeScript(ROOT,ORIGINAL,EXP,"LSHUD_EquipPanelData",SOURCE,true,true));
		assertEquals(0,running.creates);
		Service mismatch=runtimeFixture(); mismatch.runtimeName="LSHUD_EquipPanelData"; mismatch.wrongAssociation=true;
		IOException failure=assertThrows(IOException.class,()->mismatch.createRuntimeScript(ROOT,ORIGINAL,EXP,
			"LSHUD_EquipPanelData",SOURCE,true,true));
		assertTrue(failure.getMessage().contains("association-readback"));
		assertTrue(mismatch.sent.stream().noneMatch(p->p instanceof UpdateTaskInventory));
	}
	@Test void runtimeCreateFailsClosedOnCollisionAssociationAndCappedPermissions() throws Exception {
		Service collision=runtimeFixture(); collision.items.add(HelperInstallTest.script(NEW,"LSHUD_EquipPanel",0x7fffffff));
		assertThrows(IOException.class,()->collision.createRuntimeScript(ROOT,ORIGINAL,EXP,SOURCE,true,true)); assertEquals(0,collision.creates);
		Service unbound=runtimeFixture(); unbound.unbound=true;
		assertThrows(IOException.class,()->unbound.createRuntimeScript(ROOT,ORIGINAL,EXP,SOURCE,true,true)); assertEquals(0,unbound.creates);
		Service capped=runtimeFixture(); capped.cappedPermission=true;
		IOException failure=assertThrows(IOException.class,()->capped.createRuntimeScript(ROOT,ORIGINAL,EXP,SOURCE,true,true));
		assertTrue(failure.getMessage().contains("permissions-readback")); assertFalse(failure.getMessage().contains(SOURCE));
		assertEquals(1,capped.creates); assertEquals(1,capped.uploads);
	}
	@Test void runtimeCreateStopsOnAmbiguousCreationCompileFailureAndChangedAuthorization() throws Exception {
		Service ambiguous=runtimeFixture(); ambiguous.ambiguous=true;
		IOException creation=assertThrows(IOException.class,()->ambiguous.createRuntimeScript(ROOT,ORIGINAL,EXP,SOURCE,true,true));
		assertTrue(creation.getMessage().contains("create-pending")); assertEquals(0,ambiguous.uploads);
		assertTrue(creation.getMessage().toLowerCase(Locale.ROOT).contains(NEW.toLowerCase(Locale.ROOT)));
		assertTrue(creation.getMessage().toLowerCase(Locale.ROOT).contains(ASSET.toLowerCase(Locale.ROOT)));
		Service compile=runtimeFixture(); compile.compileError=true;
		IOException failure=assertThrows(IOException.class,()->compile.createRuntimeScript(ROOT,ORIGINAL,EXP,SOURCE,true,true));
		assertTrue(failure.getMessage().contains("compile-pending")); assertFalse(failure.getMessage().contains(SOURCE));
		assertFalse(failure.getMessage().contains(PRIVATE)); assertEquals(1,compile.uploads);
		Service unauthorized=runtimeFixture(); unauthorized.authorization=list();
		assertThrows(IOException.class,()->unauthorized.createRuntimeScript(ROOT,ORIGINAL,EXP,SOURCE,true,true));
		assertEquals(0,unauthorized.creates);
		Service running=runtimeFixture(); running.runningOriginal=true;
		assertThrows(IOException.class,()->running.createRuntimeScript(ROOT,ORIGINAL,EXP,SOURCE,true,true));
		assertEquals(0,running.creates);
		Service mismatch=runtimeFixture(); mismatch.wrongAssociation=true;
		IOException association=assertThrows(IOException.class,()->mismatch.createRuntimeScript(ROOT,ORIGINAL,EXP,SOURCE,true,true));
		assertTrue(association.getMessage().contains("association-readback")); assertEquals(1,mismatch.creates);
		assertTrue(mismatch.sent.stream().noneMatch(p->p instanceof UpdateTaskInventory));
		Service rights=runtimeFixture(); var old=rights.items.get(0);
		rights.items.set(0,new TaskInventory.Item(old.id(),old.parent(),old.asset(),old.creator(),old.owner(),old.group(),
			old.baseMask(),old.ownerMask(),old.groupMask(),old.everyoneMask(),0x80000,old.groupOwned(),
			old.type(),old.inventoryType(),old.flags(),old.saleType(),old.salePrice(),old.name(),old.description(),old.creationDate()));
		assertThrows(IOException.class,()->rights.createRuntimeScript(ROOT,ORIGINAL,EXP,SOURCE,true,true));
		assertEquals(0,rights.creates);
		var remote=new CommandEvent(rights.client,rights.client.region,"primRuntimeScriptCreate",Map.of(),null);
		assertThrows(IOException.class,()->rights.primRuntimeScriptCreateCommand(remote,ROOT,ORIGINAL,EXP,"private", "true","true",null));
		assertEquals(0,rights.creates);
	}
	void noOriginalWrites(Service s) {
		assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset||
			p instanceof RemoveTaskInventory||p instanceof UpdateTaskInventory||p instanceof ObjectPosition));
		assertTrue(s.creates<=1); assertTrue(s.uploads<=1);
	}
	void assertSendPacing(WireService service) {
		assertEquals(service.wire.size(),service.sendTimes.size());
		int rezIndex=-1;
		for (int i=1;i<service.sendTimes.size();i++) {
			Message previous=service.wire.get(i-1),current=service.wire.get(i);
			long elapsed=service.sendTimes.get(i)-service.sendTimes.get(i-1);
			assertTrue(elapsed>=95_000_000,()->"Pacing "+previous.getClass().getSimpleName()+" -> "+
				current.getClass().getSimpleName()+": "+elapsed+" ns");
			if (current instanceof RezScript) { rezIndex=i; assertInstanceOf(GetScriptRunning.class,previous); }
		}
		assertTrue(rezIndex>0,"Pacing must include the nested state read followed by RezScript");
	}
	@Test void metadataAndCompileListMatchViewerAndDoNotExposePrivateFields() throws Exception {
		Service s=fixture(); var p=s.experiencePreflight(ROOT,ORIGINAL);
		assertEquals("reference-authorized",p.status()); assertTrue(p.authorized()); assertEquals("Public HUD Experience",p.associatedName());
		assertFalse(Layout.JSON.toJson(p).contains(PRIVATE)); assertEquals(0,s.creates); assertEquals(0,s.uploads); noOriginalWrites(s);
		s.authorization=list(); assertEquals("no-authorized-experiences",s.experiencePreflight(ROOT,ORIGINAL).status());
		s.authorization=new LLSDMap(); assertThrows(IOException.class,()->s.experiencePreflight(ROOT,ORIGINAL));
		s.authorization=list(EXP); s.missingMetadata=true; assertThrows(IOException.class,()->s.experiencePreflight(ROOT,ORIGINAL));
		s.missingMetadata=false; s.unbound=true;
		assertEquals("reference-unbound",s.experiencePreflight(ROOT,ORIGINAL).status()); assertThrows(IOException.class,()->execute(s));
	}
	@Test void previewNoConfirmationWrongExperienceCollisionAndRunningOriginalNeverCreate() throws Exception {
		Service s=fixture();
		assertTrue(s.createExperienceTest(ROOT,ORIGINAL,EXP,NAME,null,false,false).contains("preview-new-private-stopped-test"));
		assertThrows(IOException.class,()->s.createExperienceTest(ROOT,ORIGINAL,EXP,NAME,SOURCE,true,false));
		assertThrows(IOException.class,()->s.createExperienceTest(ROOT,ORIGINAL,Experience.ZERO,NAME,SOURCE,true,true));
		assertThrows(IOException.class,()->s.createExperienceTest(ROOT,ORIGINAL,ROOT,NAME,SOURCE,true,true));
		assertThrows(IOException.class,()->s.createExperienceTest(ROOT,ORIGINAL,EXP,"HUD",SOURCE,true,true));
		s.runningOriginal=true; assertThrows(IOException.class,()->execute(s)); s.runningOriginal=false;
		s.root(ROOT,42,38,HudReadTest.WEARER,null); assertThrows(IOException.class,()->execute(s));
		s.root(ROOT,42,0,HudReadTest.WEARER,null);
		s.items.add(HelperInstallTest.script(NEW,NAME,0x7fffffff)); assertThrows(IOException.class,()->execute(s));
		assertEquals(0,s.creates); assertEquals(0,s.uploads);
	}
	@Test void newPrivateStoppedTestHasIndependentAssociationExactItemAndStateReadbacksWithoutChangingOriginals() throws Exception {
		Service s=fixture(); var originals=List.copyOf(s.items);
		var result=Layout.JSON.fromJson(execute(s),Prims.ExperienceTestResult.class);
		assertTrue(result.complete()); assertTrue(result.stopped()); assertTrue(result.assetReadbackVerified());
		assertEquals(NEW.toLowerCase(Locale.ROOT),result.item()); assertEquals(EXP.toLowerCase(Locale.ROOT),result.experienceId());
		assertEquals(originals,s.items.subList(0,2)); assertEquals(1,s.creates); assertEquals(1,s.uploads);
		assertTrue(s.metadataReads>=5); assertTrue(s.authorizationReads>=4); noOriginalWrites(s);
		assertFalse(Layout.JSON.toJson(result).contains(PRIVATE)); assertFalse(Layout.JSON.toJson(result).contains("sha256"));
		assertThrows(IOException.class,()->execute(s)); assertEquals(1,s.creates,"No repeat create under an existing test name");
	}
	@Test void previewAndExecutionUseSeparateWholeOperationContextsWithBatchedReadsAndFullFinalAudit() throws Exception {
		Service s=fixture(); s.requireReadContext=true;
		assertTrue(s.createExperienceTest(ROOT,ORIGINAL,EXP,NAME,null,false,false).contains("preview-new-private-stopped-test"));
		assertNull(s.readContext()); assertEquals(0,s.forcedInventoryReads); assertEquals(1,s.operationEntries);
		var result=Layout.JSON.fromJson(execute(s),Prims.ExperienceTestResult.class);
		assertTrue(result.complete()); assertTrue(s.batchedInventoryReads>0); assertTrue(s.forcedInventoryReads>0);
		assertEquals(2,s.operationEntries); assertEquals(2,s.readContexts.size(),"No cross-command inventory-success context");
		assertNull(s.readContext()); noOriginalWrites(s);
	}
	@Test void failedCompilationClearsReadContextWithoutRetryOrStateChanges() throws Exception {
		Service s=fixture(); s.requireReadContext=true; s.compileError=true;
		assertThrows(IOException.class,()->execute(s));
		assertEquals(1,s.operationEntries); assertTrue(s.batchedInventoryReads>0); assertNull(s.readContext());
		assertEquals(1,s.creates); assertEquals(1,s.uploads); noOriginalWrites(s);
	}
	@Test void productionStageGuardCanEmitRefreshRetriesInventoryAndNestedGuardedStateReadsWithoutRecursiveRezOrObserverLeak() throws Exception {
		Service model=fixture(); var originals=List.copyOf(model.items);
		try (WireService service=new WireService(model)) {
			service.loseGuardProperties=true; service.nestedStateRead=true;
			TaskInventory.Item item=service.stage();
			assertEquals(NEW,item.id()); assertEquals(originals,model.items.subList(0,2)); noOriginalWrites(model);
			assertEquals(1,service.guardInventoryReads); assertEquals(1,service.observed.size(),"Read packets cannot inherit the mutation observer");
			assertEquals(1,service.wire.stream().filter(p->p instanceof RezScript).count());
			var rez=(RezScript)service.wire.stream().filter(p->p instanceof RezScript).findFirst().orElseThrow();
			assertEquals(0,rez.bupdateblock.venabled.value); assertEquals(0,rez.binventoryblock.vgroupmask.value);
			assertEquals(0,rez.binventoryblock.veveryonemask.value); assertEquals(0x80000,rez.binventoryblock.vnextownermask.value);
			int rezIndex=service.wire.indexOf(rez);
			assertEquals(3,service.wire.subList(0,rezIndex).stream().filter(p->p instanceof RequestTaskInventory).count());
			assertTrue(service.wire.subList(0,rezIndex).stream().filter(p->p instanceof ObjectSelect).count()>3,"Lost guard reply must retry");
			assertSendPacing(service);
			assertNull(service.local("beforeSend")); assertNull(service.local("sendObserver"));
		}
	}
	@Test void delayedNestedReplyDoesNotAffectSenderPacingMeasurement() throws Exception {
		Service model=fixture();
		try (WireService service=new WireService(model)) {
			service.nestedStateRead=true; service.delayStateReply=n->service.creating;
			assertEquals(NEW,service.stage().id()); assertTrue(service.delayedStateReply);
			assertSendPacing(service);
		}
	}
	@Test void productionFinalGuardRejectsCollisionOwnershipIdentityOrSessionChangesWithoutSendingRez() throws Exception {
		for (String change:List.of("collision","owner","identity","session")) {
			Service model=fixture();
			try (WireService service=new WireService(model)) {
				service.lateChange=change;
				assertThrows(RuntimeException.class,service::stage);
				assertEquals(1,service.guardInventoryReads); assertEquals(0,model.creates); assertEquals(0,model.uploads);
				assertTrue(service.wire.stream().noneMatch(p->p instanceof RezScript));
				assertNull(service.local("beforeSend")); noOriginalWrites(model);
			}
		}
	}
	@Test void productionCreationGuardFailureReturnsSanitizedRecoveryInsteadOfNullDiagnosticOrBlindRetry() throws Exception {
		Service model=fixture();
		// Allow loopback replies the socket's full budget: this tests the send guard, not a read timeout.
		try (WireService service=new WireService(model,WireService.WIRE_REPLY_TIMEOUT_MILLIS)) {
			service.failGuard=true; service.delayStateReply=n->n==3; // First reply of the second, create-pending scope check.
			IOException failure=assertThrows(IOException.class,()->service.createExperienceTest(ROOT,ORIGINAL,EXP,NAME,SOURCE,true,true));
			assertTrue(service.delayedStateReply);
			assertEquals(1,service.guardInventoryReads,"Must reach the injected send guard exactly once");
			assertTrue(failure.getMessage().contains("create-pending"),"Missing creation recovery phase");
			assertTrue(failure.getMessage().contains("StackOverflowError"),"Missing injected guard error code");
			assertTrue(failure.getMessage().contains("inspect the unique test name/exact item")); assertTrue(failure.getMessage().contains("never blindly retry"));
			assertFalse(failure.getMessage().contains(SOURCE)); assertFalse(failure.getMessage().contains(PRIVATE)); assertNull(failure.getCause());
			assertNull(service.local("beforeSend")); assertNull(service.local("readOperation"));
			assertTrue(service.wire.stream().noneMatch(p->p instanceof RezScript));
			assertEquals(0,model.creates); assertEquals(0,model.uploads); noOriginalWrites(model);
		}
	}
	@Test void ambiguousLostCreationAndNonPrivateObservedPermissionsNeverUploadOrRetry() throws Exception {
		for (int scenario=0;scenario<3;scenario++) {
			Service s=fixture(); s.ambiguous=scenario==0; s.lostCreate=scenario==1; s.unsafePermissions=scenario==2;
			assertThrows(IOException.class,()->execute(s)); assertEquals(1,s.creates); assertEquals(0,s.uploads); noOriginalWrites(s);
		}
	}
	@Test void compileErrorAssociationMismatchOriginalDriftAndAuthorizationWithdrawalFailClosedPrivately() throws Exception {
		for (int scenario=0;scenario<5;scenario++) {
			Service s=fixture(); s.compileError=scenario==0; s.wrongAssociation=scenario==1; s.driftOriginal=scenario==2;
			s.withdrawAt=scenario==3?3:0;
			s.malformedCompileResponse=scenario==4;
			IOException error=assertThrows(IOException.class,()->execute(s));
			assertFalse(error.getMessage().contains(SOURCE)); assertFalse(error.getMessage().contains(PRIVATE));
			assertFalse(error.getMessage().contains("C:\\private")); assertFalse(error.getMessage().contains(ScriptMigration.hash(PRIVATE.getBytes())));
			assertNull(error.getCause()); assertEquals(1,s.creates); assertEquals(scenario==3?0:1,s.uploads); noOriginalWrites(s);
		}
	}
	@Test void hiddenAssetIsExplicitWhileIndependentAssociationAndStoppedItemRemainRequired() throws Exception {
		Service s=fixture(); s.hidden=true;
		var result=Layout.JSON.fromJson(execute(s),Prims.ExperienceTestResult.class);
		assertTrue(result.complete()); assertTrue(result.stopped()); assertFalse(result.assetReadbackVerified()); noOriginalWrites(s);
	}
	@Test void simulatorStartingDespiteFalseAndSessionChangesCannotReportSuccess() throws Exception {
		Service s=fixture(); s.startAfterCompile=true;
		String failure=assertThrows(IOException.class,()->execute(s)).getMessage();
		assertTrue(failure.contains("STARTUP_BARRIER_VIOLATION")); assertTrue(failure.contains("callbacks may have executed"));
		noOriginalWrites(s);
		Service changed=fixture(); changed.changeSession=true;
		assertThrows(IOException.class,()->execute(changed)); noOriginalWrites(s);
	}
	@Test void protocolParsersRejectMissingMalformedZeroAndWrongIdsButAcceptExplicitEmptyAndUnbound() {
		assertEquals(Set.of(),Experience.authorizedIds(list()));
		assertEquals(Experience.ZERO,Experience.association(association(Experience.ZERO)));
		assertThrows(RuntimeException.class,()->Experience.authorizedIds(new LLSDMap()));
		assertThrows(RuntimeException.class,()->Experience.authorizedIds(list(Experience.ZERO)));
		assertThrows(RuntimeException.class,()->Experience.authorizedIds(list(EXP,EXP)));
		assertThrows(RuntimeException.class,()->Experience.association(new LLSDMap()));
		LLSDMap invalid=new LLSDMap(); invalid.put("experience",new LLSDBoolean(false));
		assertThrows(RuntimeException.class,()->Experience.association(invalid));
		assertThrows(RuntimeException.class,()->Experience.publicInfo(info(ROOT),EXP));
		assertFalse(Layout.JSON.toJson(Experience.publicInfo(info(EXP),EXP)).contains(PRIVATE));
	}
	@Test void privateCommandParametersAndInvalidPrivateInputsNeverReachLogOrFailureText() throws Exception {
		assertEquals("hudScriptMigrate [private parameters omitted]",Prims.commandLogText("HUDSCRIPTMIGRATE manifest "+PRIVATE));
		assertEquals("hudScriptMigrateFast [private parameters omitted]",Prims.commandLogText("HUDSCRIPTMIGRATEFAST manifest "+PRIVATE));
		assertEquals("hudRemainingScriptMigrate [private parameters omitted]",Prims.commandLogText("HUDREMAININGSCRIPTMIGRATE file "+PRIVATE));
		String command="  PRIMEXPERIENCETESTCREATE root "+ROOT+" file \"C:\\private\\built.lsl\" name "+NAME;
		assertEquals("primExperienceTestCreate [private parameters omitted]",Prims.commandLogText(command));
		assertEquals("primRead target "+ROOT,Prims.commandLogText("primRead target "+ROOT));
		IOException error=assertThrows(IOException.class,()->fixture().createExperienceTest("C:\\private\\built.lsl",ORIGINAL,EXP,NAME,SOURCE,true,true));
		assertFalse(error.getMessage().contains("C:\\private")); assertFalse(error.getMessage().contains(SOURCE));
	}
	@Test void experienceInfoCapabilityNormalizesBothViewerEndpointFormsAndUsesGet() throws Exception {
		Service s=fixture();
		var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
		var request=new java.util.concurrent.atomic.AtomicReference<String>();
		server.createContext("/experience/id/",exchange->{
			assertEquals("GET",exchange.getRequestMethod()); assertEquals(0,exchange.getRequestBody().readAllBytes().length);
			request.set(exchange.getRequestURI().toString());
			byte[] bytes=new LLSD(info(EXP)).toXML().replaceAll(">\\s+<","><").getBytes(java.nio.charset.StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200,bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
		});
		server.start();
		try {
			CAPS caps=new CAPS(s.client.region.circuit(),""); var field=CAPS.class.getDeclaredField("capabilities"); field.setAccessible(true);
			String endpoint="http://127.0.0.1:"+server.getAddress().getPort()+"/experience";
			for (String url:List.of(endpoint,endpoint+"/")) {
				LLSDMap capabilities=new LLSDMap(); capabilities.put("GetExperienceInfo",new LLSDString(url)); field.set(caps,capabilities);
				String suffix="id/?page_size=1&public_id="+EXP;
				assertEquals(EXP.toLowerCase(Locale.ROOT),Experience.publicInfo(caps.invokeCAPS("GetExperienceInfo",suffix,null),EXP).id());
				assertEquals("/experience/"+suffix,request.get());
			}
		} finally { server.stop(0); }
	}
}
