import com.fs.starfarer.api.Global;
import com.starsector.prepatcher.headless.core.*;
import com.starsector.prepatcher.headless.core.CombatMission.Placement;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Minimal RC10 host. Only this test and its state reader accompany the core JAR. */
public final class Embedded {
  private static void run(long seed, Path out) throws Exception {
    try (var scope = StandaloneBattle.open(); var trace = new StateTrace(out.resolve("state.tsv"))) {
      var deployment = scope.start(seed, 8000, List.of(new Placement(0, "lasher_Standard", "A", 0, -400, 90),
          new Placement(1, "hammerhead_Balanced", "B", 0, 400, 270)));
      var ids = deployment.shipIds();
      if (ids.size() != 2 || ids.get(0).equals(ids.get(1))) throw new AssertionError("Deployment IDs");
      var battle = deployment.session();
      int events = battle.events().size();
      trace.commit(Global.getCombatEngine(), 0);
      for (int step = 1; step <= 1200; step++) {
        battle.step(List.of());
        if (battle.tick() != step) throw new AssertionError("Incomplete step");
        events += battle.events().size();
        trace.commit(Global.getCombatEngine(), step);
      }
      System.out.printf("Completed seed=%d tick=%d rng=%016x events=%d%n", seed, battle.tick(),
          CombatRandom.fingerprint(), events);
    }
    HeadlessAgent.check();
  }

  public static void main(String[] args) {
    try {
      HeadlessAgent.loadCombat(Files.readAllLines(Path.of("../order.txt")));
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
