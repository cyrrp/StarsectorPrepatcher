import java.lang.classfile.*;
import java.lang.instrument.Instrumentation;

/** Sylphon R&D 1.0, Veritas. */
public final class VeritasTick extends StakeWeave {
  static final String TARGET = "data/scripts/plugins/SRD_VeritasTrackerPlugin";
  private static final VeritasTick INSTANCE = new VeritasTick();

  private VeritasTick() {
    super(TARGET, "0d2f5b5aa0575c57766670b2326179914096c38ad745c7cb8cabd67620825d0d");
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
      case "<init>()V" -> body(c, m, (b, code) -> copy(b, code, pc -> pc < 42 || pc == 106));
      case INIT -> body(c, m, (b, code) -> {
        copy(b, code, pc -> pc < 38); // no layered renderer
        reset(b, "toRemove");
      });
      case ADVANCE -> body(c, m, (b, code) -> {
        copy(b, code, pc -> pc < 218); // retain projectile substitution and half damage
        // Keep independent delays and the survivor's timer write, skipping sprite selection.
        timers(b, m, "renderAllProjectiles", "SPIKES", pc -> (pc >= 40 && pc < 228) || pc >= 409);
      });
      case "renderAllProjectiles" + VIEW -> body(c, m, (b, code) -> b.return_());
      case "render(" + SPRITE + "FFFFFF" + SHIP + ")V" -> {
        /* private drawing helper */ }
      case "handleExplosion" + HIT -> body(c, m, (b, code) -> copy(b, code, pc -> pc < 150 || pc == 231)); // no particles, explosion visuals or RNG
      default -> c.with(m);
    }
  }
}
