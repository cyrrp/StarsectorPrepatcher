package org.lwjgl.opengl;
/** No programmable pipeline. The absent shader in HSI returns program 0.
 * A uniform in an absent program has no location in this backend. */
public final class GL20 {
  public static void glBlendEquationSeparate(int rgb, int alpha) {
    probe.Counts.hit("GL20.glBlendEquationSeparate");
  }
  private static void checkProgram(int id) {
    if (id != 0) throw new UnsupportedOperationException("GPU program " + id);
  }
  public static void glUseProgram(int id) {
    probe.Counts.hit("GL20.glUseProgram");
    checkProgram(id);
  }
  public static int glGetUniformLocation(int id, CharSequence name) {
    probe.Counts.hit("GL20.glGetUniformLocation");
    checkProgram(id);
    return -1;
  }
  private static void unused(int location) {
    if (location != -1) throw new UnsupportedOperationException("active uniform " + location);
  }
  public static void glUniform1f(int location, float f) {
    probe.Counts.hit("GL20.glUniform1f");
    unused(location);
  }
  public static void glUniform1i(int location, int i) {
    probe.Counts.hit("GL20.glUniform1i");
    unused(location);
  }
  public static void glUniform4f(int location, float a, float b, float c, float d) {
    probe.Counts.hit("GL20.glUniform4f");
    unused(location);
  }
}
