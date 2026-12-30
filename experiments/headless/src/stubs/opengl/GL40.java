package org.lwjgl.opengl;
public final class GL40 {
  public static void glBlendEquationSeparatei(int a, int b, int c) {
    probe.Counts.hit("GL40.glBlendEquationSeparatei");
  }
  public static void glBlendFuncSeparatei(int a, int b, int c, int d, int e) {
    probe.Counts.hit("GL40.glBlendFuncSeparatei");
  }
}
