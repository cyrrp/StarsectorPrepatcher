package org.lwjgl.opengl;
public final class GL30 {
  private static int count;
  public static int glGenVertexArrays() {
    probe.Counts.hit("GL30.glGenVertexArrays");
    return ++count;
  }
  public static void glDisablei(int a, int b) {
    probe.Counts.hit("GL30.glDisablei");
  }
  public static void glEnablei(int a, int b) {
    probe.Counts.hit("GL30.glEnablei");
  }
  public static void glBindVertexArray(int id) {
    probe.Counts.hit("GL30.glBindVertexArray");
  }
  public static void glGenerateMipmap(int target) {
    probe.Counts.hit("GL30.glGenerateMipmap");
  }
  public static void glDeleteVertexArrays(int id) {
    probe.Counts.hit("GL30.glDeleteVertexArrays");
  }
  public static void glDeleteVertexArrays(java.nio.IntBuffer ids) {
    probe.Counts.hit("GL30.glDeleteVertexArrays");
  }
}
