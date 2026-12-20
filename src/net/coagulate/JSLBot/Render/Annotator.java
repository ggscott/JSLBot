package net.coagulate.JSLBot.Render;

import java.awt.*;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Locale;

/** Draws labels, axis gizmos and status banners onto rendered views. Uses only shapes and the built-in bitmap font. */
final class Annotator {
	private Annotator() {}
	static { if (System.getProperty("java.awt.headless")==null) { System.setProperty("java.awt.headless","true"); } }
	static final int HEADER=76,FOOTER=44;
	private static final int WHITE=0xffffffff,DIM=0xffc9d1dc,PANEL=0xff141820;
	private static final String[] WORLD_NAMES={"EAST","NORTH","UP"};

	record TileInfo(int index,int total,String title,double[][] basis,double[][] rootMatrix,double[] euler,
	                ObjectRenderer.Scene scene,double scale,String banner,String status,boolean tint,String frame,double[] span) {}

	static BufferedImage tile(BufferedImage viewport,TileInfo info) {
		int w=viewport.getWidth(),vh=viewport.getHeight();
		BufferedImage out=new BufferedImage(w,vh+HEADER+FOOTER,BufferedImage.TYPE_INT_RGB);
		Graphics2D g=out.createGraphics();
		g.setColor(new Color(PANEL)); g.fillRect(0,0,out.getWidth(),out.getHeight());
		g.drawImage(viewport,0,HEADER,null);
		g.dispose();
		BufferedImage view=out.getSubimage(0,HEADER,w,vh);
		double[] right=info.basis()[0],up=info.basis()[1],toward=info.basis()[2];
		double[][] inverse=ObjectRenderer.transpose(info.rootMatrix());
		// header
		BitmapFont.draw(out,6,5,"VIEW "+info.index()+"/"+info.total()+": "+info.title(),2,WHITE);
		BitmapFont.draw(out,6,24,"CAMERA ON WORLD "+vector(toward)+" / ROOT "+vector(ObjectRenderer.multiply(inverse,toward))+" SIDE",1,DIM);
		BitmapFont.draw(out,6,35,"IMAGE RIGHT: "+direction(right,inverse)+"   IMAGE UP: "+direction(up,inverse),1,DIM);
		double[][] m=info.rootMatrix();
		BitmapFont.draw(out,6,46,"ROOT AXES IN WORLD: +X"+vector(ObjectRenderer.column(m,0))+" +Y"+vector(ObjectRenderer.column(m,1))+" +Z"+vector(ObjectRenderer.column(m,2)),1,DIM);
		BitmapFont.draw(out,6,57,"ROOT ROT EULER <"+f1(info.euler()[0])+","+f1(info.euler()[1])+","+f1(info.euler()[2])+"> DEG  "+clip(info.scene().name(),18)+
			"  ROOT "+info.scene().root().substring(0,8),1,DIM);
		BitmapFont.draw(out,6,68,"WORLD AXES: +X EAST, +Y NORTH, +Z UP",1,0xff8fb8ff);
		// viewport overlays
		edgeLabels(view,right,up,inverse);
		gizmo(view,right,up,toward,m);
		// footer
		boolean complete=info.status().equals("complete");
		Graphics2D f=out.createGraphics();
		f.setColor(complete?new Color(30,120,50):new Color(190,120,10)); f.fillRect(0,HEADER+vh,w,20); f.dispose();
		BitmapFont.draw(out,6,HEADER+vh+3,clip(info.banner(),Math.max(10,w/12-1)),2,WHITE);
		scaleBar(out,6,HEADER+vh+27,info.scale());
		BitmapFont.draw(out,w/2-30,HEADER+vh+25,info.tint()?"MAGENTA = BACK-FACING SURFACE":"BACK FACES CULLED",1,info.tint()?0xffe070e0:DIM);
		BitmapFont.draw(out,w/2-30,HEADER+vh+35,"FIXED MODEL, ORTHO CAMERA, NO EXPORT",1,DIM);
		return out;
	}

	private static void edgeLabels(BufferedImage view,double[] right,double[] up,double[][] inverse) {
		int w=view.getWidth(),h=view.getHeight();
		String r=edge(right,inverse),l=edge(neg(right),inverse),t=edge(up,inverse),b=edge(neg(up),inverse);
		if (!r.isEmpty()) { BitmapFont.label(view,w-BitmapFont.width(r,1)-6,h/2-4,r,1,WHITE,0xcc000000|PANEL); }
		if (!l.isEmpty()) { BitmapFont.label(view,6,h/2-4,l,1,WHITE,0xcc000000|PANEL); }
		if (!t.isEmpty()) { BitmapFont.label(view,w/2-BitmapFont.width(t,1)/2,6,t,1,WHITE,0xcc000000|PANEL); }
		if (!b.isEmpty()) { BitmapFont.label(view,w/2-BitmapFont.width(b,1)/2,h-14,b,1,WHITE,0xcc000000|PANEL); }
	}
	private static String edge(double[] world,double[][] inverse) {
		String a=axisName(world,false),b=axisName(ObjectRenderer.multiply(inverse,world),true);
		return a.isEmpty()?b:b.isEmpty()?a:a+" "+b;
	}
	/** Names an axis-aligned direction; empty when the direction is not close to an axis. */
	private static String axisName(double[] v,boolean root) {
		for (int axis=0;axis<3;axis++) {
			if (Math.abs(v[axis])>=0.94) {
				String sign=v[axis]>0?"+":"-",letter=String.valueOf("XYZ".charAt(axis));
				if (root) { return "ROOT "+sign+letter; }
				String[] names=v[axis]>0?WORLD_NAMES:new String[]{"WEST","SOUTH","DOWN"};
				return names[axis]+" "+sign+letter;
			}
		}
		return "";
	}
	private static String direction(double[] world,double[][] inverse) {
		String a=axisName(world,false),b=axisName(ObjectRenderer.multiply(inverse,world),true);
		String ws=a.isEmpty()?"WORLD "+vector(world):a;
		return b.isEmpty()?ws:ws+"/"+b;
	}
	private static void gizmo(BufferedImage view,double[] right,double[] up,double[] toward,double[][] root) {
		int length=Math.max(30,view.getWidth()/11),ox=length+22,oy=view.getHeight()-length-26;
		Graphics2D g=view.createGraphics();
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
		g.setColor(new Color(10,12,16,150)); g.fill(new Ellipse2D.Double(ox-length-14,oy-length-14,2*length+28,2*length+28));
		Color[] worldColours={new Color(255,80,80),new Color(90,230,90),new Color(100,150,255)};
		Color[] rootColours={new Color(255,200,60),new Color(60,230,230),new Color(255,130,255)};
		String[] worldLabels={"E +X","N +Y","UP +Z"},rootLabels={"RX","RY","RZ"};
		for (int pass=0;pass<2;pass++) {
			for (int axis=0;axis<3;axis++) {
				double[] vector=pass==0?ObjectRenderer.column(root,axis):new double[]{axis==0?1:0,axis==1?1:0,axis==2?1:0};
				double px=Camera.dot(vector,right),py=Camera.dot(vector,up),pz=Camera.dot(vector,toward);
				Color colour=pass==0?rootColours[axis]:worldColours[axis]; String label=pass==0?rootLabels[axis]:worldLabels[axis];
				float stroke=pass==0?1.5f:2.6f;
				g.setColor(colour);
				if (pass==0) { g.setStroke(new BasicStroke(stroke,BasicStroke.CAP_BUTT,BasicStroke.JOIN_MITER,10,new float[]{5,4},0)); }
				else { g.setStroke(new BasicStroke(stroke)); }
				int ex=(int)Math.round(ox+px*length),ey=(int)Math.round(oy-py*length);
				if (Math.hypot(px,py)<0.2) {
					// axis nearly along the view direction: dot = towards the camera, cross = away
					int cx=ox+(pass==0?-9:9)*(axis-1)+(pass==0?0:0),cy=oy+(pass==0?10:-10);
					g.setStroke(new BasicStroke(2f));
					if (pz>0) { g.fillOval(cx-4,cy-4,8,8); } else { g.drawLine(cx-4,cy-4,cx+4,cy+4); g.drawLine(cx-4,cy+4,cx+4,cy-4); }
					ex=cx; ey=cy;
				} else { g.drawLine(ox,oy,ex,ey); }
				int lx=ex+(px>=0?4:-BitmapFont.width(label,1)-2),ly=ey+(py>=0?-12:4);
				BitmapFont.label(view,Math.max(2,Math.min(view.getWidth()-BitmapFont.width(label,1)-2,lx)),Math.max(2,ly),label,1,colour.getRGB()|0xff000000,0xaa000000|PANEL);
			}
		}
		g.dispose();
	}
	private static void scaleBar(BufferedImage out,int x,int y,double pixelsPerMetre) {
		double[] nice={0.01,0.02,0.05,0.1,0.2,0.5,1,2,5,10,20,50,100,200,500};
		double chosen=nice[0];
		for (double n: nice) { if (n*pixelsPerMetre<=150) { chosen=n; } }
		int pixels=(int)Math.round(chosen*pixelsPerMetre);
		Graphics2D g=out.createGraphics(); g.setColor(Color.WHITE);
		g.fillRect(x,y,Math.max(1,pixels),3); g.fillRect(x,y-3,2,9); g.fillRect(x+Math.max(1,pixels)-2,y-3,2,9); g.dispose();
		BitmapFont.draw(out,x+pixels+6,y-2,(chosen>=1?String.format(Locale.ROOT,"%.0f",chosen):String.format(Locale.ROOT,"%.2f",chosen))+" M",1,WHITE);
	}

	static BufferedImage sheet(List<BufferedImage> tiles,ObjectRenderer.Scene scene,String banner,String status,String evidence,
	                           boolean tint,double[] euler) {
		int columns=Math.min(3,tiles.size()),rows=(tiles.size()+columns-1)/columns,tw=tiles.get(0).getWidth(),th=tiles.get(0).getHeight();
		int title=86;
		BufferedImage out=new BufferedImage(columns*tw,title+rows*th,BufferedImage.TYPE_INT_RGB);
		Graphics2D g=out.createGraphics(); g.setColor(new Color(PANEL)); g.fillRect(0,0,out.getWidth(),out.getHeight());
		for (int i=0;i<tiles.size();i++) { g.drawImage(tiles.get(i),(i%columns)*tw,title+(i/columns)*th,null); }
		g.setColor(status.equals("complete")?new Color(30,120,50):new Color(190,120,10)); g.fillRect(0,0,out.getWidth(),22); g.dispose();
		BitmapFont.draw(out,8,4,clip("OBJECT: "+scene.name(),out.getWidth()/12-1),2,WHITE);
		int chars=out.getWidth()/6-2;
		BitmapFont.draw(out,8,28,clip("ROOT "+scene.root()+"  EULER <"+f1(euler[0])+","+f1(euler[1])+","+f1(euler[2])+"> DEG  "+scene.primCount()+" PRIMS",chars),1,WHITE);
		BitmapFont.draw(out,8,40,clip(banner+" | "+evidence.toUpperCase(Locale.ROOT),chars),1,0xffffd080);
		BitmapFont.draw(out,8,52,clip("WORLD AXES +X EAST +Y NORTH +Z UP. SOLID GIZMO = WORLD (E/N/UP), DASHED = ROOT (RX/RY/RZ).",chars),1,DIM);
		BitmapFont.draw(out,8,64,clip("ORTHOGRAPHIC VIEWS OF A FIXED MODEL; ONLY THE CAMERA MOVES. IMAGE EDGE LABELS NAME THE DIRECTIONS.",chars),1,DIM);
		BitmapFont.draw(out,8,76,clip(tint?"MAGENTA TINT = SURFACE FACING AWAY FROM CAMERA (THE VIEWER WOULD HIDE IT)":"BACK-FACING SURFACES ARE HIDDEN AS IN THE VIEWER",chars),1,tint?0xffe070e0:DIM);
		return out;
	}

	private static double[] neg(double[] v) { return new double[]{-v[0],-v[1],-v[2]}; }
	private static String vector(double[] v) {
		return "<"+f2(v[0])+","+f2(v[1])+","+f2(v[2])+">";
	}
	private static String f1(double value) { return String.format(Locale.ROOT,"%.1f",Math.abs(value)<0.05?0.0:value); }
	private static String f2(double value) { return String.format(Locale.ROOT,"%.2f",Math.abs(value)<0.005?0.0:value); }
	private static String clip(String text,int max) { return text.length()<=max?text:text.substring(0,Math.max(0,max-1))+"~"; }
}
