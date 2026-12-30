package com.starsector.prepatcher.headless.compat;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;

/** Omit device drawing inside combat callbacks while keeping controls, timers and UI state. */
public final class Presentation {
  private Presentation() {}

  private static final String QOL = "data/plugins/qolp_shipDirection";
  private static final String MARKER = "data/scripts/plugins/PTilt_shipDirection";
  private static final String ICONS = "data/scripts/plugins/RS_VarIconRenderPlugin";
  private static final String CHATTER = "org/histidine/chatter/combat/ChatterCombatDrawer";
  private static final String SPRITE = "com/fs/starfarer/api/graphics/SpriteAPI";
  private static final String GL = "org/lwjgl/opengl/GL11";

  public static byte[] apply(String name, byte[] input) {
    if (name == null) return null;
    return switch (name) {
      case CockpitDrawing.SYSTEM, CockpitDrawing.ARMOR, CockpitDrawing.RADAR, CockpitDrawing.ENGINE_REPAIR,
          CockpitDrawing.WEAPON_REPAIR, CockpitDrawing.TORPEDO -> CockpitDrawing.apply(name, input);
      case LeadingPip.TARGET -> LeadingPip.apply(input);
      case QOL, MARKER, ICONS, CHATTER -> omitDrawing(name, input);
      default -> null;
    };
  }

  private static byte[] omitDrawing(String name, byte[] input) {
    var cf = ClassFile.of(ClassFile.DeadLabelsOption.DROP_DEAD_LABELS);
    var model = cf.parse(input);
    if (!name.equals(model.thisClass().asInternalName())) throw new IllegalArgumentException(name);
    boolean chatter = name.equals(CHATTER);
    int[] count = new int[1];
    byte[] output = cf.transformClass(model,
        ClassTransform.transformingMethods(
            m -> chatter
                ? (m.methodName().equalsString("drawMessages") && m.methodType().equalsString("()V"))
                    || (m.methodName().equalsString("drawIntro") && m.methodType().equalsString("(F)V"))
                : m.methodName().equalsString("advance") && m.methodType().equalsString("(FLjava/util/List;)V"),
            (builder, e) -> {
              if (!(e instanceof CodeModel body)) {
                builder.with(e);
                return;
              }
              count[0]++;
              builder.withCode(b -> {
                if (chatter) omitChatterDrawing(body, b);
                else omitMarkerDrawing(name, body, b);
              });
            }));
    if (count[0] != (chatter ? 2 : 1)) throw new IllegalStateException("Missing drawing method in " + name);
    return output;
  }

  // Keep the entire original control flow and all argument evaluation. This includes both plugins'
  // player/target caches, QoL's phase clock, and RogueSynth's keyboard edge and icon toggle.
  private static void omitMarkerDrawing(String name, CodeModel body, CodeBuilder b) {
    int draws = 0;
    var state = new StringBuilder();
    for (var e : body) {
      if (e instanceof InvokeInstruction call) {
        String owner = call.owner().asInternalName();
        if (owner.equals(GL) && call.opcode() == Opcode.INVOKESTATIC) {
          String operation = call.name().stringValue();
          state.append(operation).append(' ');
          switch (operation + call.type().stringValue()) {
            case "glPushMatrix()V", "glLoadIdentity()V", "glEnd()V", "glPopAttrib()V", "glPopMatrix()V" -> {
            }
            case "glEnable(I)V", "glDisable(I)V" -> b.pop();
            case "glColor4f(FFFF)V" -> b.pop2().pop2();
            case "glOrtho(DDDDDD)V" -> b.pop2().pop2().pop2().pop2().pop2().pop2();
            default -> throw new IllegalStateException("Unexpected GL operation in " + name + ": " + operation);
          }
          continue;
        }
        if (owner.equals(SPRITE) && call.opcode() == Opcode.INVOKEINTERFACE
            && call.name().equalsString("renderAtCenter") && call.type().equalsString("(FF)V")) {
          b.pop2().pop();
          draws++;
          continue;
        }
      }
      b.with(e);
    }
    String expected =
        name.equals(QOL) ? "glPushMatrix glLoadIdentity glEnable glColor4f glOrtho glPopAttrib glPopMatrix "
            : "glPushMatrix glLoadIdentity glOrtho glEnd glDisable glPopAttrib glColor4f glPopMatrix ";
    if (draws != (name.equals(ICONS) ? 1 : 6) || !expected.contentEquals(state))
      throw new IllegalStateException("Unexpected combat marker drawing in " + name);
  }

  // Chatter 1.15.2. The visual region begins with lazy font initialization and ends after the GL teardown.
  // drawIntro gates, pause handling, expiry and intro clearing precede it. Elapsed time and sound follow it.
  // Message queue updates live in ChatterCombatPlugin and remain untouched.
  private static void omitChatterDrawing(CodeModel body, CodeBuilder b) {
    boolean intro = body.parent().orElseThrow().methodName().equalsString("drawIntro");
    int starts = 0, opens = 0, closes = 0, heights = 0;
    for (var e : body) {
      if (e instanceof FieldInstruction field && field.opcode() == Opcode.GETSTATIC
          && field.owner().asInternalName().equals(CHATTER) && field.name().equalsString("fontLoaded")
          && field.type().equalsString("Z"))
        starts++;
      if (starts == closes) {
        b.with(e);
        continue;
      }
      if (e instanceof FieldInstruction field
          && (field.opcode() == Opcode.PUTFIELD || field.opcode() == Opcode.PUTSTATIC)) {
        if (!field.owner().asInternalName().equals(CHATTER + "$FleetIntro") || !field.name().equalsString("textHeight")
            || !field.type().equalsString("Ljava/lang/Integer;"))
          throw new IllegalStateException("Unexpected state write in Chatter drawing");
        heights++;
      }
      if (e instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKESTATIC
          && call.owner().asInternalName().equals(CHATTER) && call.type().equalsString("()V")) {
        if (call.name().equalsString("openGL11ForText")) opens++;
        if (call.name().equalsString("closeGL11ForText")) closes++;
      }
    }
    if (starts != 1 || opens != 1 || closes != 1 || heights != (intro ? 2 : 0))
      throw new IllegalStateException("Unexpected Chatter drawing region");
  }
}
