package org.lwjgl.opengl;
import java.nio.*;
public final class GL15 {
  private static int count;
  public static synchronized int glGenBuffers() {
    probe.Counts.hit("GL15.glGenBuffers");
    return ++count;
  }
  public static synchronized void glGenBuffers(IntBuffer ids) {
    probe.Counts.hit("GL15.glGenBuffers");
    for (int i = ids.position(); i < ids.limit(); i++) ids.put(i, ++count);
  }
  public static void glBindBuffer(int target, int id) {
    probe.Counts.hit("GL15.glBindBuffer");
  }
  public static void glDeleteBuffers(int id) {
    probe.Counts.hit("GL15.glDeleteBuffers");
  }
  public static void glDeleteBuffers(IntBuffer ids) {
    probe.Counts.hit("GL15.glDeleteBuffers");
  }
  public static void glBufferData(int target, long size, int usage) {
    probe.Counts.hit("GL15.glBufferData");
  }
  public static void glBufferData(int target, ByteBuffer data, int usage) {
    probe.Counts.hit("GL15.glBufferData");
  }
  public static void glBufferSubData(int target, long offset, ByteBuffer data) {
    probe.Counts.hit("GL15.glBufferSubData");
  }
  public static void glBufferData(int target, DoubleBuffer data, int usage) {
    probe.Counts.hit("GL15.glBufferData");
  }
  public static void glBufferSubData(int target, long offset, DoubleBuffer data) {
    probe.Counts.hit("GL15.glBufferSubData");
  }
  public static void glBufferData(int target, IntBuffer data, int usage) {
    probe.Counts.hit("GL15.glBufferData");
  }
  public static void glBufferSubData(int target, long offset, IntBuffer data) {
    probe.Counts.hit("GL15.glBufferSubData");
  }
  public static void glBufferData(int target, ShortBuffer data, int usage) {
    probe.Counts.hit("GL15.glBufferData");
  }
  public static void glBufferSubData(int target, long offset, ShortBuffer data) {
    probe.Counts.hit("GL15.glBufferSubData");
  }
  public static void glBufferData(int target, FloatBuffer data, int usage) {
    probe.Counts.hit("GL15.glBufferData");
  }
  public static void glBufferSubData(int target, long offset, FloatBuffer data) {
    probe.Counts.hit("GL15.glBufferSubData");
  }
}
