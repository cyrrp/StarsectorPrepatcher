import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;

/** Graphics calls made inside combat ticks in the RC10 mod pack. No render callbacks are invoked by the worker. */
final class Presentation implements ClassFileTransformer {
  private static final String QOL = "data/plugins/qolp_shipDirection";
  private static final String MARKER = "data/scripts/plugins/PTilt_shipDirection";
  private static final String ICONS = "data/scripts/plugins/RS_VarIconRenderPlugin";
  private static final String CHATTER = "org/histidine/chatter/combat/ChatterCombatDrawer";
  private static final String SPRITE = "com/fs/starfarer/api/graphics/SpriteAPI";
  private static final String GL = "org/lwjgl/opengl/GL11";
  private static final Set<String> targets =
      Set.of(QOL, MARKER, ICONS, CHATTER, CockpitDrawing.SYSTEM, CockpitDrawing.ARMOR, CockpitDrawing.RADAR,
          CockpitDrawing.ENGINE_REPAIR, CockpitDrawing.WEAPON_REPAIR, CockpitDrawing.TORPEDO);
  private static final Set<String> applied = new ConcurrentSkipListSet<>();
  private static volatile Throwable failure;

  static void register(Instrumentation inst) {
    inst.addTransformer(new Presentation());
  }

  static void report() {
    if (failure != null) throw new IllegalStateException("Combat presentation transform failed", failure);
    System.out.println("[Probe] omitted combat drawing in " + applied);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (name == null || !targets.contains(name)) return null;
    try {
      byte[] output = apply(name, input);
      applied.add(name);
      return output;
    } catch (RuntimeException | LinkageError e) {
      failure = new IllegalStateException(name, e);
      throw e;
    }
  }

  static byte[] apply(String name, byte[] input) {
    if (name.equals(CockpitDrawing.SYSTEM) || name.equals(CockpitDrawing.ARMOR) || name.equals(CockpitDrawing.RADAR)
        || name.equals(CockpitDrawing.ENGINE_REPAIR) || name.equals(CockpitDrawing.WEAPON_REPAIR)
        || name.equals(CockpitDrawing.TORPEDO))
      return CockpitDrawing.apply(name, input);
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
