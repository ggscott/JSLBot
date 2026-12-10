package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.*;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class BlankControlTest {
	static final String ROOT=StoppedScriptUploadTest.ROOT, ITEM=StoppedScriptUploadTest.ITEM;
	static final String HELPER=InventoryHandoffTest.FOLDER, ASSET=InventoryHandoffTest.COPY;

	static class Service extends StoppedScriptUploadTest.Service {
		int creations, metadataReads, missingMetadataAtRead;
		boolean lostCreate, invalidPermissions, failUpload, hiddenAsset, startTarget, missingMetadata, boundMetadata;
		boolean nullBeforeUpload, nullMetadata, errorMetadata, invalidMetadata, nonemptyMissingMetadata, failedMetadata;
		boolean helperDrift, changeSessionOnCreate, additionalPrim, missingAfterUpload, boundAfterUpload, errorAfterUpload,
			changeHelperAfterUpload, startAfterUpload;
		String name;
		Service(InventoryHandoffTest.Bot bot,Configuration config) { super(bot,config); }
		@Override public Capture.Meta probeHelper(String root) {
			return new Capture.Meta(ROOT,HudReadTest.WEARER,0,additionalPrim?2:1);
		}
		@Override public boolean scriptRunning(String prim,String item) {
			if (item.equalsIgnoreCase(HELPER)) { return !helperDrift; }
			return startTarget;
		}
		@Override protected LLSDMap experienceRequest(Regional region,String capability,String suffix,LLSDMap body) throws IOException {
			assertEquals("GetMetadata",capability); metadataReads++;
			assertEquals(new LLUUID(ROOT),((LLSDUUID)body.get("object-id")).toLLUUID());
			assertEquals(new LLUUID(ITEM),((LLSDUUID)body.get("item-id")).toLLUUID());
			if (failedMetadata) { throw new IOException("private response"); }
			if (nullMetadata||nullBeforeUpload&&uploads==0||metadataReads==missingMetadataAtRead) { return null; }
			if (errorMetadata) { var response=new LLSDMap(); response.put("error",new LLSDString("private response")); return response; }
			if (invalidMetadata) { var response=new LLSDMap(); response.put("experience",new LLSDString("invalid")); return response; }
			if (nonemptyMissingMetadata) { var response=new LLSDMap(); response.put("status",new LLSDString("private response")); return response; }
			return missingMetadata?new LLSDMap():ExperienceTest.association(boundMetadata?ExperienceTest.EXP:Experience.ZERO);
		}
		@Override protected void send(Regional region,Message packet) {
			if (packet instanceof RezScript rez) {
				sent.add(packet); creations++;
				assertEquals(0,rez.bupdateblock.venabled.value);
				assertEquals(42,rez.bupdateblock.vobjectlocalid.value);
				name=PrimTracking.string(rez.binventoryblock.vname.value);
				if (!lostCreate) {
					String description=PrimTracking.string(rez.binventoryblock.vdescription.value);
					items.add(new TaskInventory.Item(ITEM,ROOT,Experience.ZERO,HudReadTest.WEARER,HudReadTest.WEARER,
						Experience.ZERO,0xe000,0xe000,invalidPermissions?0x8000:0,0,0x80000,false,
						10,10,0,0,0,name,description,1));
				}
				if (changeSessionOnCreate) { client.session=LLUUID.random(); }
			} else { super.send(region,packet); }
		}
		@Override protected LLSDMap uploadTaskScript(Regional region,LLSDMap body,byte[] source) throws IOException {
			uploads++; request=body;
			assertEquals("default { state_entry() { } }",new String(source,StandardCharsets.UTF_8));
			assertEquals(new LLUUID(ROOT),((LLSDUUID)body.get("task_id")).toLLUUID());
			assertEquals(new LLUUID(ITEM),((LLSDUUID)body.get("item_id")).toLLUUID());
			assertEquals(new LLUUID(Experience.ZERO),((LLSDUUID)body.get("experience")).toLLUUID());
			assertFalse(((LLSDBoolean)body.get("is_script_running")).get());
			if (failUpload) { throw new IOException("private compiler text"); }
			if (missingAfterUpload) { missingMetadata=true; }
			if (boundAfterUpload) { boundMetadata=true; }
			if (errorAfterUpload) { errorMetadata=true; }
			if (changeHelperAfterUpload) {
				var helper=items.get(0);
				items.set(0,ScriptMigrationIntegrationTest.copy(helper,helper.id(),helper.parent(),helper.name(),"changed helper",helper.asset()));
			}
			if (startAfterUpload) { startTarget=true; }
			var old=items.get(1);
			items.set(1,ScriptMigrationIntegrationTest.copy(old,old.id(),old.parent(),old.name(),old.description(),
				hiddenAsset?Experience.ZERO:ASSET));
			LLSDMap result=new LLSDMap(); result.put("state",new LLSDString("complete"));
			result.put("compiled",new LLSDBoolean(true)); result.put("new_asset",new LLSDUUID(new LLUUID(ASSET)));
			return result;
		}
	}
	Service fixture() throws Exception {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); config.put("refreshTimeoutMillis","30");
		var service=new Service(new InventoryHandoffTest.Bot(config),config);
		service.root(ROOT,42,0,HudReadTest.WEARER,null);
		service.items.add(HelperInstallTest.script(HELPER,"JSLPrimCapture",0xe000));
		return service;
	}
	static Prims.BlankControlResult failure(IOException error) {
		return Layout.JSON.fromJson(error.getMessage().substring(error.getMessage().indexOf("Recovery=")+9),
			Prims.BlankControlResult.class);
	}
	static void noOtherWrites(Service service) {
		assertTrue(service.sent.stream().noneMatch(p->p instanceof SetScriptRunning||p instanceof ScriptReset||
			p instanceof RemoveTaskInventory||p instanceof UpdateTaskInventory||p instanceof ObjectPosition));
	}
	@Test void previewAndConfirmationAreSideEffectFree() throws Exception {
		var service=fixture();
		var preview=Layout.JSON.fromJson(service.primBlankControlCreateCommand(null,ROOT,null,null),Prims.BlankControlResult.class);
		assertEquals("preview",preview.phase()); assertFalse(preview.complete());
		assertThrows(IllegalArgumentException.class,()->service.createBlankControl(ROOT,true,false));
		assertTrue(service.sent.isEmpty()); assertEquals(0,service.metadataReads); assertEquals(0,service.uploads);
	}
	@Test void exactPrivateBlankIsCreatedOnceCompiledStoppedAndExplicitlyObservedUnbound() throws Exception {
		for (boolean hidden:new boolean[]{false,true}) {
			var service=fixture(); var helper=service.items.get(0); service.hiddenAsset=hidden;
			var result=Layout.JSON.fromJson(service.primBlankControlCreateCommand(null,ROOT,"true","true"),Prims.BlankControlResult.class);
			assertTrue(result.complete()); assertTrue(result.itemVerified()); assertEquals(Reindex.id(ROOT),result.root());
			assertEquals(Reindex.id(ITEM),result.item()); assertEquals("stopped",result.runningState());
			assertEquals("observed-unbound",result.experienceObservation()); assertEquals(Reindex.id(ASSET),result.compiledAsset());
			assertEquals("observed",result.experienceBeforeObservation()); assertEquals("observed",result.experienceReadbackObservation());
			assertEquals("observed",result.experienceInitialReadbackObservation());
			assertTrue(result.experienceVerified()); assertEquals(Experience.ZERO,result.experienceRequested());
			assertEquals(!hidden,result.assetReadbackVerified()); assertEquals(3,service.metadataReads);
			assertEquals(1,service.creations); assertEquals(1,service.uploads);
			assertEquals(helper,service.items.get(0)); assertEquals(result.name(),service.items.get(1).name());
			assertEquals(2,service.items.size()); noOtherWrites(service);
		}
	}
	@Test void nonemptyOrUntrustedRootsAndStoppedHelperRefuseBeforeCreation() throws Exception {
		for (int scenario=0;scenario<4;scenario++) {
			var service=fixture();
			if (scenario==0) { service.items.add(StoppedScriptUploadTest.item(ITEM,"other",ROOT)); }
			if (scenario==1) { service.helperDrift=true; }
			if (scenario==2) { service.root(ROOT,42,38,HudReadTest.WEARER,null); }
			if (scenario==3) { service.additionalPrim=true; service.root(HudReadTest.OWNER,43,0,HudReadTest.WEARER,null); }
			assertThrows(IOException.class,()->service.createBlankControl(ROOT,true,true));
			assertEquals(0,service.creations); assertEquals(0,service.uploads); noOtherWrites(service);
		}
	}
	@Test void missingInitialMetadataPermitsOnlyFreshBlankCompileAndReportsReadbackHonestly() throws Exception {
		for (int scenario=0;scenario<4;scenario++) {
			var service=fixture(); service.nullBeforeUpload=scenario==0; service.nullMetadata=scenario==1;
			service.missingMetadata=scenario==2; service.missingAfterUpload=scenario==3; service.hiddenAsset=true;
			var result=Layout.JSON.fromJson(service.createBlankControl(ROOT,true,true),Prims.BlankControlResult.class);
			assertTrue(result.complete()); assertEquals(1,service.creations); assertEquals(1,service.uploads);
			assertEquals(scenario==2?"metadata-field-missing":scenario==3?"observed":"metadata-response-missing",
				result.experienceBeforeObservation());
			assertEquals(scenario==0?"observed":scenario==1?"metadata-response-missing":"metadata-field-missing",
				result.experienceReadbackObservation());
			assertEquals(scenario==0?"observed-unbound":"unknown",result.experienceObservation());
			assertEquals(scenario==0,result.experienceVerified()); assertEquals(Experience.ZERO,result.experienceRequested());
			assertFalse(result.assetReadbackVerified()); assertEquals("stopped",result.runningState());
			assertTrue(result.limitations().stream().anyMatch(s->s.contains("missing metadata is unknown")));
			noOtherWrites(service);
		}
	}
	@Test void boundMalformedAndErrorMetadataNeverAuthorizesCompile() throws Exception {
		for (int scenario=0;scenario<5;scenario++) {
			var service=fixture(); service.boundMetadata=scenario==0; service.errorMetadata=scenario==1;
			service.invalidMetadata=scenario==2; service.nonemptyMissingMetadata=scenario==3;
			service.failedMetadata=scenario==4;
			var result=failure(assertThrows(IOException.class,()->service.createBlankControl(ROOT,true,true)));
			assertEquals("experience-before-compile",result.phase()); assertEquals(Reindex.id(ITEM),result.item());
			assertTrue(result.itemVerified()); assertFalse(result.complete()); assertEquals("stopped",result.runningState());
			assertEquals(scenario==0?"observed-bound":"unknown",result.experienceObservation());
			assertEquals(List.of("observed","metadata-error","metadata-field-invalid","metadata-field-missing-nonempty-response",
				"metadata-request-failed").get(scenario),
				result.experienceBeforeObservation());
			assertNull(result.experienceRequested());
			assertFalse(result.error().contains("private response"));
			assertEquals(1,service.creations); assertEquals(0,service.uploads); noOtherWrites(service);
		}
	}
	@Test void uncertainCreateAndCompileReturnActionablePartialRecordsWithoutRepeatingWrites() throws Exception {
		for (int scenario=0;scenario<4;scenario++) {
			var service=fixture(); service.lostCreate=scenario==0; service.invalidPermissions=scenario==1;
			service.changeSessionOnCreate=scenario==2; service.failUpload=scenario==3;
			var error=assertThrows(IOException.class,()->service.createBlankControl(ROOT,true,true));
			var result=failure(error); assertFalse(result.complete()); assertNotNull(result.name());
			assertEquals(Reindex.id(ROOT),result.root()); assertEquals(1,service.creations); assertEquals(scenario==3?1:0,service.uploads);
			assertEquals(scenario==3?"compile-pending":"create-pending",result.phase());
			assertEquals(scenario==1||scenario==3?Reindex.id(ITEM):null,result.item());
			assertEquals(scenario==3,result.itemVerified()); assertFalse(error.getMessage().contains("private compiler text"));
			assertTrue(result.limitations().stream().anyMatch(s->s.contains("Do not retry"))); noOtherWrites(service);
		}
	}
	@Test void postCompileMetadataOrHelperUncertaintyCannotBecomeSuccess() throws Exception {
		for (int scenario=0;scenario<4;scenario++) {
			var service=fixture(); service.boundAfterUpload=scenario==0;
			service.changeHelperAfterUpload=scenario==1;
			service.startAfterUpload=scenario==2;
			service.errorAfterUpload=scenario==3;
			var result=failure(assertThrows(IOException.class,()->service.createBlankControl(ROOT,true,true)));
			assertFalse(result.complete()); assertEquals(Reindex.id(ITEM),result.item());
			assertEquals(1,service.creations); assertEquals(1,service.uploads);
			if (scenario==0||scenario==3) {
				assertEquals("experience-readback",result.phase()); assertEquals(Reindex.id(ASSET),result.compiledAsset());
				assertEquals(scenario==0?"observed-bound":"unknown",result.experienceObservation());
				assertEquals(scenario==0?"observed":"metadata-error",result.experienceInitialReadbackObservation());
			} else {
				assertEquals("compile-pending",result.phase()); assertNotNull(result.uploadPhase());
				if (scenario==2) { assertTrue(result.runningState().contains("RUNNING")); }
			}
			noOtherWrites(service);
		}
	}
	@Test void initialMissingReadbackIsNotHiddenByLaterObservedZero() throws Exception {
		var service=fixture(); service.missingMetadataAtRead=2;
		var result=Layout.JSON.fromJson(service.createBlankControl(ROOT,true,true),Prims.BlankControlResult.class);
		assertTrue(result.complete()); assertTrue(result.experienceVerified());
		assertEquals("metadata-response-missing",result.experienceInitialReadbackObservation());
		assertEquals("observed",result.experienceReadbackObservation());
		assertTrue(result.limitations().stream().anyMatch(s->s.contains("missing metadata is unknown")));
		assertEquals(1,service.creations); assertEquals(1,service.uploads); noOtherWrites(service);
	}
}
