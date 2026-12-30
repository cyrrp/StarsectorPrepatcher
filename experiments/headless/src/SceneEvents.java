import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatEffects;
import com.starsector.prepatcher.headless.CombatSeeds;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Owner-thread event capture. No game objects survive a commit in a published frame. */
final class SceneEvents implements AutoCloseable {
  private final CombatEffects effects;
  private final CombatSeeds seeds;
  private final List<CombatFrame.Signal> events = new ArrayList<>();
  private final Map<Long, Integer> occurrences = new HashMap<>();
  private final Thread owner = Thread.currentThread();
  private int tick;
  private boolean closed;

  SceneEvents(CombatEffects effects, CombatSeeds seeds) {
    this.effects = effects;
    this.seeds = seeds;
    DebrisEvents.observe(this::event);
    SplinterEvents.observe(this::event);
    MagicEvents.observe(this::event);
    ArcGeometry.recording(true);
    effects.observe(this::event);
  }

  private void checkOwner() {
    if (closed || owner != Thread.currentThread()) throw new IllegalStateException("Recording owner required");
  }

  void event(CombatEvent payload) {
    checkOwner();
    int source = payload.source();
    int kind = payload.code();
    long key = ((long) source << 32) | Integer.toUnsignedLong(kind);
    int serial = occurrences.merge(key, 1, Integer::sum) - 1;
    long seed = seeds.effectSeed(tick, source, kind, serial);
    events.add(new CombatFrame.Signal(serial, seed, payload));
  }

  CombatFrame commit(CombatView view, long rng) {
    checkOwner();
    if (view.tick() != tick) throw new IllegalStateException("Out-of-order scene");
    ContrailEvents.drain(this::event);
    ArcGeometry.drain(this::event);
    if (rng != SimulationRandom.fingerprint()) throw new IllegalStateException("Snapshot consumed simulation RNG");
    var frame = new CombatFrame(view, rng, events);
    events.clear();
    occurrences.clear();
    tick++;
    return frame;
  }

  @Override
  public void close() {
    checkOwner();
    closed = true;
    DebrisEvents.observe(null);
    SplinterEvents.observe(null);
    MagicEvents.observe(null);
    ArcGeometry.recording(false);
    effects.observe(null);
  }
}
