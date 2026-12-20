package net.coagulate.JSLBot.Render;

/** Fetches a texture's codestream through the {@link AssetSource} and decodes it in memory for sampling. */
final class TextureLoader {
	private TextureLoader() {}
	private static final int MAX_DIMENSION=1024;
	/** @param code short machine-readable outcome: ok, not-found, denied, unavailable, unsupported, malformed */
	record Loaded(Texture texture,String code,String detail) {}

	static Loaded load(AssetSource assets,String uuid,int maxBytes) {
		AssetSource.Response response;
		try { response=assets.fetch(AssetSource.Kind.TEXTURE,uuid,0,maxBytes); }
		catch (RuntimeException e) { return new Loaded(null,"unavailable","Texture request failed: "+e.getClass().getSimpleName()); }
		switch (response.status()) {
			case OK: break;
			case NOT_FOUND: return new Loaded(null,"not-found",response.detail());
			case DENIED: return new Loaded(null,"denied",response.detail());
			default: return new Loaded(null,"unavailable",response.detail());
		}
		if (response.offset()!=0) { return new Loaded(null,"malformed","Texture response did not start at the asset start"); }
		byte[] data=response.data();
		if (data.length>maxBytes) { data=java.util.Arrays.copyOf(data,maxBytes); }
		try {
			J2cDecoder.Image image=J2cDecoder.decode(data,MAX_DIMENSION);
			return new Loaded(toTexture(image,image.truncated()),"ok","");
		} catch (J2cDecoder.Unsupported e) { return new Loaded(null,"unsupported",e.getMessage()); }
		catch (RuntimeException e) { return new Loaded(null,"malformed","Texture codestream unreadable: "+e.getMessage()); }
	}
	static Texture toTexture(J2cDecoder.Image image,boolean partial) {
		int n=image.components(); int[] argb=new int[image.width()*image.height()]; byte[] s=image.samples();
		boolean alpha=n==2||n==4;
		for (int i=0;i<argb.length;i++) {
			int r,g,b,a=255;
			if (n>=3) { r=s[i*n]&255; g=s[i*n+1]&255; b=s[i*n+2]&255; if (n==4) { a=s[i*n+3]&255; } }
			else { r=g=b=s[i*n]&255; if (n==2) { a=s[i*n+1]&255; } }
			argb[i]=a<<24|r<<16|g<<8|b;
		}
		return new Texture(image.width(),image.height(),argb,alpha,partial);
	}
}
