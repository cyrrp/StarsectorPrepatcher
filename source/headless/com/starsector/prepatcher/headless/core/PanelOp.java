package com.starsector.prepatcher.headless.core;

/** RC10 panel commands. Wire order is shared with the isolated LWJGL 2 display process. */
public enum PanelOp {
  glBegin("I"), glEnd(""), glColorMask("ZZZZ"), glEnable("I"), glDisable("I"), glPushAttrib("I"),
  glPopAttrib(""),
  glColor3b("BBB"), glColor3ub("BBB"), glColor3f("FFF"), glColor3d("DDD"), glColor4b("BBBB"), glColor4ub("BBBB"),
  glColor4f("FFFF"), glColor4d("DDDD"),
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
  glActiveTexture(13, "I"), glMultiTexCoord1f(13, "IF"), glMultiTexCoord1d(13, "ID"),
  glMultiTexCoord2f(13, "IFF"), glMultiTexCoord2d(13, "IDD"), glMultiTexCoord3f(13, "IFFF"),
  glMultiTexCoord3d(13, "IDDD"), glMultiTexCoord4f(13, "IFFFF"), glMultiTexCoord4d(13, "IDDDD"),
  glBlendEquation(14, "I"), glBlendColor(14, "FFFF"), glBlendFuncSeparate(14, "IIII"),
  glBlendEquationSeparate(20, "II"), glStencilFuncSeparate(20, "IIII"), glStencilMaskSeparate(20, "II"),
  glStencilOpSeparate(20, "IIII"),
  view("FFFFF", "o00000"), screen("FFF", "o00000"), popView("", "Õ00000"),
  // Synthesized by PanelArrays at a glDrawArrays or glDrawElements call.
  drawArrays("", null, "", 0);

  final String owner, method, descriptor;
  final int elements;

  PanelOp(String arguments) { this(11, arguments); }

  PanelOp(int version, String arguments) {
    this("org/lwjgl/opengl/GL" + version, null, arguments, 0);
  }

  PanelOp(String arguments, String projection) {
    this("com/fs/graphics/util/B", projection, arguments, 0);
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
