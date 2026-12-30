import com.starsector.prepatcher.headless.core.CombatMission.Placement;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Reuse the loaded assets for each seed. No events, state recording or frame publication. */
public final class Advance {
  public static void main(String[] args) {
    try {
      HeadlessAgent.loadCombat(Files.readAllLines(Path.of("../order.txt")));
      var ships = List.of(new Placement(0, "lasher_Standard", "A", 0, -400, 90),
          new Placement(1, "hammerhead_Balanced", "B", 0, 400, 270));
      for (String value : args.length == 0 ? new String[] {"42"} : args) {
        long seed = Long.parseLong(value);
        try (var scope = StandaloneBattle.open()) {
          var battle = scope.start(seed, 8000, ships).session();
          for (int step = 0; step < 1200; step++) battle.step(List.of());
          System.out.printf("Completed seed=%d tick=%d rng=%016x%n", seed, battle.tick(), CombatRandom.fingerprint());
        }
        HeadlessAgent.check();
      }
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
