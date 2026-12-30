import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.MessageDigest;
import java.security.ProtectionDomain;
import java.util.HexFormat;
import java.util.Map;

import static java.lang.constant.ConstantDescs.*;

/** Project Solace 0.4.2a. RC10 wraps these plugins in CustomCombatEntity and advances each one. */
final class Solace implements ClassFileTransformer {
  private static final String WEAPONS = "pigeonpun/projectsolace/weapons/";
  static final String DAEMELI = WEAPONS + "ps_daemelieffects$ps_daemeliProjectileCombatPlugin";
  static final String PUNCTATUS = WEAPONS + "ps_punctatuseffects$ps_punctatusQuakeCraterPlugin";
  // The effect slices below use bytecode offsets in these exact two inner classes.
  private static final Map<String, String> ORIGINAL =
      Map.of(DAEMELI, "f38f42289f4294ec259bc044f4c18490e4c4aa1d068712a0c00398b12f12f187", PUNCTATUS,
          "b2ac94b62a44654cc3f06fc609b66f43f5db548be9ec3efbe3f2d26c9212fc1a");
  private static final String API = "com.fs.starfarer.api.";
  private static final ClassDesc ENGINE = ClassDesc.of(API + "combat.CombatEngineAPI");
  private static final ClassDesc SHOT = ClassDesc.of(API + "combat.DamagingProjectileAPI");
  private static final ClassDesc WEAPON = ClassDesc.of(API + "combat.WeaponAPI");
  private static final ClassDesc INTERVAL = ClassDesc.of(API + "util.IntervalUtil");
  private static final MethodTypeDesc TICK = MethodTypeDesc.of(CD_void, CD_float);
  private static final MethodTypeDesc TEST = MethodTypeDesc.of(CD_boolean);
  private static volatile Throwable failure;

  static void register(Instrumentation inst) {
    inst.addTransformer(new Solace());
  }

  static void check() {
    if (failure != null) throw new IllegalStateException("Solace combat adapter failed", failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (name == null || !ORIGINAL.containsKey(name)) return null;
    try {
      if (!ORIGINAL.get(name).equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input))))
        throw new IllegalStateException("Unexpected Project Solace bytecode for " + name);
      var cf = ClassFile.of();
      var model = cf.parse(input);
      boolean railgun = name.equals(DAEMELI);
      byte[] result = cf.transformClass(model, (builder, e) -> {
        if (e instanceof MethodModel m && m.methodName().equalsString("render")) {
          // Inherit BaseCombatLayeredRenderingPlugin's empty render. No viewport or frame clock.
          builder.withMethodBody("advance", TICK, ClassFile.ACC_PUBLIC, b -> {
            b.invokestatic(ClassDesc.of(API + "Global"), "getCombatEngine", MethodTypeDesc.of(ENGINE))
                .invokeinterface(ENGINE, "isPaused", TEST).ifThen(CodeBuilder::return_);
            if (railgun) projectile(b, model.thisClass().asSymbol());
            else crater(b, model.thisClass().asSymbol());
            b.return_();
          });
        } else if (e instanceof MethodModel m
            && m.methodName().equalsString(railgun ? "startTheFun" : "doExplosionThings")) {
              builder.withMethodBody(m.methodName(), m.methodType(), m.flags().flagsMask(),
                  b -> effect(b, m.code().orElseThrow(), railgun));
            } else
          builder.with(e);
      });
      System.out.println("[Probe] Solace advance installed " + name);
      return result;
    } catch (Exception | LinkageError error) {
      failure = error;
      error.printStackTrace();
      return null;
    }
  }

  private static void projectile(CodeBuilder b, ClassDesc plugin) {
    b.aload(0).getfield(plugin, "projectile", SHOT).astore(2);
    b.aload(2).ifThen(Opcode.IFNULL, CodeBuilder::return_);
    b.aload(2).invokeinterface(SHOT, "isExpired", TEST).ifThen(CodeBuilder::return_);
    b.aload(2).invokeinterface(SHOT, "isFading", TEST).ifThen(CodeBuilder::return_);
    b.aload(0).aload(2).fload(1).invokevirtual(plugin, "calcCurrTimeTravel",
        MethodTypeDesc.of(CD_void, SHOT, CD_float));
    b.aload(0).aload(2).aload(2).invokeinterface(SHOT, "getWeapon", MethodTypeDesc.of(WEAPON))
        .invokevirtual(plugin, "calcCurrRadius", MethodTypeDesc.of(CD_float, SHOT, WEAPON)).pop();
    b.aload(0).aload(2).invokevirtual(plugin, "startTheFun", MethodTypeDesc.of(CD_void, SHOT));
  }

  private static void crater(CodeBuilder b, ClassDesc plugin) {
    b.aload(0).dup().getfield(plugin, "craterCurrentTimer", CD_float).fload(1).fadd().putfield(plugin,
        "craterCurrentTimer", CD_float);
    b.aload(0).getfield(plugin, "craterExplosionTimer", INTERVAL).fload(1).invokevirtual(INTERVAL, "advance", TICK);
    b.aload(0).getfield(plugin, "didExplosionFirstTime", CD_boolean).ifThen(Opcode.IFEQ,
        first -> first.aload(0).invokevirtual(plugin, "doExplosionThings", MTD_void).aload(0).iconst_1()
            .putfield(plugin, "didExplosionFirstTime", CD_boolean));
    b.aload(0).getfield(plugin, "craterExplosionTimer", INTERVAL).invokevirtual(INTERVAL, "intervalElapsed", TEST)
        .ifThen(due -> due.aload(0).invokevirtual(plugin, "doExplosionThings", MTD_void));
  }

  // Keep the original target loops (including owner == 1) and the entire explosion spec and spawn.
  // The omitted particle, sprite and audio blocks also draw from LazyLib's shared random stream.
  // Retain each pair of constant arguments and the random call, discarding only its visual result.
  private static void effect(CodeBuilder b, CodeModel code, boolean railgun) {
    int offset = 0;
    Instruction prev = null, before = null;
    for (var element : code) {
      if (element instanceof LabelTarget) b.with(element);
      if (!(element instanceof Instruction i)) continue;
      boolean fx = railgun ? (offset >= 145 && offset < 188) || (offset >= 307 && offset < 350)
          : (offset >= 4 && offset < 180) || (offset >= 273 && offset < 307);
      if (!fx) b.with(i);
      else if (i instanceof InvokeInstruction call && call.name().equalsString("getRandomNumberInRange"))
        b.with(before).with(prev).with(call).pop();
      before = prev;
      prev = i;
      offset += i.sizeInBytes();
    }
  }
}
