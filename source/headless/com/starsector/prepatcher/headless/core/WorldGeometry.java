package com.starsector.prepatcher.headless.core;

import static com.starsector.prepatcher.headless.CampaignScene.*;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL14.*;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.combat.CombatViewport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Resolve RC10's flat world draws on the owner. Vulkan receives world coordinates, never a GL layer. */
public final class WorldGeometry extends DrawPass {
  private final PanelState.Attributes a = state.attributes();
  private final ArrayList<Vertex> vertices = new ArrayList<>();
  private List<Detail> target;
  private int after, primitive;
  private float pixel;

  private Anchor anchor;
  private Map<Long, Anchor> markers;
  private int bound;

  static long origin(float x, float y) {
    return (long) Float.floatToIntBits(x) << 32 | Integer.toUnsignedLong(Float.floatToIntBits(y));
  }

  // RC10 renders all indicators in one pass. Its matrix scope identifies the
  // world origin without inspecting the shape, sprite order or nearest actor.
  public void glPopMatrix() {
    if (markers != null && state.glGetInteger(GL_MODELVIEW_STACK_DEPTH) < bound) anchor = null;
  }

  public void glTranslatef(float x, float y, float z) {
    if (markers == null || anchor != null || a.mode != GL_MODELVIEW) return;
    bound = state.glGetInteger(GL_MODELVIEW_STACK_DEPTH);
    if (bound > 1) anchor = markers.get(origin(x, y));
  }

  void indicators(List<Detail> target, int after, CombatViewport camera, Map<Long, Anchor> markers, Runnable render) {
    this.markers = markers;
    draw(target, after, camera, null, render);
  }

  void draw(List<Detail> target, int after, CombatViewport camera, Anchor anchor, Runnable render) {
    this.anchor = anchor;
    this.target = target;
    this.after = after;
    pixel = camera.getViewMult();
    var settings = Global.getSettings();
    try {
      record((int) settings.getScreenWidth(), (int) settings.getScreenHeight(), () -> {
        state.glMatrixMode(GL_PROJECTION);
        state.glLoadIdentity();
        state.glOrtho(camera.getLLX(), camera.getLLX() + camera.getVisibleWidth(), camera.getLLY(),
            camera.getLLY() + camera.getVisibleHeight(), -4000, 4000);
        state.glMatrixMode(GL_MODELVIEW);
        render.run();
      });
    } finally {
      vertices.clear();
      this.target = null;
      this.anchor = null;
      markers = null;
    }
  }

  private static Factor factor(int value) {
    return switch (value) {
      case GL_ZERO -> Factor.ZERO;
      case GL_ONE -> Factor.ONE;
      case GL_SRC_COLOR -> Factor.SRC_COLOR;
      case GL_ONE_MINUS_SRC_COLOR -> Factor.INV_SRC_COLOR;
      case GL_SRC_ALPHA -> Factor.SRC_ALPHA;
      case GL_ONE_MINUS_SRC_ALPHA -> Factor.INV_SRC_ALPHA;
      case GL_DST_COLOR -> Factor.DST_COLOR;
      case GL_ONE_MINUS_DST_COLOR -> Factor.INV_DST_COLOR;
      case GL_DST_ALPHA -> Factor.DST_ALPHA;
      case GL_ONE_MINUS_DST_ALPHA -> Factor.INV_DST_ALPHA;
      case GL_SRC_ALPHA_SATURATE -> Factor.SRC_ALPHA_SATURATE;
      default -> {
        unsupported("world blend factor " + value);
        yield null;
      }
    };
  }

  private static Equation equation(int value) {
    return switch (value) {
      case GL_FUNC_ADD -> Equation.ADD;
      case GL_FUNC_SUBTRACT -> Equation.SUBTRACT;
      case GL_FUNC_REVERSE_SUBTRACT -> Equation.REVERSE_SUBTRACT;
      case GL_MIN -> Equation.MIN;
      case GL_MAX -> Equation.MAX;
      default -> {
        unsupported("world blend equation " + value);
        yield null;
      }
    };
  }

  private Blend blend() {
    if (a.channels == 0) return null;
    // Color masks may change after glBlendFuncSeparate. Resolve the two
    // pairs at draw time and ignore the state of channels that cannot be written.
    boolean enabled = state.glIsEnabled(GL_BLEND);
    boolean rgb = enabled && (a.channels & 7) != 0, alpha = enabled && (a.channels & 8) != 0;
    var src = rgb ? factor(a.src) : Factor.ONE;
    var dst = rgb ? factor(a.dst) : Factor.ZERO;
    var srcAlpha = alpha ? factor(a.srcAlpha) : Factor.ONE;
    var dstAlpha = alpha ? factor(a.dstAlpha) : Factor.ZERO;
    var color = rgb ? equation(a.equation) : Equation.ADD;
    var opacity = alpha ? equation(a.alphaEquation) : Equation.ADD;
    if (src == null || dst == null || srcAlpha == null || dstAlpha == null || color == null || opacity == null)
      return null;
    return new Blend(a.channels, src, dst, srcAlpha, dstAlpha, color, opacity);
  }

  public void glLineWidth(float width) { if (width > 0) a.width = width; }
  public void glPointSize(float size) { if (size > 0) a.point = size; }

  private static int channel(double value) { return (int) Math.round(Math.clamp(value, 0, 1) * 255); }

  public void glColor4ub(byte r, byte g, byte b, byte alpha) {
    a.argb = alpha << 24 | (r & 255) << 16 | (g & 255) << 8 | b & 255;
  }
  public void glColor4d(double r, double g, double b, double alpha) {
    a.argb = channel(alpha) << 24 | channel(r) << 16 | channel(g) << 8 | channel(b);
  }
  public void glColor4f(float r, float g, float b, float v) { glColor4d(r, g, b, v); }
  public void glColor4b(byte r, byte g, byte b, byte v) { glColor4d(r / 127., g / 127., b / 127., v / 127.); }
  public void glColor3f(float r, float g, float b) { glColor4d(r, g, b, 1); }
  public void glColor3d(double r, double g, double b) { glColor4d(r, g, b, 1); }
  public void glColor3ub(byte r, byte g, byte b) { glColor4ub(r, g, b, (byte) -1); }
  public void glColor3b(byte r, byte g, byte b) { glColor4b(r, g, b, (byte) 127); }

  public void glTexCoord4f(float u, float v, float r, float q) { a.u = u; a.v = v; a.r = r; a.q = q; }
  public void glTexCoord4d(double u, double v, double r, double q) { glTexCoord4f((float) u, (float) v, (float) r, (float) q); }
  public void glTexCoord3f(float u, float v, float r) { glTexCoord4f(u, v, r, 1); }
  public void glTexCoord3d(double u, double v, double r) { glTexCoord4d(u, v, r, 1); }
  public void glTexCoord2f(float u, float v) { glTexCoord4f(u, v, 0, 1); }
  public void glTexCoord2d(double u, double v) { glTexCoord4d(u, v, 0, 1); }
  public void glTexCoord1f(float u) { glTexCoord4f(u, 0, 0, 1); }
  public void glTexCoord1d(double u) { glTexCoord4d(u, 0, 0, 1); }

  public void glBegin(int mode) { primitive = mode; vertices.clear(); }
  public void glVertex4d(double x, double y, double z, double w) {
    var m = state.model();
    double rx = m.m00 * x + m.m10 * y + m.m20 * z + m.m30 * w;
    double ry = m.m01 * x + m.m11 * y + m.m21 * z + m.m31 * w;
    double rw = m.m03 * x + m.m13 * y + m.m23 * z + m.m33 * w;
    var t = state.coordinates();
    float u = a.u, v = a.v, q = a.q;
    if (t != null) {
      u = t.m00 * a.u + t.m10 * a.v + t.m20 * a.r + t.m30 * a.q;
      v = t.m01 * a.u + t.m11 * a.v + t.m21 * a.r + t.m31 * a.q;
      q = t.m03 * a.u + t.m13 * a.v + t.m23 * a.r + t.m33 * a.q;
    }
    float px = (float) (rx / rw), py = (float) (ry / rw);
    u /= q;
    v /= q;
    if (!Float.isFinite(px) || !Float.isFinite(py) || !Float.isFinite(u) || !Float.isFinite(v)) {
      primitive = -1;
      unsupported("non-finite world vertex");
      return;
    }
    vertices.add(new Vertex(px, py, u, v, a.argb));
  }
  public void glVertex4i(int x, int y, int z, int w) { glVertex4d(x, y, z, w); }
  public void glVertex4f(float x, float y, float z, float w) { glVertex4d(x, y, z, w); }
  public void glVertex3d(double x, double y, double z) { glVertex4d(x, y, z, 1); }
  public void glVertex3f(float x, float y, float z) { glVertex4d(x, y, z, 1); }
  public void glVertex3i(int x, int y, int z) { glVertex4d(x, y, z, 1); }
  public void glVertex2i(int x, int y) { glVertex4d(x, y, 0, 1); }
  public void glVertex2f(float x, float y) { glVertex4d(x, y, 0, 1); }
  public void glVertex2d(double x, double y) { glVertex4d(x, y, 0, 1); }

  public void glRectd(double x, double y, double x2, double y2) {
    glBegin(GL_QUADS);
    glVertex2d(x, y);
    glVertex2d(x2, y);
    glVertex2d(x2, y2);
    glVertex2d(x, y2);
    glEnd();
  }
  public void glRectf(float x, float y, float u, float v) { glRectd(x, y, u, v); }
  public void glRecti(int x, int y, int u, int v) { glRectd(x, y, u, v); }

  private void lines(Blend blend) {
    int n = vertices.size();
    var lines = new ArrayList<Segment>(n);
    for (int i = 1; i < (primitive == GL_LINE_LOOP ? n + 1 : n); i += primitive == GL_LINES ? 2 : 1) {
      var start = vertices.get(i - 1);
      var end = vertices.get(i % n);
      if (start.x() == end.x() && start.y() == end.y()) continue;
      lines.add(new Segment(start.x(), start.y(), end.x(), end.y(), start.argb(), end.argb()));
    }
    if (!lines.isEmpty()) target.add(new Stroke(after, a.width, blend, lines, anchor));
  }

  private void points(Blend blend) {
    float r = a.point * pixel * .5f;
    var quads = new ArrayList<Vertex>(4 * vertices.size());
    for (var p : vertices) {
      quads.add(new Vertex(p.x() - r, p.y() - r, p.u(), p.v(), p.argb()));
      quads.add(new Vertex(p.x() + r, p.y() - r, p.u(), p.v(), p.argb()));
      quads.add(new Vertex(p.x() + r, p.y() + r, p.u(), p.v(), p.argb()));
      quads.add(new Vertex(p.x() - r, p.y() + r, p.u(), p.v(), p.argb()));
    }
    target.add(new Mesh(after, texture(), blend, Topology.QUADS, quads, anchor));
  }

  private int texture() { return (a.texturing & 1) == 0 ? 0 : a.bindings[0]; }

  public void glEnd() {
    int n = vertices.size();
    if (n == 0 || primitive < 0) return;
    Blend blend = blend();
    if (blend == null) return;
    switch (primitive) {
      case GL_LINES, GL_LINE_LOOP, GL_LINE_STRIP -> lines(blend);
      case GL_POINTS -> points(blend);
      case GL_TRIANGLE_STRIP, GL_TRIANGLE_FAN, GL_POLYGON -> {
        if (n < 3) return;
        var triangles = new ArrayList<Vertex>(3 * (n - 2));
        for (int i = 2; i < n; ++i) {
          boolean strip = primitive == GL_TRIANGLE_STRIP;
          boolean reverse = strip && (i & 1) != 0;
          triangles.add(vertices.get(strip ? (reverse ? i - 1 : i - 2) : 0));
          triangles.add(vertices.get(reverse ? i - 2 : i - 1));
          triangles.add(vertices.get(i));
        }
        target.add(new Mesh(after, texture(), blend, Topology.TRIANGLES, triangles, anchor));
      }
      case GL_QUAD_STRIP, GL_QUADS, GL_TRIANGLES -> {
        int count = n - n % (primitive == GL_QUAD_STRIP ? 2 : primitive == GL_QUADS ? 4 : 3);
        if (count < (primitive == GL_TRIANGLES ? 3 : 4)) return;
        var topology = primitive == GL_QUAD_STRIP ? Topology.STRIP :
            primitive == GL_QUADS ? Topology.QUADS : Topology.TRIANGLES;
        target.add(new Mesh(after, texture(), blend, topology, count == n ? vertices : vertices.subList(0, count), anchor));
      }
      default -> unsupported("world primitive " + primitive);
    }
    vertices.clear();
  }
}
