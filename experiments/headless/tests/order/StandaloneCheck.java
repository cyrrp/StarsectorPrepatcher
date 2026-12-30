import com.fs.state.AppDriver;
import com.fs.state.AppState;
import com.starsector.prepatcher.headless.core.CombatMission;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import com.starsector.prepatcher.headless.core.InputClock;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;

/** Run the real state and clock hand-off without loading content or starting a battle. */
public final class StandaloneCheck {
  @FunctionalInterface
  interface Action {
    void run() throws Exception;
  }

  private static void reject(Action action) throws Exception {
    try {
      action.run();
      throw new AssertionError("Expected mission ownership failure");
    } catch (IllegalStateException expected) {}
  }

  public static void main(String[] args) throws Exception {
    var driver = AppDriver.getInstance();
    @SuppressWarnings("unchecked")
    Map<String, Object> session = driver.getSession();
    String key = "campaign battle result";
    Object result = new Object();
    session.put(key, result);
    reject(StandaloneBattle::open);
    if (session.remove(key) != result) throw new AssertionError("Campaign result consumed");

    var state = AppDriver.class.getDeclaredField("currState");
    state.setAccessible(true);
    var previous = Proxy.newProxyInstance(AppState.class.getClassLoader(), new Class<?>[]{AppState.class},
        (proxy, method, values) -> null);
    state.set(driver, previous);
    try (var battle = StandaloneBattle.open()) {
      reject(StandaloneBattle::open);
      var other = new FutureTask<Void>(() -> {
        reject(battle::close);
        return null;
      });
      Thread.ofPlatform().start(other);
      other.get();
      session.put(key, result);
      state.set(driver, null);
      var edge = new CombatMission.Placement(0, "test", "test", 50, 0, 0);
      battle.prepare(100, List.of(edge));
      throw new AssertionError("Invalid deployment accepted");
    } catch (IllegalArgumentException expected) {
      if (driver.getCurrentState() != previous || session.containsKey(key))
        throw new AssertionError("Failed preparation leaked state");
    }

    try (var battle = StandaloneBattle.open()) {
      battle.start(42L, 0, List.of());
      throw new AssertionError("Invalid map accepted");
    } catch (IllegalArgumentException expected) {
      if (CombatRandom.active() || driver.getCurrentState() != previous)
        throw new AssertionError("Failed startup leaked combat or RNG");
    }
    // Taking ownership can fail partway through startup. Do not release someone else's registry.
    try (var registry = CombatRegistry.open()) {
      try (var battle = StandaloneBattle.open()) {
        reject(() -> battle.start(42L, 0, List.of()));
        reject(() -> battle.start(99L, 0, List.of()));
      }
      registry.register(List.of());
      if (CombatRandom.active()) throw new AssertionError("Failed registry acquisition leaked RNG");
    }

    var failure = new RuntimeException("cleanup");
    StandaloneBattle[] closing = new StandaloneBattle[1];
    try {
      try (var battle = StandaloneBattle.open(engine -> {}, () -> {
        try {
          reject(closing[0]::close);
        } catch (Exception problem) {
          throw new AssertionError(problem);
        }
        throw failure;
      })) {
        closing[0] = battle;
        InputClock.advance(1);
        battle.finishInput();
      }
      throw new AssertionError("Skipped cleanup");
    } catch (RuntimeException thrown) {
      if (thrown != failure) throw thrown;
    }
    try (var battle = StandaloneBattle.open()) {
      if (InputClock.millis() != 86_400_000L) throw new AssertionError("Clock not reset");
      battle.finishInput();
    }
    System.out.println("PASS mission lifecycle including aborted deployment and cleanup failure");
  }
}
