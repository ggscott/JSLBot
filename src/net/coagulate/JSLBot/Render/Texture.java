package net.coagulate.JSLBot.Render;

import java.util.ArrayList;
import java.util.List;

/** Decoded, mip-mapped colour texture held only in memory for sampling during a render; never written out. */
public final class Texture {
	private final int[] widths,heights;
	private final int[][] levels;
	private final boolean alpha;
	private final boolean partial;

	/** @param argb row-major, top row first (image order); v=1 samples the top row as in Second Life */
	public Texture(int width,int height,int[] argb,boolean alpha,boolean partial) {
		if (width<1||height<1||(long)width*height!=argb.length) { throw new IllegalArgumentException("Texture size mismatch"); }
		this.alpha=alpha; this.partial=partial;
		List<int[]> chain=new ArrayList<>(); List<int[]> sizes=new ArrayList<>();
		int[] current=argb; int w=width,h=height;
		chain.add(current); sizes.add(new int[]{w,h});
		while (w>1||h>1) {
			int nw=Math.max(1,w/2),nh=Math.max(1,h/2); int[] next=new int[nw*nh];
			for (int y=0;y<nh;y++) { for (int x=0;x<nw;x++) {
				int x0=Math.min(w-1,x*2),x1=Math.min(w-1,x*2+1),y0=Math.min(h-1,y*2),y1=Math.min(h-1,y*2+1);
				int a=current[y0*w+x0],b=current[y0*w+x1],c=current[y1*w+x0],d=current[y1*w+x1];
				int out=0;
				for (int shift=0;shift<32;shift+=8) {
					out|=((((a>>>shift)&255)+((b>>>shift)&255)+((c>>>shift)&255)+((d>>>shift)&255)+2)/4)<<shift;
				}
				next[y*nw+x]=out;
			} }
			current=next; w=nw; h=nh; chain.add(current); sizes.add(new int[]{w,h});
		}
		levels=chain.toArray(new int[0][]);
		widths=sizes.stream().mapToInt(s->s[0]).toArray(); heights=sizes.stream().mapToInt(s->s[1]).toArray();
	}
	public int width() { return widths[0]; }
	public int height() { return heights[0]; }
	public boolean hasAlpha() { return alpha; }
	/** True when the codestream was truncated and some detail is missing. */
	public boolean partial() { return partial; }
	public int levelCount() { return levels.length; }

	/** Bilinear, wrapping sample at a mip level; returns packed ARGB. */
	public int sample(double u,double v,int level) {
		int l=Math.max(0,Math.min(levels.length-1,level)); int w=widths[l],h=heights[l]; int[] data=levels[l];
		double x=u*w-0.5,y=(1-v)*h-0.5;
		int x0=(int)Math.floor(x),y0=(int)Math.floor(y); double fx=x-x0,fy=y-y0;
		int p00=data[wrap(y0,h)*w+wrap(x0,w)],p10=data[wrap(y0,h)*w+wrap(x0+1,w)];
		int p01=data[wrap(y0+1,h)*w+wrap(x0,w)],p11=data[wrap(y0+1,h)*w+wrap(x0+1,w)];
		int out=0;
		for (int shift=0;shift<32;shift+=8) {
			double top=((p00>>>shift)&255)*(1-fx)+((p10>>>shift)&255)*fx,bottom=((p01>>>shift)&255)*(1-fx)+((p11>>>shift)&255)*fx;
			out|=(int)Math.round(top*(1-fy)+bottom*fy)<<shift;
		}
		return out;
	}
	private static int wrap(int value,int size) { int m=value%size; return m<0?m+size:m; }
}
