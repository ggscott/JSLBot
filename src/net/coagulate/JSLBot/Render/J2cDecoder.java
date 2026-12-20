package net.coagulate.JSLBot.Render;

import java.io.ByteArrayOutputStream;
import java.util.*;

/**
 * Self-contained JPEG 2000 (ISO 15444-1) codestream decoder for the J2C textures Second Life serves, written in plain Java
 * because the JDK ships no JPEG 2000 codec. Supports RGB/greyscale/alpha components, 5/3 and 9/7 wavelets, all five
 * progression orders, tiles, precincts, multiple layers, SOP/EPH and truncated (range-limited) data. Features that are not
 * implemented (ROI, POC, packed headers, selective bypass, subsampled components) raise {@link Unsupported}.
 */
public final class J2cDecoder {
	public static final class Unsupported extends RuntimeException { public Unsupported(String m) { super(m); } }
	/** @param samples interleaved 8-bit samples, {@code components} per pixel; size is after any resolution reduction */
	public record Image(int width,int height,int components,byte[] samples,boolean truncated,int fullWidth,int fullHeight) {}
	private static final class EndOfData extends RuntimeException { EndOfData() { super(null,null,false,false); } }

	private static final int SOC=0xFF4F,SIZ=0xFF51,COD=0xFF52,COC=0xFF53,QCD=0xFF5C,QCC=0xFF5D,RGN=0xFF5E,POC=0xFF5F,PPM=0xFF60,
		PPT=0xFF61,SOT=0xFF90,SOD=0xFF93,EOC=0xFFD9;
	private static final long MAX_AREA=64L*1024*1024;

	// ---------- parameters ----------
	private static final class Spcod {
		int nl,xcb,ycb,style; boolean reversible; int[] ppx,ppy;
	}
	private static final class Cod {
		int prog,layers,mct; boolean sop,eph; Spcod sp;
	}
	private static final class Qcd {
		int style,guard; int[] exp,mant;
	}
	private static final class Params {
		Cod cod; Map<Integer,Spcod> coc=new HashMap<>(); Qcd qcd; Map<Integer,Qcd> qcc=new HashMap<>();
		Params copy() { Params p=new Params(); p.cod=cod; p.coc=new HashMap<>(coc); p.qcd=qcd; p.qcc=new HashMap<>(qcc); return p; }
		Spcod sp(int c) { Spcod s=coc.get(c); return s!=null?s:cod.sp; }
		Qcd q(int c) { Qcd q=qcc.get(c); return q!=null?q:qcd; }
	}
	private static final class Tile { final ByteArrayOutputStream stream=new ByteArrayOutputStream(); Params params; boolean any; }

	private final byte[] d;
	private int p;
	private boolean truncated;
	private int xsiz,ysiz,xosiz,yosiz,xtsiz,ytsiz,xtosiz,ytosiz,ncomp;
	private int[] depth=new int[0],xr,yr; private boolean[] signed;
	private final Params main=new Params();
	private Tile[] tiles;
	private int tilesX,tilesY,reduce;

	private J2cDecoder(byte[] data) { d=data; }

	public static Image decode(byte[] data,int maxDimension) {
		if (data.length<40) { throw new IllegalArgumentException("Too short for a JPEG 2000 codestream"); }
		J2cDecoder decoder=new J2cDecoder(data);
		try { return decoder.run(maxDimension); }
		catch (EndOfData|ArrayIndexOutOfBoundsException e) { throw new IllegalArgumentException("Truncated JPEG 2000 main header",e); }
	}
	private Image run(int maxDimension) {
		p=0;
		if (u16()!=SOC) { throw new IllegalArgumentException("Not a raw JPEG 2000 codestream (missing SOC)"); }
		mainHeader();
		if (main.cod==null||main.qcd==null) { throw new IllegalArgumentException("Missing COD/QCD"); }
		tileParts();
		int minLevels=Integer.MAX_VALUE;
		for (int c=0;c<ncomp;c++) { minLevels=Math.min(minLevels,main.sp(c).nl); }
		int fullW=xsiz-xosiz,fullH=ysiz-yosiz;
		while (reduce<minLevels&&Math.max(fullW>>reduce,fullH>>reduce)>maxDimension) { reduce++; }
		int ox0=ceilShift(xosiz,reduce),oy0=ceilShift(yosiz,reduce),ox1=ceilShift(xsiz,reduce),oy1=ceilShift(ysiz,reduce);
		int width=ox1-ox0,height=oy1-oy0,comps=ncomp;
		if ((long)width*height*comps>MAX_AREA) { throw new Unsupported("Image too large to decode"); }
		float[][] planes=new float[comps][width*height];
		for (int index=0;index<tiles.length;index++) {
			Tile tile=tiles[index];
			if (tile==null||!tile.any) { truncated=true; continue; }
			decodeTile(index,tile,planes,ox0,oy0,width,height);
		}
		byte[] out=new byte[width*height*comps];
		for (int c=0;c<comps;c++) {
			double max=(1L<<depth[c])-1; double shift=signed[c]?0:(1L<<(depth[c]-1));
			for (int i=0;i<width*height;i++) {
				double v=planes[c][i]+shift; if (signed[c]) { v+=(1L<<(depth[c]-1)); }
				out[i*comps+c]=(byte)Math.max(0,Math.min(255,Math.round(Math.max(0,Math.min(max,v))*255.0/max)));
			}
		}
		return new Image(width,height,comps,out,truncated,fullW,fullH);
	}

	// ---------- marker parsing ----------
	private int u8() { if (p>=d.length) { throw new EndOfData(); } return d[p++]&255; }
	private int u16() { return u8()<<8|u8(); }
	private long u32() { return (long)u16()<<16|u16(); }

	private void mainHeader() {
		while (true) {
			int marker=u16();
			if (marker==SOT) { p-=2; return; }
			if (marker==EOC) { throw new IllegalArgumentException("Codestream has no tiles"); }
			int start=p,length=u16();
			if (length<2||start+length>d.length) { throw new EndOfData(); }
			switch (marker) {
				case SIZ: siz(); break;
				case COD: main.cod=cod(start+length,true,main); break;
				case COC: coc(start+length,main); break;
				case QCD: main.qcd=qcd(start+length); break;
				case QCC: qcc(start+length,main); break;
				case RGN: throw new Unsupported("Region-of-interest (RGN) is not supported");
				case POC: throw new Unsupported("Progression order changes (POC) are not supported");
				case PPM: throw new Unsupported("Packed packet headers (PPM) are not supported");
				default: break;
			}
			p=start+length;
		}
	}
	private void siz() {
		u16(); xsiz=(int)u32(); ysiz=(int)u32(); xosiz=(int)u32(); yosiz=(int)u32(); xtsiz=(int)u32(); ytsiz=(int)u32();
		xtosiz=(int)u32(); ytosiz=(int)u32(); ncomp=u16();
		if (xsiz<=0||ysiz<=0||xosiz<0||yosiz<0||xosiz>=xsiz||yosiz>=ysiz||xtsiz<=0||ytsiz<=0||xtosiz<0||ytosiz<0||
		    xtosiz>xosiz||ytosiz>yosiz||(long)xtosiz+xtsiz<=xosiz||(long)ytosiz+ytsiz<=yosiz||ncomp<1||ncomp>16384) {
			throw new IllegalArgumentException("Invalid SIZ geometry");
		}
		if ((long)(xsiz-xosiz)*(ysiz-yosiz)>MAX_AREA) { throw new Unsupported("Image too large to decode"); }
		if (ncomp>4) { throw new Unsupported("More than four components are not supported"); }
		depth=new int[ncomp]; signed=new boolean[ncomp]; xr=new int[ncomp]; yr=new int[ncomp];
		for (int c=0;c<ncomp;c++) {
			int s=u8(); signed[c]=(s&0x80)!=0; depth[c]=(s&0x7f)+1; xr[c]=u8(); yr[c]=u8();
			if (depth[c]>16) { throw new Unsupported("Component precision above 16 bits"); }
			if (xr[c]!=1||yr[c]!=1) { throw new Unsupported("Subsampled components are not supported"); }
		}
		tilesX=(int)(((long)xsiz-xtosiz+xtsiz-1)/xtsiz); tilesY=(int)(((long)ysiz-ytosiz+ytsiz-1)/ytsiz);
		if ((long)tilesX*tilesY>65535) { throw new IllegalArgumentException("Too many tiles"); }
		tiles=new Tile[tilesX*tilesY];
	}
	private Spcod spcod(int end,boolean precincts) {
		Spcod s=new Spcod(); s.nl=u8(); s.xcb=u8()+2; s.ycb=u8()+2; s.style=u8(); int transform=u8(); s.reversible=transform==1;
		if (s.nl>32||s.xcb>10||s.ycb>10||s.xcb+s.ycb>12||(transform!=0&&transform!=1)) { throw new IllegalArgumentException("Invalid SPcod"); }
		if ((s.style&0x01)!=0) { throw new Unsupported("Selective arithmetic coding bypass is not supported"); }
		s.ppx=new int[s.nl+1]; s.ppy=new int[s.nl+1];
		for (int r=0;r<=s.nl;r++) {
			if (precincts) { int v=u8(); s.ppx[r]=v&15; s.ppy[r]=v>>4; if (r>0&&(s.ppx[r]==0||s.ppy[r]==0)) { throw new IllegalArgumentException("Invalid precinct size"); } }
			else { s.ppx[r]=15; s.ppy[r]=15; }
		}
		return s;
	}
	private Cod cod(int end,boolean main,Params target) {
		int scod=u8(); Cod c=new Cod(); c.sop=(scod&2)!=0; c.eph=(scod&4)!=0; c.prog=u8(); c.layers=u16(); c.mct=u8();
		if (c.prog>4||c.layers<1||c.mct>1) { throw new IllegalArgumentException("Invalid COD"); }
		c.sp=spcod(end,(scod&1)!=0); return c;
	}
	private void coc(int end,Params target) {
		int comp=ncomp<257?u8():u16(); int scoc=u8(); if (comp>=ncomp) { throw new IllegalArgumentException("COC component"); }
		target.coc.put(comp,spcod(end,(scoc&1)!=0));
	}
	private Qcd qcd(int end) {
		Qcd q=new Qcd(); int s=u8(); q.style=s&31; q.guard=s>>5;
		if (q.style>2) { throw new IllegalArgumentException("Invalid quantization style"); }
		int count=q.style==0?end-p:(end-p)/2;
		if (count<1||count>97) { throw new IllegalArgumentException("Invalid QCD"); }
		q.exp=new int[count]; q.mant=new int[count];
		for (int i=0;i<count;i++) {
			if (q.style==0) { q.exp[i]=u8()>>3; }
			else { int v=u16(); q.exp[i]=v>>11; q.mant[i]=v&0x7ff; }
		}
		return q;
	}
	private void qcc(int end,Params target) {
		int comp=ncomp<257?u8():u16(); if (comp>=ncomp) { throw new IllegalArgumentException("QCC component"); }
		target.qcc.put(comp,qcd(end));
	}
	private void tileParts() {
		while (p+12<=d.length) {
			int marker=u16();
			if (marker==EOC) { return; }
			if (marker!=SOT) { truncated=true; return; }
			int start=p-2; u16(); int index=u16(); long psot=u32(); u8(); u8();
			if (index>=tiles.length) { throw new IllegalArgumentException("Tile index out of range"); }
			Tile tile=tiles[index]; if (tile==null) { tile=new Tile(); tile.params=main.copy(); tiles[index]=tile; }
			long end=psot==0?(d.length>=2&&(d[d.length-2]&255)==0xFF&&(d[d.length-1]&255)==0xD9?d.length-2:d.length):start+psot;
			if (end>d.length||end<p) { end=d.length; truncated=true; }
			boolean sod=false;
			try {
				while (p<end) {
					int m=u16();
					if (m==SOD) { sod=true; break; }
					int segStart=p,length=u16();
					if (length<2||segStart+length>d.length) { throw new EndOfData(); }
					switch (m) {
						case COD: { Cod c=cod(segStart+length,false,tile.params); tile.params.cod=c; tile.params.coc.clear(); break; }
						case COC: coc(segStart+length,tile.params); break;
						case QCD: tile.params.qcd=qcd(segStart+length); tile.params.qcc.clear(); break;
						case QCC: qcc(segStart+length,tile.params); break;
						case RGN: throw new Unsupported("Region-of-interest (RGN) is not supported");
						case POC: throw new Unsupported("Progression order changes (POC) are not supported");
						case PPT: throw new Unsupported("Packed packet headers (PPT) are not supported");
						default: break;
					}
					p=segStart+length;
				}
			} catch (EndOfData e) { truncated=true; p=d.length; return; }
			if (!sod) { truncated=true; return; }
			int stop=(int)Math.min(end,d.length);
			if (stop>p) { tile.stream.write(d,p,stop-p); tile.any=true; }
			p=stop;
		}
	}

	// ---------- tile geometry ----------
	private static long ceilShift(long v,int s) { return (v+(1L<<s)-1)>>s; }
	private static int ceilShift(int v,int s) { return (int)(((long)v+(1L<<s)-1)>>s); }
	private static int floorShift(int v,int s) { return v>>s; }

	private static final class CodeBlock {
		int x0,y0,x1,y1; boolean seen; int zbp,lblock=3,passes;
		final List<ByteArrayOutputStream> segs=new ArrayList<>(); final List<Integer> segPasses=new ArrayList<>();
	}
	private static final class PBand { int cbw,cbh; CodeBlock[] blocks=new CodeBlock[0]; TagTree incl,zbp; }
	private static final class Precinct { PBand[] bands; }
	private static final class Band {
		int type,x0,y0,x1,y1,qIndex; float[] data;
		int width() { return Math.max(0,x1-x0); } int height() { return Math.max(0,y1-y0); }
	}
	private static final class Res { int x0,y0,x1,y1,ppx,ppy,pw,ph; Band[] bands; Precinct[] precincts; }
	private static final class TileComp { int x0,y0,x1,y1; Res[] res; Spcod sp; Qcd q; }

	private void decodeTile(int index,Tile tile,float[][] planes,int ox0,int oy0,int width,int height) {
		Params params=tile.params; Cod cod=params.cod;
		int tx=index%tilesX,ty=index/tilesX;
		int tx0=Math.max(xtosiz+tx*xtsiz,xosiz),ty0=Math.max(ytosiz+ty*ytsiz,yosiz);
		int tx1=(int)Math.min((long)xtosiz+(long)(tx+1)*xtsiz,xsiz),ty1=(int)Math.min((long)ytosiz+(long)(ty+1)*ytsiz,ysiz);
		int comps=ncomp; TileComp[] tc=new TileComp[comps];
		for (int c=0;c<comps;c++) {
			TileComp t=new TileComp(); t.sp=params.sp(c); t.q=params.q(c);
			t.x0=ceilShift(tx0,0); t.y0=ty0; t.x1=tx1; t.y1=ty1; // component sampling is 1:1 for decoded components
			build(t); tc[c]=t;
		}
		byte[] stream=tile.stream.toByteArray();
		try { packets(stream,cod,tc,tx0,ty0,tx1,ty1); } catch (EndOfData e) { truncated=true; }
		int usable=ncomp;
		float[][] outputs=new float[usable][];
		int rw=0,rh=0,rx0=0,ry0=0;
		for (int c=0;c<usable;c++) {
			TileComp t=tc[c]; int target=t.sp.nl-reduce;
			if (target<0) { throw new Unsupported("Resolution reduction exceeds decomposition levels"); }
			Res last=t.res[target]; rx0=last.x0; ry0=last.y0; rw=last.x1-last.x0; rh=last.y1-last.y0;
			outputs[c]=reconstruct(t,target,depth[c]);
		}
		if (cod.mct==1&&usable>=3) {
			boolean reversible=tc[0].sp.reversible;
			for (int i=0;i<rw*rh;i++) {
				float y0=outputs[0][i],y1=outputs[1][i],y2=outputs[2][i];
				if (reversible) { float g=y0-(float)Math.floor((y2+y1)/4.0); outputs[0][i]=y2+g; outputs[1][i]=g; outputs[2][i]=y1+g; }
				else { outputs[0][i]=(float)(y0+1.402*y2); outputs[1][i]=(float)(y0-0.34413*y1-0.71414*y2); outputs[2][i]=(float)(y0+1.772*y1); }
			}
		}
		for (int c=0;c<usable;c++) {
			for (int y=0;y<rh;y++) {
				int oy=ry0+y-oy0; if (oy<0||oy>=height) { continue; }
				for (int x=0;x<rw;x++) {
					int ox=rx0+x-ox0; if (ox<0||ox>=width) { continue; }
					planes[c][oy*width+ox]=outputs[c][y*rw+x];
				}
			}
		}
	}
	private void build(TileComp t) {
		t.res=new Res[t.sp.nl+1];
		for (int r=0;r<=t.sp.nl;r++) { t.res[r]=resolution(t,r); }
	}
	private Res resolution(TileComp t,int r) {
		Spcod sp=t.sp; int nl=sp.nl,lev=nl-r; Res res=new Res();
		res.x0=ceilShift(t.x0,lev); res.y0=ceilShift(t.y0,lev); res.x1=ceilShift(t.x1,lev); res.y1=ceilShift(t.y1,lev);
		res.ppx=sp.ppx[r]; res.ppy=sp.ppy[r];
		boolean empty=res.x1<=res.x0||res.y1<=res.y0;
		res.pw=empty?0:ceilShift(res.x1,res.ppx)-floorShift(res.x0,res.ppx);
		res.ph=empty?0:ceilShift(res.y1,res.ppy)-floorShift(res.y0,res.ppy);
		if ((long)res.pw*res.ph>1_000_000) { throw new Unsupported("Too many precincts"); }
		int[] types=r==0?new int[]{0}:new int[]{1,2,3};
		res.bands=new Band[types.length];
		for (int i=0;i<types.length;i++) {
			Band b=new Band(); b.type=types[i]; b.qIndex=r==0?0:3*(r-1)+types[i];
			if (r==0) { b.x0=res.x0; b.y0=res.y0; b.x1=res.x1; b.y1=res.y1; }
			else {
				int nb=nl-r+1; int xob=(b.type==1||b.type==3)?1:0,yob=(b.type==2||b.type==3)?1:0;
				b.x0=(int)ceilShift((long)t.x0-((long)(1<<(nb-1))*xob),nb); b.x1=(int)ceilShift((long)t.x1-((long)(1<<(nb-1))*xob),nb);
				b.y0=(int)ceilShift((long)t.y0-((long)(1<<(nb-1))*yob),nb); b.y1=(int)ceilShift((long)t.y1-((long)(1<<(nb-1))*yob),nb);
			}
			res.bands[i]=b;
		}
		res.precincts=new Precinct[res.pw*res.ph];
		for (int k=0;k<res.precincts.length;k++) {
			Precinct pr=new Precinct(); pr.bands=new PBand[types.length];
			int pxAbs=floorShift(res.x0,res.ppx)+k%res.pw,pyAbs=floorShift(res.y0,res.ppy)+k/res.pw;
			for (int i=0;i<types.length;i++) {
				Band b=res.bands[i]; PBand pb=new PBand(); pr.bands[i]=pb;
				int sx=r==0?res.ppx:res.ppx-1,sy=r==0?res.ppy:res.ppy-1;
				long bx0=Math.max(b.x0,(long)pxAbs<<sx),bx1=Math.min(b.x1,(long)(pxAbs+1)<<sx);
				long by0=Math.max(b.y0,(long)pyAbs<<sy),by1=Math.min(b.y1,(long)(pyAbs+1)<<sy);
				if (bx1<=bx0||by1<=by0) { pb.incl=new TagTree(0,0); pb.zbp=new TagTree(0,0); continue; }
				int xcb=Math.min(sp.xcb,sx),ycb=Math.min(sp.ycb,sy);
				int ix0=(int)(bx0>>xcb),ix1=(int)((bx1+(1L<<xcb)-1)>>xcb),iy0=(int)(by0>>ycb),iy1=(int)((by1+(1L<<ycb)-1)>>ycb);
				pb.cbw=ix1-ix0; pb.cbh=iy1-iy0; pb.blocks=new CodeBlock[pb.cbw*pb.cbh];
				for (int j=0;j<pb.cbh;j++) { for (int i2=0;i2<pb.cbw;i2++) {
					CodeBlock cb=new CodeBlock();
					cb.x0=(int)Math.max(bx0,(long)(ix0+i2)<<xcb); cb.x1=(int)Math.min(bx1,(long)(ix0+i2+1)<<xcb);
					cb.y0=(int)Math.max(by0,(long)(iy0+j)<<ycb); cb.y1=(int)Math.min(by1,(long)(iy0+j+1)<<ycb);
					pb.blocks[j*pb.cbw+i2]=cb;
				} }
				pb.incl=new TagTree(pb.cbw,pb.cbh); pb.zbp=new TagTree(pb.cbw,pb.cbh);
			}
			res.precincts[k]=pr;
		}
		return res;
	}

	// ---------- tier-2: packets ----------
	private record Packet(int layer,int res,int comp,int precinct) {}
	private record PrecinctKey(int res,int comp,int precinct,long x,long y) {}
	private List<Packet> order(Cod cod,TileComp[] tc,int tx0,int ty0) {
		int comps=ncomp; int maxRes=0;
		for (int c=0;c<comps;c++) { maxRes=Math.max(maxRes,tc[c].sp.nl+1); }
		List<Packet> list=new ArrayList<>(); int layers=cod.layers;
		switch (cod.prog) {
			case 0:
				for (int l=0;l<layers;l++) { for (int r=0;r<maxRes;r++) { for (int c=0;c<comps;c++) {
					if (r<tc[c].res.length) { for (int k=0;k<tc[c].res[r].precincts.length;k++) { list.add(new Packet(l,r,c,k)); } }
				} } }
				return list;
			case 1:
				for (int r=0;r<maxRes;r++) { for (int l=0;l<layers;l++) { for (int c=0;c<comps;c++) {
					if (r<tc[c].res.length) { for (int k=0;k<tc[c].res[r].precincts.length;k++) { list.add(new Packet(l,r,c,k)); } }
				} } }
				return list;
			default: {
				List<PrecinctKey> keys=new ArrayList<>();
				for (int c=0;c<comps;c++) { for (int r=0;r<tc[c].res.length;r++) {
					Res res=tc[c].res[r]; int lev=tc[c].sp.nl-r;
					for (int k=0;k<res.precincts.length;k++) {
						long pxAbs=floorShift(res.x0,res.ppx)+k%res.pw,pyAbs=floorShift(res.y0,res.ppy)+k/res.pw;
						long x=Math.max(tx0,(pxAbs<<res.ppx)<<lev),y=Math.max(ty0,(pyAbs<<res.ppy)<<lev);
						keys.add(new PrecinctKey(r,c,k,x,y));
					}
				} }
				Comparator<PrecinctKey> byPosition=Comparator.comparingLong(PrecinctKey::y).thenComparingLong(PrecinctKey::x);
				Comparator<PrecinctKey> comparator=switch (cod.prog) {
					case 2->Comparator.comparingInt(PrecinctKey::res).thenComparing(byPosition).thenComparingInt(PrecinctKey::comp).thenComparingInt(PrecinctKey::precinct);
					case 3->byPosition.thenComparingInt(PrecinctKey::comp).thenComparingInt(PrecinctKey::res).thenComparingInt(PrecinctKey::precinct);
					default->Comparator.comparingInt(PrecinctKey::comp).thenComparing(byPosition).thenComparingInt(PrecinctKey::res).thenComparingInt(PrecinctKey::precinct);
				};
				keys.sort(comparator);
				for (PrecinctKey key: keys) { for (int l=0;l<layers;l++) { list.add(new Packet(l,key.res(),key.comp(),key.precinct())); } }
				return list;
			}
		}
	}
	private void packets(byte[] s,Cod cod,TileComp[] tc,int tx0,int ty0,int tx1,int ty1) {
		int pos=0; boolean termall=false;
		for (Packet packet: order(cod,tc,tx0,ty0)) {
			if (pos>=s.length) { truncated=true; return; }
			TileComp comp=tc[packet.comp()]; Res res=comp.res[packet.res()]; Precinct precinct=res.precincts[packet.precinct()];
			termall=(comp.sp.style&0x04)!=0;
			if (cod.sop&&pos+6<=s.length&&(s[pos]&255)==0xFF&&(s[pos+1]&255)==0x91) { pos+=6; }
			BitReader br=new BitReader(s,pos);
			List<Object[]> contributions=new ArrayList<>();
			try {
				if (br.bit()==1) {
					for (PBand pb: precinct.bands) {
						for (int i=0;i<pb.blocks.length;i++) {
							CodeBlock cb=pb.blocks[i]; boolean included;
							if (!cb.seen) { included=pb.incl.decode(br,i,packet.layer()+1); } else { included=br.bit()==1; }
							if (!included) { continue; }
							if (!cb.seen) {
								int v=1; while (!pb.zbp.decode(br,i,v)) { v++; if (v>64) { throw new IllegalArgumentException("Invalid zero bit-plane count"); } }
								cb.zbp=v-1; cb.seen=true;
							}
							int passes=passes(br);
							while (br.bit()==1) { cb.lblock++; if (cb.lblock>32) { throw new IllegalArgumentException("Invalid Lblock"); } }
							int[] lengths;
							if (termall) { lengths=new int[passes]; for (int q=0;q<passes;q++) { lengths[q]=br.bits(cb.lblock); } }
							else { lengths=new int[]{br.bits(cb.lblock+(31-Integer.numberOfLeadingZeros(passes)))}; }
							contributions.add(new Object[]{cb,passes,lengths});
						}
					}
				}
				br.align();
			} catch (EndOfData e) { truncated=true; return; }
			pos=br.pos;
			if (cod.eph) {
				if (pos+2<=s.length&&(s[pos]&255)==0xFF&&(s[pos+1]&255)==0x92) { pos+=2; }
			}
			for (Object[] c: contributions) {
				CodeBlock cb=(CodeBlock)c[0]; int passes=(Integer)c[1]; int[] lengths=(int[])c[2];
				if (termall) {
					for (int q=0;q<passes;q++) {
						if (pos+lengths[q]>s.length) { truncated=true; return; }
						ByteArrayOutputStream seg=new ByteArrayOutputStream(); seg.write(s,pos,lengths[q]); pos+=lengths[q];
						cb.segs.add(seg); cb.segPasses.add(1); cb.passes++;
					}
				} else {
					if (pos+lengths[0]>s.length) { truncated=true; return; }
					if (cb.segs.isEmpty()) { cb.segs.add(new ByteArrayOutputStream()); cb.segPasses.add(0); }
					cb.segs.get(0).write(s,pos,lengths[0]); pos+=lengths[0];
					cb.segPasses.set(0,cb.segPasses.get(0)+passes); cb.passes+=passes;
				}
			}
		}
	}
	private static int passes(BitReader br) {
		if (br.bit()==0) { return 1; }
		if (br.bit()==0) { return 2; }
		int n=br.bits(2); if (n!=3) { return 3+n; }
		n=br.bits(5); if (n!=31) { return 6+n; }
		return 37+br.bits(7);
	}

	private static final class BitReader {
		final byte[] s; int pos,buf,ct;
		BitReader(byte[] s,int pos) { this.s=s; this.pos=pos; }
		private void next() {
			buf=(buf<<8)&0xffff; ct=buf==0xff00?7:8;
			if (pos>=s.length) { throw new EndOfData(); }
			buf|=s[pos++]&255;
		}
		int bit() { if (ct==0) { next(); } ct--; return (buf>>ct)&1; }
		int bits(int n) { int v=0; for (int i=0;i<n;i++) { v=v<<1|bit(); } return v; }
		void align() { if ((buf&0xff)==0xff) { next(); } ct=0; }
	}
	private static final class TagTree {
		final int levels; final int[] w,h; final int[][] value,low;
		TagTree(int width,int height) {
			if (width==0||height==0) { levels=0; w=h=new int[0]; value=low=new int[0][]; return; }
			List<int[]> dims=new ArrayList<>(); int cw=width,ch=height;
			dims.add(new int[]{cw,ch});
			while (cw>1||ch>1) { cw=(cw+1)/2; ch=(ch+1)/2; dims.add(new int[]{cw,ch}); }
			levels=dims.size(); w=new int[levels]; h=new int[levels]; value=new int[levels][]; low=new int[levels][];
			for (int i=0;i<levels;i++) {
				w[i]=dims.get(i)[0]; h[i]=dims.get(i)[1]; value[i]=new int[w[i]*h[i]]; low[i]=new int[w[i]*h[i]];
				Arrays.fill(value[i],Integer.MAX_VALUE);
			}
		}
		/** True when the leaf value is below the threshold (decoding just enough bits to know). */
		boolean decode(BitReader br,int leaf,int threshold) {
			int x=leaf%w[0],y=leaf/w[0]; int lowest=0;
			for (int level=levels-1;level>=0;level--) {
				int idx=(y>>level)*w[level]+(x>>level);
				if (lowest>low[level][idx]) { low[level][idx]=lowest; } else { lowest=low[level][idx]; }
				while (lowest<threshold&&lowest<value[level][idx]) {
					if (br.bit()==1) { value[level][idx]=lowest; } else { lowest++; }
				}
				low[level][idx]=lowest;
			}
			return value[0][y*w[0]+x]<threshold;
		}
	}

	// ---------- tier-1: code-block decoding ----------
	private static final int[] QE={0x5601,0x3401,0x1801,0x0AC1,0x0521,0x0221,0x5601,0x5401,0x4801,0x3801,0x3001,0x2401,0x1C01,0x1601,
		0x5601,0x5401,0x5101,0x4801,0x3801,0x3401,0x3001,0x2801,0x2401,0x2201,0x1C01,0x1801,0x1601,0x1401,0x1201,0x1101,0x0AC1,0x09C1,
		0x08A1,0x0521,0x0441,0x02A1,0x0221,0x0141,0x0111,0x0085,0x0049,0x0025,0x0015,0x0009,0x0005,0x0001,0x5601};
	private static final int[] NMPS={1,2,3,4,5,38,7,8,9,10,11,12,13,29,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31,32,33,34,35,36,37,38,39,40,41,42,43,44,45,45,46};
	private static final int[] NLPS={1,6,9,12,29,33,6,14,14,14,17,18,20,21,14,14,15,16,17,18,19,19,20,21,22,23,24,25,26,27,28,29,30,31,32,33,34,35,36,37,38,39,40,41,42,43,46};
	private static final boolean[] SWITCH=new boolean[47];
	static { SWITCH[0]=true; SWITCH[6]=true; SWITCH[14]=true; }

	private static final class Mq {
		byte[] data; int start,end,bp,ct; long c; int a;
		final int[] state=new int[19],mps=new int[19];
		void resetContexts() { Arrays.fill(state,0); Arrays.fill(mps,0); state[0]=4; state[17]=3; state[18]=46; }
		void init(byte[] bytes) {
			data=bytes; start=0; end=bytes.length; bp=0;
			c=(end==0?0xff:b(0))<<16; bytein(); c<<=7; ct-=7; a=0x8000;
		}
		private int b(int i) { return i<end?data[i]&255:0xff; }
		private void bytein() {
			if (b(bp)==0xff) {
				if (b(bp+1)>0x8f) { c+=0xff00; ct=8; }
				else { bp++; c+=(long)b(bp)<<9; ct=7; }
			} else { bp++; c+=(long)b(bp)<<8; ct=8; }
		}
		int decode(int cx) {
			int qe=QE[state[cx]],dbit;
			a-=qe;
			if ((c>>>16)<qe) {
				if (a<qe) { dbit=mps[cx]; state[cx]=NMPS[state[cx]]; }
				else { dbit=1-mps[cx]; if (SWITCH[state[cx]]) { mps[cx]=1-mps[cx]; } state[cx]=NLPS[state[cx]]; }
				a=qe; renorm();
			} else {
				c-=(long)qe<<16;
				if ((a&0x8000)==0) {
					if (a<qe) { dbit=1-mps[cx]; if (SWITCH[state[cx]]) { mps[cx]=1-mps[cx]; } state[cx]=NLPS[state[cx]]; }
					else { dbit=mps[cx]; state[cx]=NMPS[state[cx]]; }
					renorm();
				} else { dbit=mps[cx]; }
			}
			return dbit;
		}
		private void renorm() { do { if (ct==0) { bytein(); } a<<=1; c<<=1; ct--; } while ((a&0x8000)==0); }
	}

	/** Decode one code-block into signed values in quantizer-index units (including the mid-point reconstruction offset). */
	private static float[] decodeBlock(CodeBlock cb,int orient,int mb,int style,boolean reversible,Mq mq) {
		int w=cb.x1-cb.x0,h=cb.y1-cb.y0; float[] out=new float[w*h];
		int planes=mb-cb.zbp;
		if (cb.passes==0||planes<=0) { return out; }
		if (planes>30) { throw new Unsupported("Code-block bit-plane depth above 30"); }
		int stride=w+2; int size=stride*(h+2);
		byte[] sig=new byte[size],neg=new byte[size],vis=new byte[size],ref=new byte[size],last=new byte[size]; int[] mag=new int[size];
		boolean termall=(style&0x04)!=0,reset=(style&0x02)!=0,vcausal=(style&0x08)!=0,segsym=(style&0x20)!=0;
		mq.resetContexts();
		int segIndex=0,remainingInSeg=0;
		for (int pass=0;pass<cb.passes;pass++) {
			if (remainingInSeg==0) {
				if (segIndex>=cb.segs.size()) { break; }
				mq.init(cb.segs.get(segIndex).toByteArray()); remainingInSeg=cb.segPasses.get(segIndex); segIndex++;
			}
			remainingInSeg--;
			int type,plane;
			if (pass==0) { type=2; plane=planes-1; } else { int q=(pass-1)/3; plane=planes-2-q; type=(pass-1)%3; }
			if (plane<0) { break; }
			switch (type) {
				case 0: significance(mq,w,h,stride,sig,neg,vis,ref,mag,last,plane,orient,vcausal); break;
				case 1: refinement(mq,w,h,stride,sig,neg,vis,ref,mag,last,plane,vcausal); break;
				default:
					cleanup(mq,w,h,stride,sig,neg,vis,ref,mag,last,plane,orient,vcausal);
					if (segsym) { for (int i=0;i<4;i++) { mq.decode(18); } }
					Arrays.fill(vis,(byte)0);
			}
			if (reset) { mq.resetContexts(); }
		}
		for (int y=0;y<h;y++) { for (int x=0;x<w;x++) {
			int i=(y+1)*stride+x+1; if (sig[i]==0) { continue; }
			double v=mag[i]; int lp=last[i];
			v+=reversible?(1<<lp)>>1:(1<<lp)/2.0;
			out[y*w+x]=(float)(neg[i]!=0?-v:v);
		} }
		return out;
	}
	private static int zc(byte[] sig,int i,int stride,int orient,boolean below) {
		int hh=sig[i-1]+sig[i+1],vv=sig[i-stride]+(below?sig[i+stride]:0);
		int dd=sig[i-stride-1]+sig[i-stride+1]+(below?sig[i+stride-1]+sig[i+stride+1]:0);
		if (orient==1) { int t=hh; hh=vv; vv=t; }
		if (orient==3) {
			int hv=hh+vv;
			if (dd>=3) { return 8; }
			if (dd==2) { return hv>=1?7:6; }
			if (dd==1) { return hv>=2?5:hv==1?4:3; }
			return hv>=2?2:hv==1?1:0;
		}
		if (hh==2) { return 8; }
		if (hh==1) { return vv>=1?7:dd>=1?6:5; }
		if (vv==2) { return 4; }
		if (vv==1) { return 3; }
		return dd>=2?2:dd==1?1:0;
	}
	private static void decodeSign(Mq mq,byte[] sig,byte[] neg,int i,int stride,boolean below) {
		int hc=contribution(sig,neg,i-1)+contribution(sig,neg,i+1),vc=contribution(sig,neg,i-stride)+(below?contribution(sig,neg,i+stride):0);
		hc=Math.max(-1,Math.min(1,hc)); vc=Math.max(-1,Math.min(1,vc));
		int ctx,xor=0;
		if (hc==1) { ctx=vc==1?13:vc==0?12:11; }
		else if (hc==0) { ctx=vc==0?9:10; xor=vc==-1?1:0; }
		else { ctx=vc==1?11:vc==0?12:13; xor=1; }
		neg[i]=(byte)(mq.decode(ctx)^xor);
	}
	private static int contribution(byte[] sig,byte[] neg,int i) { return sig[i]==0?0:neg[i]!=0?-1:1; }
	private static void significance(Mq mq,int w,int h,int stride,byte[] sig,byte[] neg,byte[] vis,byte[] ref,int[] mag,byte[] last,int plane,int orient,boolean vcausal) {
		for (int y0=0;y0<h;y0+=4) { for (int x=0;x<w;x++) { for (int y=y0;y<Math.min(h,y0+4);y++) {
			int i=(y+1)*stride+x+1; boolean below=!(vcausal&&(y&3)==3);
			if (sig[i]!=0) { continue; }
			int ctx=zc(sig,i,stride,orient,below); if (ctx==0) { continue; }
			vis[i]=1;
			if (mq.decode(ctx)==1) { decodeSign(mq,sig,neg,i,stride,below); sig[i]=1; mag[i]|=1<<plane; last[i]=(byte)plane; }
		} } }
	}
	private static void refinement(Mq mq,int w,int h,int stride,byte[] sig,byte[] neg,byte[] vis,byte[] ref,int[] mag,byte[] last,int plane,boolean vcausal) {
		for (int y0=0;y0<h;y0+=4) { for (int x=0;x<w;x++) { for (int y=y0;y<Math.min(h,y0+4);y++) {
			int i=(y+1)*stride+x+1; if (sig[i]==0||vis[i]!=0) { continue; }
			boolean below=!(vcausal&&(y&3)==3);
			int ctx;
			if (ref[i]!=0) { ctx=16; }
			else {
				int n=sig[i-1]+sig[i+1]+sig[i-stride]+sig[i-stride-1]+sig[i-stride+1]+(below?sig[i+stride]+sig[i+stride-1]+sig[i+stride+1]:0);
				ctx=n==0?14:15;
			}
			if (mq.decode(ctx)==1) { mag[i]|=1<<plane; }
			ref[i]=1; last[i]=(byte)plane;
		} } }
	}
	private static void cleanup(Mq mq,int w,int h,int stride,byte[] sig,byte[] neg,byte[] vis,byte[] ref,int[] mag,byte[] last,int plane,int orient,boolean vcausal) {
		for (int y0=0;y0<h;y0+=4) { for (int x=0;x<w;x++) {
			int startRow=y0; boolean runMode=false;
			if (y0+4<=h) {
				runMode=true;
				for (int y=y0;y<y0+4;y++) {
					int i=(y+1)*stride+x+1;
					if (sig[i]!=0||vis[i]!=0||zc(sig,i,stride,orient,!(vcausal&&(y&3)==3))!=0) { runMode=false; break; }
				}
			}
			if (runMode) {
				if (mq.decode(17)==0) { continue; }
				int first=mq.decode(18)<<1|mq.decode(18);
				int y=y0+first; int i=(y+1)*stride+x+1;
				decodeSign(mq,sig,neg,i,stride,!(vcausal&&(y&3)==3)); sig[i]=1; mag[i]|=1<<plane; last[i]=(byte)plane;
				startRow=y+1;
			}
			for (int y=startRow;y<Math.min(h,y0+4);y++) {
				int i=(y+1)*stride+x+1; if (sig[i]!=0||vis[i]!=0) { continue; }
				boolean below=!(vcausal&&(y&3)==3);
				if (mq.decode(zc(sig,i,stride,orient,below))==1) { decodeSign(mq,sig,neg,i,stride,below); sig[i]=1; mag[i]|=1<<plane; last[i]=(byte)plane; }
			}
		} }
	}

	// ---------- dequantisation and inverse wavelet transform ----------
	private float[] reconstruct(TileComp t,int target,int bitDepth) {
		Spcod sp=t.sp; Qcd q=t.q; Mq mq=new Mq(); float[] ll=null; int llW=0,llH=0;
		for (int r=0;r<=target;r++) {
			Res res=t.res[r]; int rw=Math.max(0,res.x1-res.x0),rh=Math.max(0,res.y1-res.y0);
			for (int bandIndex=0;bandIndex<res.bands.length;bandIndex++) {
				Band b=res.bands[bandIndex];
				int bw=b.width(),bh=b.height(); b.data=new float[bw*bh];
				if (bw==0||bh==0) { continue; }
				int exp,mant=0;
				if (q.style==1) { exp=q.exp[0]-(r==0?0:r-1); mant=q.mant[0]; }
				else {
					if (b.qIndex>=q.exp.length) { throw new IllegalArgumentException("Quantization parameters missing for subband"); }
					exp=q.exp[b.qIndex]; mant=q.style==2?q.mant[b.qIndex]:0;
				}
				int mb=q.guard+exp-1;
				double step=1;
				if (!sp.reversible) {
					int gain=b.type==0?0:b.type==3?2:1;
					step=Math.pow(2,bitDepth+gain-exp)*(1+mant/2048.0);
				}
				int orient=b.type;
				for (Precinct pr: res.precincts) {
					PBand pb=pr.bands[bandIndex];
					for (CodeBlock cb: pb.blocks) {
						float[] values=decodeBlock(cb,orient,mb,sp.style,sp.reversible,mq);
						int cw=cb.x1-cb.x0,ch=cb.y1-cb.y0;
						for (int y=0;y<ch;y++) { for (int x=0;x<cw;x++) {
							b.data[(cb.y0-b.y0+y)*bw+(cb.x0-b.x0+x)]=(float)(values[y*cw+x]*step);
						} }
						cb.segs.clear();
					}
				}
			}
			if (r==0) { ll=res.bands[0].data; llW=rw; llH=rh; continue; }
			float[] next=new float[rw*rh];
			for (int y=0;y<rh;y++) { for (int x=0;x<rw;x++) {
				int ax=res.x0+x,ay=res.y0+y; boolean hx=(ax&1)!=0,hy=(ay&1)!=0;
				Band src=!hx&&!hy?null:hx&&!hy?res.bands[0]:!hx?res.bands[1]:res.bands[2];
				int u=hx?(ax-1)>>1:ax>>1,v=hy?(ay-1)>>1:ay>>1;
				if (src==null) {
					Res prev=t.res[r-1]; next[y*rw+x]=ll[(v-prev.y0)*llW+(u-prev.x0)];
				} else { next[y*rw+x]=src.data[(v-src.y0)*src.width()+(u-src.x0)]; }
			} }
			synthesize(next,rw,rh,res.x0,res.y0,sp.reversible);
			ll=next; llW=rw; llH=rh;
		}
		for (Res res: t.res) { for (Band b: res.bands) { b.data=null; } }
		return ll;
	}
	private static void synthesize(float[] a,int w,int h,int x0,int y0,boolean reversible) {
		float[] line=new float[Math.max(w,h)];
		for (int y=0;y<h;y++) {
			System.arraycopy(a,y*w,line,0,w); lift(line,w,x0,reversible); System.arraycopy(line,0,a,y*w,w);
		}
		for (int x=0;x<w;x++) {
			for (int y=0;y<h;y++) { line[y]=a[y*w+x]; }
			lift(line,h,y0,reversible);
			for (int y=0;y<h;y++) { a[y*w+x]=line[y]; }
		}
	}
	private static int mirror(int i,int n) {
		if (n==1) { return 0; }
		while (i<0||i>=n) { if (i<0) { i=-i; } if (i>=n) { i=2*(n-1)-i; } }
		return i;
	}
	private static void lift(float[] a,int n,int i0,boolean reversible) {
		if (n==0) { return; }
		if (n==1) { if ((i0&1)!=0) { a[0]/=2; } return; }
		int first=(i0&1)==0?0:1; // index of the first low-pass (even absolute coordinate) sample
		if (reversible) {
			for (int k=first;k<n;k+=2) { a[k]-=(float)Math.floor((a[mirror(k-1,n)]+a[mirror(k+1,n)]+2)/4.0); }
			for (int k=1-first;k<n;k+=2) { a[k]+=(float)Math.floor((a[mirror(k-1,n)]+a[mirror(k+1,n)])/2.0); }
			return;
		}
		final double alpha=-1.586134342059924,beta=-0.052980118572961,gamma=0.882911075530934,delta=0.443506852043971,kk=1.230174104914001;
		for (int k=first;k<n;k+=2) { a[k]*=(float)kk; }
		for (int k=1-first;k<n;k+=2) { a[k]/=(float)kk; }
		for (int k=first;k<n;k+=2) { a[k]-=(float)(delta*(a[mirror(k-1,n)]+a[mirror(k+1,n)])); }
		for (int k=1-first;k<n;k+=2) { a[k]-=(float)(gamma*(a[mirror(k-1,n)]+a[mirror(k+1,n)])); }
		for (int k=first;k<n;k+=2) { a[k]-=(float)(beta*(a[mirror(k-1,n)]+a[mirror(k+1,n)])); }
		for (int k=1-first;k<n;k+=2) { a[k]-=(float)(alpha*(a[mirror(k-1,n)]+a[mirror(k+1,n)])); }
	}
}
