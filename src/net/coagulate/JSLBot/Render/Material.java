package net.coagulate.JSLBot.Render;

/** How one face is coloured: TextureEntry base colour, optional decoded texture and the viewer's fullbright flag. */
record Material(double red,double green,double blue,double alpha,boolean fullbright,Texture texture) {}
