package net.coagulate.JSLBot.Prims;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.Strictness;

import java.io.StringReader;
import java.util.*;
import java.util.regex.Pattern;

/** Versioned measured snapshots and explicit, non-destructive-by-default layout patches. */
public final class Layout {
	public static final Gson JSON=new GsonBuilder().serializeNulls().setPrettyPrinting().create();
	private Layout() {}

	public record Vec(double x,double y,double z) {
		public Vec {
			if (!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(z)) {
				throw new IllegalArgumentException("Vector components must be finite");
			}
		}
	}
	public record Rotation(double x,double y,double z,double w) {
		public Rotation {
			double norm=x*x+y*y+z*z+w*w;
			if (!Double.isFinite(norm)||Math.abs(norm-1)>0.001) {
				throw new IllegalArgumentException("Rotation must be a normalized quaternion");
			}
		}
	}
	public record Face(int face,String texture,Vec colour,Double alpha,Double glow,Boolean fullbright,
	                   Double repeatU,Double repeatV,Double offsetU,Double offsetV,Double rotation) {
		public Face {
			if (face<0||face>31) { throw new IllegalArgumentException("Face must be 0..31"); }
			if (texture!=null) { uuid(texture); }
			unit(alpha,"alpha"); unit(glow,"glow");
			if (colour!=null) { unit(colour.x,"red"); unit(colour.y,"green"); unit(colour.z,"blue"); }
			for (Double v: Arrays.asList(repeatU,repeatV,offsetU,offsetV,rotation)) {
				if (v!=null&&!Double.isFinite(v)) { throw new IllegalArgumentException("UVs must be finite"); }
			}
		}
	}
	public record Text(String value,Vec colour,double alpha) {
		public Text {
			Objects.requireNonNull(value); Objects.requireNonNull(colour); unit(alpha,"text alpha");
			unit(colour.x,"text red"); unit(colour.y,"text green"); unit(colour.z,"text blue");
		}
	}
	public record Prim(int link,String uuid,long localId,String name,String description,Vec position,
	                   Rotation rotation,Vec scale,Map<String,Integer> shape,int faceCount,List<Face> faces,
	                   Text text,String textureEntry,String mediaUrl) {
		public Prim {
			Layout.uuid(uuid);
			if (link<1||localId<0||localId>0xffffffffL) { throw new IllegalArgumentException("Invalid link/local ID"); }
			Objects.requireNonNull(name); Objects.requireNonNull(description);
			Objects.requireNonNull(position); Objects.requireNonNull(rotation); validScale(scale);
			shape=Map.copyOf(shape); validShape(shape,true); faces=List.copyOf(faces);
			if (faceCount<1||faceCount>32||faces.size()!=faceCount) {
				throw new IllegalArgumentException("Incomplete face inventory for "+uuid);
			}
			Set<Integer> seen=new HashSet<>();
			for (Face face: faces) {
				if (face.face>=faceCount||!seen.add(face.face)||face.texture==null||face.colour==null||
				    face.alpha==null||face.glow==null||face.fullbright==null||face.repeatU==null||
				    face.repeatV==null||face.offsetU==null||face.offsetV==null||face.rotation==null) {
					throw new IllegalArgumentException("Incomplete/duplicate face for "+uuid);
				}
			}
		}
	}
	public record Snapshot(int version,String root,String wearer,int attachmentPoint,long region,
	                       String runtimeState,long capturedAt,int primCount,List<Prim> prims) {
		public Snapshot {
			if (version!=1) { throw new IllegalArgumentException("Unsupported snapshot version"); }
			uuid(root); if (wearer!=null) { uuid(wearer); }
			prims=List.copyOf(prims);
			if (primCount!=prims.size()||primCount<1) { throw new IllegalArgumentException("Incomplete prim count"); }
			Set<String> ids=new HashSet<>(); Set<Integer> links=new HashSet<>();
			for (Prim prim: prims) {
				if (!ids.add(prim.uuid)||!links.add(prim.link)||prim.link>primCount) {
					throw new IllegalArgumentException("Duplicate/missing UUID or link");
				}
				if (prim.link==1&&!prim.uuid.equals(root)) { throw new IllegalArgumentException("Root mismatch"); }
			}
		}
		public Prim byLink(int link) {
			return prims.stream().filter(p->p.link==link).findFirst()
			            .orElseThrow(()->new IllegalArgumentException("Unknown link "+link));
		}
	}
	public record Edit(String action,int link,String uuid,String name,String description,Vec position,
	                   Rotation rotation,Vec scale,Map<String,Integer> shape,List<Face> faces,Text text) {
		public Edit {
			if (!Set.of("update","add","remove").contains(action)||link<1) {
				throw new IllegalArgumentException("Invalid action/link");
			}
			if (uuid!=null) { Layout.uuid(uuid); }
			if (scale!=null) { validScale(scale); }
			if (shape!=null) { shape=Map.copyOf(shape); validShape(shape,false); }
			if (faces!=null) {
				faces=List.copyOf(faces);
				Set<Integer> seen=new HashSet<>();
				for (Face f: faces) {
					if (!seen.add(f.face)) { throw new IllegalArgumentException("Duplicate face patch"); }
				}
			}
			if ("add".equals(action)&&(name==null||position==null||rotation==null||scale==null)) {
				throw new IllegalArgumentException("Added prim requires measured name/position/rotation/scale");
			}
		}
	}
	public record Document(int version,String root,List<Edit> edits) {
		public Document {
			if (version!=1) { throw new IllegalArgumentException("Unsupported layout version"); }
			uuid(root); edits=List.copyOf(edits);
			Set<Integer> links=new HashSet<>();
			for (Edit e: edits) {
				if (!links.add(e.link)) { throw new IllegalArgumentException("Contradictory edits for link "+e.link); }
			}
		}
	}
	public record Change(String action,int link,String uuid,String beforeName,String afterName,Edit edit) {}

	public static List<Change> diff(Snapshot baseline,Document layout) {
		if (!baseline.root.equals(layout.root)) { throw new IllegalArgumentException("Layout root mismatch"); }
		List<Change> result=new ArrayList<>();
		for (Edit e: layout.edits) {
			if ("add".equals(e.action)) {
				if (e.link<=baseline.primCount||e.uuid!=null) {
					throw new IllegalArgumentException("Added link already exists or has an existing UUID");
				}
				result.add(new Change("add",e.link,null,null,e.name,e)); continue;
			}
			Prim p=baseline.byLink(e.link);
			if (e.faces!=null) { for (Face f: e.faces) { faceChanged(p,f); } }
			if (e.uuid==null||!e.uuid.equals(p.uuid)) { throw new IllegalArgumentException("Edit UUID mismatch"); }
			if ("remove".equals(e.action)&&e.link==1) { throw new IllegalArgumentException("Cannot remove HUD root"); }
			if ("remove".equals(e.action)||changed(p,e)) {
				result.add(new Change(e.action,e.link,p.uuid,p.name,e.name==null?p.name:e.name,e));
			}
		}
		return List.copyOf(result);
	}
	private static boolean changed(Prim p,Edit e) {
		return e.name!=null&&!e.name.equals(p.name)||e.description!=null&&!e.description.equals(p.description)||
		       e.position!=null&&!e.position.equals(p.position)||e.rotation!=null&&!e.rotation.equals(p.rotation)||
		       e.scale!=null&&!e.scale.equals(p.scale)||e.shape!=null&&!p.shape.entrySet().containsAll(e.shape.entrySet())||
		       e.text!=null&&!e.text.equals(p.text)||e.faces!=null&&e.faces.stream().anyMatch(f->faceChanged(p,f));
	}
	private static boolean faceChanged(Prim p,Face f) {
		if (f.face>=p.faceCount) { throw new IllegalArgumentException("Face outside measured baseline"); }
		Face old=p.faces.stream().filter(v->v.face==f.face).findFirst().orElseThrow();
		return f.texture!=null&&!f.texture.equals(old.texture)||f.colour!=null&&!f.colour.equals(old.colour)||
		       f.alpha!=null&&!f.alpha.equals(old.alpha)||f.glow!=null&&!f.glow.equals(old.glow)||
		       f.fullbright!=null&&!f.fullbright.equals(old.fullbright)||f.repeatU!=null&&!f.repeatU.equals(old.repeatU)||
		       f.repeatV!=null&&!f.repeatV.equals(old.repeatV)||f.offsetU!=null&&!f.offsetU.equals(old.offsetU)||
		       f.offsetV!=null&&!f.offsetV.equals(old.offsetV)||f.rotation!=null&&!f.rotation.equals(old.rotation);
	}
	public static void verifyProtected(Snapshot before,Snapshot after) {
		if (!before.root.equals(after.root)) { throw new IllegalStateException("Root UUID changed"); }
		for (Prim p: before.prims) {
			if (!after.byLink(p.link).uuid.equals(p.uuid)) {
				throw new IllegalStateException("Renumbered link "+p.link+" ("+p.name+"); runtime scripts must stay paused");
			}
		}
	}
	public static Map<String,Integer> constants(String source) {
		Map<String,Integer> map=new LinkedHashMap<>();
		var matcher=Pattern.compile("(?m)^\\s*#define\\s+(HUD_\\w+)\\s+(\\d+)\\s*(?://.*)?$").matcher(source);
		while (matcher.find()) {
			if (map.putIfAbsent(matcher.group(1),Integer.parseInt(matcher.group(2)))!=null) {
				throw new IllegalArgumentException("Duplicate constant "+matcher.group(1));
			}
		}
		if (map.isEmpty()) { throw new IllegalArgumentException("No numeric HUD_* link constants found"); }
		return Map.copyOf(map);
	}
	public static void checkConstants(Snapshot snapshot,String source) {
		constants(source).forEach((name,link)->snapshot.byLink(link));
	}
	public static <T> T parse(String json,Class<T> type) {
		try {
			if (json.length()>2_000_000) { throw new IllegalArgumentException("JSON exceeds size limit"); }
			JsonReader reader=new JsonReader(new StringReader(json)); reader.setStrictness(Strictness.STRICT);
			JsonElement tree=readJson(reader,0);
			if (reader.peek()!=com.google.gson.stream.JsonToken.END_DOCUMENT) {
				throw new IllegalArgumentException("Trailing JSON data");
			}
			checkFields(tree,type);
			return Objects.requireNonNull(JSON.fromJson(tree,type),"Null JSON document");
		} catch (java.io.IOException|JsonParseException e) { throw new IllegalArgumentException("Invalid layout JSON",e); }
	}
	private static JsonElement readJson(JsonReader reader,int depth) throws java.io.IOException {
		if (depth>32) { throw new IllegalArgumentException("JSON nesting exceeds limit"); }
		switch (reader.peek()) {
			case BEGIN_OBJECT: {
				JsonObject object=new JsonObject(); reader.beginObject();
				while (reader.hasNext()) {
					String name=reader.nextName();
					if (object.has(name)) { throw new IllegalArgumentException("Duplicate JSON field "+name); }
					object.add(name,readJson(reader,depth+1));
				}
				reader.endObject(); return object;
			}
			case BEGIN_ARRAY: {
				JsonArray array=new JsonArray(); reader.beginArray();
				while (reader.hasNext()) { array.add(readJson(reader,depth+1)); }
				reader.endArray(); return array;
			}
			case STRING: return new JsonPrimitive(reader.nextString());
			case NUMBER: return new JsonPrimitive(new java.math.BigDecimal(reader.nextString()));
			case BOOLEAN: return new JsonPrimitive(reader.nextBoolean());
			case NULL: reader.nextNull(); return JsonNull.INSTANCE;
			default: throw new IllegalArgumentException("Unexpected JSON token");
		}
	}
	private static void checkFields(JsonElement value,Class<?> type) {
		if (value.isJsonNull()) { return; }
		if (type==int.class||type==Integer.class||type==long.class||type==Long.class||type==double.class||type==Double.class) {
			if (!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isNumber()) { throw new IllegalArgumentException("Numeric field required"); }
			try {
				if (type==int.class||type==Integer.class) { value.getAsBigDecimal().intValueExact(); }
				if (type==long.class||type==Long.class) { value.getAsBigDecimal().longValueExact(); }
			} catch (ArithmeticException e) { throw new IllegalArgumentException("Integer out of range",e); }
			return;
		}
		if (type==boolean.class||type==Boolean.class) {
			if (!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isBoolean()) { throw new IllegalArgumentException("Boolean field required"); }
			return;
		}
		if (type==String.class) {
			if (!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isString()) { throw new IllegalArgumentException("String field required"); }
			return;
		}
		if (!type.isRecord()) { return; }
		JsonObject object=value.getAsJsonObject();
		Map<String,java.lang.reflect.RecordComponent> fields=new HashMap<>();
		for (var c: type.getRecordComponents()) {
			fields.put(c.getName(),c);
			if (c.getType().isPrimitive()&&(!object.has(c.getName())||object.get(c.getName()).isJsonNull())) {
				throw new IllegalArgumentException("Missing "+type.getSimpleName()+" field "+c.getName());
			}
		}
		for (var entry: object.entrySet()) {
			var c=fields.get(entry.getKey());
			if (c==null) { throw new IllegalArgumentException("Unknown "+type.getSimpleName()+" field "+entry.getKey()); }
			if (entry.getValue().isJsonNull()) { continue; }
			if (c.getType()==List.class) {
				Class<?> item=(Class<?>)((java.lang.reflect.ParameterizedType)c.getGenericType()).getActualTypeArguments()[0];
				for (JsonElement child: entry.getValue().getAsJsonArray()) { checkFields(child,item); }
			} else if (c.getType()==Map.class) {
				Class<?> item=(Class<?>)((java.lang.reflect.ParameterizedType)c.getGenericType()).getActualTypeArguments()[1];
				for (JsonElement child: entry.getValue().getAsJsonObject().asMap().values()) { checkFields(child,item); }
			} else { checkFields(entry.getValue(),c.getType()); }
		}
	}
	public static String uuid(String value) {
		if (value==null||!UUID.fromString(value).toString().equalsIgnoreCase(value)) {
			throw new IllegalArgumentException("Canonical UUID required");
		}
		return value.toLowerCase(Locale.ROOT);
	}
	private static void validScale(Vec v) {
		Objects.requireNonNull(v);
		if (v.x<=0||v.y<=0||v.z<=0||v.x>64||v.y>64||v.z>64) {
			throw new IllegalArgumentException("Scale must be >0 and <=64 metres");
		}
	}
	private static void validShape(Map<String,Integer> shape,boolean complete) {
		Set<String> fields=PrimPackets.boxShape().keySet();
		if (!fields.containsAll(shape.keySet())||complete&&!shape.keySet().equals(fields)) {
			throw new IllegalArgumentException("Unknown/incomplete protocol shape fields");
		}
		for (var entry: shape.entrySet()) {
			int max=Set.of("vpathbegin","vpathend","vprofilebegin","vprofileend","vprofilehollow").contains(entry.getKey())?65535:255;
			if (entry.getValue()<0||entry.getValue()>max) { throw new IllegalArgumentException("Shape field outside wire range"); }
		}
	}
	private static void unit(Double v,String name) {
		if (v!=null&&(!Double.isFinite(v)||v<0||v>1)) { throw new IllegalArgumentException(name+" must be 0..1"); }
	}
}
