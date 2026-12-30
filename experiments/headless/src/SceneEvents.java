import com.starsector.prepatcher.headless.core.ContrailEvents;
import com.starsector.prepatcher.headless.core.ArcGeometry;
import com.starsector.prepatcher.headless.compat.SplinterEvents;
import com.starsector.prepatcher.headless.compat.CombatEffects;
import com.starsector.prepatcher.headless.compat.MagicEvents;
import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.client.CombatSignals;
import com.starsector.prepatcher.headless.CombatView;

/** Attach the experimental event producers only while a recording or live reader is active. */
final class SceneEvents implements AutoCloseable {
  private final CombatEffects effects;
  private final CombatSignals signals;

  SceneEvents(CombatEffects effects, CombatSeeds seeds) {
    this.effects = effects;
    signals = new CombatSignals(seeds);
    SplinterEvents.identifyWith(effects::id);
    DebrisEvents.observe(signals::add);
    SplinterEvents.observe(signals::add);
    MagicEvents.observe(signals::add);
    ArcGeometry.recording(true);
    effects.observe(signals::add);
  }

  // FirstHit temporarily observes debris and forwards the same event to the collector.
  void event(CombatEvent payload) {
    signals.add(payload);
  }

  CombatFrame commit(CombatView view, long rng) {
    if (signals.nextTick() != view.tick()) throw new IllegalStateException("Out-of-order scene");
    ContrailEvents.drain(signals::add);
    ArcGeometry.drain(signals::add);
    if (rng != SimulationRandom.fingerprint()) throw new IllegalStateException("Snapshot consumed simulation RNG");
    return signals.commit(view, rng);
  }

  @Override
  public void close() {
    signals.close();
    DebrisEvents.observe(null);
    SplinterEvents.observe(null);
    MagicEvents.observe(null);
    SplinterEvents.identifyWith(null);
    ArcGeometry.recording(false);
    effects.observe(null);
  }
}
