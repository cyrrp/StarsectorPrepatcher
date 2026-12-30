package com.starsector.prepatcher.headless.compat;

import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** These HUD paths run in advance() only when there is an actual player flagship. */
public final class CockpitDrawing {
  private CockpitDrawing() {}

  public static final String SYSTEM = "System_Marker/plugins/STM_EveryFramePlugin";
  public static final String ENGINE_REPAIR = "System_Marker/plugins/STM_EngineRepairMarkerPlugin";
  public static final String WEAPON_REPAIR = "System_Marker/plugins/STM_WeaponRepairMarkerPlugin";
  public static final String TORPEDO = "System_Marker/plugins/STM_TorpedoMarkerPlugin";
  public static final String ARMOR = "org/selkie/kol/plugins/KOL_ArmorPaperdolls";
  public static final String RADAR = "org/lazywizard/radar/plugins/CombatRadarPlugin";
  private static final String VECTOR = "Lorg/lwjgl/util/vector/Vector2f;";
  private static final String ARC = "(Ljava/awt/Color;FF" + VECTOR;
  private static final String FONT = "org/lazywizard/lazylib/ui/LazyFont$DrawableString";
  private static final String TEXT = "drawFont(Lcom/fs/starfarer/api/combat/CombatEngineAPI;L" + FONT
      + ";Ljava/lang/String;Ljava/awt/Color;F" + VECTOR + "FZ)V";
  private static final String GL = "org/lwjgl/opengl/GL11";
  private static final String COMBAT = "Lcom/fs/starfarer/api/combat/";
  private static final String VIEWPORT = "com/fs/starfarer/api/combat/ViewportAPI";
  private static final String DOTS = "glLineWidth glColor4ub glBegin glVertex2f glEnd";
  private static final Map<String, String> MARKS = Map.of("glIn(L" + VIEWPORT + ";)V",
      "glMatrixMode glPushMatrix glLoadIdentity glOrtho glMatrixMode glPushMatrix"
          + " glLoadIdentity glDisable glEnable glHint glEnable glBlendFunc glTranslatef",
      "glOut()V", "glDisable glMatrixMode glPopMatrix glMatrixMode glPopMatrix glPopAttrib",
      "drawArc" + ARC + "FFFFFF)V", DOTS, "drawArcFacing" + ARC + "FFF)V", DOTS);
  private static final Set<String> SOURCES =
      Set.of("java/awt/Color.getRed()I", "java/awt/Color.getGreen()I", "java/awt/Color.getBlue()I",
          "java/lang/Math.round(F)I", "java/lang/Math.min(II)I", "java/lang/Math.max(II)I", VIEWPORT + ".getLLX()F",
          VIEWPORT + ".getLLY()F", VIEWPORT + ".getVisibleWidth()F", VIEWPORT + ".getVisibleHeight()F",
          VIEWPORT + ".getViewMult()F", "com/fs/starfarer/api/combat/CombatEngineAPI.getViewport()L" + VIEWPORT + ";",
          "org/lwjgl/util/vector/Vector2f.<init>(FF)V", SYSTEM + ".rotate(" + VECTOR + "F)" + VECTOR,
          SYSTEM + ".getPoint(" + VECTOR + "FF)" + VECTOR);

  private static String key(MethodModel method) {
    return method.methodName().stringValue() + method.methodType().stringValue();
  }

  private static String site(InvokeInstruction call) {
    return call.owner().asInternalName() + "." + call.name().stringValue() + call.type().stringValue();
  }

  // Only the four checked geometry helpers are pure. Preserve the plugins which compute the
  // positions, read weapon/repair state and populate text caches, including all their arguments.
  private static void verifyGeometry(CodeModel method, String expected) {
    var calls = new ArrayList<String>();
    for (var e : method) {
      if (e instanceof InvokeInstruction call) {
        if (call.opcode() == Opcode.INVOKESTATIC && call.owner().asInternalName().equals(GL)
            && call.typeSymbol().returnType().descriptorString().equals("V"))
          calls.add(call.name().stringValue());
        else
          if (!SOURCES.contains(site(call))) throw new IllegalStateException("Unknown marker operation " + site(call));
      } else if (e instanceof Instruction i) {
        switch (i.opcode()) {
          case PUTFIELD, PUTSTATIC, INVOKEDYNAMIC, IASTORE, LASTORE, FASTORE, DASTORE, AASTORE, BASTORE, CASTORE,
              SASTORE, MONITORENTER, MONITOREXIT, ATHROW ->
            throw new IllegalStateException("Marker write");
          default -> {
          }
        }
      }
    }
    if (!expected.equals(String.join(" ", calls))) throw new IllegalStateException("Unknown marker geometry " + calls);
  }

  static byte[] apply(String name, byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(name)) throw new IllegalArgumentException(name);
    if (name.equals(SYSTEM)) {
      var methods = model.methods().stream().filter(m -> MARKS.containsKey(key(m))).toList();
      if (methods.size() != MARKS.size()) throw new IllegalStateException("Missing marker methods");
      for (var m : methods) verifyGeometry(m.code().orElseThrow(), MARKS.get(key(m)));
      model = cf.parse(cf.transformClass(model, ClassTransform.transformingMethods(methods::contains, (builder, e) -> {
        if (e instanceof CodeModel) builder.withCode(CodeBuilder::return_);
        else builder.with(e);
      })));
    }

    // Radar's checkInit must still initialize zoom and the renderer list. ArmorPaperdolls
    // also updates mutable sprite parameters. Remove only the terminal rendering calls.
    var targets = switch (name) {
      case SYSTEM -> Set.of(TEXT);
      case ENGINE_REPAIR -> Set.of("drawEngineRepair(" + COMBAT + "ShipAPI;" + COMBAT
          + "ShipEngineControllerAPI$ShipEngineAPI;Ljava/awt/Color;F)V");
      case WEAPON_REPAIR -> Set.of("drawWeaponRepair(" + COMBAT + "WeaponAPI;Ljava/awt/Color;F)V");
      case TORPEDO -> Set.of("drawTriangle(Ljava/awt/Color;F" + VECTOR + "FF)V");
      case ARMOR ->
        Set.of("advance(FLjava/util/List;)V", "drawPaperdoll(Lcom/fs/starfarer/api/combat/ShipAPI;" + VECTOR + "F)V");
      case RADAR -> Set.of("checkInit()V");
      default -> throw new IllegalArgumentException(name);
    };
    var edits = new ArrayList<String>();
    var output =
        cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> targets.contains(key(m)), (b, e) -> {
          if (e instanceof InvokeInstruction c) {
            var id = site(c);
            if ((name.equals(ENGINE_REPAIR) || name.equals(WEAPON_REPAIR) || name.equals(TORPEDO))
                && c.opcode() == Opcode.INVOKESTATIC && c.owner().asInternalName().equals(GL)) {
              // Preserve repair progress, mine timers, alarms and all vertex arguments.
              switch (id) {
                case GL + ".glColor4ub(BBBB)V" -> b.pop2().pop2();
                case GL + ".glLineWidth(F)V", GL + ".glBegin(I)V" -> b.pop();
                case GL + ".glVertex2f(FF)V" -> b.pop2();
                case GL + ".glEnd()V" -> {
                }
                default -> throw new IllegalStateException("Unknown marker drawing " + id);
              }
            } else
              if (name.equals(SYSTEM) && c.opcode() == Opcode.INVOKEVIRTUAL && id.equals(FONT + ".drawAtAngle(FFF)V")) {
                b.pop2().pop2();
              } else if (name.equals(ARMOR) && c.opcode() == Opcode.INVOKESTATIC
                  && (id.equals("org/magiclib/util/MagicUI.openGLForMiscWithinViewport()V")
                      || id.equals("org/magiclib/util/MagicUI.closeGLForMiscWithinViewport()V"))) {
                        // No receiver or arguments.
                      } else
                if (name.equals(ARMOR) && c.opcode() == Opcode.INVOKEINTERFACE
                    && id.equals("com/fs/starfarer/api/graphics/SpriteAPI.renderAtCenter(FF)V")) {
                      b.pop2().pop();
                    } else
                  if (name.equals(RADAR) && c.opcode() == Opcode.INVOKESTATIC
                      && id.equals("org/lwjgl/opengl/Display.getWidth()I")) {
                        b.sipush((short) 1024);
                      } else {
                        b.with(e);
                        return;
                      }
            edits.add(c.name().stringValue());
          } else b.with(e);
        }));
    List<String> expected = switch (name) {
      case SYSTEM -> List.of("drawAtAngle");
      case ENGINE_REPAIR, WEAPON_REPAIR -> List.of("glColor4ub", "glLineWidth", "glBegin", "glVertex2f", "glEnd");
      case TORPEDO -> List.of("glColor4ub", "glBegin", "glVertex2f", "glEnd");
      case ARMOR -> List.of("openGLForMiscWithinViewport", "closeGLForMiscWithinViewport", "renderAtCenter");
      default -> List.of("getWidth");
    };
    if (!expected.equals(edits)) throw new IllegalStateException("Unexpected calls in " + name + " " + edits);
    return output;
  }
}
