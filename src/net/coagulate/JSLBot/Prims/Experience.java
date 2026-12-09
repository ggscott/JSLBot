package net.coagulate.JSLBot.Prims;

import net.coagulate.JSLBot.CAPS;
import net.coagulate.JSLBot.LLSD.*;
import net.coagulate.JSLBot.Packets.Types.LLUUID;
import java.util.*;

/** Viewer-compatible Experience metadata; never returns private Experience keys. */
public final class Experience {
	private Experience() {}
	public static final String ZERO="00000000-0000-0000-0000-000000000000";
	public record PublicInfo(String id,String name) {}
	public record Preflight(String root,String item,String associatedExperience,String associatedName,
	                        boolean authorized,String status,List<PublicInfo> authorizedExperiences) {}
	public record TargetPreflight(String associatedExperience,String status,String observation,
	                              String authorizationStatus,List<String> authorizedExperiences,CAPS.MetadataDiagnostics metadataDiagnostics) {}
	public record MetadataObservation(String experience,String category) {}
	public static String uuid(Atomic value,boolean allowZero) {
		if (!(value instanceof LLSDUUID)&&!(value instanceof LLSDString)) {
			throw new IllegalStateException("Experience UUID observation missing or invalid");
		}
		String id=Reindex.id(value instanceof LLSDUUID u?u.toLLUUID().toUUIDString():value.toString());
		if (!allowZero&&id.equals(ZERO)) { throw new IllegalStateException("Nonzero Experience UUID required"); }
		return id;
	}
	public static LLSDMap metadataRequest(String root,String item) {
		LLSDMap request=new LLSDMap(); LLSDArray fields=new LLSDArray(); fields.add("experience");
		request.put("object-id",new LLSDUUID(new LLUUID(Reindex.id(root))));
		request.put("item-id",new LLSDUUID(new LLUUID(Reindex.id(item)))); request.put("fields",fields);
		return request;
	}
	public static String association(LLSDMap response) {
		check(response); return uuid(response.get("experience"),true);
	}
	public static MetadataObservation observeMetadata(LLSDMap response) {
		if (response==null) { return new MetadataObservation(null,"metadata-response-missing"); }
		if (!response.hasValidStructure()) { return new MetadataObservation(null,"metadata-field-invalid"); }
		if (response.containsKey("error")||response.containsKey("errors")||
		    response.hasUndefinedKey("error")||response.hasUndefinedKey("errors")) { return new MetadataObservation(null,"metadata-error"); }
		if (response.hasUndefinedKey("experience")||response.hasInvalidUuidKey("experience")) {
			return new MetadataObservation(null,"metadata-field-invalid");
		}
		if (!response.containsKey("experience")) { return new MetadataObservation(null,"metadata-field-missing"); }
		try { return new MetadataObservation(association(response),"observed"); }
		catch (RuntimeException failure) { return new MetadataObservation(null,"metadata-field-invalid"); }
	}
	public static Set<String> authorizedIds(LLSDMap response) {
		check(response);
		if (!(response.get("experience_ids") instanceof LLSDArray ids)) {
			throw new IllegalStateException("Authorized Experience list missing or invalid");
		}
		Set<String> result=new LinkedHashSet<>();
		for (Atomic id:ids) {
			if (!result.add(uuid(id,false))) { throw new IllegalStateException("Duplicate authorized Experience"); }
		}
		return Collections.unmodifiableSet(result);
	}
	public static PublicInfo publicInfo(LLSDMap response,String requested) {
		check(response);
		if (response.get("error_ids") instanceof LLSDArray errors&&!errors.get().isEmpty()) {
			throw new IllegalStateException("Experience lookup reported unknown IDs");
		}
		if (response.containsKey("error_ids")&&!(response.get("error_ids") instanceof LLSDArray)) {
			throw new IllegalStateException("Invalid Experience lookup errors");
		}
		if (!(response.get("experience_keys") instanceof LLSDArray rows)||rows.get().size()!=1||
		    !(rows.get().get(0) instanceof LLSDMap row)||!uuid(row.get("public_id"),false).equals(Reindex.id(requested))||
		    !(row.get("name") instanceof LLSDString name)||!(row.get("properties") instanceof LLSDInteger properties)||
		    (properties.get()&(1|64|128))!=0) {
			throw new IllegalStateException("Exact valid Experience information unavailable");
		}
		return new PublicInfo(Reindex.id(requested),name.toString());
	}
	private static void check(LLSDMap response) {
		if (response==null||response.containsKey("error")||response.containsKey("errors")) {
			throw new IllegalStateException("Experience capability observation failed");
		}
	}
}
