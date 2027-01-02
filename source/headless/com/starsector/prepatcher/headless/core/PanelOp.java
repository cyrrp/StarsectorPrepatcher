package com.starsector.prepatcher.headless.core;

/** RC10 panel commands. The Vulkan client derives its wire decoder from this enum. */
public enum PanelOp {
  glBegin("I"), glEnd(""), glColorMask("ZZZZ"), glEnable("I"), glDisable("I"), glPushAttrib("I"),
  glPopAttrib(""),
  glColor3b("BBB"), glColor3ub("BBB"), glColor3f("FFF"), glColor3d("DDD"), glColor4b("BBBB"), glColor4ub("BBBB"),
  glColor4f("FFFF"), glColor4d("DDDD"),
  glNormal3b("BBB"), glNormal3i("III"), glNormal3f("FFF"), glNormal3d("DDD"),
  glColorMaterial("II"), glMaterialf("IIF"), glMateriali("III"),
  glMaterialfv("IILjava/nio/FloatBuffer;", "glMaterial", 4),
  glMaterialiv("IILjava/nio/IntBuffer;", "glMaterial", 4),
  glLightf("IIF"), glLighti("III"),
  glLightfv("IILjava/nio/FloatBuffer;", "glLight", 4), glLightiv("IILjava/nio/IntBuffer;", "glLight", 4),
  glLightModelf("IF"), glLightModeli("II"),
  glLightModelfv("ILjava/nio/FloatBuffer;", "glLightModel", 4),
  glLightModeliv("ILjava/nio/IntBuffer;", "glLightModel", 4),
  glFogf("IF"), glFogi("II"),
  glFogfv("ILjava/nio/FloatBuffer;", "glFog", 4), glFogiv("ILjava/nio/IntBuffer;", "glFog", 4),
  glTexGenf("IIF"), glTexGend("IID"), glTexGeni("III"),
  glTexGenfv("IILjava/nio/FloatBuffer;", "glTexGen", 4), glTexGendv("IILjava/nio/DoubleBuffer;", "glTexGen", 4),
  glTexGeniv("IILjava/nio/IntBuffer;", "glTexGen", 4),
  glVertex2i("II"), glVertex2f("FF"), glVertex2d("DD"), glVertex3i("III"), glVertex3f("FFF"), glVertex3d("DDD"),
  glVertex4i("IIII"), glVertex4f("FFFF"), glVertex4d("DDDD"),
  glRecti("IIII"), glRectf("FFFF"), glRectd("DDDD"), glTexCoord1f("F"), glTexCoord1d("D"), glTexCoord2f("FF"),
  glTexCoord2d("DD"), glTexCoord3f("FFF"), glTexCoord3d("DDD"), glTexCoord4f("FFFF"), glTexCoord4d("DDDD"),
  glBindTexture("II"), glTexParameteri("III"), glTexParameterf("IIF"), glTexEnvi("III"), glTexEnvf("IIF"),
  glTexParameterfv("IILjava/nio/FloatBuffer;", "glTexParameter", 4),
  glTexParameteriv("IILjava/nio/IntBuffer;", "glTexParameter", 4),
  glTexEnvfv("IILjava/nio/FloatBuffer;", "glTexEnv", 4), glTexEnviv("IILjava/nio/IntBuffer;", "glTexEnv", 4),
  glMatrixMode("I"), glLoadIdentity(""), glPushMatrix(""), glPopMatrix(""),
  glLoadMatrixfv("Ljava/nio/FloatBuffer;", "glLoadMatrix", 16),
  glLoadMatrixdv("Ljava/nio/DoubleBuffer;", "glLoadMatrix", 16),
  glMultMatrixfv("Ljava/nio/FloatBuffer;", "glMultMatrix", 16),
  glMultMatrixdv("Ljava/nio/DoubleBuffer;", "glMultMatrix", 16),
  glTranslatef("FFF"), glTranslated("DDD"), glRotatef("FFFF"), glRotated("DDDD"), glScalef("FFF"),
  glScaled("DDD"), glOrtho("DDDDDD"), glFrustum("DDDDDD"),
  glBlendFunc("II"), glHint("II"), glAlphaFunc("IF"), glScissor("IIII"), glViewport("IIII"), glClear("I"),
  glClearColor("FFFF"), glClearStencil("I"), glClearDepth("D"),
  glStencilFunc("III"), glStencilMask("I"), glStencilOp("III"), glDepthMask("Z"), glDepthFunc("I"),
  glDepthRange("DD"),
  glShadeModel("I"), glCullFace("I"), glFrontFace("I"), glPolygonMode("II"), glPolygonOffset("FF"),
  glLineWidth("F"), glLineStipple("IS"), glPointSize("F"), glLogicOp("I"), glEdgeFlag("Z"),
  glClipPlanedv("ILjava/nio/DoubleBuffer;", "glClipPlane", 4),
  glPixelStorei("II"), glPixelStoref("IF"), glPixelTransferi("II"), glPixelTransferf("IF"), glPixelZoom("FF"),
  glRasterPos2i("II"), glRasterPos2f("FF"), glRasterPos2d("DD"),
  glRasterPos3i("III"), glRasterPos3f("FFF"), glRasterPos3d("DDD"),
  glRasterPos4i("IIII"), glRasterPos4f("FFFF"), glRasterPos4d("DDDD"),
  glCopyPixels("IIIII"),
  glPolygonStipple("Ljava/nio/ByteBuffer;", "glPolygonStipple", -1),
  glBitmap("IIFFFFLjava/nio/ByteBuffer;", "glBitmap", -1),
  glDrawPixelsBytes("IIIILjava/nio/ByteBuffer;", "glDrawPixels", -1),
  glDrawPixelsShorts("IIIILjava/nio/ShortBuffer;", "glDrawPixels", -1),
  glDrawPixelsInts("IIIILjava/nio/IntBuffer;", "glDrawPixels", -1),
  glPixelMapfv("ILjava/nio/FloatBuffer;", "glPixelMap", -1),
  glPixelMapuiv("ILjava/nio/IntBuffer;", "glPixelMapu", -1),
  glPixelMapusv("ILjava/nio/ShortBuffer;", "glPixelMapu", -1),
  glMap1f("IFFIILjava/nio/FloatBuffer;", "glMap1f", -1), glMap1d("IDDIILjava/nio/DoubleBuffer;", "glMap1d", -1),
  glMap2f("IFFIIFFIILjava/nio/FloatBuffer;", "glMap2f", -1),
  glMap2d("IDDIIDDIILjava/nio/DoubleBuffer;", "glMap2d", -1),
  glMapGrid1f("IFF"), glMapGrid1d("IDD"), glMapGrid2f("IFFIFF"), glMapGrid2d("IDDIDD"),
  glEvalPoint1("I"), glEvalPoint2("II"), glEvalCoord1f("F"), glEvalCoord1d("D"),
  glEvalCoord2f("FF"), glEvalCoord2d("DD"), glEvalMesh1("III"), glEvalMesh2("IIIII"),
  glActiveTexture(13, "I"), glMultiTexCoord1f(13, "IF"), glMultiTexCoord1d(13, "ID"),
  glMultiTexCoord2f(13, "IFF"), glMultiTexCoord2d(13, "IDD"), glMultiTexCoord3f(13, "IFFF"),
  glMultiTexCoord3d(13, "IDDD"), glMultiTexCoord4f(13, "IFFFF"), glMultiTexCoord4d(13, "IDDDD"),
  glBlendEquation(14, "I"), glBlendColor(14, "FFFF"), glBlendFuncSeparate(14, "IIII"),
  glBlendEquationSeparate(20, "II"), glStencilFuncSeparate(20, "IIII"), glStencilMaskSeparate(20, "II"),
  glStencilOpSeparate(20, "IIII"),
  // Synthesized by PanelArrays at a glDrawArrays or glDrawElements call.
  drawArrays("", null, "", 0),
  // Rows normalized on the owner, independent of the client pixel format.
  upload("", null, "", 0),
  // Per-packet programs, named uniform payloads and framebuffer texture names.
  program("", null, "", 0), uniform("", null, "", 0),
  target("", null, "", 0), copyTexture("", null, "", 0),
  upload1D("", null, "", 0),
  // Only for the game world's projection. Screen widgets and private surfaces keep their own.
  worldView("", null, "", 0);

  static {
    if (values().length > 256) throw new IllegalStateException("Panel opcode no longer fits in a byte");
  }

  final String owner, method, descriptor;
  // A negative count carries a length-prefixed copy of the NIO range used by the command.
  final int elements;

  PanelOp(String arguments) { this(11, arguments); }

  PanelOp(int version, String arguments) {
    this("org/lwjgl/opengl/GL" + version, null, arguments, 0);
  }

  PanelOp(String arguments, String method, int elements) {
    this("org/lwjgl/opengl/GL11", method, arguments, elements);
  }

  PanelOp(String owner, String method, String arguments, int elements) {
    this.owner = owner;
    this.method = method == null ? name() : method;
    this.descriptor = "(" + arguments + ")V";
    this.elements = elements;
  }
}
