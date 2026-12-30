package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.HudLines;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;

/** Keep Leading Pip's input, targeting, projection, color cache and both indicator paths. */
final class LeadingPip {
  static final String TARGET = "data/scripts/everyframe/TargetingLeadIndicator";
  private static final String SHIP = "Lcom/fs/starfarer/api/combat/ShipAPI;";
  private static final String ADVANCE = "advance(FLjava/util/List;)V";
  private static final String COLOR = "setPipColorIfNeeded(" + SHIP + SHIP + "FF)V";
  private static final String LOOP = "glBegin glVertex2f glVertex2f glVertex2f glVertex2f glEnd ";
  private static final String DRAW = "glPushAttrib getWidth getPixelScaleFactor getHeight getPixelScaleFactor "
      + "glViewport glMatrixMode glPushMatrix glLoadIdentity glOrtho glMatrixMode glPushMatrix glLoadIdentity "
      + "glDisable glEnable glHint glEnable glBlendFunc glTranslatef glLineWidth "
      + LOOP + LOOP + "glDisable glMatrixMode glPopMatrix glMatrixMode glPopMatrix glPopAttrib ";
  private static final ClassDesc LINES = HudLines.class.describeConstable().orElseThrow();

  private LeadingPip() {}

  static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(TARGET)) throw new IllegalStateException(TARGET);
    var draw = new StringBuilder();
    var color = new StringBuilder();
    byte[] result = cf.transformClass(model, ClassTransform.transformingMethods((mb, e) -> {
      if (e instanceof CodeModel body) {
        var m = body.parent().orElseThrow();
        String key = m.methodName().stringValue() + m.methodType().stringValue();
        if (ADVANCE.equals(key) || COLOR.equals(key)) {
          var calls = ADVANCE.equals(key) ? draw : color;
          mb.transformCode(body, new CodeTransform() {
            private Opcode previous;

            @Override
            public void accept(CodeBuilder b, CodeElement element) {
              if (element instanceof InvokeInstruction call && call.owner().asInternalName().startsWith("org/lwjgl/opengl/")) {
                calls.append(call.name().stringValue()).append(' ');
                redirect(b, call, previous);
              } else b.with(element);
              if (element instanceof Instruction i) previous = i.opcode();
            }
          });
          return;
        }
      }
      mb.with(e);
    }));
    if (!DRAW.contentEquals(draw) || !"glColor4ub ".contentEquals(color))
      throw new IllegalStateException("Unexpected Leading Pip calls " + draw + color);
    return result;
  }

  private static void redirect(CodeBuilder b, InvokeInstruction call, Opcode previous) {
    String owner = call.owner().asInternalName(), name = call.name().stringValue();
    String key = name + call.type().stringValue();
    if (call.opcode() != Opcode.INVOKESTATIC) throw new IllegalStateException(key);
    if (owner.equals("org/lwjgl/opengl/Display")) {
      switch (key) {
        case "getWidth()I", "getHeight()I" -> {
          var settings = ClassDesc.of("com.fs.starfarer.api.SettingsAPI");
          b.invokestatic(ClassDesc.of("com.fs.starfarer.api.Global"), "getSettings", MethodTypeDesc.of(settings))
              .invokeinterface(settings, name.equals("getWidth") ? "getScreenWidthPixels" : "getScreenHeightPixels",
                  MethodTypeDesc.ofDescriptor("()F")).f2i();
        }
        case "getPixelScaleFactor()F" -> b.fconst_1(); // Settings dimensions already in pixels.
        default -> throw new IllegalStateException(key);
      }
      return;
    }
    if (!owner.equals("org/lwjgl/opengl/GL11")) throw new IllegalStateException(owner);
    // Drop only device state. Keep evaluation of every argument, including all viewport queries.
    switch (key) {
      case "glPushMatrix()V", "glLoadIdentity()V", "glPopMatrix()V", "glPopAttrib()V" -> {}
      case "glPushAttrib(I)V", "glMatrixMode(I)V", "glEnable(I)V", "glDisable(I)V" -> b.pop();
      case "glBlendFunc(II)V", "glHint(II)V" -> b.pop2();
      case "glViewport(IIII)V" -> b.pop2().pop2();
      case "glOrtho(DDDDDD)V" -> b.pop2().pop2().pop2().pop2().pop2().pop2();
      case "glBegin(I)V" -> {
        if (previous != Opcode.ICONST_2) throw new IllegalStateException("Expected GL_LINE_LOOP");
        b.pop();
      }
      case "glTranslatef(FFF)V" -> b.invokestatic(LINES, "translate", call.typeSymbol());
      case "glLineWidth(F)V" -> b.invokestatic(LINES, "width", call.typeSymbol());
      case "glColor4ub(BBBB)V" -> b.invokestatic(LINES, "color", call.typeSymbol());
      case "glVertex2f(FF)V" -> b.invokestatic(LINES, "vertex", call.typeSymbol());
      case "glEnd()V" -> b.invokestatic(LINES, "closeLoop", call.typeSymbol());
      default -> throw new IllegalStateException(key);
    }
  }
}
