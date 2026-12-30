package org.lwjgl.opengl;
public final class GL13 {
  public static void glCompressedTexImage2D(int target, int mip, int format, int width, int height, int border,
      java.nio.ByteBuffer pixels) {
    probe.Counts.hit("GL13.glCompressedTexImage2D");
    GL11.image(target, mip, format, width, height, 1);
  }
  public static void glClientActiveTexture(int a) {
    probe.Counts.hit("GL13.glClientActiveTexture");
  }
  public static void glActiveTexture(int a) {
    probe.Counts.hit("GL13.glActiveTexture");
    GL11.active(a);
  }
}
