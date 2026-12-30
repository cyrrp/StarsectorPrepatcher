package org.lwjgl.opengl;
import com.starsector.prepatcher.headless.core.CpuTextureStore;
import java.nio.*;
public final class GL11 {
  public static String glGetString(int n) {
    probe.Counts.hit("GL11.glGetString");
    switch (n) {
      case 7936 :
        return "Headless";
      case 7937 :
        return "No native renderer";
      case 7938 :
        return "0.0";
      case 7939 :
        return "";
      default :
        throw new UnsupportedOperationException("glGetString " + n);
    }
  }
  public static final int GL_TEXTURE_2D = 3553, GL_BLEND = 3042, GL_SRC_ALPHA = 770, GL_ONE_MINUS_SRC_ALPHA = 771,
      GL_QUADS = 7;
  public static void glLoadMatrix(FloatBuffer buffer) {
    probe.Counts.hit("GL11.glLoadMatrix");
  }
  static void active(int unit) {
    CpuTextureStore.select(unit - 33984);
  }
  static void image(int target, int level, int format, int w, int h, int compressed) {
    if (target != GL_TEXTURE_2D) throw new UnsupportedOperationException("texture target " + target);
    if (level == 0) CpuTextureStore.define(format, w, h, compressed != 0);
  }
  public static boolean glIsTexture(int id) {
    probe.Counts.hit("GL11.glIsTexture");
    return CpuTextureStore.exists(id);
  }
  public static int glGetTexLevelParameteri(int target, int level, int pname) {
    probe.Counts.hit("GL11.glGetTexLevelParameteri");
    if (target != GL_TEXTURE_2D || level != 0)
      throw new UnsupportedOperationException("texture level " + target + "/" + level);
    int id = CpuTextureStore.bound();
    var data = CpuTextureStore.image(id);
    if (queries.add(pname)) System.err.println("[Probe] texture " + id + " pname " + pname + " metadata " + data);
    return switch (pname) {
      case 4096 -> data == null ? 0 : data.width();
      case 4097 -> data == null ? 0 : data.height();
      case 4099 -> {
        if (data == null) throw new UnsupportedOperationException("undefined texture " + id);
        yield data.format();
      }
      case 34465 -> data != null && data.compressed() ? 1 : 0;
      default -> throw new UnsupportedOperationException("texture parameter " + pname);
    };
  }
  public static void glCopyTexImage2D(int target, int level, int format, int x, int y, int w, int h, int border) {
    probe.Counts.hit("GL11.glCopyTexImage2D");
    image(target, level, format, w, h, 0);
  }
  private static final java.util.Set<Integer> queries = java.util.concurrent.ConcurrentHashMap.newKeySet();
  public static int glGetInteger(int p) {
    probe.Counts.hit("GL11.glGetInteger");
    if (queries.add(p)) System.err.println("[Probe] GL integer " + p);
    if (p == 32873) return CpuTextureStore.bound();
    if (p == 34016) return 33984 + CpuTextureStore.selected();
    if (p == 3379) return 16384;
    throw new UnsupportedOperationException("GL query " + p);
  }
  public static void glPixelStorei(int pname, int param) {
    probe.Counts.hit("GL11.glPixelStorei");
  }
  public static int glGetError() {
    probe.Counts.hit("GL11.glGetError");
    return 0;
  }
  public static int glGenTextures() {
    probe.Counts.hit("GL11.glGenTextures");
    return CpuTextureStore.allocate();
  }
  public static int count;
  public static void glGenTextures(IntBuffer ids) {
    probe.Counts.hit("GL11.glGenTextures");
    for (int i = ids.position(); i < ids.limit(); i++) ids.put(i, CpuTextureStore.allocate());
  }
  public static void glDeleteTextures(int id) {
    probe.Counts.hit("GL11.glDeleteTextures");
    CpuTextureStore.delete(id);
  }
  public static void glBindTexture(int target, int id) {
    probe.Counts.hit("GL11.glBindTexture");
    if (target != GL_TEXTURE_2D) throw new UnsupportedOperationException("texture " + target);
    CpuTextureStore.bind(id);
  }
  public static void glTexParameteri(int a, int b, int c) {
    probe.Counts.hit("GL11.glTexParameteri");
  }
  public static void glTexImage2D(int a, int b, int c, int d, int e, int f, int g, int h, ByteBuffer pixels) {
    probe.Counts.hit("GL11.glTexImage2D");
    count++;
    image(a, b, c, d, e, 0);
  }
  public static void glTexSubImage2D(int a, int b, int c, int d, int e, int f, int g, int h, ByteBuffer image) {
    probe.Counts.hit("GL11.glTexSubImage2D");
    count++;
  }
  public static void glBegin(int a) {
    probe.Counts.hit("GL11.glBegin");
  }
  public static void glEnd() {
    probe.Counts.hit("GL11.glEnd");
  }
  public static void glBlendFunc(int a, int b) {
    probe.Counts.hit("GL11.glBlendFunc");
  }
  // RC10 FR answers GL_TEXTURE_2D and GL_BLEND on its client. These two
  // enables pass through to the dedicated render thread of each context.
  private static final boolean trackEnables =
      Boolean.getBoolean("arena.glEnableState") && "false".equals(System.getProperty("nativeGL"));
  private static final int LINE_STIPPLE = 2852, DEPTH_TEST = 2929;
  private static final int LINE_BIT = 0x4, DEPTH_BUFFER_BIT = 0x100, ENABLE_BIT = 0x2000;
  private static final int TRACKED = LINE_BIT | DEPTH_BUFFER_BIT;
  // [current bits (both disabled initially), next free index, mask, saved bits, ...]
  private static final ThreadLocal<int[]> enables = ThreadLocal.withInitial(() -> {
    int[] s = new int[34];
    s[1] = 2;
    return s;
  });
  private static int enableBit(int cap) {
    return cap == LINE_STIPPLE ? LINE_BIT : cap == DEPTH_TEST ? DEPTH_BUFFER_BIT : 0;
  }
  public static void glDisable(int cap) {
    probe.Counts.hit("GL11.glDisable");
    if (trackEnables && enableBit(cap) != 0) enables.get()[0] &= ~enableBit(cap);
  }
  public static void glEnable(int cap) {
    probe.Counts.hit("GL11.glEnable");
    if (trackEnables && enableBit(cap) != 0) enables.get()[0] |= enableBit(cap);
  }
  public static boolean glIsEnabled(int cap) {
    probe.Counts.hit("GL11.glIsEnabled");
    int bit = enableBit(cap);
    if (!trackEnables || bit == 0)
      throw new UnsupportedOperationException("org/lwjgl/opengl/GL11.glIsEnabled(I)Z cap=" + cap);
    boolean value = (enables.get()[0] & bit) != 0;
    if (queries.add(cap)) System.err.println("[Probe] GL enabled " + cap + "=" + value);
    return value;
  }
  public static void glColorMask(boolean a, boolean b, boolean c, boolean d) {
    probe.Counts.hit("GL11.glColorMask");
  }
  public static void glScissor(int a, int b, int c, int d) {
    probe.Counts.hit("GL11.glScissor");
  }
  public static void glMultMatrix(FloatBuffer buffer) {
    probe.Counts.hit("GL11.glMultMatrix");
  }
  public static void glRectf(float a, float b, float c, float d) {
    probe.Counts.hit("GL11.glRectf");
  }
  public static void glClear(int a) {
    probe.Counts.hit("GL11.glClear");
  }
  public static void glClearColor(float a, float b, float c, float d) {
    probe.Counts.hit("GL11.glClearColor");
  }
  public static void glMatrixMode(int a) {
    probe.Counts.hit("GL11.glMatrixMode");
  }
  public static void glLoadIdentity() {
    probe.Counts.hit("GL11.glLoadIdentity");
  }
  public static void glPushMatrix() {
    probe.Counts.hit("GL11.glPushMatrix");
  }
  public static void glPopMatrix() {
    probe.Counts.hit("GL11.glPopMatrix");
  }
  public static void glOrtho(double a, double b, double c, double d, double e, double f) {
    probe.Counts.hit("GL11.glOrtho");
  }
  public static void glVertex2f(float a, float b) {
    probe.Counts.hit("GL11.glVertex2f");
  }
  public static void glTexCoord4f(float a, float b, float c, float d) {
    probe.Counts.hit("GL11.glTexCoord4f");
  }
  public static void glVertex4f(float a, float b, float c, float d) {
    probe.Counts.hit("GL11.glVertex4f");
  }
  public static void glColor4ub(java.nio.ByteBuffer buff) {
    probe.Counts.hit("GL11.glColor4ub");
  }
  public static void glTexCoord2f(float a, float b) {
    probe.Counts.hit("GL11.glTexCoord2f");
  }
  public static void glColor4ub(byte a, byte b, byte c, byte d) {
    probe.Counts.hit("GL11.glColor4ub");
  }
  public static void glColor4f(float a, float b, float c, float d) {
    probe.Counts.hit("GL11.glColor4f");
  }
  public static void glTranslatef(float a, float b, float c) {
    probe.Counts.hit("GL11.glTranslatef");
  }
  public static void glRotatef(float a, float b, float c, float d) {
    probe.Counts.hit("GL11.glRotatef");
  }
  public static void glPushAttrib(int mask) {
    probe.Counts.hit("GL11.glPushAttrib");
    CpuTextureStore.push((mask & 0x40000) != 0);
    if (!trackEnables) return;
    int[] s = enables.get();
    int at = s[1];
    if (at == s.length) enables.set(s = java.util.Arrays.copyOf(s, at * 2));
    s[at] = (mask & ENABLE_BIT) != 0 ? TRACKED : mask & TRACKED;
    s[at + 1] = s[0];
    s[1] = at + 2;
  }
  public static void glPopAttrib() {
    probe.Counts.hit("GL11.glPopAttrib");
    if (!CpuTextureStore.pop()) return;
    if (!trackEnables) return;
    int[] s = enables.get();
    int at = s[1] - 2;
    int restore = s[at];
    s[0] = (s[0] & ~restore) | (s[at + 1] & restore);
    s[1] = at;
  }
  public static void glViewport(int a, int b, int c, int d) {
    probe.Counts.hit("GL11.glViewport");
  }
  public static void glAlphaFunc(int p0, float p1) {
    probe.Counts.hit("GL11.glAlphaFunc");
  }
  public static void glArrayElement(int p0) {
    probe.Counts.hit("GL11.glArrayElement");
  }
  public static void glCallList(int p0) {
    probe.Counts.hit("GL11.glCallList");
  }
  public static void glColor3d(double p0, double p1, double p2) {
    probe.Counts.hit("GL11.glColor3d");
  }
  public static void glColor3f(float p0, float p1, float p2) {
    probe.Counts.hit("GL11.glColor3f");
  }
  public static void glColor3ub(byte p0, byte p1, byte p2) {
    probe.Counts.hit("GL11.glColor3ub");
  }
  public static void glColorMaterial(int p0, int p1) {
    probe.Counts.hit("GL11.glColorMaterial");
  }
  public static void glColorPointer(int p0, int p1, int p2, long p3) {
    probe.Counts.hit("GL11.glColorPointer");
  }
  public static void glColorPointer(int p0, int p1, FloatBuffer p2) {
    probe.Counts.hit("GL11.glColorPointer");
  }
  public static void glColorPointer(int p0, boolean p1, int p2, ByteBuffer p3) {
    probe.Counts.hit("GL11.glColorPointer");
  }
  public static void glDeleteLists(int p0, int p1) {
    probe.Counts.hit("GL11.glDeleteLists");
  }
  public static void glDisableClientState(int p0) {
    probe.Counts.hit("GL11.glDisableClientState");
  }
  public static void glDrawArrays(int p0, int p1, int p2) {
    probe.Counts.hit("GL11.glDrawArrays");
  }
  public static void glDrawElements(int p0, IntBuffer p1) {
    probe.Counts.hit("GL11.glDrawElements");
  }
  public static void glEnableClientState(int p0) {
    probe.Counts.hit("GL11.glEnableClientState");
  }
  public static void glEndList() {
    probe.Counts.hit("GL11.glEndList");
  }
  public static void glFinish() {
    probe.Counts.hit("GL11.glFinish");
  }
  public static void glFlush() {
    probe.Counts.hit("GL11.glFlush");
  }
  public static void glHint(int p0, int p1) {
    probe.Counts.hit("GL11.glHint");
  }
  public static void glInterleavedArrays(int p0, int p1, FloatBuffer p2) {
    probe.Counts.hit("GL11.glInterleavedArrays");
  }
  public static void glLight(int p0, int p1, FloatBuffer p2) {
    probe.Counts.hit("GL11.glLight");
  }
  public static void glLineWidth(float p0) {
    probe.Counts.hit("GL11.glLineWidth");
  }
  public static void glMaterial(int p0, int p1, FloatBuffer p2) {
    probe.Counts.hit("GL11.glMaterial");
  }
  public static void glMateriali(int p0, int p1, int p2) {
    probe.Counts.hit("GL11.glMateriali");
  }
  public static void glNewList(int p0, int p1) {
    probe.Counts.hit("GL11.glNewList");
  }
  public static void glNormal3f(float p0, float p1, float p2) {
    probe.Counts.hit("GL11.glNormal3f");
  }
  public static void glPointSize(float p0) {
    probe.Counts.hit("GL11.glPointSize");
  }
  public static void glPolygonMode(int p0, int p1) {
    probe.Counts.hit("GL11.glPolygonMode");
  }
  public static void glScalef(float p0, float p1, float p2) {
    probe.Counts.hit("GL11.glScalef");
  }
  public static void glShadeModel(int p0) {
    probe.Counts.hit("GL11.glShadeModel");
  }
  public static void glStencilFunc(int p0, int p1, int p2) {
    probe.Counts.hit("GL11.glStencilFunc");
  }
  public static void glStencilOp(int p0, int p1, int p2) {
    probe.Counts.hit("GL11.glStencilOp");
  }
  // Rasterization-only commands. No buffer or pixel queries are answered by these.
  public static void glStencilMask(int mask) {
    probe.Counts.hit("GL11.glStencilMask");
  }
  public static void glClearStencil(int value) {
    probe.Counts.hit("GL11.glClearStencil");
  }
  public static void glDepthMask(boolean enabled) {
    probe.Counts.hit("GL11.glDepthMask");
  }
  public static void glClearDepth(double value) {
    probe.Counts.hit("GL11.glClearDepth");
  }
  public static void glDepthFunc(int func) {
    probe.Counts.hit("GL11.glDepthFunc");
  }
  public static void glDepthRange(double near, double far) {
    probe.Counts.hit("GL11.glDepthRange");
  }
  public static void glFrontFace(int mode) {
    probe.Counts.hit("GL11.glFrontFace");
  }
  public static void glCullFace(int mode) {
    probe.Counts.hit("GL11.glCullFace");
  }
  public static void glEdgeFlag(boolean flag) {
    probe.Counts.hit("GL11.glEdgeFlag");
  }
  public static void glVertex2d(double x, double y) {
    probe.Counts.hit("GL11.glVertex2d");
  }
  public static void glVertex2i(int x, int y) {
    probe.Counts.hit("GL11.glVertex2i");
  }
  public static void glTexCoord2d(double x, double y) {
    probe.Counts.hit("GL11.glTexCoord2d");
  }
  public static void glTexEnvi(int target, int name, int value) {
    probe.Counts.hit("GL11.glTexEnvi");
  }
  public static void glLightf(int light, int name, float value) {
    probe.Counts.hit("GL11.glLightf");
  }
  public static void glDrawBuffer(int mode) {
    probe.Counts.hit("GL11.glDrawBuffer");
  }
  public static void glReadBuffer(int mode) {
    probe.Counts.hit("GL11.glReadBuffer");
  }
  public static void glCopyTexSubImage2D(int target, int level, int dx, int dy, int x, int y, int width, int height) {
    probe.Counts.hit("GL11.glCopyTexSubImage2D");
  }
  public static void glTexCoordPointer(int p0, int p1, int p2, long p3) {
    probe.Counts.hit("GL11.glTexCoordPointer");
  }
  public static void glTexCoordPointer(int p0, int p1, FloatBuffer p2) {
    probe.Counts.hit("GL11.glTexCoordPointer");
  }
  public static void glTexEnvf(int p0, int p1, float p2) {
    probe.Counts.hit("GL11.glTexEnvf");
  }
  public static void glTranslated(double p0, double p1, double p2) {
    probe.Counts.hit("GL11.glTranslated");
  }
  public static void glVertex3d(double p0, double p1, double p2) {
    probe.Counts.hit("GL11.glVertex3d");
  }
  public static void glVertex3f(float p0, float p1, float p2) {
    probe.Counts.hit("GL11.glVertex3f");
  }
  public static void glVertexPointer(int p0, int p1, int p2, long p3) {
    probe.Counts.hit("GL11.glVertexPointer");
  }
  public static void glVertexPointer(int p0, int p1, FloatBuffer p2) {
    probe.Counts.hit("GL11.glVertexPointer");
  }
  public static void glVertexPointer(int p0, int p1, IntBuffer p2) {
    probe.Counts.hit("GL11.glVertexPointer");
  }
  private static int list;
  public static int glGenLists(int range) {
    probe.Counts.hit("GL11.glGenLists");
    int next = list + 1;
    list += range;
    return next;
  }
  public static void glPushClientAttrib(int a) {
    probe.Counts.hit("GL11.glPushClientAttrib");
  }
  public static void glPopClientAttrib() {
    probe.Counts.hit("GL11.glPopClientAttrib");
  }
  public static void glNormalPointer(int a, FloatBuffer b) {
    probe.Counts.hit("GL11.glNormalPointer");
  }
  public static void glVertexPointer(int size, int type, int stride, ByteBuffer data) {
    probe.Counts.hit("GL11.glVertexPointer");
  }
  public static void glColorPointer(int size, int type, int stride, ByteBuffer data) {
    probe.Counts.hit("GL11.glColorPointer");
  }
  public static void glTexCoordPointer(int size, int type, int stride, ByteBuffer data) {
    probe.Counts.hit("GL11.glTexCoordPointer");
  }
}
