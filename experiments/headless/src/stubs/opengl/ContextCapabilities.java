package org.lwjgl.opengl;
/** No physical GL, so capabilities queried by this test profile are unavailable. */
public final class ContextCapabilities {
  public final boolean GL_EXT_framebuffer_object = false, GL_ARB_framebuffer_object = false, OpenGL15 = false,
      OpenGL20 = false, OpenGL30 = false;
}
