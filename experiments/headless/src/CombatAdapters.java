import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.*;
import java.security.*;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Set;

/** Separates presentation from the two mixed callbacks in the installed RC10 pack. */
final class CombatAdapters implements ClassFileTransformer {
  static final String SYSTEM = "originem/al/shipsystems/scripts/AL_ApproLightFluxStats";
  static final String WEAPON = "data/scripts/weapons/StingerOnHitEffect";
  static final String API = "Lcom/fs/starfarer/api/combat/";
  static final String SHIP = API + "ShipAPI;";
  static final String ENTITY = API + "CombatEntityAPI;";
  static final String PROJECTILE = API + "DamagingProjectileAPI;";
  static final String VECTOR = "Lorg/lwjgl/util/vector/Vector2f;";
  static final String APPLY = "(" + API + "MutableShipStatsAPI;Ljava/lang/String;"
      + "Lcom/fs/starfarer/api/plugins/ShipSystemStatsScript$State;F)V";
  static final String HIT =
      "(" + PROJECTILE + ENTITY + VECTOR + "Z" + API + "listeners/ApplyDamageResultAPI;" + API + "CombatEngineAPI;)V";
  private static final ClassDesc HOOK = ClassDesc.of("com.starsector.prepatcher.headless.compat.CombatEffects");
  private static final Set<String> installed = ConcurrentHashMap.newKeySet();
  private static volatile Throwable failure;

  static void report(boolean requireBoth) {
    if (failure != null || requireBoth && installed.size() != 2)
      throw new IllegalStateException("Mixed callbacks installed: " + installed, failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (!SYSTEM.equals(name) && !WEAPON.equals(name)) return null;
    try {
      byte[] updated = port(name, input);
      installed.add(name);
      System.out.println("[Probe] mixed callback " + name);
      return updated;
    } catch (RuntimeException | LinkageError problem) {
      failure = problem;
      throw problem;
    }
  }

  static byte[] port(String name, byte[] input) {
    boolean system = SYSTEM.equals(name);
    String expected = system ? "33cd003c8cdaa0511f4b650692d6a61160c5b722689d4ee5ee7f722659c15d3e"
        : "b13bbf064064a7a7dec04b2c58e46ac555e806d4b77df447ad564d467789da6c";
    try {
      String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!expected.equals(actual)) throw new IllegalArgumentException("Unrecognised callback " + name + " " + actual);
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }

    ClassFile cf = ClassFile.of(ClassFile.DebugElementsOption.DROP_DEBUG, ClassFile.LineNumbersOption.DROP_LINE_NUMBERS,
        ClassFile.StackMapsOption.GENERATE_STACK_MAPS);
    var model = cf.parse(input);
    if (!name.equals(model.thisClass().asInternalName())) throw new IllegalArgumentException(name);
    var method = model.methods().stream().filter(m -> m.methodName().equalsString(system ? "apply" : "onHit")
        && m.methodType().equalsString(system ? APPLY : HIT)).findFirst().orElseThrow();
    byte[] output = cf.transformClass(model,
        ClassTransform.transformingMethods(m -> m == method, MethodTransform.transformingCode(new CodeTransform() {
          int offset;

          private void hook(CodeBuilder b, String method, String descriptor) {
            b.invokestatic(HOOK, method, MethodTypeDesc.ofDescriptor(descriptor));
          }

          @Override
          public void accept(CodeBuilder b, CodeElement e) {
            if (e instanceof Instruction i) {
              int pc = offset;
              offset += i.sizeInBytes();
              if (system) {
                // Preserve stats, thrust vector, control state and velocity write.
                if (pc == 33) hook(b.aload(5).fload(4), "trail", "(" + SHIP + "F)V");
                if (pc >= 33 && pc < 361 || pc >= 423 && pc < 437) return;
                if (pc == 632) hook(b.aload(5).fload(4).fload(10), "jet", "(" + SHIP + "FF)V");
                if (pc >= 632 && pc < 902) return;
              } else {
                // Both decisions and the magnitude are scoped to this weapon. Keep applyDamage intact.
                if (pc == 0 || pc == 22) {
                  hook(b.aload(1), pc == 0 ? "chance" : "damageTypeRoll", "(" + PROJECTILE + ")D");
                  return;
                }
                if (pc == 16) {
                  hook(b.aload(1), "damage", "(FF" + PROJECTILE + ")F");
                  return;
                }
                if (pc == 48) hook(b.aload(1).aload(2).aload(3), "hit", "(" + PROJECTILE + ENTITY + VECTOR + ")V");
                if (pc >= 48 && pc < 194) return;
              }
            }
            b.with(e);
          }
        })));
    var issues = cf.verify(output);
    if (!issues.isEmpty()) throw new IllegalStateException(issues.getFirst());
    return output;
  }
}
