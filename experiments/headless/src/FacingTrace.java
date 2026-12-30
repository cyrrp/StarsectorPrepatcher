import com.starsector.prepatcher.headless.core.FacingGuard;
import com.fs.starfarer.api.combat.ShipAPI;
import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.Locale;

/** Optional investigation of non-converging RC10 turns. Never changes an angle or velocity. */
public final class FacingTrace {
  static final boolean ENABLED = Boolean.getBoolean("traceFacing");
  static final String BASE = "com/fs/starfarer/combat/entities/BaseEntity";
  private static boolean baseHook, shipHook;
  private static final Peak facing = new Peak("facing"), spin = new Peak("spin");
  static int tick;

  private static final class Peak {
    final String field;
    float max;
    int seen;
    int issues;
    int exponent = 12;

    Peak(String field) {
      this.field = field;
    }

    void observe(Object entity, float value) {
      if (!(entity instanceof ShipAPI ship)) return;
      seen++;
      float magnitude = Math.abs(value);
      if (Float.isFinite(magnitude)) max = Math.max(max, magnitude);
      if (magnitude < 0x1p13f) return;
      int bin = Math.getExponent(value);
      if (bin <= exponent && Float.isFinite(value)) return;
      exponent = Math.max(exponent, bin);
      if (++issues > 32) return;
      try {
        var hull = ship.getHullSpec();
        System.err.printf(Locale.ROOT,
            "[Facing] tick=%d %s=%s value=%s hull=%s id=%s oldFacing=%s oldSpin=%s parent=%s hulk=%s%n", tick, field,
            value, Float.toHexString(value), hull == null ? null : hull.getHullId(), ship.getId(), ship.getFacing(),
            ship.getAngularVelocity(), ship.getParentStation() == null ? null : ship.getParentStation().getId(),
            ship.isHulk());
      } catch (RuntimeException unavailable) {
        System.err.printf("[Facing] tick=%d %s=%s incomplete ship (%s)%n", tick, field, value, unavailable);
      }
      StackWalker.getInstance().forEach(frame -> System.err.println("[Facing]    " + frame));
    }
  }

  public static void onSpin(Object entity, float value) {
    spin.observe(entity, value);
  }
  public static void onFacing(Object entity, float value) {
    facing.observe(entity, value);
  }

  static byte[] apply(byte[] input, boolean base) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(base ? BASE : FacingGuard.SHIP))
      throw new IllegalArgumentException("Expected angle owner");
    var name = base ? "setAngularVelocity" : "setFacing";
    var method =
        model.methods().stream().filter(m -> m.methodName().equalsString(name) && m.methodType().equalsString("(F)V"))
            .findFirst().orElseThrow();
    method.code().orElseThrow();
    // Ship is already guarded. Preserve the checked loop and its original exit semantics.
    var out = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m == method, new CodeTransform() {
      public void atStart(CodeBuilder b) {
        b.aload(0).fload(1).invokestatic(ClassDesc.of("FacingTrace"), base ? "onSpin" : "onFacing",
            MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;F)V"));
      }

      public void accept(CodeBuilder b, CodeElement e) {
        b.with(e);
      }
    }));
    var body = cf.parse(out).methods().stream()
        .filter(m -> m.methodName().equalsString(name) && m.methodType().equalsString("(F)V")).findFirst().orElseThrow()
        .code().orElseThrow();
    var calls = body.elementStream().filter(java.lang.classfile.instruction.InvokeInstruction.class::isInstance)
        .map(java.lang.classfile.instruction.InvokeInstruction.class::cast).toList();
    if (calls.isEmpty() || !calls.getFirst().owner().asInternalName().equals("FacingTrace")
        || !base && calls.stream().filter(i -> i.opcode() == Opcode.INVOKESTATIC
            && i.owner().asSymbol().equals(FacingGuard.class.describeConstable().orElseThrow())
            && i.name().equalsString("subtract") && i.type().equalsString("(FF)F")).count() != 1)
      throw new IllegalStateException("Missing angle hooks");
    if (base) baseHook = true;
    else shipHook = true;
    return out;
  }

  static void report() {
    if (!ENABLED) return;
    if (!baseHook || !shipHook || facing.seen == 0) throw new IllegalStateException("Missing ship angle trace");
    System.out.printf(Locale.ROOT, "[Probe] facing trace turns=%d max=%s velocityWrites=%d maxSpin=%s warnings=%d%n",
        facing.seen, facing.max, spin.seen, spin.max, facing.issues + spin.issues);
  }
}
