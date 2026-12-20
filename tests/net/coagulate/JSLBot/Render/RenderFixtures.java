package net.coagulate.JSLBot.Render;

import net.coagulate.JSLBot.Prims.Layout;
import net.coagulate.JSLBot.Prims.TextureEntry;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.Deflater;

/** Original synthetic assets for the offline renderer tests: LLMesh writer, asymmetric solids, mock region and scene helpers. */
public final class RenderFixtures {
	private RenderFixtures() {}
	public static final String ROOT="a0000000-0000-4000-8000-000000000001";
	public static final String CHILD="a0000000-0000-4000-8000-000000000002";
	public static final String THIRD="a0000000-0000-4000-8000-000000000003";
	public static final String BOX_MESH="b0000000-0000-4000-8000-0000000000b1";
	public static final String POINTER_MESH="b0000000-0000-4000-8000-0000000000b2";
	public static final String TEXTURE="c0000000-0000-4000-8000-0000000000c1";

	// ---------- binary LLSD / LLMesh writer ----------
	public static void llsd(ByteArrayOutputStream out,Object value) {
		if (value==null) { out.write('!'); }
		else if (value instanceof Boolean b) { out.write(b?'1':'0'); }
		else if (value instanceof Integer || value instanceof Long) {
			out.write('i'); out.writeBytes(ByteBuffer.allocate(4).putInt(((Number)value).intValue()).array());
		} else if (value instanceof Double d) { out.write('r'); out.writeBytes(ByteBuffer.allocate(8).putDouble(d).array()); }
		else if (value instanceof byte[] raw) { out.write('b'); out.writeBytes(ByteBuffer.allocate(4).putInt(raw.length).array()); out.writeBytes(raw); }
		else if (value instanceof String s) {
			byte[] raw=s.getBytes(StandardCharsets.UTF_8); out.write('s'); out.writeBytes(ByteBuffer.allocate(4).putInt(raw.length).array()); out.writeBytes(raw);
		} else if (value instanceof List<?> list) {
			out.write('['); out.writeBytes(ByteBuffer.allocate(4).putInt(list.size()).array());
			for (Object item: list) { llsd(out,item); }
			out.write(']');
		} else if (value instanceof Map<?,?> map) {
			out.write('{'); out.writeBytes(ByteBuffer.allocate(4).putInt(map.size()).array());
			for (Map.Entry<?,?> entry: map.entrySet()) {
				byte[] key=entry.getKey().toString().getBytes(StandardCharsets.UTF_8);
				out.write('k'); out.writeBytes(ByteBuffer.allocate(4).putInt(key.length).array()); out.writeBytes(key);
				llsd(out,entry.getValue());
			}
			out.write('}');
		} else { throw new IllegalArgumentException("Cannot encode "+value.getClass()); }
	}
	public static byte[] llsd(Object value) { ByteArrayOutputStream out=new ByteArrayOutputStream(); llsd(out,value); return out.toByteArray(); }
	public static byte[] deflate(byte[] raw) {
		Deflater deflater=new Deflater(); deflater.setInput(raw); deflater.finish();
		ByteArrayOutputStream out=new ByteArrayOutputStream(); byte[] buffer=new byte[4096];
		while (!deflater.finished()) { out.write(buffer,0,deflater.deflate(buffer)); }
		deflater.end(); return out.toByteArray();
	}

	/** One submesh (one TextureEntry face). Coordinates are mesh-normalised, as the viewer's mesh upload produces. */
	public record Sub(float[] positions,float[] normals,float[] uvs,int[] indices) {}
	private static byte[] u16(float[] values,double min,double max,int stride) {
		ByteBuffer b=ByteBuffer.allocate(values.length*2).order(ByteOrder.LITTLE_ENDIAN);
		for (float v: values) { b.putShort((short)Math.round((v-min)/(max-min)*65535)); }
		return b.array();
	}
	public static byte[] block(List<Sub> subs,double min,double max) {
		List<Object> array=new ArrayList<>();
		for (Sub sub: subs) {
			Map<String,Object> map=new LinkedHashMap<>();
			if (sub==null) { map.put("NoGeometry",true); array.add(map); continue; }
			map.put("PositionDomain",Map.of("Min",List.of(min,min,min),"Max",List.of(max,max,max)));
			map.put("Position",u16(sub.positions(),min,max,3));
			if (sub.normals()!=null) { map.put("Normal",u16(sub.normals(),-1,1,3)); }
			if (sub.uvs()!=null) {
				map.put("TexCoord0Domain",Map.of("Min",List.of(0.0,0.0),"Max",List.of(1.0,1.0)));
				map.put("TexCoord0",u16(sub.uvs(),0,1,2));
			}
			ByteBuffer t=ByteBuffer.allocate(sub.indices().length*2).order(ByteOrder.LITTLE_ENDIAN);
			for (int index: sub.indices()) { t.putShort((short)index); }
			map.put("TriangleList",t.array());
			array.add(map);
		}
		return deflate(llsd(array));
	}
	/** A complete LLMesh asset: legacy LLSD header, then each LOD's compressed block in header order. */
	public static byte[] asset(Map<String,byte[]> blocks,Map<String,Object> extraHeader) {
		Map<String,Object> header=new LinkedHashMap<>(); header.put("version",1);
		int offset=0;
		for (Map.Entry<String,byte[]> entry: blocks.entrySet()) {
			header.put(entry.getKey(),Map.of("offset",offset,"size",entry.getValue().length)); offset+=entry.getValue().length;
		}
		header.putAll(extraHeader);
		ByteArrayOutputStream out=new ByteArrayOutputStream();
		out.writeBytes("<? LLSD/Binary ?>\n".getBytes(StandardCharsets.US_ASCII)); llsd(out,header);
		for (byte[] block: blocks.values()) { out.writeBytes(block); }
		return out.toByteArray();
	}
	public static byte[] asset(List<Sub> subs) { return asset(new LinkedHashMap<>(Map.of("high_lod",block(subs,-0.5,0.5))),Map.of()); }

	// ---------- solids ----------
	public static final int PX=0,MX=1,PY=2,MY=3,PZ=4,MZ=5;
	/** Unit cube; face index order +X,-X,+Y,-Y,+Z,-Z, each with flat normals and a 0..1 quad of UVs. */
	public static List<Sub> box() {
		float[][][] quads={
			{{.5f,-.5f,-.5f},{.5f,.5f,-.5f},{.5f,.5f,.5f},{.5f,-.5f,.5f}},
			{{-.5f,.5f,-.5f},{-.5f,-.5f,-.5f},{-.5f,-.5f,.5f},{-.5f,.5f,.5f}},
			{{.5f,.5f,-.5f},{-.5f,.5f,-.5f},{-.5f,.5f,.5f},{.5f,.5f,.5f}},
			{{-.5f,-.5f,-.5f},{.5f,-.5f,-.5f},{.5f,-.5f,.5f},{-.5f,-.5f,.5f}},
			{{-.5f,-.5f,.5f},{.5f,-.5f,.5f},{.5f,.5f,.5f},{-.5f,.5f,.5f}},
			{{-.5f,.5f,-.5f},{.5f,.5f,-.5f},{.5f,-.5f,-.5f},{-.5f,-.5f,-.5f}}};
		float[][] normals={{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
		List<Sub> subs=new ArrayList<>();
		for (int face=0;face<6;face++) {
			float[] p=new float[12],n=new float[12];
			for (int v=0;v<4;v++) { for (int a=0;a<3;a++) { p[v*3+a]=quads[face][v][a]; n[v*3+a]=normals[face][a]; } }
			subs.add(new Sub(p,n,new float[]{0,0,1,0,1,1,0,1},new int[]{0,1,2,0,2,3}));
		}
		return subs;
	}
	/** Asymmetric: a square pyramid with its apex on +Y; face 0 is the four sides, face 1 the base (facing -Y). */
	public static List<Sub> pointer() {
		float[][] base={{-.5f,-.5f,-.5f},{.5f,-.5f,-.5f},{.5f,-.5f,.5f},{-.5f,-.5f,.5f}};
		float[] apex={0,.5f,0};
		List<float[][]> sides=new ArrayList<>();
		for (int i=0;i<4;i++) { sides.add(new float[][]{base[i],base[(i+1)%4],apex}); }
		return List.of(solid(sides,new float[]{0,-.1f,0}),solid(List.of(new float[][]{base[0],base[1],base[2]},new float[][]{base[0],base[2],base[3]}),new float[]{0,-.1f,0}));
	}
	/** Flat-shaded triangles wound counter-clockwise as seen from outside the convex solid containing {@code interior}. */
	public static Sub solid(List<float[][]> triangles,float[] interior) {
		float[] p=new float[triangles.size()*9],n=new float[triangles.size()*9]; int[] idx=new int[triangles.size()*3]; int v=0;
		for (float[][] t: triangles) {
			double[] a=sub(t[1],t[0]),b=sub(t[2],t[0]);
			double[] normal={a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]};
			double[] centre={(t[0][0]+t[1][0]+t[2][0])/3-interior[0],(t[0][1]+t[1][1]+t[2][1])/3-interior[1],(t[0][2]+t[1][2]+t[2][2])/3-interior[2]};
			boolean flip=normal[0]*centre[0]+normal[1]*centre[1]+normal[2]*centre[2]<0;
			double length=Math.sqrt(normal[0]*normal[0]+normal[1]*normal[1]+normal[2]*normal[2]); double s=(flip?-1:1)/length;
			float[][] ordered=flip?new float[][]{t[0],t[2],t[1]}:t;
			for (int k=0;k<3;k++) { for (int axis=0;axis<3;axis++) { p[(v+k)*3+axis]=ordered[k][axis]; n[(v+k)*3+axis]=(float)(normal[axis]*s); } idx[v+k]=v+k; }
			v+=3;
		}
		return new Sub(p,n,null,idx);
	}
	private static double[] sub(float[] a,float[] b) { return new double[]{a[0]-b[0],a[1]-b[1],a[2]-b[2]}; }

	// ---------- TextureEntry ----------
	public static Layout.Face face(int index,double r,double g,double b,String texture,boolean fullbright) {
		return new Layout.Face(index,texture,new Layout.Vec(r,g,b),1.0,0.0,fullbright,1.0,1.0,0.0,0.0,0.0);
	}
	public static String te(int faces,Layout.Face... edits) {
		TextureEntry entry=new TextureEntry(new byte[47]);
		for (Layout.Face edit: edits) { entry.patch(edit,faces); }
		return Base64.getEncoder().encodeToString(entry.bytes());
	}
	/** Opaque, distinctly coloured faces (index→colour), lit normally. */
	public static String palette(int faces) {
		double[][] colours={{.9,.1,.1},{.1,.8,.1},{.15,.25,.95},{.95,.85,.1},{.1,.85,.85},{.9,.5,.1}};
		Layout.Face[] edits=new Layout.Face[faces];
		for (int i=0;i<faces;i++) { edits[i]=face(i,colours[i%6][0],colours[i%6][1],colours[i%6][2],"00000000-0000-0000-0000-000000000000",false); }
		return te(faces,edits);
	}

	// ---------- rotations (independent of the production code under test) ----------
	public static double[] qmul(double[] a,double[] b) {
		return new double[]{a[3]*b[0]+a[0]*b[3]+a[1]*b[2]-a[2]*b[1],a[3]*b[1]-a[0]*b[2]+a[1]*b[3]+a[2]*b[0],
			a[3]*b[2]+a[0]*b[1]-a[1]*b[0]+a[2]*b[3],a[3]*b[3]-a[0]*b[0]-a[1]*b[1]-a[2]*b[2]};
	}
	/** llEuler2Rot: roll about X, then pitch about Y, then yaw about Z, all in the fixed (parent) frame. */
	public static Layout.Rotation euler(double xDegrees,double yDegrees,double zDegrees) {
		double[] qx={Math.sin(Math.toRadians(xDegrees)/2),0,0,Math.cos(Math.toRadians(xDegrees)/2)};
		double[] qy={0,Math.sin(Math.toRadians(yDegrees)/2),0,Math.cos(Math.toRadians(yDegrees)/2)};
		double[] qz={0,0,Math.sin(Math.toRadians(zDegrees)/2),Math.cos(Math.toRadians(zDegrees)/2)};
		double[] q=qmul(qz,qmul(qy,qx)); return new Layout.Rotation(q[0],q[1],q[2],q[3]);
	}
	/** Rotates a vector by roll(X), then pitch(Y), then yaw(Z) using plain axis rotations. */
	public static double[] rotate(double xDegrees,double yDegrees,double zDegrees,double[] v) {
		double x=v[0],y=v[1],z=v[2],c=Math.cos(Math.toRadians(xDegrees)),s=Math.sin(Math.toRadians(xDegrees));
		double y1=c*y-s*z,z1=s*y+c*z; y=y1; z=z1;
		c=Math.cos(Math.toRadians(yDegrees)); s=Math.sin(Math.toRadians(yDegrees));
		double x2=c*x+s*z,z2=-s*x+c*z; x=x2; z=z2;
		c=Math.cos(Math.toRadians(zDegrees)); s=Math.sin(Math.toRadians(zDegrees));
		double x3=c*x-s*y,y3=s*x+c*y; return new double[]{x3,y3,z};
	}

	// ---------- scene helpers ----------
	public static Layout.Vec vec(double... v) { return new Layout.Vec(v[0],v[1],v[2]); }
	public static ObjectRenderer.PrimSpec prim(int link,String uuid,double[] position,Layout.Rotation rotation,double[] scale,String mesh,String te) {
		return new ObjectRenderer.PrimSpec(link,uuid,"part"+link,vec(position),rotation,vec(scale),mesh,0,false,false,te);
	}
	public static ObjectRenderer.Scene scene(Layout.Rotation root,ObjectRenderer.PrimSpec... prims) {
		return new ObjectRenderer.Scene(prims[0].uuid(),"fixture",vec(128,128,30),root,List.of(prims));
	}
	public static ObjectRenderer.Options options(String frame,String views,int size,boolean textures) {
		return new ObjectRenderer.Options(frame,views,size,"high_lod",textures,true,1_048_576);
	}
	public static Map<String,Integer> visible(ObjectRenderer.Report report,String viewId) {
		Map<String,Integer> result=new TreeMap<>();
		for (ObjectRenderer.ViewReport view: report.views()) {
			if (view.id().equals(viewId)) { for (ObjectRenderer.Visible v: view.visible()) { result.put(v.link()+":"+v.face(),v.pixels()); } }
		}
		return result;
	}
	public static ObjectRenderer.ViewReport view(ObjectRenderer.Report report,String id) {
		return report.views().stream().filter(v->v.id().equals(id)).findFirst().orElseThrow(()->new AssertionError("No view "+id+" in "+report.views().stream().map(ObjectRenderer.ViewReport::id).toList()));
	}
	/** RGB of a pixel inside the viewport (the tile has a fixed header above the render). */
	public static int[] pixel(BufferedImage tile,int x,int y) {
		int rgb=tile.getRGB(x,Annotator.HEADER+y); return new int[]{rgb>>16&255,rgb>>8&255,rgb&255};
	}

	/** Region emulator: serves registered mesh/texture bytes with HTTP-like range semantics, and can refuse or fail per asset. */
	public static final class MockAssets implements AssetSource {
		public final Map<String,byte[]> meshes=new HashMap<>(),textures=new HashMap<>();
		public final Map<String,Status> refusals=new HashMap<>();
		public final Set<String> exploding=new HashSet<>();
		public final List<String> requests=new ArrayList<>();
		public boolean ignoreRanges;
		@Override public Response fetch(Kind kind,String requested,long offset,int length) {
			String uuid=requested.toLowerCase(java.util.Locale.ROOT);
			requests.add(kind+" "+uuid+" "+offset+"+"+length);
			if (exploding.contains(uuid)) { throw new IllegalStateException("simulated transport failure"); }
			Status refused=refusals.get(uuid);
			if (refused!=null) { return Response.failed(refused,"simulated "+refused); }
			byte[] data=(kind==Kind.MESH?meshes:textures).get(uuid);
			if (data==null) { return Response.failed(Status.NOT_FOUND,"HTTP 404"); }
			if (ignoreRanges) { return Response.ok(Arrays.copyOf(data,(int)Math.min(data.length,offset+length)),0); }
			if (offset>=data.length) { return Response.failed(Status.ERROR,"range beyond end"); }
			return Response.ok(Arrays.copyOfRange(data,(int)offset,(int)Math.min(data.length,offset+length)),offset);
		}
	}
	public static MockAssets region() {
		MockAssets assets=new MockAssets();
		assets.meshes.put(BOX_MESH,asset(box())); assets.meshes.put(POINTER_MESH,asset(pointer()));
		return assets;
	}
}
