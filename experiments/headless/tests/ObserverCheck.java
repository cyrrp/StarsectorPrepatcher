import com.starsector.prepatcher.headless.compat.SplinterEvents;
import com.starsector.prepatcher.headless.client.FrameArchive;
import com.starsector.prepatcher.headless.client.SceneWriter;
import com.fs.starfarer.api.combat.*;
import com.starsector.prepatcher.headless.compat.CombatEffects;
import com.starsector.prepatcher.headless.core.BattleEvents;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import com.starsector.prepatcher.headless.core.DebrisEvents;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.CombatView;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** A splinter hits a newly deployed ship during advance, before getShips() lists it. */
final class ObserverCheck {
  private static <T> T mock(Class<T> type, Map<String, Object> calls) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (o, m, args) -> {
      if (!calls.containsKey(m.getName())) throw new AssertionError(m);
      return calls.get(m.getName());
    }));
  }

  private record Result(int a, int b, double chance, float damage) {
  }

  private static Result run(boolean watch) throws Exception {
    var a = mock(ShipAPI.class, Map.of());
    var b = mock(ShipAPI.class, Map.of());
    var shotMethods = new HashMap<String, Object>();
    shotMethods.put("getSource", a);
    shotMethods.put("getWeapon", null);
    var shot = mock(DamagingProjectileAPI.class, shotMethods);
    var seeds = new CombatSeeds(42L, 1L);
    try (var effects = CombatEffects.open(seeds);
        var archive = watch ? new FrameArchive(new SceneWriter(Path.of("scene.tsv"))) : null;
        var view = watch ? new SceneEvents(effects, seeds) : null) {
      try {
        effects.id(a);
        throw new AssertionError("Reader allocated an id");
      } catch (IllegalStateException expected) {
        // A failed lookup must have no effect on subsequent registration.
      }
      CombatEffects.added(b);
      SplinterEvents
          .hit(Map.of("relativex", 1f, "relativey", 2f, "width", 3f, "height", 4f, "relativeangle", 5f, "ttl", 2f), b);
      SplinterEvents.removed(b, Map.of("pending", b));
      SplinterEvents.removed(b, Map.of());
      effects.register(List.of(a, b));
      if (watch) {
        archive.publish(
            view.commit(new CombatView(0, 0f, List.of(), List.of(), List.of()), SimulationRandom.fingerprint()));
      }
      return new Result(effects.id(a), effects.id(b), CombatEffects.chance(shot), CombatEffects.damage(10f, 5f, shot));
    }
  }

  public static void main(String[] args) throws Exception {
    // An interrupted setup may leave the registry as the last owner of a recorder.
    var point = new Vector2f();
    try (var first = CombatRegistry.open()) {
      var recorder = new BattleEvents(first);
      DebrisEvents.hit(point, point, 0, 100, 5);
      var hits = recorder.finishTick();
      if (!recorder.finishTick().isEmpty() || hits.size() != 1) throw new AssertionError("Tick isolation");
    }
    DebrisEvents.hit(point, point, 0, 95, 5);
    SimulationRandom.start(42L);
    var silent = run(false);
    var watched = run(true);
    var again = run(false);
    SimulationRandom.report();
    if (silent.a != 2 || silent.b != 1 || !silent.equals(watched) || !watched.equals(again))
      throw new AssertionError(List.of(silent, watched, again));
    var lines = Files.readAllLines(Path.of("scene.tsv"));
    if (lines.size() != 5 || !lines.get(2).startsWith("EVENT\t0\t1\t0\t") || !lines.get(2).contains("\tSPLINTER\t")
        || !lines.get(3).endsWith("\tDROP") || !lines.get(4).equals("END\t0\t2"))
      throw new AssertionError(lines);
    System.out.println("Observer isolation OK " + watched);
  }
}
