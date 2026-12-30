import com.fs.starfarer.api.combat.BaseCombatLayeredRenderingPlugin;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.starsector.prepatcher.headless.compat.DelayedDamage;
import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.Instrumentation;

/** Sylphon R&D 1.0, Veritas. */
public final class VeritasTick extends StakeWeave {
  static final String TARGET = "data/scripts/plugins/SRD_VeritasTrackerPlugin";
  private static final VeritasTick INSTANCE = new VeritasTick();

  private VeritasTick() {
    super(TARGET, "0d2f5b5aa0575c57766670b2326179914096c38ad745c7cb8cabd67620825d0d", LAYER);
  }

  static void register(Instrumentation inst) {
    inst.addTransformer(INSTANCE);
  }
  static void report() {
    INSTANCE.check();
  }

  // The queued CustomCombatEntity becomes active at executeAdds and leaves at executeRemoves.
  public static void enqueue(CombatEngineAPI engine, DelayedDamage.LayerRule rule) {
    engine.addLayeredRenderingPlugin(new BaseCombatLayeredRenderingPlugin() {
      @Override
      public void init(CombatEntityAPI entity) {
        super.init(entity);
        DelayedDamage.attachLayer(engine, this, rule);
      }

      @Override
      public void cleanup() {
        DelayedDamage.detachLayer(this);
      }
    });
  }

  @Override
  void edit(ClassBuilder c, MethodModel m, String signature) {
    switch (signature) {
      case "<init>()V" -> body(c, m, (b, code) -> copy(b, code, pc -> pc < 42 || pc == 106));
      case INIT -> body(c, m, (b, code) -> {
        copy(b, code, pc -> pc < 38);
        b.aload(1).aload(0).invokestatic(ClassDesc.of("VeritasTick"), "enqueue",
            MethodTypeDesc.ofDescriptor("(" + COMBAT + "CombatEngineAPI;" + LAYER.descriptorString() + ")V"));
        reset(b, "toRemove");
      });
      case "renderAllProjectiles" + VIEW -> {
        timers(c, m, "SPIKES", (b, code) -> copy(b, code, pc -> (pc >= 40 && pc < 228) || pc >= 409));
        body(c, m, (b, code) -> b.return_());
      }
      case "render(" + SPRITE + "FFFFFF" + SHIP + ")V" -> {
        /* private drawing helper */ }
      case "handleExplosion" + HIT -> body(c, m, (b, code) -> copy(b, code, pc -> pc < 150 || pc == 231)); // no particles, explosion visuals or RNG
      default -> c.with(m);
    }
  }
}
