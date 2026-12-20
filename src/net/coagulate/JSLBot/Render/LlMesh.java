package net.coagulate.JSLBot.Render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Decoder for the Second Life mesh asset format: binary LLSD header plus zlib-compressed per-LOD submesh arrays. */
public final class LlMesh {
	private LlMesh() {}
	public static final List<String> LODS=List.of("high_lod","medium_lod","low_lod","lowest_lod");
	private static final int MAX_BLOCK=8_000_000,MAX_INFLATED=64_000_000,MAX_TRIANGLES=2_000_000,FIRST_RANGE=4096;
	/** One submesh, which is one TextureEntry face. Positions are mesh-normalized (before prim scale). */
	public record Face(int index,float[] positions,float[] normals,float[] uvs,int[] indices,boolean normalsGenerated) {
		public int vertices() { return positions.length/3; }
		public int triangles() { return indices.length/3; }
	}
	public record Mesh(String lod,List<Face> faces,int emptyFaces) {
		public int triangles() { return faces.stream().mapToInt(Face::triangles).sum(); }
	}
	public enum Status { OK,NOT_FOUND,DENIED,UNAVAILABLE,MALFORMED,UNSUPPORTED,EMPTY }
	public record Result(Status status,Mesh mesh,String detail,List<String> notes) {
		public Result { notes=List.copyOf(notes); }
		static Result failed(Status status,String detail) { return new Result(status,null,detail,List.of()); }
	}

	/** Fetch (header first, then only the chosen LOD block) and decode a mesh asset. */
	public static Result load(AssetSource source,String uuid,String preferredLod) {
		String wanted=preferredLod==null?"high_lod":preferredLod;
		if (!LODS.contains(wanted)) { throw new IllegalArgumentException("Unknown mesh LOD "+preferredLod); }
		byte[] head=new byte[0]; Map<String,Object> header=null; int headerSize=0;
		for (int request=FIRST_RANGE;request<=FIRST_RANGE*16&&header==null;request*=4) {
			AssetSource.Response response=source.fetch(AssetSource.Kind.MESH,uuid,0,request);
			if (response.status()!=AssetSource.Status.OK) { return failed(response); }
			if (response.offset()!=0) { return Result.failed(Status.MALFORMED,"Mesh header response did not start at the asset start"); }
			head=response.data();
			try {
				int start=BinaryLlsd.skipNotationHeader(head);
				BinaryLlsd.Parsed parsed=BinaryLlsd.parse(head,start);
				if (!(parsed.value() instanceof Map<?,?> map)) { return Result.failed(Status.MALFORMED,"Mesh header is not an LLSD map"); }
				@SuppressWarnings("unchecked") Map<String,Object> typed=(Map<String,Object>)map;
				header=typed; headerSize=parsed.end();
			} catch (IllegalArgumentException e) {
				boolean mayBeTruncated=head.length>=request;
				if (!mayBeTruncated||request*4>FIRST_RANGE*16) {
					return Result.failed(Status.MALFORMED,"Mesh header unreadable: "+e.getMessage());
				}
			}
		}
		if (header==null) { return Result.failed(Status.MALFORMED,"Mesh header unreadable"); }
		List<String> notes=new ArrayList<>();
		if (header.containsKey("skin")) {
			return new Result(Status.UNSUPPORTED,null,"Rigged/skinned mesh (skin block present); a static bind-pose render is not implemented",notes);
		}
		String lod=chooseLod(header,wanted,notes);
		if (lod==null) { return Result.failed(Status.EMPTY,"Mesh header has no visual LOD block"); }
		@SuppressWarnings("unchecked") Map<String,Object> block=(Map<String,Object>)header.get(lod);
		long offset=number(block.get("offset")),size=number(block.get("size"));
		if (offset<0||size<=0||size>MAX_BLOCK) { return Result.failed(Status.MALFORMED,"Invalid "+lod+" block offset/size"); }
		long absolute=headerSize+offset;
		byte[] compressed;
		if (absolute+size<=head.length) { compressed=Arrays.copyOfRange(head,(int)absolute,(int)(absolute+size)); }
		else {
			AssetSource.Response response=source.fetch(AssetSource.Kind.MESH,uuid,absolute,(int)size);
			if (response.status()!=AssetSource.Status.OK) { return failed(response); }
			long first=response.offset(),end=first+response.data().length;
			if (first>absolute||end<absolute+size) { return Result.failed(Status.MALFORMED,"Truncated "+lod+" mesh block"); }
			compressed=Arrays.copyOfRange(response.data(),(int)(absolute-first),(int)(absolute-first+size));
		}
		try { return new Result(Status.OK,decodeBlock(compressed,lod,notes),"",notes); }
		catch (UnsupportedOperationException e) { return new Result(Status.UNSUPPORTED,null,e.getMessage(),notes); }
		catch (IllegalArgumentException e) { return new Result(Status.MALFORMED,null,"Mesh "+lod+" unreadable: "+e.getMessage(),notes); }
	}
	private static Result failed(AssetSource.Response response) {
		Status status=switch (response.status()) {
			case NOT_FOUND->Status.NOT_FOUND; case DENIED->Status.DENIED; case UNAVAILABLE->Status.UNAVAILABLE; default->Status.UNAVAILABLE;
		};
		return Result.failed(status,response.detail());
	}
	private static String chooseLod(Map<String,Object> header,String wanted,List<String> notes) {
		List<String> order=new ArrayList<>(LODS.subList(LODS.indexOf(wanted),LODS.size()));
		order.addAll(LODS.subList(0,LODS.indexOf(wanted)));
		for (String candidate: order) {
			if (header.get(candidate) instanceof Map<?,?> block&&block.get("size") instanceof Long size&&size>0) {
				if (!candidate.equals(wanted)) { notes.add("Requested "+wanted+" is absent; used "+candidate); }
				return candidate;
			}
		}
		return null;
	}
	private static long number(Object value) { return value instanceof Long l?l:-1; }

	/** Inflate and decode one LOD block (an LLSD array with one map per face). */
	public static Mesh decodeBlock(byte[] compressed,String lod,List<String> notes) {
		byte[] raw=inflate(compressed);
		BinaryLlsd.Parsed parsed=BinaryLlsd.parse(raw,0);
		if (!(parsed.value() instanceof List<?> submeshes)) { throw new IllegalArgumentException("LOD block is not an array"); }
		if (submeshes.isEmpty()||submeshes.size()>32) { throw new IllegalArgumentException("Unexpected submesh count "+submeshes.size()); }
		List<Face> faces=new ArrayList<>(); int empty=0; long triangles=0;
		for (int index=0;index<submeshes.size();index++) {
			if (!(submeshes.get(index) instanceof Map<?,?> submesh)) { throw new IllegalArgumentException("Submesh "+index+" is not a map"); }
			@SuppressWarnings("unchecked") Map<String,Object> map=(Map<String,Object>)submesh;
			if (Boolean.TRUE.equals(map.get("NoGeometry"))||!map.containsKey("Position")) { empty++; continue; }
			if (map.containsKey("Weights")) { throw new UnsupportedOperationException("Submesh "+index+" carries skin weights (rigged mesh)"); }
			Face face=decodeFace(index,map,notes);
			triangles+=face.triangles();
			if (triangles>MAX_TRIANGLES) { throw new IllegalArgumentException("Mesh exceeds "+MAX_TRIANGLES+" triangles"); }
			faces.add(face);
		}
		return new Mesh(lod,List.copyOf(faces),empty);
	}
	private static Face decodeFace(int index,Map<String,Object> map,List<String> notes) {
		byte[] position=bytes(map,"Position");
		if (position.length==0||position.length%6!=0||position.length/6>65535) { throw new IllegalArgumentException("Submesh "+index+" invalid Position size"); }
		int count=position.length/6;
		double[] min=domain(map.get("PositionDomain"),"Min",3,-0.5),max=domain(map.get("PositionDomain"),"Max",3,0.5);
		ByteBuffer p=ByteBuffer.wrap(position).order(ByteOrder.LITTLE_ENDIAN);
		float[] positions=new float[count*3];
		for (int v=0;v<count;v++) { for (int axis=0;axis<3;axis++) {
			positions[v*3+axis]=(float)(min[axis]+(p.getShort()&65535)/65535.0*(max[axis]-min[axis]));
		} }
		byte[] triangles=bytes(map,"TriangleList");
		if (triangles.length==0||triangles.length%6!=0) { throw new IllegalArgumentException("Submesh "+index+" invalid TriangleList size"); }
		int[] indices=new int[triangles.length/2]; ByteBuffer t=ByteBuffer.wrap(triangles).order(ByteOrder.LITTLE_ENDIAN);
		for (int i=0;i<indices.length;i++) {
			indices[i]=t.getShort()&65535;
			if (indices[i]>=count) { throw new IllegalArgumentException("Submesh "+index+" index outside vertices"); }
		}
		float[] normals;
		boolean generated=false;
		if (map.containsKey("Normal")) {
			byte[] raw=bytes(map,"Normal");
			if (raw.length!=count*6) { throw new IllegalArgumentException("Submesh "+index+" Normal size mismatch"); }
			ByteBuffer n=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN); normals=new float[count*3];
			for (int v=0;v<count;v++) {
				double x=(n.getShort()&65535)/65535.0*2-1,y=(n.getShort()&65535)/65535.0*2-1,z=(n.getShort()&65535)/65535.0*2-1;
				double length=Math.sqrt(x*x+y*y+z*z); if (length<1e-9) { length=1; x=0; y=0; z=1; }
				normals[v*3]=(float)(x/length); normals[v*3+1]=(float)(y/length); normals[v*3+2]=(float)(z/length);
			}
		} else { normals=smoothNormals(positions,indices); generated=true; notes.add("Submesh "+index+" has no Normal data; normals generated from triangles"); }
		float[] uvs=null;
		if (map.containsKey("TexCoord0")) {
			byte[] raw=bytes(map,"TexCoord0");
			if (raw.length!=count*4) { throw new IllegalArgumentException("Submesh "+index+" TexCoord0 size mismatch"); }
			double[] uvMin=domain(map.get("TexCoord0Domain"),"Min",2,0),uvMax=domain(map.get("TexCoord0Domain"),"Max",2,1);
			ByteBuffer u=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN); uvs=new float[count*2];
			for (int v=0;v<count;v++) { for (int axis=0;axis<2;axis++) {
				uvs[v*2+axis]=(float)(uvMin[axis]+(u.getShort()&65535)/65535.0*(uvMax[axis]-uvMin[axis]));
			} }
		}
		return new Face(index,positions,normals,uvs,indices,generated);
	}
	private static byte[] bytes(Map<String,Object> map,String key) {
		if (!(map.get(key) instanceof byte[] value)) { throw new IllegalArgumentException("Missing binary "+key); }
		return value;
	}
	private static double[] domain(Object domain,String key,int size,double fallback) {
		double[] result=new double[size]; Arrays.fill(result,fallback);
		if (domain==null) { return result; }
		if (!(domain instanceof Map<?,?> map)||!(map.get(key) instanceof List<?> list)||list.size()!=size) {
			throw new IllegalArgumentException("Invalid domain "+key);
		}
		for (int i=0;i<size;i++) {
			if (!(list.get(i) instanceof Double d)||!Double.isFinite(d)) { throw new IllegalArgumentException("Invalid domain value"); }
			result[i]=d;
		}
		return result;
	}
	private static byte[] inflate(byte[] compressed) {
		Inflater inflater=new Inflater();
		try {
			inflater.setInput(compressed);
			java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream(Math.min(MAX_INFLATED,compressed.length*4));
			byte[] buffer=new byte[65536];
			while (!inflater.finished()) {
				int read=inflater.inflate(buffer);
				if (read==0&&(inflater.needsInput()||inflater.needsDictionary())) { throw new IllegalArgumentException("Truncated or invalid zlib block"); }
				out.write(buffer,0,read);
				if (out.size()>MAX_INFLATED) { throw new IllegalArgumentException("Mesh block exceeds "+MAX_INFLATED+" inflated bytes"); }
			}
			return out.toByteArray();
		} catch (DataFormatException e) { throw new IllegalArgumentException("Invalid zlib block",e); }
		finally { inflater.end(); }
	}
	/** Area-weighted vertex normals for faces whose asset omitted them. */
	static float[] smoothNormals(float[] positions,int[] indices) {
		float[] normals=new float[positions.length];
		for (int i=0;i+2<indices.length;i+=3) {
			int a=indices[i]*3,b=indices[i+1]*3,c=indices[i+2]*3;
			double ux=positions[b]-positions[a],uy=positions[b+1]-positions[a+1],uz=positions[b+2]-positions[a+2];
			double vx=positions[c]-positions[a],vy=positions[c+1]-positions[a+1],vz=positions[c+2]-positions[a+2];
			double nx=uy*vz-uz*vy,ny=uz*vx-ux*vz,nz=ux*vy-uy*vx;
			for (int vertex: new int[]{a,b,c}) { normals[vertex]+=nx; normals[vertex+1]+=ny; normals[vertex+2]+=nz; }
		}
		for (int v=0;v<normals.length;v+=3) {
			double length=Math.sqrt(normals[v]*normals[v]+normals[v+1]*normals[v+1]+normals[v+2]*normals[v+2]);
			if (length<1e-12) { normals[v+2]=1; } else { normals[v]/=length; normals[v+1]/=length; normals[v+2]/=length; }
		}
		return normals;
	}
}
