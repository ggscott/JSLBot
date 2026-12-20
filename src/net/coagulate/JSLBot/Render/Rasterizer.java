package net.coagulate.JSLBot.Render;

import java.awt.image.BufferedImage;

/** Small z-buffered software triangle rasteriser (orthographic, 2x2 supersampled) with a per-pixel face id buffer. */
final class Rasterizer {
	static final int SS=2;
	private static final double[] LIGHT=normalized(0.30,0.45,0.85);
	private final int width,height,w,h;
	private final float[] depth;
	private final int[] rgb,ids;
	private final int background;
	long trianglesDrawn,trianglesCulled;

	Rasterizer(int width,int height,int background) {
		this.width=width; this.height=height; w=width*SS; h=height*SS; this.background=background;
		depth=new float[w*h]; rgb=new int[w*h]; ids=new int[w*h];
		java.util.Arrays.fill(depth,-Float.MAX_VALUE); java.util.Arrays.fill(rgb,background);
	}
	private static double[] normalized(double x,double y,double z) {
		double l=Math.sqrt(x*x+y*y+z*z); return new double[]{x/l,y/l,z/l};
	}

	/** @param id positive id written to the id buffer for every pixel this part wins */
	void draw(int id,Part part,Camera camera,boolean tintBack) {
		int n=part.vertices();
		double[] sx=new double[n],sy=new double[n],vz=new double[n],nx=new double[n],ny=new double[n],nz=new double[n];
		float[] p=part.positions(),q=part.normals();
		for (int i=0;i<n;i++) {
			double vx=camera.x(p[i*3],p[i*3+1],p[i*3+2]),vy=camera.y(p[i*3],p[i*3+1],p[i*3+2]);
			sx[i]=(vx-camera.centreX())*camera.scale()*SS+w/2.0; sy[i]=h/2.0-(vy-camera.centreY())*camera.scale()*SS;
			vz[i]=camera.z(p[i*3],p[i*3+1],p[i*3+2]);
			nx[i]=camera.x(q[i*3],q[i*3+1],q[i*3+2]); ny[i]=camera.y(q[i*3],q[i*3+1],q[i*3+2]); nz[i]=camera.z(q[i*3],q[i*3+1],q[i*3+2]);
		}
		int[] idx=part.indices(); float[] uv=part.uvs(); Material material=part.material();
		for (int t=0;t+2<idx.length;t+=3) {
			int a=idx[t],b=idx[t+1],c=idx[t+2];
			double area=(sx[b]-sx[a])*(sy[c]-sy[a])-(sy[b]-sy[a])*(sx[c]-sx[a]);
			if (Math.abs(area)<1e-9) { continue; }
			// Screen y is flipped, so a counter-clockwise (front facing) triangle has negative screen area.
			boolean front=area<0;
			if (!front&&!tintBack) { trianglesCulled++; continue; }
			trianglesDrawn++;
			int minX=Math.max(0,(int)Math.floor(Math.min(sx[a],Math.min(sx[b],sx[c]))-0.5));
			int maxX=Math.min(w-1,(int)Math.ceil(Math.max(sx[a],Math.max(sx[b],sx[c]))));
			int minY=Math.max(0,(int)Math.floor(Math.min(sy[a],Math.min(sy[b],sy[c]))-0.5));
			int maxY=Math.min(h-1,(int)Math.ceil(Math.max(sy[a],Math.max(sy[b],sy[c]))));
			int level=0;
			if (material.texture()!=null&&uv!=null) {
				double ua=uv[a*2],va=uv[a*2+1];
				double uvArea=Math.abs((uv[b*2]-ua)*(uv[c*2+1]-va)-(uv[b*2+1]-va)*(uv[c*2]-ua))/2;
				double texels=uvArea*material.texture().width()*material.texture().height();
				if (texels>0) { level=(int)Math.max(0,Math.floor(0.5*Math.log(texels/(Math.abs(area)/2))/Math.log(2)+0.5)); }
			}
			for (int y=minY;y<=maxY;y++) {
				double py=y+0.5;
				for (int x=minX;x<=maxX;x++) {
					double px=x+0.5;
					double w0=((sx[b]-px)*(sy[c]-py)-(sy[b]-py)*(sx[c]-px))/area;
					double w1=((sx[c]-px)*(sy[a]-py)-(sy[c]-py)*(sx[a]-px))/area;
					double w2=1-w0-w1;
					if (w0<-1e-9||w1<-1e-9||w2<-1e-9) { continue; }
					float z=(float)(w0*vz[a]+w1*vz[b]+w2*vz[c]);
					int pixel=y*w+x;
					if (z<=depth[pixel]) { continue; }
					double mx=w0*nx[a]+w1*nx[b]+w2*nx[c],my=w0*ny[a]+w1*ny[b]+w2*ny[c],mz=w0*nz[a]+w1*nz[b]+w2*nz[c];
					double length=Math.sqrt(mx*mx+my*my+mz*mz);
					if (length>1e-12) { mx/=length; my/=length; mz/=length; }
					double r=material.red(),g=material.green(),bl=material.blue(),alpha=material.alpha();
					if (material.texture()!=null&&uv!=null) {
						double u=w0*uv[a*2]+w1*uv[b*2]+w2*uv[c*2],v=w0*uv[a*2+1]+w1*uv[b*2+1]+w2*uv[c*2+1];
						int texel=material.texture().sample(u,v,level);
						r*=((texel>>16)&255)/255.0; g*=((texel>>8)&255)/255.0; bl*=(texel&255)/255.0;
						if (material.texture().hasAlpha()) { alpha*=((texel>>>24)&255)/255.0; }
					}
					if (alpha<0.5) { continue; }
					double light=1;
					if (!material.fullbright()) {
						double dot=front?mx*LIGHT[0]+my*LIGHT[1]+mz*LIGHT[2]:-(mx*LIGHT[0]+my*LIGHT[1]+mz*LIGHT[2]);
						light=0.32+0.68*Math.max(0,dot);
					}
					r*=light; g*=light; bl*=light;
					if (!front) { r=r*0.35+0.65*0.60; g=g*0.35+0.65*0.12; bl=bl*0.35+0.65*0.60; }
					depth[pixel]=z; ids[pixel]=id;
					rgb[pixel]=0xff000000|clamp(r)<<16|clamp(g)<<8|clamp(bl);
				}
			}
		}
	}
	private static int clamp(double value) { return (int)Math.max(0,Math.min(255,Math.round(value*255))); }

	BufferedImage image() {
		BufferedImage out=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);
		for (int y=0;y<height;y++) { for (int x=0;x<width;x++) {
			int r=0,g=0,b=0;
			for (int dy=0;dy<SS;dy++) { for (int dx=0;dx<SS;dx++) {
				int c=rgb[(y*SS+dy)*w+x*SS+dx]; r+=(c>>16)&255; g+=(c>>8)&255; b+=c&255;
			} }
			int s=SS*SS; out.setRGB(x,y,((r+s/2)/s)<<16|((g+s/2)/s)<<8|((b+s/2)/s));
		} }
		return out;
	}
	/** Visible supersamples per id (index = id), a measure of what the camera actually sees. */
	int[] visibleSamples(int maxId) {
		int[] counts=new int[maxId+1];
		for (int id: ids) { if (id>0&&id<=maxId) { counts[id]++; } }
		return counts;
	}
	int idAt(int x,int y) { return ids[(y*SS+SS/2)*w+x*SS+SS/2]; }
	int background() { return background; }
}
