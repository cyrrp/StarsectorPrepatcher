import com.starsector.prepatcher.headless.core.BattleEvents;
import com.starsector.prepatcher.headless.compat.CombatEffects;
import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.client.CombatSignals;
import com.starsector.prepatcher.headless.CombatView;

/** Attach the experimental event producers only while a recording or live reader is active. */
final class SceneEvents implements AutoCloseable {
  private final BattleEvents events;
  private final CombatSignals signals;

  SceneEvents(CombatEffects effects, CombatSeeds seeds) {
    signals = new CombatSignals(seeds);
    events = new BattleEvents(effects);
  }

  // FirstHit temporarily observes debris and forwards the same event to the collector.
  void event(CombatEvent payload) {
    events.add(payload);
  }

  CombatFrame commit(CombatView view, long rng) {
    if (signals.nextTick() != view.tick()) throw new IllegalStateException("Out-of-order scene");
    events.finishTick().forEach(signals::add);
    if (rng != SimulationRandom.fingerprint()) throw new IllegalStateException("Snapshot consumed simulation RNG");
    return signals.commit(view, rng);
  }

  @Override
  public void close() {
    try (events) {
      signals.close();
    }
  }
}
