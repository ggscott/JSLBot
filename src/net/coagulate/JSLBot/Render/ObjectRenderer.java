package net.coagulate.JSLBot.Render;

import net.coagulate.JSLBot.Prims.Layout;
import net.coagulate.JSLBot.Prims.PrimTracking;
import net.coagulate.JSLBot.Prims.TextureEntry;

import java.awt.image.BufferedImage;
import java.util.*;

/**
 * Renders one fixed linkset from several virtual cameras. The model never moves; only orthographic cameras are placed on
 * the world axes (+X east, +Y north, +Z up) and/or the root prim's own axes. Geometry comes from decoded mesh assets
 * only: anything that cannot be decoded is listed as a gap, never replaced by a proxy shape.
 */
public final class ObjectRenderer {
	private ObjectRenderer() {}
	public static final String BLANK_TEXTURE="5748decc-f629-461c-9a36-a35a221fe21f";
	private static final int BACKGROUND=0xff2c323c;

	/**
	 * One prim. Child position/rotation are relative to the root prim's frame; for the root (uuid equals the scene root) they are ignored.
	 * {@code renderMaterial} marks a prim carrying glTF/PBR render materials, which are not drawn.
	 */
	public record PrimSpec(int link,String uuid,String name,Layout.Vec position,Layout.Rotation rotation,Layout.Vec scale,
	                       String meshAsset,int sculptType,boolean animatedMesh,boolean flexible,String textureEntry,boolean renderMaterial) {
		public PrimSpec(int link,String uuid,String name,Layout.Vec position,Layout.Rotation rotation,Layout.Vec scale,
		                String meshAsset,int sculptType,boolean animatedMesh,boolean flexible,String textureEntry) {
			this(link,uuid,name,position,rotation,scale,meshAsset,sculptType,animatedMesh,flexible,textureEntry,false);
		}
	}
	/**
	 * @param unresolved linkset members the caller could not describe (state not received, not a prim, ...); they are
	 *                   reported as gaps and force a partial status
	 */
	public record Scene(String root,String name,Layout.Vec rootPosition,Layout.Rotation rootRotation,List<PrimSpec> prims,List<Gap> unresolved) {
		public Scene { prims=List.copyOf(prims); unresolved=List.copyOf(unresolved); }
		public Scene(String root,String name,Layout.Vec rootPosition,Layout.Rotation rootRotation,List<PrimSpec> prims) {
			this(root,name,rootPosition,rootRotation,prims,List.of());
		}
		public int primCount() { return prims.size()+unresolved.size(); }
	}
	public record Options(String frame,String views,int size,String lod,boolean textures,boolean tintBackfaces,int textureBytes) {
		public Options {
			if (!Set.of("world","root","both").contains(frame)) { throw new IllegalArgumentException("frame must be world, root or both"); }
			if (size<256||size>1024) { throw new IllegalArgumentException("size must be 256..1024 pixels"); }
			if (frame.equals("both")&&views!=null&&!views.isBlank()) { throw new IllegalArgumentException("views cannot be combined with frame=both; choose world or root"); }
			if (!LlMesh.LODS.contains(lod)) { throw new IllegalArgumentException("lod must be high, medium, low or lowest"); }
			if (textureBytes<4096||textureBytes>8_000_000) { throw new IllegalArgumentException("textureBytes must be 4096..8000000"); }
		}
		public static Options defaults() { return new Options("world",null,512,"high_lod",true,true,1_048_576); }
		public static String lod(String name) {
			if (name==null||name.isBlank()) { return "high_lod"; }
			String lower=name.toLowerCase(Locale.ROOT); return lower.endsWith("_lod")?lower:lower+"_lod";
		}
	}
	public record Gap(String scope,String code,String detail) {}
	public record FaceReport(int face,String texture,String textureState) {}
	public record PrimReport(int link,String uuid,String name,boolean rendered,String lod,int triangles,String code,String detail,
	                         List<FaceReport> faces) {}
	public record Visible(int link,int face,int pixels) {}
	public record ViewReport(String id,String title,String frame,String file,double[] towardWorld,double[] rightWorld,
	                         double[] upWorld,double[] towardRoot,double[] rightRoot,double[] upRoot,
	                         double pixelsPerMetre,List<Visible> visible) {}
	public record Report(String tool,String status,String orientationEvidence,String root,String name,
	                     double[] rootRotation,double[] rootEulerDegrees,Map<String,double[]> rootAxesInWorld,String worldAxes,
	                     int primCount,int primsRendered,int triangles,int texturesRequested,int texturesDecoded,
	                     Map<String,String> projection,List<PrimReport> prims,List<ViewReport> views,List<Gap> gaps,
	                     Map<String,String> policy) {}
	public record ViewImage(String id,String title,BufferedImage image) {}
	public record Result(Report report,List<ViewImage> views,BufferedImage sheet) {}

	public static Result render(Scene scene,Options options,AssetSource assets) {
		Objects.requireNonNull(scene); Objects.requireNonNull(options); Objects.requireNonNull(assets);
		List<String> viewFrames=options.frame().equals("both")?List.of("world","root"):List.of(options.frame());
		List<Views.View> views=new ArrayList<>();
		for (String frame: viewFrames) {
			views.addAll(Views.parse(frame,options.views()!=null&&viewFrames.size()==1?options.views():null));
		}
		List<Gap> gaps=new ArrayList<>(scene.unresolved()); List<PrimReport> primReports=new ArrayList<>(); List<Part> parts=new ArrayList<>();
		Map<String,LlMesh.Result> meshes=new HashMap<>();
		Map<String,TextureLoader.Loaded> textures=new LinkedHashMap<>();
		Layout.Rotation rootRotation=scene.rootRotation();
		int triangles=0,rendered=0;
		for (PrimSpec prim: scene.prims()) {
			String scope="part "+prim.link()+" ("+prim.uuid()+")";
			String missing=prim.meshAsset()==null?(prim.sculptType()>0?
				"Sculpt prim: sculpt-map geometry is not implemented":
				"Parametric (non-mesh) prim: path/profile geometry is not implemented"):
				prim.animatedMesh()?"Animated mesh: rigged geometry is not implemented":null;
			if (missing!=null) {
				String code=prim.meshAsset()==null?"not-mesh":"animated-mesh";
				gaps.add(new Gap(scope,code,missing)); primReports.add(new PrimReport(prim.link(),prim.uuid(),prim.name(),false,null,0,code,missing,List.of()));
				continue;
			}
			LlMesh.Result loaded=meshes.computeIfAbsent(prim.meshAsset()+"|"+options.lod(),k->loadMesh(assets,prim.meshAsset(),options.lod()));
			if (loaded.status()!=LlMesh.Status.OK) {
				String code="mesh-"+loaded.status().name().toLowerCase(Locale.ROOT).replace('_','-');
				gaps.add(new Gap(scope,code,loaded.detail()));
				primReports.add(new PrimReport(prim.link(),prim.uuid(),prim.name(),false,null,0,code,loaded.detail(),List.of()));
				continue;
			}
			LlMesh.Mesh mesh=loaded.mesh();
			for (String note: loaded.notes()) { gaps.add(new Gap(scope,"mesh-note",note)); }
			if (mesh.faces().isEmpty()) {
				String detail="Mesh "+mesh.lod()+" has no face with geometry";
				gaps.add(new Gap(scope,"mesh-empty",detail));
				primReports.add(new PrimReport(prim.link(),prim.uuid(),prim.name(),false,mesh.lod(),0,"mesh-empty",detail,List.of()));
				continue;
			}
			if (prim.flexible()) { gaps.add(new Gap(scope,"flexible","Flexible-path setting present; rendered unflexed (static)")); }
			if (prim.renderMaterial()) {
				gaps.add(new Gap(scope,"pbr-material-not-rendered","glTF/PBR render materials are present but not drawn; only the TextureEntry colour and texture are, so surface colours can differ from a PBR viewer"));
			}
			List<Layout.Face> entry=textureEntry(prim,mesh,gaps,scope);
			List<FaceReport> faceReports=new ArrayList<>();
			boolean isRoot=prim.uuid().equalsIgnoreCase(scene.root());
			Layout.Rotation world=isRoot?rootRotation:PrimTracking.worldRotation(rootRotation,prim.rotation());
			double[][] matrix=matrix(world);
			Layout.Vec offset=isRoot?new Layout.Vec(0,0,0):PrimTracking.rotate(rootRotation,prim.position());
			Layout.Vec s=prim.scale(); int primTriangles=0;
			for (LlMesh.Face face: mesh.faces()) {
				Layout.Face te=face.index()<entry.size()?entry.get(face.index()):null;
				String state="no-texture-entry"; Texture texture=null;
				double r=1,g=1,b=1,a=1; boolean full=false;
				if (te!=null) {
					r=te.colour().x(); g=te.colour().y(); b=te.colour().z(); a=te.alpha(); full=te.fullbright();
					state=BLANK_TEXTURE.equalsIgnoreCase(te.texture())||isNil(te.texture())?"blank-default":"not-requested";
					if (!options.textures()&&state.equals("not-requested")) { state="skipped-by-option"; }
					if (state.equals("not-requested")) {
						TextureLoader.Loaded tex=textures.computeIfAbsent(te.texture().toLowerCase(Locale.ROOT),
							k->TextureLoader.load(assets,k,options.textureBytes()));
						if (tex.texture()!=null) {
							state=tex.texture().partial()?"decoded-partial":"decoded";
							if (face.uvs()==null) { state="decoded-but-mesh-has-no-uvs"; }
							else { texture=tex.texture(); }
						} else { state="unavailable:"+tex.code(); }
					}
				}
				faceReports.add(new FaceReport(face.index(),te==null?null:te.texture(),state));
				float[] positions=new float[face.positions().length],normals=new float[face.normals().length];
				for (int v=0;v<face.vertices();v++) {
					double px=face.positions()[v*3]*s.x(),py=face.positions()[v*3+1]*s.y(),pz=face.positions()[v*3+2]*s.z();
					positions[v*3]=(float)(matrix[0][0]*px+matrix[0][1]*py+matrix[0][2]*pz+offset.x());
					positions[v*3+1]=(float)(matrix[1][0]*px+matrix[1][1]*py+matrix[1][2]*pz+offset.y());
					positions[v*3+2]=(float)(matrix[2][0]*px+matrix[2][1]*py+matrix[2][2]*pz+offset.z());
					double nx=face.normals()[v*3]/s.x(),ny=face.normals()[v*3+1]/s.y(),nz=face.normals()[v*3+2]/s.z();
					double wx=matrix[0][0]*nx+matrix[0][1]*ny+matrix[0][2]*nz,wy=matrix[1][0]*nx+matrix[1][1]*ny+matrix[1][2]*nz,
						wz=matrix[2][0]*nx+matrix[2][1]*ny+matrix[2][2]*nz;
					double length=Math.sqrt(wx*wx+wy*wy+wz*wz); if (length<1e-12) { length=1; }
					normals[v*3]=(float)(wx/length); normals[v*3+1]=(float)(wy/length); normals[v*3+2]=(float)(wz/length);
				}
				float[] uvs=face.uvs()==null||te==null?face.uvs():transformUv(face.uvs(),te);
				parts.add(new Part(prim.link(),face.index(),positions,normals,uvs,face.indices(),new Material(r,g,b,a,full,texture)));
				primTriangles+=face.triangles();
			}
			triangles+=primTriangles; rendered++;
			primReports.add(new PrimReport(prim.link(),prim.uuid(),prim.name(),true,mesh.lod(),primTriangles,"ok","",faceReports));
		}
		int requested=textures.size(),decoded=(int)textures.values().stream().filter(t->t.texture()!=null).count();
		int reduced=0;
		for (var entry: textures.entrySet()) {
			if (entry.getValue().texture()==null) { gaps.add(new Gap("texture "+entry.getKey(),"texture-"+entry.getValue().code(),entry.getValue().detail())); }
			else if (entry.getValue().texture().partial()) {
				reduced++;
				gaps.add(new Gap("texture "+entry.getKey(),"texture-partial","The texture codestream was incomplete (at most "+options.textureBytes()+" bytes requested); detail is reduced"));
			}
		}
		boolean allPrims=rendered==scene.primCount(),allTextures=decoded==requested&&reduced==0;
		boolean unknownColours=gaps.stream().anyMatch(g->g.code().equals("texture-entry-unreadable"));
		boolean pbr=gaps.stream().anyMatch(g->g.code().equals("pbr-material-not-rendered"));
		String status=parts.isEmpty()?"failed":allPrims&&allTextures&&!unknownColours&&!pbr?"complete":"partial";
		String evidence=parts.isEmpty()?"none: no mesh geometry could be decoded":
			(allPrims?"mesh geometry for all "+rendered+" prims":"mesh geometry for only "+rendered+" of "+scene.primCount()+" prims")+
			(options.textures()?(requested==0?"; no textures needed (base colour/shading only)":
				"; textures decoded "+decoded+"/"+requested+(allTextures?"":" (others shown as base colour only or at reduced detail)")):
				"; textures skipped by option (base colour/shading only)")+(unknownColours?"; face colours unknown for some prims (drawn grey)":"")+
			(pbr?"; glTF/PBR render materials not drawn (TextureEntry colour/texture only)":"");
		String banner=banner(status,rendered,scene.primCount(),requested,decoded,reduced,unknownColours,pbr);
		double[][] rootMatrix=matrix(rootRotation);
		Map<String,double[]> rootAxes=new LinkedHashMap<>();
		rootAxes.put("+X",column(rootMatrix,0)); rootAxes.put("+Y",column(rootMatrix,1)); rootAxes.put("+Z",column(rootMatrix,2));
		double[] euler=eulerDegrees(rootRotation);
		Map<String,String> projection=new LinkedHashMap<>();
		projection.put("camera","orthographic; the model is fixed and only cameras move");
		projection.put("worldAxes","+X east, +Y north, +Z up (Second Life region axes)");
		projection.put("culling","back-facing triangles are "+(options.tintBackfaces()?"drawn tinted magenta (the viewer would cull them)":"culled as in the viewer"));
		projection.put("lighting","fixed headlight-style directional light; fullbright faces unlit; alpha below 0.5 not drawn");
		projection.put("uvTransform","TextureEntry repeat/offset/rotation applied about (0.5,0.5); texture alpha honoured as a cut-out only");
		Map<String,String> policy=new LinkedHashMap<>();
		policy.put("access","Read-only. Only mesh/texture bytes the logged-in session's own region capabilities return are used; denials are reported, never bypassed.");
		policy.put("assets","Decoded in memory only. No mesh, texture, geometry export or cache is written; output is limited to these preview PNGs and this report.");
		policy.put("network","No external services; only the region capabilities already used by the viewer.");
		policy.put("linksetMembership","The prims supplied by the caller. A child the bot never received an update for cannot be detected from the root alone.");
		if (parts.isEmpty()) {
			return new Result(new Report("JSLBot object renderer 1",status,evidence,scene.root(),scene.name(),
				quat(rootRotation),euler,rootAxes,"+X east, +Y north, +Z up",scene.primCount(),rendered,0,requested,decoded,projection,
				List.copyOf(primReports),List.of(),List.copyOf(gaps),policy),List.of(),null);
		}
		return finish(scene,options,parts,views,rootMatrix,rootAxes,euler,gaps,primReports,rendered,triangles,requested,decoded,status,
			evidence,banner,projection,policy);
	}

	private static Result finish(Scene scene,Options options,List<Part> parts,List<Views.View> views,double[][] rootMatrix,
	                             Map<String,double[]> rootAxes,double[] euler,List<Gap> gaps,List<PrimReport> primReports,
	                             int rendered,int triangles,int requested,int decoded,String status,String evidence,String banner,
	                             Map<String,String> projection,Map<String,String> policy) {
		List<double[][]> bases=new ArrayList<>();
		for (Views.View view: views) {
			double[] toward=view.frame().equals("world")?view.toward():multiply(rootMatrix,view.toward());
			double[] up=view.frame().equals("world")?view.up():multiply(rootMatrix,view.up());
			bases.add(Camera.basis(toward,up));
		}
		double[][] spans=new double[bases.size()][4];
		double fit=Double.MAX_VALUE; int margin=Math.max(16,options.size()/16);
		for (int i=0;i<bases.size();i++) {
			double minX=Double.MAX_VALUE,maxX=-Double.MAX_VALUE,minY=Double.MAX_VALUE,maxY=-Double.MAX_VALUE;
			double[] right=bases.get(i)[0],up=bases.get(i)[1];
			for (Part part: parts) {
				float[] p=part.positions();
				for (int v=0;v<p.length;v+=3) {
					double x=p[v]*right[0]+p[v+1]*right[1]+p[v+2]*right[2],y=p[v]*up[0]+p[v+1]*up[1]+p[v+2]*up[2];
					minX=Math.min(minX,x); maxX=Math.max(maxX,x); minY=Math.min(minY,y); maxY=Math.max(maxY,y);
				}
			}
			spans[i]=new double[]{(minX+maxX)/2,(minY+maxY)/2,maxX-minX,maxY-minY};
			fit=Math.min(fit,(options.size()-2.0*margin)/Math.max(1e-3,Math.max(maxX-minX,maxY-minY)));
		}
		List<ViewImage> images=new ArrayList<>(); List<ViewReport> viewReports=new ArrayList<>(); List<BufferedImage> tiles=new ArrayList<>();

		for (int i=0;i<views.size();i++) {
			Views.View view=views.get(i); double[][] basis=bases.get(i);
			Camera camera=new Camera(basis[0],basis[1],basis[2],spans[i][0],spans[i][1],fit,options.size(),options.size());
			Rasterizer raster=new Rasterizer(options.size(),options.size(),BACKGROUND);
			for (int p=0;p<parts.size();p++) { raster.draw(p+1,parts.get(p),camera,options.tintBackfaces()); }
			int[] samples=raster.visibleSamples(parts.size());
			Map<String,Integer> visibleByFace=new TreeMap<>();
			List<Visible> visible=new ArrayList<>();
			for (int p=0;p<parts.size();p++) {
				int pixels=samples[p+1]/(Rasterizer.SS*Rasterizer.SS);
				if (pixels>0) { visible.add(new Visible(parts.get(p).link(),parts.get(p).face(),pixels)); }
			}
			double[][] transposed=transpose(rootMatrix);
			BufferedImage tile=Annotator.tile(raster.image(),new Annotator.TileInfo(i+1,views.size(),view.title(),
				basis,rootMatrix,euler,scene,fit,banner,status,options.tintBackfaces(),view.frame(),spans[i]));
			tiles.add(tile); images.add(new ViewImage(view.id(),view.title(),tile));
			viewReports.add(new ViewReport(view.id(),view.title(),view.frame(),view.id()+".png",basis[2],basis[0],basis[1],
				multiply(transposed,basis[2]),multiply(transposed,basis[0]),multiply(transposed,basis[1]),fit,List.copyOf(visible)));
		}
		BufferedImage sheet=Annotator.sheet(tiles,scene,banner,status,evidence,options.tintBackfaces(),euler);
		Report report=new Report("JSLBot object renderer 1",status,evidence,scene.root(),scene.name(),quat(scene.rootRotation()),euler,
			rootAxes,"+X east, +Y north, +Z up",scene.primCount(),rendered,triangles,requested,decoded,projection,
			List.copyOf(primReports),List.copyOf(viewReports),List.copyOf(gaps),policy);
		return new Result(report,List.copyOf(images),sheet);
	}
	private static String banner(String status,int rendered,int prims,int requested,int decoded,int reduced,boolean unknownColours,boolean pbr) {
		if (status.equals("complete")) {
			return "COMPLETE: "+rendered+"/"+prims+" PRIMS"+(requested>0?", "+decoded+"/"+requested+" TEXTURES":"");
		}
		StringBuilder text=new StringBuilder("PARTIAL:");
		if (rendered<prims) { text.append(' ').append(prims-rendered).append('/').append(prims).append(" PRIMS NOT RENDERED"); }
		if (decoded<requested) { text.append(' ').append(requested-decoded).append(" TEXTURES MISSING (COLOUR ONLY)"); }
		if (reduced>0) { text.append(' ').append(reduced).append(" TEXTURES REDUCED DETAIL"); }
		if (unknownColours) { text.append(" FACE COLOURS UNKNOWN"); }
		if (pbr) { text.append(" PBR MATERIALS NOT DRAWN"); }
		return text.toString();
	}

	private static LlMesh.Result loadMesh(AssetSource assets,String uuid,String lod) {
		try { return LlMesh.load(assets,uuid,lod); }
		catch (RuntimeException e) { return new LlMesh.Result(LlMesh.Status.UNAVAILABLE,null,"Mesh decode failed: "+e.getClass().getSimpleName(),List.of()); }
	}
	private static boolean isNil(String uuid) { return uuid==null||uuid.equals("00000000-0000-0000-0000-000000000000"); }
	private static List<Layout.Face> textureEntry(PrimSpec prim,LlMesh.Mesh mesh,List<Gap> gaps,String scope) {
		int count=Math.max(1,Math.min(32,mesh.faces().stream().mapToInt(LlMesh.Face::index).max().orElse(0)+1));
		try {
			if (prim.textureEntry()==null||prim.textureEntry().isEmpty()) { throw new IllegalArgumentException("TextureEntry not received"); }
			return new TextureEntry(Base64.getDecoder().decode(prim.textureEntry())).faces(count);
		} catch (IllegalArgumentException e) {
			gaps.add(new Gap(scope,"texture-entry-unreadable","Face colours/textures unknown ("+e.getMessage()+"); faces drawn plain grey"));
			List<Layout.Face> fallback=new ArrayList<>();
			for (int i=0;i<count;i++) {
				fallback.add(new Layout.Face(i,BLANK_TEXTURE,new Layout.Vec(0.7,0.7,0.7),1.0,0.0,false,1.0,1.0,0.0,0.0,0.0));
			}
			return fallback;
		}
	}
	private static float[] transformUv(float[] uv,Layout.Face te) {
		float[] out=new float[uv.length]; double cos=Math.cos(te.rotation()),sin=Math.sin(te.rotation());
		for (int i=0;i<uv.length;i+=2) {
			double s=uv[i]-0.5,t=uv[i+1]-0.5;
			out[i]=(float)((s*cos+t*sin)*te.repeatU()+te.offsetU()+0.5);
			out[i+1]=(float)((-s*sin+t*cos)*te.repeatV()+te.offsetV()+0.5);
		}
		return out;
	}

	// ----- small linear algebra helpers (rotation matrices act on column vectors) -----
	static double[][] matrix(Layout.Rotation q) {
		double x=q.x(),y=q.y(),z=q.z(),w=q.w();
		return new double[][]{{1-2*(y*y+z*z),2*(x*y-z*w),2*(x*z+y*w)},{2*(x*y+z*w),1-2*(x*x+z*z),2*(y*z-x*w)},
			{2*(x*z-y*w),2*(y*z+x*w),1-2*(x*x+y*y)}};
	}
	static double[] column(double[][] m,int c) { return new double[]{m[0][c],m[1][c],m[2][c]}; }
	static double[] multiply(double[][] m,double[] v) {
		return new double[]{m[0][0]*v[0]+m[0][1]*v[1]+m[0][2]*v[2],m[1][0]*v[0]+m[1][1]*v[1]+m[1][2]*v[2],m[2][0]*v[0]+m[2][1]*v[1]+m[2][2]*v[2]};
	}
	static double[][] transpose(double[][] m) {
		return new double[][]{{m[0][0],m[1][0],m[2][0]},{m[0][1],m[1][1],m[2][1]},{m[0][2],m[1][2],m[2][2]}};
	}
	private static double[] quat(Layout.Rotation q) { return new double[]{q.x(),q.y(),q.z(),q.w()}; }
	/** The degrees shown by the Build floater and returned by llRot2Euler (X, Y, Z). */
	public static double[] eulerDegrees(Layout.Rotation q) {
		double[][] m=matrix(q); double pitch=-Math.asin(Math.max(-1,Math.min(1,m[2][0]))),cy=Math.cos(pitch),roll,yaw;
		if (Math.abs(cy)>0.005) { roll=Math.atan2(m[2][1],m[2][2]); yaw=Math.atan2(m[1][0],m[0][0]); }
		else { roll=0; yaw=Math.atan2(-m[0][1],m[1][1]); }
		return new double[]{Math.toDegrees(roll),Math.toDegrees(pitch),Math.toDegrees(yaw)};
	}
}
