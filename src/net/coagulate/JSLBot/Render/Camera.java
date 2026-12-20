package net.coagulate.JSLBot.Render;

/** Orthographic camera. (right,up,toward) is a right-handed world-space basis; toward points from the object to the camera. */
record Camera(double[] right,double[] up,double[] toward,double centreX,double centreY,double scale,int width,int height) {
	double x(float px,float py,float pz) { return px*right[0]+py*right[1]+pz*right[2]; }
	double y(float px,float py,float pz) { return px*up[0]+py*up[1]+pz*up[2]; }
	double z(float px,float py,float pz) { return px*toward[0]+py*toward[1]+pz*toward[2]; }

	/** Build the basis from the direction towards the camera and an up hint (not parallel to it). */
	static double[][] basis(double[] toward,double[] upHint) {
		double[] t=unit(toward),forward={-t[0],-t[1],-t[2]};
		double[] right=unit(cross(forward,upHint));
		double[] up=cross(right,forward);
		return new double[][]{right,unit(up),t};
	}
	static double[] cross(double[] a,double[] b) {
		return new double[]{a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]};
	}
	static double dot(double[] a,double[] b) { return a[0]*b[0]+a[1]*b[1]+a[2]*b[2]; }
	static double[] unit(double[] v) {
		double length=Math.sqrt(dot(v,v));
		if (!(length>1e-12)) { throw new IllegalArgumentException("Zero-length view vector"); }
		return new double[]{v[0]/length,v[1]/length,v[2]/length};
	}
}
