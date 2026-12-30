import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatEvent.Exhaust;
import com.starsector.prepatcher.headless.CombatEvent.Splinter;
import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.client.CombatSignals;
import com.starsector.prepatcher.headless.CombatView;
import java.util.List;
import java.util.concurrent.FutureTask;

/** Run with the client JAR alone. No engine, adapters or renderer. */
final class SignalsCheck {
  private static final CombatSeeds SEEDS = new CombatSeeds(42, 77);

  private static CombatView view(int tick) {
    return new CombatView(tick, tick / 60f, List.of(), List.of(), List.of());
  }

  private static CombatFrame.Signal expected(int tick, int ordinal, CombatEvent event) {
    return new CombatFrame.Signal(ordinal, SEEDS.effectSeed(tick, event.source(), event.code(), ordinal), event);
  }

  private static void rejected(Runnable action) {
    try {
      action.run();
      throw new AssertionError("Invalid operation accepted");
    } catch (IllegalStateException expected) {
      // The owner must still be able to commit the original batch.
    }
  }

  private static void denied(CombatSignals signals, CombatEvent event, int tick) {
    rejected(signals::nextTick);
    rejected(() -> signals.add(event));
    rejected(() -> signals.commit(view(tick), 123));
    rejected(signals::close);
  }

  public static void main(String[] args) throws Exception {
    var drop = new Splinter.Drop(7);
    var hit = new Splinter.Hit(7, 1, 2, 3, 4, 5, 6);
    var other = new Splinter.Drop(8);
    var point = new Exhaust.Point(9, 0, 0, 1, 2, 1);
    var stop = new Exhaust.Stop(3);
    var batch = new CombatSignals(SEEDS);
    var initial = new CombatFrame(view(0), -19, List.of(expected(0, 0, drop), expected(0, 0, hit),
        expected(0, 0, other), expected(0, 0, point), expected(0, 1, drop), expected(0, 1, stop)));
    CombatFrame first;
    try (batch) {
      batch.add(drop);
      batch.add(hit);
      batch.add(other);
      batch.add(point);
      rejected(() -> batch.commit(view(1), 0));
      var foreign = new FutureTask<Void>(() -> {
        denied(batch, drop, 0);
        return null;
      });
      Thread.ofPlatform().start(foreign);
      foreign.get();
      batch.add(new Splinter.Drop(7));
      // Different payload and emitter, same code and source zero.
      batch.add(stop);
      first = batch.commit(view(0), -19);
      if (!initial.equals(first) || batch.nextTick() != 1) throw new AssertionError(first);
      rejected(() -> batch.commit(view(0), -19));
      batch.add(drop);
      var next = batch.commit(view(1), 23);
      if (!next.events().equals(List.of(expected(1, 0, drop)))) throw new AssertionError(next);
      if (!batch.commit(view(2), 24).events().isEmpty()) throw new AssertionError("Stale events");
      batch.add(hit);
    }
    denied(batch, drop, 3);
    var reader = new FutureTask<Boolean>(() -> initial.equals(first));
    Thread.ofPlatform().start(reader);
    if (!reader.get()) throw new AssertionError("Published frame changed after close");
    try {
      first.events().clear();
      throw new AssertionError("Mutable event list");
    } catch (UnsupportedOperationException expected) {
      // Published frames are immutable.
    }
    try (var fresh = new CombatSignals(SEEDS)) {
      fresh.add(drop);
      if (!fresh.commit(view(0), 0).events().equals(List.of(expected(0, 0, drop))))
        throw new AssertionError("State leaked across recordings");
    }
    System.out.println("Combat signal ordering, ownership and retention OK");
  }
}
