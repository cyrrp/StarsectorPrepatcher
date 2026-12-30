package org.lwjgl.input;
public final class Cursor {
  public Cursor(int w, int h, int x, int y, int k, java.nio.IntBuffer data, java.nio.IntBuffer delay) {
    probe.Counts.hit("Cursor.create");
  }
  public static int getCapabilities() {
    probe.Counts.hit("Cursor.getCapabilities");
    return 7;
  }
  public static int getMinCursorSize() {
    probe.Counts.hit("Cursor.getMinCursorSize");
    return 1;
  }
  public static int getMaxCursorSize() {
    probe.Counts.hit("Cursor.getMaxCursorSize");
    return 64;
  }
  public void destroy() {
    probe.Counts.hit("Cursor.destroy");
  }
}
