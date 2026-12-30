import com.starsector.prepatcher.headless.CombatEvent.Effect;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.*;
import com.fs.starfarer.api.plugins.ShipSystemStatsScript;
import com.starsector.prepatcher.headless.compat.CombatEffects;
import com.starsector.prepatcher.headless.CombatSeeds;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.lwjgl.util.vector.Vector2f;
import probe.RunPhase;

/** A controlled, pre-tick probe of the same adapters as normal play. The target's armor accumulates damage. */
final class MixedHit {
  private static void check(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }

  static void run(CombatEngineAPI engine, ShipAPI source, ShipAPI target) {
    RunPhase.current = "damage";
    var settings = Global.getSettings();
    var system = (ShipSystemStatsScript) settings.getInstanceOfScript(CombatAdapters.SYSTEM.replace('/', '.'));
    var effect = (OnHitEffectPlugin) settings.getInstanceOfScript(CombatAdapters.WEAPON.replace('/', '.'));
    check("AL_approlightflux".equals(source.getSystem().getId()), "Unexpected ship system");
    check(!engine.isPaused() && source.getFacing() == 90f, "Expected unpaused launch facing north");
    CombatAdapters.report(true);
    var velocity = source.getVelocity();
    var old = new Vector2f(velocity);
    var entity =
        engine.spawnProjectile(source, null, "brdy_stinger", new Vector2f(source.getLocation()), 90f, new Vector2f());
    if (!(entity instanceof DamagingProjectileAPI shot) || shot.getSource() != source || shot.getWeapon() != null)
      throw new IllegalStateException("Expected a scripted Stinger without a mount");
    int[] seen = new int[2];
    float[] base = new float[1];
    DamageTakenModifier incoming = (param, victim, damage, point, shield) -> {
      if (victim == target && damage.getType() == DamageType.ENERGY) {
        seen[0]++;
        base[0] = damage.getBaseDamage();
      }
      return null;
    };
    DamageListener applied = (param, victim, result) -> {
      if (victim == target && result.getType() == DamageType.ENERGY) seen[1]++;
    };
    target.addListener(incoming);
    target.addListener(applied);
    final var stats = source.getMutableStats();
    final String key = "headless.test.preTick";
    int emitted = 0;
    try {
      for (long seed : new long[]{42L, 1L, 12345L}) {
        var streams = new CombatSeeds(seed, 37);
        float expected = 10f - 5f * streams.damage(1L << 32).nextFloat();
        for (int count : new int[]{0, 1, 17}) {
          List<Float> first = null;
          for (int watch = 0; watch < 2; watch++) {
            var events = new ArrayList<Effect>();
            try (var battle = CombatEffects.open(streams, SimulationRandom::stingerDraw)) {
              battle.register(List.of(source, target));
              if (watch == 1) battle.observe(events::add);
              velocity.set(old);
              for (int i = 0; i < count; i++) system.apply(stats, key, ShipSystemStatsScript.State.ACTIVE, 0.6f);
              check(Math.abs(velocity.x - old.x) < 0.001f && Math.abs(velocity.y - old.y - count * 1.2f) < 0.001f,
                  "Wrong thrust " + velocity);
              var motion = List.of(velocity.x, velocity.y, stats.getTurnAcceleration().getModifiedValue(),
                  stats.getMaxTurnRate().getModifiedValue(), stats.getDeceleration().getModifiedValue());
              if (watch == 0) first = motion;
              else check(first.equals(motion), "Observer changed motion");
              var point = new Vector2f(target.getLocation()).translate(11.25f, 8.5f);
              int before = seen[0];
              effect.onHit(shot, target, point, false, null, engine);
              check(seen[0] == before + 1 && seen[1] == before + 1, "Missing or duplicate damage");
              check(base[0] == expected, "Base damage " + base[0] + " expected " + expected);
              var rolls = streams.chance(1L << 32);
              rolls.nextDouble();
              rolls.nextDouble();
              check(CombatEffects.chance(shot) == rolls.nextDouble(), "Unexpected chance stream");
              check(events.size() == watch * (2 * count + 1), "Event count");
              if (watch == 1) {
                for (int i = 0; i < count * 2; i++) check(events.get(i).kind() == 1 + i % 2, "Thrust event order");
                check(events.getLast().kind() == CombatEffects.IMPACT, "Impact event order");
                emitted += events.size();
              }
              System.out.printf(Locale.ROOT, "[Live] seed=%d count=%d watch=%d energy=%.7f events=%d%n", seed, count,
                  watch, base[0], events.size());
            } finally {
              system.unapply(stats, key);
            }
          }
        }
      }
    } finally {
      velocity.set(old);
      target.removeListener(incoming);
      target.removeListener(applied);
      engine.removeEntity(shot);
      RunPhase.current = "setup";
    }
    check(emitted == 117 && seen[0] == 18 && seen[1] == 18, "Insufficient coverage");
    System.out.println("[Live] PASS 18 damage inputs and callbacks, 9 matched thrust pairs, 117 events");
  }
}
