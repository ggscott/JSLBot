package net.coagulate.JSLBot.Render;

import net.coagulate.JSLBot.CAPS;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * {@link AssetSource} backed by the region capabilities a viewer itself uses (ViewerAsset, else GetMesh2/GetMesh for
 * meshes and GetTexture for textures). Only an unrestricted, read-only ranged GET is made; any refusal is reported.
 */
public final class CapsAssetSource implements AssetSource {
	private static final Pattern UUID=Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
	private static final List<String> MESH=List.of("ViewerAsset","GetMesh2","GetMesh"),TEXTURE=List.of("ViewerAsset","GetTexture");
	/** The two things needed from a region's capability set; a seam so the mapping can be tested without a circuit. */
	interface Region {
		boolean offers(String capability);
		CAPS.AssetBytes get(String capability,String query,long offset,int length);
	}
	private final Region region;
	public CapsAssetSource(CAPS caps) {
		this(caps==null?null:new Region() {
			@Override public boolean offers(String capability) { return caps.hasCapability(capability); }
			@Override public CAPS.AssetBytes get(String capability,String query,long offset,int length) { return caps.fetchAsset(capability,query,offset,length); }
		});
	}
	CapsAssetSource(Region region) { this.region=region; }

	@Override public Response fetch(Kind kind,String uuid,long offset,int length) {
		if (uuid==null||!UUID.matcher(uuid).matches()) { throw new IllegalArgumentException("Asset id is not a UUID"); }
		if (region==null) { return Response.failed(Status.UNAVAILABLE,"Region capabilities are not available yet"); }
		String query=(kind==Kind.MESH?"mesh_id=":"texture_id=")+uuid.toLowerCase(Locale.ROOT);
		Response last=Response.failed(Status.UNAVAILABLE,"Region offers no "+kind.name().toLowerCase(Locale.ROOT)+" capability");
		for (String capability: kind==Kind.MESH?MESH:TEXTURE) {
			CAPS.AssetBytes bytes;
			try {
				if (!region.offers(capability)) { continue; }
				bytes=region.get(capability,query,offset,length);
			} catch (IllegalStateException e) { return Response.failed(Status.UNAVAILABLE,"Region capabilities are not ready"); }
			int code=bytes.httpStatus();
			if (code==200||code==206) { return Response.ok(bytes.data(),bytes.offset()); }
			String detail=capability+" "+(bytes.detail().isEmpty()?"HTTP "+code:bytes.detail());
			if (code==404) { return Response.failed(Status.NOT_FOUND,detail); }
			if (code==401||code==403) { return Response.failed(Status.DENIED,detail); }
			if (code==416) { return Response.failed(Status.ERROR,detail+" (range beyond end of asset)"); }
			last=Response.failed(Status.UNAVAILABLE,detail);
		}
		return last;
	}
}
