import com.starsector.prepatcher.headless.core.DebrisEvents;
import com.starsector.prepatcher.headless.CombatEvent.Debris;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.DamageListener;
import com.fs.starfarer.api.combat.listeners.DamageTakenModifier;
import org.lwjgl.util.vector.Vector2f;
import java.util.ArrayList;
import java.util.Locale;
import probe.RunPhase;

/** Controlled damage before the first map or engine advance. No particle system has seen a viewport. */
final class FirstHit {
  static void check(CombatEngineAPI engine, ShipAPI source, ShipAPI target, SceneEvents view) {
    final float amount = 150f;
    var grid = target.getArmorGrid();
    for (int x = 0; x < grid.getGrid().length; x++)
      for (int y = 0; y < grid.getGrid()[x].length; y++) grid.setArmorValue(x, y, 0f);
    target.syncWithArmorGridState();
    float hp = target.getHitpoints();
    int[] seen = new int[2];
    DamageTakenModifier base = (param, victim, damage, point, shield) -> {
      if (victim == target && damage.getBaseDamage() == amount && damage.getType() == DamageType.ENERGY) seen[0]++;
      return null;
    };
    DamageListener applied = (param, victim, result) -> {
      if (victim == target && result.getType() == DamageType.ENERGY) seen[1]++;
    };
    target.addListener(base);
    target.addListener(applied);
    var events = new ArrayList<Debris>();
    try {
      RunPhase.current = "damage";
      DebrisEvents.observe(event -> {
        events.add(event);
        if (view != null) view.event(event);
      });
      var point = new Vector2f(target.getLocation()).translate(11.25f, 8.5f);
      engine.applyDamage(target, point, amount, DamageType.ENERGY, 0f, true, false, source, false);
      if (seen[0] != 1 || seen[1] != 1)
        throw new AssertionError("Unexpected damage callbacks " + seen[0] + "/" + seen[1]);
      if (!(target.getHitpoints() < hp) || events.size() != 1 || !(events.getFirst() instanceof Debris.Hit hit)
          || hit.hpAfter() != target.getHitpoints() || Math.abs(hp - hit.hpAfter() - hit.hullDamage()) > 0.001f)
        throw new AssertionError("Damage mismatch hp=" + target.getHitpoints() + " events=" + events);
      System.out.printf(Locale.ROOT, "[Probe] firstHit input=%s callbacks=%d/%d hpBefore=%.3f hpAfter=%.3f events=%s%n",
          amount, seen[0], seen[1], hp, target.getHitpoints(), events);
    } finally {
      target.removeListener(base);
      target.removeListener(applied);
      DebrisEvents.observe(view == null ? null : view::event);
      RunPhase.current = "setup";
    }
  }
}
