package com.starsector.prepatcher.headless.core;

import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL30.*;

import java.nio.IntBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** The supported FBO has one color texture. Draw/read bindings are independent. */
public final class PanelTargets {
  private static final AtomicInteger names = new AtomicInteger();
  private static final Map<Integer, Integer> colors = new ConcurrentHashMap<>();
  private static final Map<Integer, Long> buffers = new ConcurrentHashMap<>();
  private static final Map<Integer, Integer> depth = new ConcurrentHashMap<>();
  int read, draw, renderbuffer;
  private int playing;

  static void clear() { colors.clear(); buffers.clear(); depth.clear(); }
  void reset() { draw = read = playing = renderbuffer = 0; }

  // The Vulkan player supplies depth/stencil storage per attached color image.
  public int glGenRenderbuffers() {
    int id = names.incrementAndGet();
    buffers.put(id, 0L);
    return id;
  }
  public void glBindRenderbuffer(int target, int id) { if (target == GL_RENDERBUFFER) renderbuffer = id; }
  public void glDeleteRenderbuffers(int id) {
    buffers.remove(id);
    if (renderbuffer == id) renderbuffer = 0;
  }
  public void glRenderbufferStorage(int target, int format, int w, int h) {
    if (target == GL_RENDERBUFFER) buffers.replace(renderbuffer, (long) w << 32 | Integer.toUnsignedLong(h));
  }
  public void glFramebufferRenderbuffer(int target, int attachment, int type, int id) {
    int fbo = target == GL_READ_FRAMEBUFFER ? read : draw;
    if (fbo == 0) return;
    if (attachment == GL_DEPTH_ATTACHMENT || attachment == GL_DEPTH_STENCIL_ATTACHMENT
        || attachment == GL_STENCIL_ATTACHMENT) {
      if (id == 0) depth.remove(fbo); else depth.put(fbo, id);
    } else DrawPass.unsupported("glFramebufferRenderbuffer attachment " + attachment);
    if (fbo == draw) select();
  }

  public int glGenFramebuffers() {
    int id = names.incrementAndGet();
    colors.put(id, 0);
    return id;
  }
  public void glGenFramebuffers(IntBuffer out) {
    for (int i = out.position(); i < out.limit(); ++i) out.put(i, glGenFramebuffers());
  }
  public void glDeleteFramebuffers(int id) {
    if (id == 0) return;
    colors.remove(id);
    depth.remove(id);
    if (read == id) read = 0;
    if (draw == id) {
      draw = 0;
      select();
    }
  }
  public void glDeleteFramebuffers(IntBuffer ids) {
    for (int i = ids.position(); i < ids.limit(); ++i) glDeleteFramebuffers(ids.get(i));
  }
  public boolean glIsFramebuffer(int id) { return colors.containsKey(id); }
  public void glBindFramebuffer(int target, int id) {
    if (target == GL_FRAMEBUFFER || target == GL_READ_FRAMEBUFFER) read = id;
    if (target == GL_FRAMEBUFFER || target == GL_DRAW_FRAMEBUFFER) {
      draw = id;
      select();
    }
  }
  public void glFramebufferTexture2D(int target, int attachment, int type, int id, int level) {
    int fbo = target == GL_READ_FRAMEBUFFER ? read : draw;
    if (fbo == 0) return;
    if (attachment != GL_COLOR_ATTACHMENT0 || type != GL_TEXTURE_2D || level != 0) {
      DrawPass.unsupported("glFramebufferTexture2D attachment " + attachment);
      if (attachment != GL_COLOR_ATTACHMENT0) return;
      id = 0;
    }
    colors.replace(fbo, id);
    if (fbo == draw) select();
  }
  public int glCheckFramebufferStatus(int target) {
    return color(target == GL_READ_FRAMEBUFFER ? read : draw) < 0
        ? GL_FRAMEBUFFER_INCOMPLETE_ATTACHMENT : GL_FRAMEBUFFER_COMPLETE;
  }

  /** Keep attached texture names, depth and sampling parameters across an owner resize. */
  public static void resize(int id, int width, int height) {
    var image = PanelImage.get(id);
    if (image == null || image.rgba() != null || image.width() == width && image.height() == height) return;
    if (image.rowFormat() != 0 || ShipMaterials.resource(id) != null || PanelImage.storage(id, width, height) == null) return;
    CpuTextureStore.resize(id, width, height);
    colors.forEach((fbo, texture) -> {
      if (texture != id) return;
      var attached = depth.get(fbo);
      if (attached != null) buffers.replace(attached, (long) width << 32 | Integer.toUnsignedLong(height));
    });
  }

  private static int color(int framebuffer) {
    if (framebuffer == 0) return 0;
    int texture = colors.getOrDefault(framebuffer, 0);
    var image = PanelImage.get(texture);
    if (image == null || image.width() < 1 || image.rowFormat() != 0 || ShipMaterials.resource(texture) != null) return -1;
    var buffer = depth.get(framebuffer);
    if (buffer != null && buffers.getOrDefault(buffer, 0L) != ((long) image.width() << 32 | image.height())) return -1;
    return texture;
  }

  // Never draw an incomplete target back onto the screen.
  boolean blocked() {
    return draw != 0 && (!(DrawPass.current() instanceof PanelCommands) || color(draw) < 0);
  }

  void select() {
    if (DrawPass.current() instanceof PanelCommands panel) select(panel);
  }
  void select(PanelCommands panel) {
    int target = color(draw);
    if (target < 0 || target == playing) return;
    if (target != 0) panel.include(target);
    panel.reserve(5).put((byte) PanelOp.target.ordinal()).putInt(target);
    playing = target;
  }

  public void glCopyTexImage2D(int type, int level, int format, int x, int y, int w, int h, int border) {
    var state = PanelState.context();
    state.glTexImage2D(type, level, format, w, h, border, GL_RGBA, GL_UNSIGNED_BYTE, null);
    glCopyTexSubImage2D(type, level, 0, 0, x, y, w, h);
  }
  public void glCopyTexSubImage2D(int type, int level, int dx, int dy, int x, int y, int w, int h) {
    var pass = DrawPass.current();
    int source = color(read);
    int target = PanelState.context().bound();
    var image = PanelImage.get(target);
    if (!(pass instanceof PanelCommands panel) || source < 0 || target == source || image == null
        || type != GL_TEXTURE_2D || level != 0 || w <= 0 || h <= 0 || dx < 0 || dy < 0
        || dx > image.width() - w || dy > image.height() - h || ShipMaterials.resource(target) != null) {
      DrawPass.unsupported("glCopyTexSubImage2D without complete 2D textures");
      return;
    }
    if (source != 0) panel.include(source);
    panel.include(target);
    panel.reserve(33).put((byte) PanelOp.copyTexture.ordinal()).putInt(source).putInt(target)
        .putInt(x).putInt(y).putInt(w).putInt(h).putInt(dx).putInt(dy);
  }
}
