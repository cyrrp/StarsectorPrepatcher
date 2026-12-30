package org.lwjgl.opengl;
public final class GL14 {
  public static void glBlendEquation(int mode) {
    probe.Counts.hit("GL14.glBlendEquation");
  }
  public static void glBlendFuncSeparate(int a, int b, int c, int d) {
    probe.Counts.hit("GL14.glBlendFuncSeparate");
  }
}
