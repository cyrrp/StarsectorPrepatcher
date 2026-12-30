import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.Instrumentation;

/** Sephira Conclave 2.1, NF-SD/02 TRUENO. */
public final class StakeTick extends StakeWeave {
  static final String TARGET = "data/scripts/everyframe/bbplus_StakeDriverPlugin";
  private static final StakeTick INSTANCE = new StakeTick();
  private static final MethodTypeDesc ARCS =
      MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void, ClassDesc.ofDescriptor(SHIP));

  private StakeTick() {
    super(TARGET, "71c68c6da15050d2dffebd899098d0daa51344c03502639aea72c9f95227c828", RULE);
  }

  static void register(Instrumentation inst) {
    inst.addTransformer(INSTANCE);
  }
  static void report() {
    INSTANCE.check();
  }

  @Override
  void edit(ClassBuilder c, MethodModel m, String signature) {
    switch (signature) {
      case "<init>()V" -> body(c, m, (b, code) -> copy(b, code, pc -> pc < 69 || pc == 85));
      case INIT -> body(c, m, (b, code) -> {
        copy(b, code, pc -> pc < 43);
        reset(b, "splintersToRemove", "arcs", "arcsToRemove");
      });
      case "addData" + HIT -> c.transformMethod(m, MethodTransform.transformingCode((b, e) -> {
        if (e instanceof Instruction i && i.opcode() == Opcode.RETURN)
          b.invokestatic(ClassDesc.of("com.starsector.prepatcher.headless.compat.DelayedDamage"), "worldHit",
              java.lang.constant.ConstantDescs.MTD_void);
        b.with(e);
      }));
      case ADVANCE -> body(c, m, (b, code) -> {
        // Both launch branches retain their source, muzzle location, alternating
        // barrel and spawnProjectile. Skip only flash, smoke and their RNG.
        copy(b, code, pc -> pc < 254 || (pc >= 358 && pc < 385) || pc == 410 || (pc >= 517 && pc < 544) || pc >= 569);
      });
      case "renderInWorldCoords" + VIEW -> timers(c, m, "splinters", (b, code) -> copy(b, code, pc -> {
        // After the max-TTL and stack multiplier checks only a surviving
        // stake drains pending arcs. A fully detonated group leaves them queued.
        if (pc == 533) b.aload(0).aload(5).invokespecial(ClassDesc.ofInternalName(TARGET), "emitArcs", ARCS);
        return (pc >= 45 && pc < 533) || pc >= 623;
      }));
      case "renderSprite(" + SPRITE + "FFFFF" + SHIP + ")V" ->
        c.withMethodBody("emitArcs", ARCS, ClassFile.ACC_PRIVATE, b -> {
          // As for Vayra, zero damage/EMP still creates an engine entity.
          b.aload(1).astore(7);
          copy(b, m.code().orElseThrow(), pc -> pc >= 136);
        });
      case "explode" + HIT -> body(c, m, (b, code) -> copy(b, code, pc -> pc < 174 || pc == 250)); // keep alive guard and attributed damage
      default -> c.with(m);
    }
  }
}
