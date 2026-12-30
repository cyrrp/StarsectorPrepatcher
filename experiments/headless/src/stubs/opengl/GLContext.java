package org.lwjgl.opengl;
public final class GLContext {
  private static final ContextCapabilities NONE = new ContextCapabilities();
  public GLContext() {
    probe.Counts.hit("GLContext.create");
  }
  public static ContextCapabilities getCapabilities() {
    probe.Counts.hit("GLContext.getCapabilities");
    return NONE;
  }
}
