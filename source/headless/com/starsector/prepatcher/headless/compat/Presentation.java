package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.HudCommands;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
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
  private static final String ECM = "levianeer/draconis/data/scripts/shipsystems/XLII_ECM_SuiteStats";
  private static final String SYSTEM_APPLY = "(Lcom/fs/starfarer/api/combat/MutableShipStatsAPI;Ljava/lang/String;"
      + "Lcom/fs/starfarer/api/plugins/ShipSystemStatsScript$State;F)V";
  private static final String SPRITE = "com/fs/starfarer/api/graphics/SpriteAPI";
  private static final String GL = "org/lwjgl/opengl/GL11";

  public static byte[] apply(String name, byte[] input) {
    if (name == null) return null;
    return switch (name) {
      case CockpitDrawing.SYSTEM, CockpitDrawing.ARMOR, CockpitDrawing.RADAR, CockpitDrawing.ENGINE_REPAIR,
          CockpitDrawing.WEAPON_REPAIR, CockpitDrawing.TORPEDO -> CockpitDrawing.apply(name, input);
      case LeadingPip.TARGET -> LeadingPip.apply(input);
      case QOL, MARKER, ICONS, CHATTER, ECM -> adapt(name, input);
      default -> null;
    };
  }

  private static byte[] adapt(String name, byte[] input) {
    var cf = ClassFile.of(ClassFile.DeadLabelsOption.DROP_DEAD_LABELS);
    var model = cf.parse(input);
    if (!name.equals(model.thisClass().asInternalName())) throw new IllegalArgumentException(name);
    boolean chatter = name.equals(CHATTER);
    int[] count = new int[1];
    byte[] output = cf.transformClass(model,
        ClassTransform.transformingMethods(
            m -> switch (name) {
              case CHATTER -> (m.methodName().equalsString("drawMessages") && m.methodType().equalsString("()V"))
                  || (m.methodName().equalsString("drawIntro") && m.methodType().equalsString("(F)V"));
              case ECM -> m.methodName().equalsString("apply") && m.methodType().equalsString(SYSTEM_APPLY);
              default -> m.methodName().equalsString("advance") && m.methodType().equalsString("(FLjava/util/List;)V");
            },
            (builder, e) -> {
              if (!(e instanceof CodeModel body)) {
                builder.with(e);
                return;
              }
              count[0]++;
              builder.withCode(b -> {
                if (chatter) omitChatterDrawing(body, b);
                else markerDrawing(name, body, b);
              });
            }));
    if (count[0] != (chatter ? 2 : 1)) throw new IllegalStateException("Missing drawing method in " + name);
    return output;
  }

  static void display(CodeBuilder b, String key) {
    switch (key) {
      case "getWidth()I", "getHeight()I" -> {
        var settings = ClassDesc.of("com.fs.starfarer.api.SettingsAPI");
        b.invokestatic(ClassDesc.of("com.fs.starfarer.api.Global"), "getSettings", MethodTypeDesc.of(settings))
            .invokeinterface(settings, key.equals("getWidth()I") ? "getScreenWidthPixels" : "getScreenHeightPixels",
                MethodTypeDesc.ofDescriptor("()F")).f2i();
      }
      case "getPixelScaleFactor()F" -> b.fconst_1(); // Settings dimensions already in pixels.
      default -> throw new IllegalStateException(key);
    }
  }

  // Keep all argument evaluation and the game logic on both sides of the draw, including
  // the sprite angle and the missile scan that follows the Draconis ring.
  private static void markerDrawing(String name, CodeModel body, CodeBuilder b) {
    boolean screen = name.equals(ECM);
    int draws = 0;
    var state = new StringBuilder();
    for (var e : body) {
      if (e instanceof InvokeInstruction call) {
        String owner = call.owner().asInternalName();
        if (screen && owner.equals("org/lwjgl/opengl/Display") && call.opcode() == Opcode.INVOKESTATIC) {
          state.append(call.name().stringValue()).append(' ');
          display(b, call.name().stringValue() + call.type().stringValue());
          continue;
        }
        if (owner.equals(GL) && call.opcode() == Opcode.INVOKESTATIC) {
          String operation = call.name().stringValue();
          state.append(operation).append(' ');
          switch (operation + call.type().stringValue()) {
            case "glPushMatrix()V", "glLoadIdentity()V", "glEnd()V", "glPopAttrib()V", "glPopMatrix()V" -> {
            }
            case "glEnable(I)V", "glDisable(I)V", "glPushAttrib(I)V", "glMatrixMode(I)V" -> b.pop();
            case "glColor4f(FFFF)V", "glViewport(IIII)V" -> b.pop2().pop2();
            case "glOrtho(DDDDDD)V" -> b.pop2().pop2().pop2().pop2().pop2().pop2();
            default -> throw new IllegalStateException("Unexpected GL operation in " + name + ": " + operation);
          }
          continue;
        }
        if (owner.equals(SPRITE) && call.opcode() == Opcode.INVOKEINTERFACE
            && call.name().equalsString("renderAtCenter") && call.type().equalsString("(FF)V")) {
          if (screen) {
            state.append("renderAtCenter ");
            b.invokestatic(HudCommands.class.describeConstable().orElseThrow(), "centered",
                MethodTypeDesc.ofDescriptor("(L" + SPRITE + ";FF)V"));
          } else b.pop2().pop();
          draws++;
          continue;
        }
      }
      b.with(e);
    }
    String expected = switch (name) {
      case ECM -> "glPushAttrib glMatrixMode glPushMatrix getWidth getHeight glViewport getWidth getHeight "
          + "glOrtho glEnable glEnable renderAtCenter glPopMatrix glPopAttrib ";
      case QOL -> "glPushMatrix glLoadIdentity glEnable glColor4f glOrtho glPopAttrib glPopMatrix ";
      default -> "glPushMatrix glLoadIdentity glOrtho glEnd glDisable glPopAttrib glColor4f glPopMatrix ";
    };
    if (draws != (screen || name.equals(ICONS) ? 1 : 6) || !expected.contentEquals(state))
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
