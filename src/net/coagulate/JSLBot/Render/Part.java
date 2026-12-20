package net.coagulate.JSLBot.Render;

/** Mesh geometry of one TextureEntry face of one prim, already placed in the object's world-oriented frame (metres). */
record Part(int link,int face,float[] positions,float[] normals,float[] uvs,int[] indices,Material material) {
	int vertices() { return positions.length/3; }
}
