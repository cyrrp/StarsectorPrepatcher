import java.lang.classfile.*;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.security.*;
import java.util.HexFormat;
import java.util.function.BiConsumer;
import java.util.function.IntPredicate;

/** Shared install and extraction of straight bytecode regions for the two RC10 trackers. */
abstract class StakeWeave implements ClassFileTransformer {
  static final String COMBAT = "Lcom/fs/starfarer/api/combat/";
  static final String SPRITE = "Lcom/fs/starfarer/api/graphics/SpriteAPI;";
  static final String SHIP = COMBAT + "ShipAPI;";
  static final String HIT = "(Ljava/util/Map;" + SHIP + ")V";
  static final String VIEW = "(" + COMBAT + "ViewportAPI;)V";
  static final String INIT = "init(" + COMBAT + "CombatEngineAPI;)V";
  static final String ADVANCE = "advance(FLjava/util/List;)V";
  static final ClassDesc RULE = ClassDesc.of("com.starsector.prepatcher.headless.compat.DelayedDamage$Rule");
  static final ClassDesc LAYER = ClassDesc.of("com.starsector.prepatcher.headless.compat.DelayedDamage$LayerRule");
  static final ClassDesc LIST = ClassDesc.of("java.util.List");

  private final String target, hash;
  private final ClassDesc rule;
  private volatile Throwable failure;
  private volatile boolean applied;

  StakeWeave(String target, String hash, ClassDesc rule) {
    this.rule = rule;
    this.target = target;
    this.hash = hash;
  }

  final void check() {
    if (failure != null) throw new IllegalStateException("Tracker transform failed " + target, failure);
    if (applied) System.out.println("[Probe] Delayed damage on combat tick " + target);
  }

  @Override
  public final byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain,
      byte[] input) {
    if (!target.equals(name)) return null;
    try {
      // The intervals below refer to the installed mod releases before PP and RNG hooks.
      byte[] result = apply(input);
      applied = true;
      return result;
    } catch (RuntimeException | LinkageError problem) {
      failure = problem;
      problem.printStackTrace();
      return null;
    }
  }

  final byte[] apply(byte[] input) {
    try {
      if (!hash.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input))))
        throw new IllegalStateException("Unexpected RC10 tracker " + target);
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.interfaces().isEmpty()) throw new IllegalStateException("Unexpected interfaces on " + target);
    return cf.transformClass(model, (c, e) -> {
      if (e instanceof Interfaces) {
        c.withInterfaceSymbols(rule);
        return;
      }
      if (e instanceof FieldModel f && f.fieldType().equalsString(SPRITE)) return;
      if (e instanceof MethodModel m) edit(c, m, m.methodName().stringValue() + m.methodType().stringValue());
      else c.with(e);
    });
  }

  abstract void edit(ClassBuilder c, MethodModel m, String signature);

  static void body(ClassBuilder c, MethodModel m, BiConsumer<CodeBuilder, CodeModel> edit) {
    c.transformMethod(m, (method, e) -> {
      if (e instanceof CodeModel code) method.withCode(b -> edit.accept(b, code));
      else method.with(e);
    });
  }

  static void copy(CodeBuilder b, CodeModel code, IntPredicate keep) {
    if (!code.exceptionHandlers().isEmpty()) throw new IllegalStateException("Unexpected protected region");
    int pc = 0;
    for (var e : code) {
      if (e instanceof LabelTarget) b.with(e);
      if (e instanceof Instruction i) {
        if (keep.test(pc)) b.with(i);
        pc += i.sizeInBytes();
      }
    }
  }

  // The timer is called at the next world boundary, independently of the projectile pass.
  static void timers(ClassBuilder c, MethodModel render, String entries, BiConsumer<CodeBuilder, CodeModel> edit) {
    c.withMethodBody("advanceDelayedDamage", MethodTypeDesc.ofDescriptor("(F)V"), ClassFile.ACC_PUBLIC, b -> {
      var owner = render.parent().orElseThrow().thisClass().asSymbol();
      b.aload(0).getfield(owner, entries, LIST).invokeinterface(LIST, "isEmpty", MethodTypeDesc.ofDescriptor("()Z"))
          .ifThen(CodeBuilder::return_).fload(1);
      edit.accept(b, render.code().orElseThrow());
    });
  }

  void reset(CodeBuilder b, String... names) {
    for (String name : names) b.aload(0).getfield(ClassDesc.ofInternalName(target), name, LIST).invokeinterface(LIST,
        "clear", java.lang.constant.ConstantDescs.MTD_void);
    b.return_();
  }
}
