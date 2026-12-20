package net.coagulate.JSLBot;

import net.coagulate.JSLBot.Handlers.Objects;
import net.coagulate.JSLBot.Handlers.Prims;
import net.coagulate.JSLBot.Packets.Message;
import net.coagulate.JSLBot.Packets.Messages.*;
import net.coagulate.JSLBot.Packets.Types.*;
import net.coagulate.JSLBot.Prims.Layout;
import net.coagulate.JSLBot.Prims.PrimTracking;
import net.coagulate.JSLBot.Render.AssetSource;
import net.coagulate.JSLBot.Render.ObjectRenderer;
import net.coagulate.JSLBot.Render.RenderFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static net.coagulate.JSLBot.Render.RenderFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** The render command/API over the real Prims tracking path, with a simulated region: no grid, rez, edit or asset access. */
class PrimRenderTest {
	static final int ROOT_LOCAL=41,CHILD_LOCAL=42,AVATAR_LOCAL=7;
	record Def(int local,String uuid,int parent,int pcode,double[] position,Layout.Rotation rotation,double[] scale,String te,byte[] extra,String name) {}

	static byte[] extras(String meshOrSculpt,int type,boolean animated,boolean flexible) {
		ByteBuffer b=ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN); int count=0; b.position(1);
		if (flexible) { b.putShort((short)0x10).putInt(16).put(new byte[16]); count++; }
		if (meshOrSculpt!=null) { b.putShort((short)0x30).putInt(17); new LLUUID(meshOrSculpt).write(b); b.put((byte)type); count++; }
		if (animated) { b.putShort((short)0x70).putInt(4).putInt(1); count++; }
		b.put(0,(byte)count); return Arrays.copyOf(b.array(),b.position());
	}
	static byte[] meshExtras(String mesh) { return extras(mesh,5,false,false); }
	static byte[] meshPayload(String uuid,int type) { ByteBuffer p=ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN); new LLUUID(uuid).write(p); p.put((byte)type); return p.array(); }
	static byte[] entries(int[] ids,byte[]... payloads) {
		ByteBuffer b=ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN); b.put((byte)payloads.length);
		for (int i=0;i<payloads.length;i++) { b.putShort((short)ids[i]).putInt(payloads[i].length).put(payloads[i]); }
		return Arrays.copyOf(b.array(),b.position());
	}

	static class Service extends Prims {
		final HudReadTest.OfflineBot client;
		final List<Message> sent=Collections.synchronizedList(new ArrayList<>());
		final Map<Integer,Def> defs=new LinkedHashMap<>();
		final Set<Integer> silent=new HashSet<>(),forgetSculpt=new HashSet<>();
		final MockAssets assets=region();
		Service(HudReadTest.OfflineBot bot,Configuration config) { super(bot,config); client=bot; }
		@Override protected AssetSource assetSource(Regional region) { return assets; }
		Objects objects() { return (Objects)client.getHandler("Objects"); }
		void add(Def def) { defs.put(def.local(),def); emit(def.local()); }
		@Override protected void send(Regional region,Message message) {
			sent.add(message);
			if (message instanceof RequestMultipleObjects request) {
				for (var data: request.bobjectdata) { if (!silent.contains(data.vid.value)) { emit(data.vid.value); } }
			} else if (message instanceof ObjectSelect select) {
				for (var data: select.bobjectdata) { if (!silent.contains(data.vobjectlocalid.value)) { properties(data.vobjectlocalid.value); } }
			} else { assertInstanceOf(ObjectDeselect.class,message,"Rendering only requests updates and reads properties"); }
		}
		void emit(int local) {
			Def d=defs.get(local); var data=new ObjectUpdate_bObjectData();
			data.vid=new U32(d.local()); data.vfullid=new LLUUID(d.uuid()); data.vpcode=new U8(d.pcode()); data.vparentid=new U32(d.parent());
			data.vownerid=new LLUUID(HudReadTest.OWNER); data.vupdateflags=new U32(6); data.vscale=new LLVector3((float)d.scale()[0],(float)d.scale()[1],(float)d.scale()[2]);
			data.vtextureentry.value=d.te()==null?new byte[0]:Base64.getDecoder().decode(d.te());
			data.vextraparams.value=d.extra()==null?new byte[]{0}:d.extra();
			ByteBuffer transform=ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN);
			transform.putFloat((float)d.position()[0]).putFloat((float)d.position()[1]).putFloat((float)d.position()[2]); transform.position(36);
			double sign=d.rotation().w()<0?-1:1;
			transform.putFloat((float)(sign*d.rotation().x())).putFloat((float)(sign*d.rotation().y())).putFloat((float)(sign*d.rotation().z()));
			data.vobjectdata.value=transform.array();
			client.region.getObject(d.local()).requested=true;
			var packet=new ObjectUpdate(); packet.bobjectdata=List.of(data);
			objects().objectUpdateUDPImmediate(new UDPEvent(client,client.region,packet,"ObjectUpdate"));
			if (forgetSculpt.contains(local)) { client.region.getObject(local).sculpt=null; }
		}
		void properties(int local) {
			Def d=defs.get(local); var data=new ObjectProperties_bObjectData();
			data.vobjectid=new LLUUID(d.uuid()); data.vownerid=new LLUUID(HudReadTest.OWNER); data.vcreatorid=new LLUUID(HudReadTest.OWNER);
			data.vownermask=new U32(581632); data.vname=new Variable1(d.name()); data.vdescription=new Variable1("");
			var packet=new ObjectProperties(); packet.bobjectdata=List.of(data);
			objects().objectPropertiesUDPImmediate(new UDPEvent(client,client.region,packet,"ObjectProperties"));
		}
	}
	static Service service() throws Exception {
		LLCATruster.doNotUse(); var config=HudReadTest.config(); config.put("refreshTimeoutMillis","200"); config.put("spacingMillis","100");
		var bot=new HudReadTest.OfflineBot(config);
		var prepare=Brain.class.getDeclaredMethod("prepare"); prepare.setAccessible(true); prepare.invoke(bot.brain());
		var service=new Service(bot,config);
		var avatar=bot.region.getObject(AVATAR_LOCAL); avatar.fullid=new LLUUID(HudReadTest.WEARER); avatar.agent=true;
		return service;
	}
	/** Root plate yawed 57 degrees, with a pointer child offset along the root's own +X. */
	static Service linkset() throws Exception {
		Service s=service();
		s.assets.meshes.put(BOX_MESH,asset(box())); s.assets.meshes.put(POINTER_MESH,asset(pointer()));
		s.add(new Def(ROOT_LOCAL,ROOT,0,9,new double[]{128,128,30},euler(0,0,57),new double[]{.4,.7,1.1},palette(6),meshExtras(BOX_MESH),"Plate"));
		s.add(new Def(CHILD_LOCAL,CHILD,ROOT_LOCAL,9,new double[]{1.2,0,.3},euler(0,90,0),new double[]{.3,.3,.5},palette(2),meshExtras(POINTER_MESH),"Pointer"));
		return s;
	}
	static ObjectRenderer.Options worldViews() { return options("world",null,512,true); }

	@Test void rendersTheTrackedLinksetFromItsRealMeshesAndReportsTheRootAndEulerOrientation() throws Exception {
		Service s=linkset(); s.sent.clear();
		ObjectRenderer.Result result=s.renderObject(ROOT,worldViews());
		var report=result.report();
		assertEquals("complete",report.status(),report.orientationEvidence()+" "+report.gaps());
		assertEquals(2,report.primCount()); assertEquals(2,report.primsRendered());
		assertEquals(List.of("Plate","Pointer"),report.prims().stream().map(ObjectRenderer.PrimReport::name).toList());
		assertTrue(ROOT.equalsIgnoreCase(report.root())); assertEquals(6,result.views().size());
		assertArrayEquals(new double[]{0,0,57},report.rootEulerDegrees(),1e-3);
		// Root yawed 57: its +X axis is non-cardinal in world coordinates.
		assertArrayEquals(rotate(0,0,57,new double[]{1,0,0}),report.rootAxesInWorld().get("+X"),1e-4);
		assertTrue(s.sent.stream().noneMatch(m->!(m instanceof RequestMultipleObjects||m instanceof ObjectSelect||m instanceof ObjectDeselect)),"Read-only: "+s.sent);
		for (ObjectRenderer.ViewReport view: report.views()) { assertFalse(view.visible().isEmpty(),view.id()); }
		var east=report.views().get(2); assertEquals("world-px",east.id());
		assertTrue(east.visible().stream().anyMatch(v->v.link()==1)&&east.visible().stream().anyMatch(v->v.link()==2));
	}
	@Test void childPoseComesFromTheTrackedStateNotFromTheCallerAndFollowsTheRoot() throws Exception {
		Service s=linkset();
		var plain=s.renderObject(ROOT,options("world","top",512,true)).report();
		// Move the tracked pointer three metres out along the root X axis: the fitted scale must shrink.
		s.defs.put(CHILD_LOCAL,new Def(CHILD_LOCAL,CHILD,ROOT_LOCAL,9,new double[]{3,0,.3},euler(0,90,0),new double[]{.3,.3,.5},palette(2),meshExtras(POINTER_MESH),"Pointer"));
		var moved=s.renderObject(ROOT,options("world","top",512,true)).report();
		assertTrue(moved.views().get(0).pixelsPerMetre()<0.7*plain.views().get(0).pixelsPerMetre(),plain.views().get(0).pixelsPerMetre()+" -> "+moved.views().get(0).pixelsPerMetre());
		assertEquals(2,moved.primsRendered());
	}
	@Test void aChildThatDoesNotAnswerTheFreshReadIsReportedNotDrawn() throws Exception {
		Service s=linkset(); s.silent.add(CHILD_LOCAL);
		var report=s.renderObject(ROOT,worldViews()).report();
		assertEquals("partial",report.status()); assertEquals(2,report.primCount()); assertEquals(1,report.primsRendered());
		assertTrue(report.gaps().stream().anyMatch(g->g.code().equals("prim-not-refreshed")&&g.scope().toLowerCase().contains(CHILD.toLowerCase())));
	}
	@Test void parametricSculptedAnimatedAndFlexibleChildrenAreHandledExplicitly() throws Exception {
		Service s=linkset();
		s.add(new Def(43,THIRD,ROOT_LOCAL,9,new double[]{0,1,0},euler(0,0,0),new double[]{.3,.3,.3},palette(6),new byte[]{0},"Cube"));
		s.add(new Def(44,"a0000000-0000-4000-8000-000000000004",ROOT_LOCAL,9,new double[]{0,-1,0},euler(0,0,0),new double[]{.3,.3,.3},palette(1),extras(BOX_MESH,1,false,false),"Sculpt"));
		s.add(new Def(45,"a0000000-0000-4000-8000-000000000005",ROOT_LOCAL,9,new double[]{0,0,1},euler(0,0,0),new double[]{.3,.3,.3},palette(6),extras(BOX_MESH,5,true,false),"Animesh"));
		s.add(new Def(46,"a0000000-0000-4000-8000-000000000006",ROOT_LOCAL,9,new double[]{0,0,-1},euler(0,0,0),new double[]{.3,.3,.3},palette(6),extras(BOX_MESH,5,false,true),"Flexi"));
		var report=s.renderObject(ROOT,worldViews()).report();
		assertEquals("partial",report.status()); assertEquals(6,report.primCount()); assertEquals(3,report.primsRendered(),"root, pointer and the flexible mesh drawn unflexed");
		Set<String> codes=new HashSet<>(); report.gaps().forEach(g->codes.add(g.code()));
		assertTrue(codes.containsAll(Set.of("not-mesh","animated-mesh","flexible")),codes.toString());
		assertTrue(report.gaps().stream().anyMatch(g->g.detail().startsWith("Sculpt")));
	}
	@Test void seatedAvatarsAreNotPartOfTheLinkset() throws Exception {
		Service s=linkset();
		var data=new ObjectUpdate_bObjectData(); data.vid=new U32(99); data.vfullid=new LLUUID("a0000000-0000-4000-8000-0000000000aa"); data.vpcode=new U8(47);
		data.vparentid=new U32(ROOT_LOCAL); data.vscale=new LLVector3(1,1,1); data.vobjectdata.value=new byte[76]; data.vextraparams.value=new byte[]{0};
		var packet=new ObjectUpdate(); packet.bobjectdata=List.of(data);
		s.client.region.getObject(99).requested=true;
		s.objects().objectUpdateUDPImmediate(new UDPEvent(s.client,s.client.region,packet,"ObjectUpdate"));
		assertTrue(s.client.region.getObject(99).agent);
		var report=s.renderObject(ROOT,worldViews()).report();
		assertEquals("complete",report.status()); assertEquals(2,report.primCount());
	}
	@Test void childPrimsAndAttachmentsAreRefusedBecauseTheyHaveNoStandaloneOrientation() throws Exception {
		Service s=linkset();
		assertTrue(assertThrows(IllegalArgumentException.class,()->s.renderObject(CHILD,worldViews())).getMessage().contains("root prim"));
		s.add(new Def(60,"a0000000-0000-4000-8000-000000000060",AVATAR_LOCAL,9,new double[3],euler(0,0,0),new double[]{1,1,1},palette(6),meshExtras(BOX_MESH),"Worn"));
		assertTrue(assertThrows(IllegalArgumentException.class,()->s.renderObject("a0000000-0000-4000-8000-000000000060",worldViews())).getMessage().contains("attachment"));
		assertThrows(IllegalArgumentException.class,()->s.renderObject("a0000000-0000-4000-8000-0000000000ff",worldViews()));
	}
	@Test void missingMeshesComeBackAsGapsNotAsEmptySuccess() throws Exception {
		Service s=linkset(); s.assets.meshes.clear();
		var result=s.renderObject(ROOT,worldViews());
		assertEquals("failed",result.report().status()); assertTrue(result.views().isEmpty());
		assertTrue(result.report().gaps().stream().allMatch(g->g.code().equals("mesh-not-found")));
	}
	@Test void commandWritesViewsSheetAndReportToANewDirectoryOnly(@TempDir Path temp) throws Exception {
		Service s=linkset();
		Path out=temp.resolve("render");
		var event=new CommandEvent(s.client,s.client.region,"primRender",Map.of("target",ROOT,"dir",out.toString()),null);
		assertThrows(IllegalArgumentException.class,()->s.primRenderCommand(event,ROOT,out.toString(),null,null,"256",null,null,null),"Remote commanders cannot write local files");
		event.localConsole(true);
		String message=s.primRenderCommand(event,ROOT,out.toString(),null,"north,top","256",null,"true","false");
		assertTrue(message.startsWith("Render complete")&&message.contains("2 views"),message);
		List<String> names; try (var list=Files.list(out)) { names=list.map(p->p.getFileName().toString()).sorted().toList(); }
		assertEquals(List.of("report.json","sheet.png","world-py.png","world-pz.png"),names);
		var image=javax.imageio.ImageIO.read(out.resolve("world-py.png").toFile());
		assertEquals(256,image.getWidth()); assertTrue(image.getHeight()>256,"labelled tile is taller than the bare render");
		var json=com.google.gson.JsonParser.parseString(Files.readString(out.resolve("report.json"))).getAsJsonObject();
		assertEquals("complete",json.get("status").getAsString()); assertEquals(2,json.getAsJsonArray("views").size());
		assertEquals("world-py.png",json.getAsJsonArray("views").get(0).getAsJsonObject().get("file").getAsString());
		assertThrows(IllegalArgumentException.class,()->s.primRenderCommand(event,ROOT,out.toString(),null,null,"256",null,null,null),"Never overwrites an earlier render");
		assertThrows(IllegalArgumentException.class,()->s.primRenderCommand(event,ROOT,null,null,null,null,null,null,null));
		assertFalse(Files.exists(temp.resolve("nope")));
		assertThrows(IllegalArgumentException.class,()->s.primRenderCommand(event,ROOT,temp.resolve("bad").toString(),"both","north","256",null,null,null));
		assertFalse(Files.exists(temp.resolve("bad")),"Invalid options leave no directory behind");
	}
	@Test void aFailedRenderWritesNoFilesAtAll(@TempDir Path temp) throws Exception {
		Service s=linkset(); s.assets.meshes.clear();
		var event=new CommandEvent(s.client,s.client.region,"primRender",Map.of(),null); event.localConsole(true);
		Path out=temp.resolve("render");
		String message=s.primRenderCommand(event,ROOT,out.toString(),null,null,"256",null,null,null);
		assertTrue(message.startsWith("No image produced: failed"),message); assertFalse(Files.exists(out));
	}
	@Test void commandIsRoutedThroughThePrimWorkerSoItNeverBlocksTheNetworkThread() {
		assertTrue(Prims.needsWorker("primRenderCommand"));
	}
	@Test void meshIdentityIsAlsoReadFromTheLegacyMeshExtraParameterAndRendersTheSame() throws Exception {
		PrimTracking.Sculpt legacy=PrimTracking.sculpt(entries(new int[]{0x60},meshPayload(BOX_MESH,5)));
		assertTrue(legacy.mesh()&&BOX_MESH.equalsIgnoreCase(legacy.asset()));
		Service s=linkset();
		s.add(new Def(ROOT_LOCAL,ROOT,0,9,new double[]{128,128,30},euler(0,0,57),new double[]{.4,.7,1.1},palette(6),entries(new int[]{0x60},meshPayload(BOX_MESH,5)),"Plate"));
		var report=s.renderObject(ROOT,worldViews()).report();
		assertEquals("complete",report.status(),report.gaps().toString()); assertEquals(2,report.primsRendered());
	}
	@Test void pbrRenderMaterialsAreReportedNotSilentlyDropped() throws Exception {
		Service s=linkset();
		s.add(new Def(ROOT_LOCAL,ROOT,0,9,new double[]{128,128,30},euler(0,0,57),new double[]{.4,.7,1.1},palette(6),
			entries(new int[]{0x30,0x80},meshPayload(BOX_MESH,5),new byte[]{1,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16}),"Plate"));
		var report=s.renderObject(ROOT,worldViews()).report();
		assertEquals("partial",report.status()); assertEquals(2,report.primsRendered());
		assertTrue(report.gaps().stream().anyMatch(g->g.code().equals("pbr-material-not-rendered")&&g.scope().startsWith("part 1")),report.gaps().toString());
		assertTrue(report.orientationEvidence().contains("PBR"),report.orientationEvidence());
	}
	@Test void aRootWhoseMeshParametersAreUnknownIsRefusedInsteadOfBeingCalledParametric() throws Exception {
		Service s=linkset(); s.forgetSculpt.add(ROOT_LOCAL); s.add(s.defs.get(ROOT_LOCAL));
		assertTrue(assertThrows(IllegalStateException.class,()->s.renderObject(ROOT,worldViews())).getMessage().contains("not received"));
	}
	@Test void meshAndSculptParametersAreParsedFromFullAndCompressedUpdatesAndDroppedWhenMalformed() throws Exception {
		var f=HudReadTest.fixture(); var handler=(Objects)f.bot().getHandler("Objects");
		handler.objectUpdateUDPImmediate(new UDPEvent(f.bot(),f.bot().region,HudReadTest.fullExtra(extras(BOX_MESH,5,true,true)),"ObjectUpdate"));
		PrimTracking.Sculpt full=f.bot().region.getObject(42).sculpt;
		assertTrue(full.mesh()); assertTrue(BOX_MESH.equalsIgnoreCase(full.asset())); assertTrue(full.animatedMesh()); assertTrue(full.flexible());
		handler.objectUpdateCompressedUDPImmediate(new UDPEvent(f.bot(),f.bot().region,HudReadTest.compressedExtra(extras(POINTER_MESH,1,false,false)),"ObjectUpdateCompressed"));
		PrimTracking.Sculpt compressed=f.bot().region.getObject(42).sculpt;
		assertFalse(compressed.mesh()); assertTrue(compressed.sculpted()); assertTrue(POINTER_MESH.equalsIgnoreCase(compressed.asset())); assertFalse(compressed.animatedMesh());
		handler.objectUpdateUDPImmediate(new UDPEvent(f.bot(),f.bot().region,HudReadTest.fullExtra(new byte[]{0}),"ObjectUpdate"));
		PrimTracking.Sculpt plain=f.bot().region.getObject(42).sculpt;
		assertNull(plain.asset()); assertFalse(plain.mesh()||plain.sculpted());
		handler.objectUpdateUDPImmediate(new UDPEvent(f.bot(),f.bot().region,HudReadTest.fullExtra(new byte[]{1}),"ObjectUpdate"));
		assertNull(f.bot().region.getObject(42).sculpt,"Malformed extra parameters leave the mesh identity unknown");
	}
}
