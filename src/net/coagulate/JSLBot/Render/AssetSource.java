package net.coagulate.JSLBot.Render;

/**
 * Source of viewer-permitted region assets. Implementations must only use ordinary region capabilities (never bypass
 * a denial, never log capability URLs) and report failures in {@link Response#detail()} without URLs or secrets.
 */
public interface AssetSource {
	enum Kind { MESH,TEXTURE }
	enum Status { OK,NOT_FOUND,DENIED,UNAVAILABLE,ERROR }
	/** @param offset position in the asset of the first returned byte (0 when a server ignored the range) */
	record Response(Status status,byte[] data,long offset,String detail) {
		public Response { data=data==null?new byte[0]:data; detail=detail==null?"":detail; }
		public static Response ok(byte[] data,long offset) { return new Response(Status.OK,data,offset,""); }
		public static Response failed(Status status,String detail) { return new Response(status,null,0,detail); }
	}
	/** Fetch up to {@code length} bytes from {@code offset}; the returned data may be larger when ranges are ignored. */
	Response fetch(Kind kind,String uuid,long offset,int length);
}
