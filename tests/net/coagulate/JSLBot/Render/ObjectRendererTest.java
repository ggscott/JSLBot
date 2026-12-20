package net.coagulate.JSLBot.Render;

import net.coagulate.JSLBot.Prims.Layout;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.*;

import static net.coagulate.JSLBot.Render.RenderFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** End to end offline coverage: LLMesh decode, TextureEntry, transforms, cameras, occlusion, labels and explicit gaps. */
class ObjectRendererTest {
	static final double[] PLATE={0.4,0.7,1.1};
	static final double[][] NORMALS={{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
	static final Layout.Rotation IDENTITY=new Layout.Rotation(0,0,0,1);
	static final String PLANE_MESH="b0000000-0000-4000-8000-0000000000b3";
	static final String NIL="00000000-0000-0000-0000-000000000000";

	static double area(int face,double[] s) { return face<2?s[1]*s[2]:face<4?s[0]*s[2]:s[0]*s[1]; }
	static double dot(double[] a,double[] b) { return a[0]*b[0]+a[1]*b[1]+a[2]*b[2]; }
	static ObjectRenderer.Result render(ObjectRenderer.Scene scene,ObjectRenderer.Options options,MockAssets assets) { return ObjectRenderer.render(scene,options,assets); }
	static ObjectRenderer.Scene plate(double xDeg,double yDeg,double zDeg) {
		return scene(euler(xDeg,yDeg,zDeg),prim(1,ROOT,new double[3],IDENTITY,PLATE,BOX_MESH,palette(6)));
	}
	static String fullbright(double r,double g,double b) {
		Layout.Face[] faces=new Layout.Face[6];
		for (int i=0;i<6;i++) { faces[i]=face(i,r,g,b,NIL,true); }
		return te(6,faces);
	}

	@Test void visibleFaceAreasMatchAnalyticProjectionForNonCardinalHeadingAndTilt() {
		for (double[] angles: new double[][]{{0,0,0},{0,0,57},{20,10,57},{-35,70,200},{90,0,0}}) {
			ObjectRenderer.Result result=render(plate(angles[0],angles[1],angles[2]),options("world",null,512,true),region());
			ObjectRenderer.Report report=result.report();
			assertEquals("complete",report.status(),Arrays.toString(angles));
			assertEquals(6,result.views().size());
			for (ObjectRenderer.ViewReport view: report.views()) {
				double ppm=view.pixelsPerMetre(); Map<String,Integer> visible=visible(report,view.id());
				for (int face=0;face<6;face++) {
					double facing=dot(rotate(angles[0],angles[1],angles[2],NORMALS[face]),view.towardWorld());
					double expected=facing>1e-6?area(face,PLATE)*facing*ppm*ppm:0;
					int actual=visible.getOrDefault("1:"+face,0);
					assertEquals(expected,actual,Math.max(0.04*expected,30),Arrays.toString(angles)+" "+view.id()+" face "+face);
				}
			}
		}
	}
	@Test void plateSpawnedAtZ57ShowsADifferentSideToNorthThanAtZ0AndZ180() {
		Map<Double,Map<String,Integer>> north=new LinkedHashMap<>();
		for (double z: new double[]{0,57,180}) {
			north.put(z,visible(render(plate(0,0,z),options("world","north",512,true),region()).report(),"world-py"));
		}
		assertEquals(Set.of("1:"+PY),north.get(0.0).keySet(),"unrotated: the +Y face points north");
		assertEquals(Set.of("1:"+MY),north.get(180.0).keySet(),"Z 180: the -Y face points north");
		assertEquals(Set.of("1:"+PX,"1:"+PY),north.get(57.0).keySet(),"Z 57: +X and +Y faces both turned partly north");
		assertTrue(north.get(57.0).get("1:"+PX)>north.get(57.0).get("1:"+PY),"sin57 > cos57");
		assertNotEquals(north.get(0.0).keySet(),north.get(180.0).keySet());
	}
	@Test void everyViewIsRelatedToWorldAxesAndToTheRootAxes() {
		ObjectRenderer.Report report=render(plate(0,0,57),options("world",null,512,true),region()).report();
		Map<String,double[][]> expected=Map.of(
			"world-py",new double[][]{{0,1,0},{-1,0,0},{0,0,1}},"world-my",new double[][]{{0,-1,0},{1,0,0},{0,0,1}},
			"world-px",new double[][]{{1,0,0},{0,1,0},{0,0,1}},"world-mx",new double[][]{{-1,0,0},{0,-1,0},{0,0,1}},
			"world-pz",new double[][]{{0,0,1},{1,0,0},{0,1,0}},"world-mz",new double[][]{{0,0,-1},{-1,0,0},{0,1,0}});
		for (var entry: expected.entrySet()) {
			ObjectRenderer.ViewReport view=view(report,entry.getKey());
			assertArrayEquals(entry.getValue()[0],view.towardWorld(),1e-9,entry.getKey()+" toward");
			assertArrayEquals(entry.getValue()[1],view.rightWorld(),1e-9,entry.getKey()+" right");
			assertArrayEquals(entry.getValue()[2],view.upWorld(),1e-9,entry.getKey()+" up");
			double[] inverse=rotate(0,0,-57,entry.getValue()[0]);
			assertArrayEquals(inverse,view.towardRoot(),1e-9,entry.getKey()+" camera direction in root axes");
		}
		assertArrayEquals(rotate(0,0,57,new double[]{1,0,0}),report.rootAxesInWorld().get("+X"),1e-9);
		assertArrayEquals(rotate(0,0,57,new double[]{0,1,0}),report.rootAxesInWorld().get("+Y"),1e-9);
		assertArrayEquals(new double[]{0,0,57},report.rootEulerDegrees(),1e-6);
	}
	@Test void rootEulerMatchesWhatTheBuildFloaterShows() {
		for (double[] angles: new double[][]{{20,10,57},{-35,70,200},{0,0,180},{90,0,0},{10,-80,-120}}) {
			double[] euler=render(plate(angles[0],angles[1],angles[2]),options("world","north",256,false),region()).report().rootEulerDegrees();
			for (int i=0;i<3;i++) {
				double difference=Math.abs(((angles[i]-euler[i]+180)%360+360)%360-180);
				assertEquals(0,difference,1e-6,Arrays.toString(angles)+" axis "+i+" got "+Arrays.toString(euler));
			}
		}
		double[] gimbal=render(plate(0,90,30),options("world","north",256,false),region()).report().rootEulerDegrees();
		for (double v: gimbal) { assertTrue(Double.isFinite(v)); }
		assertEquals(90,gimbal[1],1e-4);
	}
	@Test void rootFrameViewsFollowTheRootsOwnAxesWhateverItsHeading() {
		ObjectRenderer.Result result=render(plate(20,10,57),options("root","+x,+y,+z,-z",512,true),region());
		assertEquals(List.of("root-px","root-py","root-pz","root-mz"),result.views().stream().map(ObjectRenderer.ViewImage::id).toList());
		for (ObjectRenderer.ViewReport view: result.report().views()) {
			assertEquals("root",view.frame());
			double[] axis=rotate(20,10,57,NORMALS[switch (view.id()) { case "root-px"->PX; case "root-py"->PY; case "root-pz"->PZ; default->MZ; }]);
			assertArrayEquals(axis,view.towardWorld(),1e-9,view.id());
			Map<String,Integer> visible=visible(result.report(),view.id());
			int face=switch (view.id()) { case "root-px"->PX; case "root-py"->PY; case "root-pz"->PZ; default->MZ; };
			double expected=area(face,PLATE)*view.pixelsPerMetre()*view.pixelsPerMetre();
			assertEquals(expected,visible.get("1:"+face),0.03*expected,view.id()+" shows the root face it is named for, full on");
		}
		ObjectRenderer.ViewReport px=view(result.report(),"root-px");
		assertArrayEquals(new double[]{1,0,0},px.towardRoot(),1e-9); assertArrayEquals(new double[]{0,1,0},px.rightRoot(),1e-9); assertArrayEquals(new double[]{0,0,1},px.upRoot(),1e-9);
		assertEquals(12,render(plate(0,0,0),options("both",null,256,false),region()).views().size());
	}
	@Test void childPositionAndRotationComposeWithTheRootInTheRightOrder() {
		// Root yawed 90 degrees: root +X points north. A child 1.5 m along root +X therefore sits north of the root.
		ObjectRenderer.PrimSpec root=prim(1,ROOT,new double[3],IDENTITY,new double[]{.2,.2,.2},BOX_MESH,fullbright(1,0,0));
		ObjectRenderer.PrimSpec child=prim(2,CHILD,new double[]{1.5,0,0},euler(90,0,0),new double[]{1,.1,.2},BOX_MESH,fullbright(0,1,0));
		ObjectRenderer.Result result=render(scene(euler(0,0,90),root,child),options("world","east,top",512,false),region());
		ObjectRenderer.ViewReport top=view(result.report(),"world-pz");
		// Child extents in the world: x=0.2 y=1 z=0.1 (X-rotation of the root-frame child, then the root's yaw)
		int childPixels=visible(result.report(),"world-pz").entrySet().stream().filter(e->e.getKey().startsWith("2:")).mapToInt(Map.Entry::getValue).sum();
		double expected=0.2*1.0*top.pixelsPerMetre()*top.pixelsPerMetre();
		assertEquals(expected,childPixels,0.05*expected,"A wrong rotation order would give 0.02 m2 instead");
		BufferedImage east=result.views().get(0).image(); ObjectRenderer.ViewReport eastReport=view(result.report(),"world-px");
		double leftEdge=greenLeftEdgeX(east);
		double expectedX=256+(1.0-0.95)*eastReport.pixelsPerMetre();
		assertEquals(expectedX,leftEdge,3,"Camera east of the object: north is image right, and the child (world y 1..2) starts just right of centre");
	}
	/** Left edge of the pure-green child; the right edge label panel can cover the far end of the bar. */
	static double greenLeftEdgeX(BufferedImage tile) {
		int left=Integer.MAX_VALUE,count=0;
		for (int y=Annotator.HEADER+40;y<Annotator.HEADER+360;y++) { for (int x=60;x<tile.getWidth();x++) {
			int rgb=tile.getRGB(x,y),r=rgb>>16&255,g=rgb>>8&255,b=rgb&255;
			if (g>200&&r<60&&b<60) { left=Math.min(left,x); count++; }
		} }
		assertTrue(count>200,"child visible: "+count);
		return left;
	}
	@Test void nearerPrimsHideFartherOnesAndOnlyTheFarSideShowsThemFromTheOtherDirection() {
		ObjectRenderer.PrimSpec plate=prim(1,ROOT,new double[3],IDENTITY,new double[]{1,.05,1},BOX_MESH,palette(6));
		ObjectRenderer.PrimSpec behind=prim(2,CHILD,new double[]{0,-.3,0},IDENTITY,new double[]{.5,.05,.5},BOX_MESH,fullbright(0,1,0));
		ObjectRenderer.Report report=render(scene(IDENTITY,plate,behind),options("world","north,south",512,true),region()).report();
		Map<String,Integer> north=visible(report,"world-py"),south=visible(report,"world-my");
		assertFalse(north.keySet().stream().anyMatch(k->k.startsWith("2:")),"Hidden behind the plate as seen from the north: "+north);
		double ppm=view(report,"world-my").pixelsPerMetre();
		int far=south.entrySet().stream().filter(e->e.getKey().startsWith("2:")).mapToInt(Map.Entry::getValue).sum();
		assertEquals(0.25*ppm*ppm,far,0.04*0.25*ppm*ppm,"Visible from the south");
		assertEquals((1.0-0.25)*ppm*ppm,south.get("1:"+MY),0.04*ppm*ppm,"The plate loses exactly the area the nearer prim covers");
		assertEquals(1.0*ppm*ppm,north.get("1:"+PY),0.04*ppm*ppm);
	}
	@Test void backFacesAreTintedOnlyWhenNothingHidesThemAndCulledOtherwise() {
		MockAssets assets=region();
		List<Sub> quad=new ArrayList<>(); quad.add(box().get(PY)); assets.meshes.put(PLANE_MESH,asset(quad));
		ObjectRenderer.Scene scene=scene(IDENTITY,prim(1,ROOT,new double[3],IDENTITY,new double[]{1,1,1},PLANE_MESH,fullbright(.2,.4,1)));
		int[] front=pixel(render(scene,options("world","north",512,true),assets).views().get(0).image(),256,256);
		assertTrue(front[2]>200&&front[0]<80,"front face keeps its (fullbright) colour: "+Arrays.toString(front));
		int[] back=pixel(render(scene,options("world","south",512,true),assets).views().get(0).image(),256,256);
		assertTrue(back[0]>front[0]+50&&back[1]<front[1]-30&&back[2]<front[2],"back face is shifted toward magenta: front "+Arrays.toString(front)+" back "+Arrays.toString(back));
		ObjectRenderer.Options culled=new ObjectRenderer.Options("world","south",512,"high_lod",true,false,1_048_576);
		int[] none=pixel(render(scene,culled,assets).views().get(0).image(),256,256);
		assertArrayEquals(new int[]{44,50,60},none,"culled like the viewer: background shows through");
	}
	@Test void textureIsDecodedFromJpeg2000AndMappedUprightAcrossTheFace() {
		J2kFixtures.Case texture=J2kFixtures.CASES.get(0);
		MockAssets assets=region(); assets.textures.put(TEXTURE,Base64.getDecoder().decode(texture.codestream()));
		ObjectRenderer.PrimSpec prim=prim(1,ROOT,new double[3],IDENTITY,new double[]{.8,.2,.6},BOX_MESH,
			te(6,face(PY,1,1,1,TEXTURE,true),face(MY,1,1,1,NIL,true)));
		ObjectRenderer.Result result=render(scene(IDENTITY,prim),options("world","north",512,true),assets);
		assertEquals("complete",result.report().status()); assertEquals(1,result.report().texturesRequested()); assertEquals(1,result.report().texturesDecoded());
		assertEquals("decoded",result.report().prims().get(0).faces().get(PY).textureState());
		BufferedImage tile=result.views().get(0).image();
		double ppm=result.report().views().get(0).pixelsPerMetre(); double width=.8*ppm,height=.6*ppm;
		for (int[] spot: new int[][]{{3,18},{24,21},{20,6},{3,3}}) {
			double u=(spot[0]+.5)/32,v=1-(spot[1]+.5)/24;
			int x=(int)Math.round(256-width/2+u*width),y=(int)Math.round(256-height/2+(1-v)*height);
			int[] expected=J2cDecoderTest.pattern(32,24,spot[0],spot[1]);
			int[] actual=pixel(tile,x,y);
			for (int k=0;k<3;k++) { assertEquals(expected[k],actual[k],8,"texel "+Arrays.toString(spot)+" channel "+k+" at "+x+","+y); }
		}
		int[] plain=pixel(render(scene(IDENTITY,prim),options("world","north",512,false),assets).views().get(0).image(),256,256);
		assertArrayEquals(new int[]{255,255,255},plain,"textures=false leaves the base colour");
	}
	@Test void mirroredViewsShowTheTextureMirroredNotRepainted() {
		MockAssets assets=region(); assets.textures.put(TEXTURE,Base64.getDecoder().decode(J2kFixtures.CASES.get(0).codestream()));
		ObjectRenderer.PrimSpec prim=prim(1,ROOT,new double[3],IDENTITY,new double[]{.8,.2,.6},BOX_MESH,te(6,face(PY,1,1,1,TEXTURE,true),face(MY,1,1,1,NIL,true)));
		BufferedImage tile=render(scene(IDENTITY,prim),options("world","south",512,true),assets).views().get(0).image();
		int[] centre=pixel(tile,256,256);
		assertArrayEquals(new int[]{255,255,255},centre,"From the south only the untextured -Y face shows; the +Y texture is on the far side");
	}

	@Test void labelsNameTheViewTheCameraAndTheRootInEveryTile() {
		ObjectRenderer.Result result=render(plate(0,0,57),options("world",null,512,true),region());
		for (int i=0;i<result.views().size();i++) {
			ObjectRenderer.ViewImage view=result.views().get(i); BufferedImage tile=view.image();
			assertEquals(512,tile.getWidth()); assertEquals(Annotator.HEADER+512+Annotator.FOOTER,tile.getHeight());
			BufferedImage expected=new BufferedImage(512,Annotator.HEADER,BufferedImage.TYPE_INT_RGB);
			java.awt.Graphics2D g=expected.createGraphics(); g.setColor(new java.awt.Color(0xff141820)); g.fillRect(0,0,512,Annotator.HEADER); g.dispose();
			BitmapFont.draw(expected,6,5,"VIEW "+(i+1)+"/6: "+view.title(),2,0xffffffff);
			for (int y=5;y<19;y++) { for (int x=0;x<512;x++) { assertEquals(expected.getRGB(x,y),tile.getRGB(x,y),"title row at "+x+","+y+" of "+view.id()); } }
			boolean otherInk=false;
			for (int y=24;y<Annotator.HEADER;y++) { for (int x=0;x<512&&!otherInk;x++) { otherInk=(tile.getRGB(x,y)&0xffffff)!=0x141820; } }
			assertTrue(otherInk,"camera/axes/Euler lines are drawn under the title");
		}
		assertTrue(result.views().get(0).title().contains("NORTH")&&result.views().get(1).title().contains("SOUTH")
			&&result.views().get(4).title().contains("TOP")&&result.views().get(5).title().contains("BOTTOM"));
		assertNotNull(result.sheet()); assertTrue(result.sheet().getWidth()>=3*512);
		int[] banner=new int[]{result.views().get(0).image().getRGB(2,Annotator.HEADER+512+2)>>16&255};
		assertEquals(30,banner[0],"complete render: green status bar");
	}
	@Test void rendersAreDeterministic() {
		ObjectRenderer.Scene scene=plate(20,10,57);
		ObjectRenderer.Result a=render(scene,options("world",null,256,true),region()),b=render(scene,options("world",null,256,true),region());
		for (int i=0;i<6;i++) { assertTrue(sameImage(a.views().get(i).image(),b.views().get(i).image())); }
		assertTrue(sameImage(a.sheet(),b.sheet()));
	}
	static boolean sameImage(BufferedImage a,BufferedImage b) {
		if (a.getWidth()!=b.getWidth()||a.getHeight()!=b.getHeight()) { return false; }
		for (int y=0;y<a.getHeight();y++) { for (int x=0;x<a.getWidth();x++) { if (a.getRGB(x,y)!=b.getRGB(x,y)) { return false; } } }
		return true;
	}

	// ---------- incomplete, unavailable and unsupported inputs are explicit ----------
	static ObjectRenderer.Scene pair(String childMesh) {
		return scene(IDENTITY,prim(1,ROOT,new double[3],IDENTITY,new double[]{.5,.5,.5},BOX_MESH,palette(6)),
			prim(2,CHILD,new double[]{1,0,0},IDENTITY,new double[]{.3,.3,.3},childMesh,palette(6)));
	}
	static Optional<ObjectRenderer.Gap> gap(ObjectRenderer.Report report,String code) { return report.gaps().stream().filter(g->g.code().equals(code)).findFirst(); }
	static void assertPartialBanner(ObjectRenderer.Result result) {
		assertEquals("partial",result.report().status());
		for (ObjectRenderer.ViewImage view: result.views()) {
			int rgb=view.image().getRGB(2,Annotator.HEADER+512+2)&0xffffff;
			assertEquals(0xbe780a,rgb,"amber status bar, never the green 'complete' bar");
		}
	}
	@Test void aMissingMeshLeavesAGapAndAPartialStatusNeverAProxyShape() {
		ObjectRenderer.Result result=render(pair("b0000000-0000-4000-8000-00000000dead"),options("world",null,512,true),region());
		assertPartialBanner(result);
		assertEquals("mesh-not-found",gap(result.report(),"mesh-not-found").orElseThrow().code());
		assertTrue(gap(result.report(),"mesh-not-found").orElseThrow().scope().contains(CHILD));
		assertEquals(1,result.report().primsRendered()); assertEquals(2,result.report().primCount());
		assertTrue(result.report().orientationEvidence().contains("only 1 of 2 prims"));
		for (ObjectRenderer.ViewReport view: result.report().views()) {
			assertTrue(view.visible().stream().allMatch(v->v.link()==1),"nothing is drawn for the missing child");
		}
		assertEquals(12,result.report().triangles(),"only the root's 12 triangles");
	}
	@Test void whenNothingCanBeDecodedNoImageIsProducedAtAll() {
		ObjectRenderer.Scene scene=scene(IDENTITY,prim(1,ROOT,new double[3],IDENTITY,new double[]{1,1,1},"b0000000-0000-4000-8000-00000000dead",palette(6)));
		ObjectRenderer.Result result=render(scene,options("world",null,512,true),region());
		assertEquals("failed",result.report().status()); assertTrue(result.views().isEmpty()); assertNull(result.sheet());
		assertTrue(result.report().views().isEmpty()); assertFalse(result.report().gaps().isEmpty());
	}
	@Test void parametricSculptedAndAnimatedPrimsAreUnsupportedGapsNotGuessedGeometry() {
		ObjectRenderer.PrimSpec root=prim(1,ROOT,new double[3],IDENTITY,new double[]{.5,.5,.5},BOX_MESH,palette(6));
		ObjectRenderer.PrimSpec parametric=prim(2,CHILD,new double[]{1,0,0},IDENTITY,new double[]{.3,.3,.3},null,palette(6));
		ObjectRenderer.PrimSpec sculpt=new ObjectRenderer.PrimSpec(3,THIRD,"sculpt",vec(0,1,0),IDENTITY,vec(.3,.3,.3),null,1,false,false,palette(1));
		ObjectRenderer.PrimSpec animated=new ObjectRenderer.PrimSpec(4,"a0000000-0000-4000-8000-000000000004","anim",vec(0,-1,0),IDENTITY,vec(.3,.3,.3),BOX_MESH,0,true,false,palette(6));
		ObjectRenderer.Result result=render(scene(IDENTITY,root,parametric,sculpt,animated),options("world","top",512,true),region());
		assertEquals("partial",result.report().status());
		assertTrue(gap(result.report(),"not-mesh").isPresent()); assertTrue(gap(result.report(),"animated-mesh").isPresent());
		assertTrue(result.report().gaps().stream().anyMatch(g->g.detail().startsWith("Sculpt")));
		assertTrue(result.report().gaps().stream().anyMatch(g->g.detail().startsWith("Parametric")));
		assertEquals(1,result.report().primsRendered()); assertEquals(12,result.report().triangles());
		assertTrue(visible(result.report(),"world-pz").keySet().stream().allMatch(k->k.startsWith("1:")));
	}
	@Test void regionRefusalsAndFailuresAreNamedAndLeakNothing() {
		MockAssets assets=region(); assets.meshes.put(CHILD,asset(box()));
		assets.refusals.put(CHILD,AssetSource.Status.DENIED);
		ObjectRenderer.Report denied=render(pair(CHILD),options("world","north",256,true),assets).report();
		assertTrue(gap(denied,"mesh-denied").isPresent());
		MockAssets exploding=region(); exploding.meshes.put(CHILD,asset(box())); exploding.exploding.add(CHILD);
		ObjectRenderer.Report failed=render(pair(CHILD),options("world","north",256,true),exploding).report();
		assertTrue(gap(failed,"mesh-unavailable").isPresent()); assertEquals("partial",failed.status());
		MockAssets rigged=region(); rigged.meshes.put(CHILD,asset(new LinkedHashMap<>(Map.of("high_lod",block(box(),-.5,.5))),Map.of("skin",Map.of("joint_names",List.of("mPelvis")))));
		assertTrue(gap(render(pair(CHILD),options("world","north",256,true),rigged).report(),"mesh-unsupported").isPresent());
		MockAssets broken=region(); broken.meshes.put(CHILD,"junk bytes".getBytes());
		assertTrue(gap(render(pair(CHILD),options("world","north",256,true),broken).report(),"mesh-malformed").isPresent());
		assertFalse(Layout.JSON.toJson(denied).contains(BOX_MESH),"mesh asset ids are not exposed in the report");
	}
	@Test void unavailableTexturesStayBaseColourAndAreCountedAsMissing() {
		MockAssets assets=region();
		ObjectRenderer.PrimSpec prim=prim(1,ROOT,new double[3],IDENTITY,new double[]{.8,.2,.6},BOX_MESH,te(6,face(PY,1,1,1,TEXTURE,true)));
		ObjectRenderer.Result missing=render(scene(IDENTITY,prim),options("world","north",512,true),assets);
		assertPartialBanner(missing);
		assertEquals("unavailable:not-found",missing.report().prims().get(0).faces().get(PY).textureState());
		assertTrue(gap(missing.report(),"texture-not-found").isPresent()); assertEquals(1,missing.report().texturesRequested()); assertEquals(0,missing.report().texturesDecoded());
		assertArrayEquals(new int[]{255,255,255},pixel(missing.views().get(0).image(),256,256),"base colour, no pretend texture");
		assets.textures.put(TEXTURE,"not a jpeg2000 stream".getBytes());
		assertTrue(gap(render(scene(IDENTITY,prim),options("world","north",256,true),assets).report(),"texture-malformed").isPresent());
		assets.textures.remove(TEXTURE); assets.refusals.put(TEXTURE,AssetSource.Status.DENIED);
		assertTrue(gap(render(scene(IDENTITY,prim),options("world","north",256,true),assets).report(),"texture-denied").isPresent());
	}
	@Test void aTruncatedTextureIsUsedAtReducedDetailAndSaidToBe() {
		J2kFixtures.Case texture=J2kFixtures.CASES.stream().filter(c->c.name().equals("IRR_64_LAYERS")).findFirst().orElseThrow();
		byte[] full=Base64.getDecoder().decode(texture.codestream());
		MockAssets assets=region(); assets.textures.put(TEXTURE,Arrays.copyOf(full,full.length/3));
		ObjectRenderer.PrimSpec prim=prim(1,ROOT,new double[3],IDENTITY,new double[]{.8,.2,.6},BOX_MESH,te(6,face(PY,1,1,1,TEXTURE,true)));
		ObjectRenderer.Result result=render(scene(IDENTITY,prim),options("world","north",256,true),assets);
		assertEquals("partial",result.report().status());
		assertEquals("decoded-partial",result.report().prims().get(0).faces().get(PY).textureState());
		assertTrue(gap(result.report(),"texture-partial").isPresent());
	}
	@Test void unreadableTextureEntriesAreFlaggedInsteadOfGuessingColours() {
		ObjectRenderer.PrimSpec prim=prim(1,ROOT,new double[3],IDENTITY,new double[]{.8,.2,.6},BOX_MESH,"");
		ObjectRenderer.Result result=render(scene(IDENTITY,prim),options("world","north",256,true),region());
		assertEquals("partial",result.report().status()); assertTrue(gap(result.report(),"texture-entry-unreadable").isPresent());
	}
	@Test void unresolvedLinksetMembersMakeTheRenderPartial() {
		ObjectRenderer.Scene base=scene(IDENTITY,prim(1,ROOT,new double[3],IDENTITY,new double[]{1,1,1},BOX_MESH,palette(6)));
		ObjectRenderer.Scene scene=new ObjectRenderer.Scene(base.root(),base.name(),base.rootPosition(),base.rootRotation(),base.prims(),
			List.of(new ObjectRenderer.Gap("part 2 ("+CHILD+")","prim-not-refreshed","not freshly received")));
		ObjectRenderer.Result result=render(scene,options("world","north",512,true),region());
		assertPartialBanner(result); assertEquals(2,result.report().primCount()); assertEquals(1,result.report().primsRendered());
		assertTrue(gap(result.report(),"prim-not-refreshed").isPresent());
	}
	@Test void alodFallbackIsNotedButTheRenderStillCompletes() {
		MockAssets assets=region(); assets.meshes.put(BOX_MESH,asset(new LinkedHashMap<>(Map.of("low_lod",block(box(),-.5,.5))),Map.of()));
		ObjectRenderer.Result result=render(plate(0,0,0),options("world","north",256,true),assets);
		assertEquals("complete",result.report().status()); assertEquals("low_lod",result.report().prims().get(0).lod());
		assertTrue(gap(result.report(),"mesh-note").orElseThrow().detail().contains("low_lod"));
	}
	@Test void optionsAreValidatedBeforeAnyAssetIsRequested() {
		assertThrows(IllegalArgumentException.class,()->options("world",null,100,true));
		assertThrows(IllegalArgumentException.class,()->options("sideways",null,512,true));
		assertThrows(IllegalArgumentException.class,()->options("both","north",512,true));
		assertThrows(IllegalArgumentException.class,()->new ObjectRenderer.Options("world",null,512,"ultra_lod",true,true,1_048_576));
		MockAssets assets=region();
		assertThrows(IllegalArgumentException.class,()->render(plate(0,0,0),options("world","sideways",512,true),assets));
		assertTrue(assets.requests.isEmpty(),"A bad view list is rejected before touching the region: "+assets.requests);
		assertEquals("high_lod",ObjectRenderer.Options.lod(null)); assertEquals("low_lod",ObjectRenderer.Options.lod("Low"));
	}
	@Test void sharedMeshAndTextureAssetsAreFetchedOncePerRender() {
		MockAssets assets=region();
		ObjectRenderer.Scene scene=scene(IDENTITY,prim(1,ROOT,new double[3],IDENTITY,new double[]{.5,.5,.5},BOX_MESH,palette(6)),
			prim(2,CHILD,new double[]{1,0,0},IDENTITY,new double[]{.3,.3,.3},BOX_MESH,palette(6)),prim(3,THIRD,new double[]{0,1,0},IDENTITY,new double[]{.3,.3,.3},BOX_MESH,palette(6)));
		render(scene,options("world",null,256,true),assets);
		assertEquals(1,assets.requests.stream().filter(r->r.startsWith("MESH")&&r.contains(" 0+4096")).count(),assets.requests.toString());
	}
}
