import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.client.CombatSignals;
import com.starsector.prepatcher.headless.client.FrameSampler;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.ShipMaterials;
import java.nio.file.Path;

/** Optional reader of the same three battles, with a separate client JAR on the core profile. */
public final class EmbeddedLive {
  public static void main(String[] args) {
    Embedded.sequence(true, EmbeddedLive::record);
  }

  private static void record(long seed, Path out) throws Exception {
    try (var signals = new CombatSignals(new CombatSeeds(seed, 1));
        var sampler = FrameSampler.live(out, 1, Boolean.getBoolean("liveEffects"), ShipMaterials::publish)) {
      int last = Embedded.run(seed, out, battle -> {
        battle.events().forEach(signals::add);
        sampler.publish(signals.commit(battle.view(), CombatRandom.fingerprint()));
      });
      sampler.complete(last);
    }
  }
}
