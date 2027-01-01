package com.starsector.prepatcher.headless.core;

/** RC10 panel commands. Wire order is shared with the isolated LWJGL 2 display process. */
public enum PanelOp {
  glBegin("I"), glEnd(""), glBindTexture("II"), glBlendFunc("II"), glColor4ub("BBBB"), glColorMask("ZZZZ"),
  glEnable("I"), glDisable("I"), glPushMatrix(""), glPopMatrix(""), glRotatef("FFFF"), glScalef("FFF"),
  glTranslatef("FFF"), glTexCoord2f("FF"), glVertex2f("FF"), glHint("II"), glLineWidth("F"), glScissor("IIII"),
  glAlphaFunc("IF"), glStencilFunc("III"), glStencilOp("III"), glTexParameteri("III"),
  view("FFFFF", "o00000"), popView("", "Õ00000"), glVertex3d("DDD"), glColor3d("DDD"), screen("FFF", "o00000"),
  glColor4f("FFFF"), glRectf("FFFF"), glPushAttrib("I"), glPopAttrib("");

  final String descriptor, projection;

  PanelOp(String arguments) {
    this(arguments, null);
  }

  PanelOp(String arguments, String projection) {
    this.projection = projection;
    descriptor = "(" + arguments + ")V";
  }
}
