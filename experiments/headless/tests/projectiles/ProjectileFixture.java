import com.starsector.prepatcher.headless.core.IdentityRemoval;
import com.starsector.prepatcher.headless.core.LazyRay;
import com.starsector.prepatcher.headless.compat.ProjectileScanLoop;
import com.starsector.prepatcher.headless.compat.ProjectileScan;
import com.starsector.prepatcher.headless.compat.ProjectileProbe;
import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.*;
import java.security.ProtectionDomain;

/** Add constructors without graphics. Leave all fields observed by these loops on the real RC10 objects. */
public final class ProjectileFixture implements ClassFileTransformer {
  static final boolean APPLY = Boolean.getBoolean("apply");
  static final boolean HOST = Boolean.getBoolean("standalone");
  static int hooks, trailReads;

  public static void trailRead() {
    trailReads++;
  }

  // All six handlers read the source only after a match. Stop before spawning effects.
  static final RuntimeException MATCH = new RuntimeException();
  static boolean probing;

  public static void onSource() {
    if (probing) throw MATCH;
  }

  private static ClassModel model(String name) throws Exception {
    try (var stream = ProjectileFixture.class.getResourceAsStream("/" + name + ".class")) {
      return ClassFile.of().parse(stream.readAllBytes());
    }
  }

  static void constructorOnly(String name, String getter) throws Exception {
    var model = model(name);
    var read = model.methods().stream().filter(m -> m.methodName().equalsString(getter)).findFirst().orElseThrow()
        .code().orElseThrow().elementStream().filter(FieldInstruction.class::isInstance)
        .map(FieldInstruction.class::cast).filter(f -> f.opcode() == Opcode.GETFIELD).findFirst().orElseThrow();
    int writes = 0;
    for (var m : model.methods()) if (m.code().isPresent()) {
      for (var op : m.code().get()) if (op instanceof FieldInstruction f && f.opcode() == Opcode.PUTFIELD
          && f.owner().asInternalName().equals(name) && f.name().equalsString(read.name().stringValue())) {
            if (!m.methodName().equalsString("<init>")) throw new AssertionError(m);
            writes++;
          }
    }
    if (writes != 1) throw new AssertionError(name);
  }

  // A superficially identical filter that ticks on unrelated projectiles must be refused.
  static void rejectTimerAdvance() throws Exception {
    String name = "data/scripts/everyframe/yrxp_SplitterWeaponPlugin";
    var model = model(name);
    var interval = ClassDesc.of("com.fs.starfarer.api.util.IntervalUtil");
    int[] writes = {0};
    var bytes = ClassFile.of().transformClass(model,
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("advance"), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.name().equalsString("getProjectileSpecId")) {
            b.getstatic(model.thisClass().asSymbol(), "RAILGUN_FX_TIMER", interval).fload(1).invokevirtual(interval,
                "advance", MethodTypeDesc.ofDescriptor("(F)V"));
            writes[0]++;
          }
          b.with(e);
        }));
    if (writes[0] != 1 || !ClassFile.of().verify(bytes).isEmpty()) throw new AssertionError();
    var loader = ProjectileFixture.class.getClassLoader();
    var changed = HOST ? new ProjectileScan().transform(loader, name, null, null, bytes)
        : new ProjectileProbe().transform(loader, name, null, null, bytes);
    if (changed != null)
      throw new AssertionError("Skipped an unconditional timer update");
  }

  // Mutate the real no-match path, not the unrelated rendering body. The missing key
  // must still execute arbitrary code, take the right branch and reach the original exit.
  static void checkTrailMatcher() throws Exception {
    var cf = ClassFile.of();
    var trail = model("org/magiclib/plugins/MagicAutoTrails");
    if (!"PROJ_TRAILS".equals(ProjectileScanLoop.field(trail))) throw new AssertionError();
    for (String change : new String[]{"side effect", "inverted branch", "exit"}) {
      boolean[] afterKey = {false};
      byte[] bad = cf.transformClass(trail, ClassTransform.transformingMethodBodies(
          m -> m.methodName().equalsString("advance"), (b, e) -> {
            if (e instanceof Instruction i) {
              if ((change.equals("side effect") && i instanceof InvokeInstruction call
                  && call.name().equalsString("getProjectileSpecId"))
                  || (change.equals("exit") && i.opcode() == Opcode.RETURN))
                b.invokestatic(ClassDesc.of("ProjectileFixture"), "onSource", MethodTypeDesc.ofDescriptor("()V"));
              if (change.equals("inverted branch") && afterKey[0] && i.opcode() == Opcode.IFNE) {
                b.ifeq(((java.lang.classfile.instruction.BranchInstruction) i).target());
                return;
              }
              afterKey[0] = i instanceof InvokeInstruction call && call.name().equalsString("containsKey");
            }
            b.with(e);
          }));
      if (!cf.verify(bad).isEmpty() || ProjectileScanLoop.field(cf.parse(bad)) != null)
        throw new AssertionError(change);
    }
  }

  public static void premain(String args, Instrumentation inst) {
    if (HOST) ProjectileScan.register(inst);
    else if (APPLY) ProjectileProbe.register(inst);
    inst.addTransformer(new ProjectileFixture());
    SimulationRandom.register(inst);
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] input) {
        if (name != null && (name.startsWith("data/") || name.equals("org/magiclib/plugins/MagicAutoTrails")))
          for (var m : ClassFile.of().parse(input).methods()) if (m.methodName().equalsString("advance"))
            for (var op : m.code().orElseThrow()) if (op instanceof InvokeInstruction i
                && i.owner().asSymbol().equals(ProjectileScan.class.describeConstable().orElseThrow()) && i.name().equalsString("filtered"))
              hooks++;
        return null;
      }
    });
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] input) {
    boolean tsc = "data/scripts/plugins/TSC_ProjectileTrailHandler".equals(name);
    if (tsc || "org/magiclib/plugins/MagicAutoTrails".equals(name)
        || "data/scripts/plugins/MagicAutoTrails".equals(name)) {
      var cf = ClassFile.of();
      return cf.transformClass(cf.parse(input), ClassTransform.transformingMethodBodies(
          m -> m.methodName().equalsString("advance"), (b, e) -> {
            if (e instanceof InvokeInstruction i && i.name().equalsString("getProjectileSpecId"))
              b.invokestatic(ClassDesc.of("ProjectileFixture"), "trailRead", MethodTypeDesc.ofDescriptor("()V"));
            // Stop at the first successful lookup before any trail objects are needed.
            if (e instanceof InvokeInstruction i && i.name().equalsString(tsc ? "getSettings" : "getVelocity"))
              b.invokestatic(ClassDesc.of("ProjectileFixture"), "onSource", MethodTypeDesc.ofDescriptor("()V"));
            b.with(e);
          }));
    }
    if (name == null || !name.startsWith("com/fs/")) return null;
    input = LazyRay.apply(name, input);
    if (IdentityRemoval.REPO.equals(name)) input = IdentityRemoval.apply(input);
    if (name.equals("com/fs/starfarer/combat/CombatEngine")
        || name.equals("com/fs/starfarer/combat/entities/DamagingExplosion")
        || name.equals("com/fs/starfarer/combat/entities/Missile")
        || name.equals("com/fs/starfarer/combat/entities/MovingRay")
        || name.equals("com/fs/starfarer/combat/entities/BallisticProjectile")) {
      var cf = ClassFile.of();
      var model = cf.parse(input);
      var parent = model.superclass().orElseThrow().asSymbol();
      var spec = MethodTypeDesc.ofDescriptor(name.endsWith("/Missile") ? "(Lcom/fs/starfarer/loading/specs/h;)V"
          : "(Lcom/fs/starfarer/loading/specs/D;)V");
      input = cf.transformClass(model,
          ClassTransform.endHandler(b -> b.withMethodBody("<init>", spec, ClassFile.ACC_PUBLIC, code -> {
            code.aload(0).invokespecial(parent, "<init>", MethodTypeDesc.ofDescriptor("()V"));
            if (!name.endsWith("/CombatEngine") && !name.endsWith("/DamagingExplosion"))
              code.aload(0).aload(1).putfield(model.thisClass().asSymbol(), "spec", spec.parameterType(0));
            code.return_();
          })));
    }
    if (name.equals("com/fs/starfarer/combat/entities/Missile")) {
      var cf = ClassFile.of();
      input = cf.transformClass(cf.parse(input),
          ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("getSource")
              && m.methodType().equalsString("()Lcom/fs/starfarer/api/combat/ShipAPI;"), (b, e) -> {
                if (e instanceof Instruction i && i.opcode() == Opcode.ARETURN)
                  b.invokestatic(ClassDesc.of("ProjectileFixture"), "onSource", MethodTypeDesc.ofDescriptor("()V"));
                b.with(e);
              }));
    }
    return com.starsector.prepatcher.agent.RepairFixture.apply(name, input);
  }
}
