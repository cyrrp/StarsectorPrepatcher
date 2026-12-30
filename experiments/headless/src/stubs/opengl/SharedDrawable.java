package org.lwjgl.opengl;

import org.lwjgl.PointerBuffer;
import probe.Counts;

/** Keep Drawable dispatch and covariant bridges. Never enter DrawableGL's context or native methods. */
public final class SharedDrawable extends DrawableGL {
  public SharedDrawable(Drawable ignored) {
    Counts.hit("SharedDrawable.create");
  }
  @Override
  public void makeCurrent() {
    Counts.hit("SharedDrawable.makeCurrent");
  }
  @Override
  public void destroy() {
    Counts.hit("SharedDrawable.destroy");
  }

  private static UnsupportedOperationException unsupported(String name) {
    Counts.hit("SharedDrawable." + name);
    return new UnsupportedOperationException("No shared context for " + name);
  }

  @Override
  public boolean isCurrent() {
    throw unsupported("isCurrent");
  }
  @Override
  public void releaseContext() {
    throw unsupported("releaseContext");
  }
  @Override
  public void setCLSharingProperties(PointerBuffer b) {
    throw unsupported("setCLSharingProperties");
  }
  @Override
  public void initContext(float r, float g, float b) {
    throw unsupported("initContext");
  }
  @Override
  public void swapBuffers() {
    throw unsupported("swapBuffers");
  }
  @Override
  public void setSwapInterval(int i) {
    throw unsupported("setSwapInterval");
  }
  @Override
  public void checkGLError() {
    throw unsupported("checkGLError");
  }
  @Override
  public ContextGL createSharedContext() {
    throw unsupported("createSharedContext");
  }
  @Override
  public ContextGL getContext() {
    throw unsupported("getContext");
  }
  @Override
  public PixelFormatLWJGL getPixelFormat() {
    throw unsupported("getPixelFormat");
  }
  @Override
  public void setPixelFormat(PixelFormatLWJGL format) {
    throw unsupported("setPixelFormat");
  }
  @Override
  public void setPixelFormat(PixelFormatLWJGL format, ContextAttribs attribs) {
    throw unsupported("setPixelFormat");
  }
}
