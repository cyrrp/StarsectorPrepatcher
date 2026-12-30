import com.starsector.prepatcher.headless.core.*;
import com.starsector.prepatcher.headless.core.CombatMission.Placement;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Minimal RC10 host. Only this test and its state reader accompany the core JAR. */
public final class Embedded {
  private static void run(long seed, Path out) throws Exception {
    try (var scope = StandaloneBattle.open()) {
      CombatRandom.start(seed);
      try (var registry = CombatRegistry.open(); var trace = new StateTrace(out.resolve("state.tsv"))) {
        var mission = scope.prepare(8000, List.of(new Placement(0, "lasher_Standard", "A", 0, -400, 90),
            new Placement(1, "hammerhead_Balanced", "B", 0, 400, 270)));
        var ships = mission.deploy();
        CombatRandom.deployed();
        if (ships.size() != 2 || registry.id(ships.get(0)) == registry.id(ships.get(1)))
          throw new AssertionError("RC10 did not register the deployment");
        var battle = new CombatSession(mission.engine(), registry);
        trace.commit(mission.engine(), registry, 0);
        for (int step = 1; step <= 1200; step++) {
          battle.step(List.of());
          if (battle.tick() != step) throw new AssertionError("Incomplete step");
          trace.commit(mission.engine(), registry, step);
        }
        System.out.printf("Completed seed=%d tick=%d rng=%016x%n", seed, battle.tick(), CombatRandom.fingerprint());
      } finally {
        try {
          scope.finishInput();
        } finally {
          CombatRandom.finish();
        }
      }
    }
    HeadlessAgent.check();
  }

  public static void main(String[] args) {
    try {
      HeadlessAgent.loadCombat(List.of("starsector_prepatcher"));
      var root = Path.of("..");
      run(42, root);
      run(99, Files.createDirectory(root.resolve("battle-2")));
      run(42, Files.createDirectory(root.resolve("battle-3")));
      System.exit(0);
    } catch (Throwable ex) {
      ex.printStackTrace();
      System.exit(1);
    }
  }
}
