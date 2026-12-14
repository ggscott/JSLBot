package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class StoppedScriptUploadTest {
	static final String ROOT=HudReadTest.ROOT,ITEM=HelperInstallTest.SCRIPT,ASSET=InventoryHandoffTest.COPY;
	static final String SOURCE="default { state_entry() { llSetPos(<1,2,3>); } }";
	static TaskInventory.Item item(String uuid,String name,String asset) {
		return new TaskInventory.Item(uuid,ROOT,asset,HudReadTest.WEARER,HudReadTest.WEARER,ROOT,
			0xe000,0xe000,0,0,0xe000,false,10,10,0,0,0,name,"saved description",1);
	}
	static class Service extends HelperInstallTest.Service {
		boolean failCompile,missingAsset,replaceIdentity,wrongAsset,startDespiteFalse,changeSession,otherRunning,hiddenAsset;
		int callbacks;
		Service(InventoryHandoffTest.Bot bot,Configuration config) { super(bot,config); }
		@Override public Capture.Meta probeHelper(String root) { return new Capture.Meta(ROOT,HudReadTest.WEARER,0,1); }
		@Override public boolean scriptRunning(String uuid,String item) {
			if (item.equalsIgnoreCase(InventoryHandoffTest.FOLDER)) { return true; }
			if (item.equalsIgnoreCase(InventoryHandoffTest.OFFER)) { return otherRunning; }
			return super.scriptRunning(uuid,item);
		}
		@Override void root(String uuid,int local,int point,String owner,String inventoryItem) {
			client.region.getObject(local).requested=true;
			var d=new ObjectUpdate_bObjectData(); d.vid=new U32(local); d.vfullid=new LLUUID(uuid); d.vpcode=new U8(9);
			d.vparentid=new U32(point==0?0:7); d.vstate=new U8(((point&15)<<4)|((point&0xf0)>>4));
			d.vownerid=new LLUUID(owner); d.vscale=new LLVector3(1,1,1); d.vobjectdata.value=new byte[60];
			d.vnamevalue=new Variable2("");
			var update=new ObjectUpdate(); update.bobjectdata=List.of(d);
			objects().objectUpdateUDPImmediate(new UDPEvent(client,client.region,update,"ObjectUpdate"));
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap body,byte[] source) throws IOException {
			uploads++; request=body;
			assertEquals(ROOT.toLowerCase(Locale.ROOT),((LLSDUUID)body.get("task_id")).toLLUUID().toUUIDString().toLowerCase(Locale.ROOT));
			assertEquals(ITEM.toLowerCase(Locale.ROOT),((LLSDUUID)body.get("item_id")).toLLUUID().toUUIDString().toLowerCase(Locale.ROOT));
			assertFalse(((LLSDBoolean)body.get("is_script_running")).get(),"False must be sent before simulator compilation");
			assertFalse(running,"Upload must not be used to stop a running source");
			if (failCompile) { throw new IOException("Simulator script compilation failed: syntax error"); }
			if (changeSession) { client.session=LLUUID.random(); }
			items.set(0,item(replaceIdentity?InventoryHandoffTest.OFFER:ITEM,"LSHUD_State",
				hiddenAsset?"00000000-0000-0000-0000-000000000000":wrongAsset?ROOT:ASSET));
			running=startDespiteFalse;
			if (running) { callbacks++; }
			LLSDMap result=new LLSDMap(); result.put("state",new LLSDString("complete")); result.put("compiled",new LLSDBoolean(true));
			if (!missingAsset) { result.put("new_asset",new LLSDUUID(new LLUUID(ASSET))); }
			return result;
		}
	}
	Service fixture() throws Exception {
		LLCATruster.doNotUse(); Configuration config=HudReadTest.config(); config.put("refreshTimeoutMillis","30");
		InventoryHandoffTest.Bot bot=new InventoryHandoffTest.Bot(config); Service s=new Service(bot,config);
		s.root(ROOT,42,0,HudReadTest.WEARER,null);
		s.items.add(item(ITEM,"LSHUD_State",ROOT));
		s.items.add(item(InventoryHandoffTest.FOLDER,"JSLPrimCapture",ROOT));
		return s;
	}
	String execute(Service s) throws Exception { return s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,true); }
	void noStartupPackets(Service s) {
		assertTrue(s.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset||
			p instanceof ObjectPosition||p instanceof ScriptDialogReply),"No start/reset/helper invocation or geometry edits");
	}
	@Test void stoppedFlagPrecedesCompilationAndExactAssetReadbackLeavesScriptStoppedWithoutCallbacks() throws Exception {
		Service s=fixture(); var helper=s.items.get(1);
		var result=Layout.JSON.fromJson(execute(s),Prims.StoppedUploadRecovery.class);
		assertEquals("compiled-stopped-exact-item-verified",result.phase()); assertEquals("stopped",result.runningState());
		assertEquals(ASSET.toLowerCase(Locale.ROOT),result.compiledAsset()); assertEquals(ITEM,result.observed().id());
		assertFalse(s.running); assertEquals(0,s.callbacks); assertEquals(helper,s.items.get(1)); noStartupPackets(s);
	}
	@Test void previewMissingConfirmationRunningSourceHelperAndWornTargetNeverUpload() throws Exception {
		Service s=fixture(); assertTrue(s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,false,false).startsWith("Preview"));
		assertTrue(s.sent.isEmpty());
		assertThrows(IllegalArgumentException.class,()->s.uploadStoppedScript(ROOT,ROOT,ITEM,SOURCE,true,false));
		s.running=true; assertThrows(IllegalStateException.class,()->execute(s)); s.running=false;
		assertThrows(IllegalArgumentException.class,()->s.uploadStoppedScript(ROOT,ROOT,InventoryHandoffTest.FOLDER,SOURCE,true,true));
		s.root(ROOT,42,38,HudReadTest.WEARER,null);
		assertThrows(IllegalArgumentException.class,()->execute(s)); assertEquals(0,s.uploads); noStartupPackets(s);
	}
	@Test void compileFailureReportsExactRecoveryAndDoesNotRetryOrStart() throws Exception {
		Service s=fixture(); s.failCompile=true;
		String error=assertThrows(IOException.class,()->execute(s)).getMessage();
		assertFalse(error.contains("syntax error")); assertFalse(error.contains("saved description"));
		assertTrue(error.contains("IOException")); assertTrue(error.contains(ITEM.toLowerCase(Locale.ROOT)));
		assertTrue(error.contains("\"runningState\": \"stopped\"")); assertEquals(1,s.uploads); assertFalse(s.running); noStartupPackets(s);
	}
	@Test void missingCompiledAssetChangedItemWrongAssetAndSessionDriftCannotReportSuccess() throws Exception {
		for (int scenario=0;scenario<4;scenario++) {
			Service s=fixture(); s.missingAsset=scenario==0; s.replaceIdentity=scenario==1;
			s.wrongAsset=scenario==2; s.changeSession=scenario==3;
			assertThrows(IOException.class,()->execute(s)); assertEquals(1,s.uploads); assertFalse(s.running); noStartupPackets(s);
		}
	}
	@Test void simulatorIgnoringStoppedFlagIsReportedAsBarrierViolationNotSilentlyStoppedAfterUpload() throws Exception {
		Service s=fixture(); s.startDespiteFalse=true;
		String error=assertThrows(IOException.class,()->execute(s)).getMessage();
		assertTrue(error.contains("startup barrier violated")); assertTrue(error.contains("RUNNING - barrier violated"));
		assertEquals(1,s.callbacks); noStartupPackets(s);
	}
	@Test void runningRootControllerBlocksEvenWhenReplacementTargetIsAlreadyStopped() throws Exception {
		Service s=fixture(); s.items.add(item(InventoryHandoffTest.OFFER,"LSHUD",ROOT)); s.otherRunning=true;
		assertThrows(IllegalStateException.class,()->execute(s)); assertEquals(0,s.uploads); noStartupPackets(s);
	}
	@Test void protectedSourceIsNotCompiledAndHiddenAssetReadbackIsExplicitlyNotCertified() throws Exception {
		Service s=fixture(); var old=s.items.get(0);
		s.items.set(0,new TaskInventory.Item(old.id(),old.parent(),old.asset(),old.creator(),old.owner(),old.group(),
			565248,565248,0,0,565248,false,10,10,0,0,0,old.name(),old.description(),old.creationDate()));
		assertThrows(IllegalArgumentException.class,()->execute(s)); assertEquals(0,s.uploads);
		assertThrows(IllegalArgumentException.class,()->s.uploadScript(ROOT,ITEM,SOURCE,false,true,true)); assertEquals(0,s.uploads);
		s.items.set(0,old); s.hiddenAsset=true;
		s.items.set(1,item(InventoryHandoffTest.FOLDER,"JSLPrimCapture","00000000-0000-0000-0000-000000000000"));
		var result=Layout.JSON.fromJson(execute(s),Prims.StoppedUploadRecovery.class);
		assertFalse(result.assetReadbackVerified()); assertEquals("compiled-stopped-item-verified-asset-hidden",result.phase());
		assertFalse(result.identityLimitations().isEmpty()); assertFalse(s.running); noStartupPackets(s);
	}
	@Test void hudBuildRequiresConfirmationAndStoppedOwnedTargetAndSuppressesCompileDiagnostics(@TempDir Path root) throws Exception {
		Files.writeString(root.resolve("configuration.lsl"),"#define COMMS_DEVKEY \"synthetic-secret-42\"\n");
		Files.writeString(root.resolve("hud.lsl"),"#include \"configuration.lsl\"\ndefault { state_entry() { string s=COMMS_DEVKEY; } }\n");
		Service s=fixture();
		String preview=s.buildHudScript(root,"hud.lsl",ROOT,ROOT,ITEM,false,false);
		assertFalse(preview.contains("synthetic-secret-42")); assertEquals(0,s.uploads);
		assertThrows(IllegalArgumentException.class,()->s.buildHudScript(root,"hud.lsl",ROOT,ROOT,ITEM,true,false));
		s.running=true;
		assertThrows(IOException.class,()->s.buildHudScript(root,"hud.lsl",ROOT,ROOT,ITEM,true,true));
		assertEquals(0,s.uploads); s.running=false;
		s.failCompile=true;
		String error=assertThrows(IOException.class,()->s.buildHudScript(root,"hud.lsl",ROOT,ROOT,ITEM,true,true)).getMessage();
		assertFalse(error.contains("syntax error")); assertFalse(error.contains("synthetic-secret-42"));
		s.failCompile=false;
		String result=s.buildHudScript(root,"hud.lsl",ROOT,ROOT,ITEM,true,true);
		assertTrue(result.contains("compiled; stopped")); assertFalse(result.contains("synthetic-secret-42"));
		assertFalse(s.running);
	}
}
