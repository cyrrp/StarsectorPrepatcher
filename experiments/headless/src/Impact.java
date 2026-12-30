import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.*;
import org.lwjgl.util.vector.Vector2f;
import java.lang.reflect.Proxy;
import java.util.Locale;
import java.security.MessageDigest;
import java.util.HexFormat;

final class Impact {
  static int tick, applied;
  static int firstHE = -1;
  static double initialArmor, initialHP;
  static double armor(ShipAPI victim) {
    double total = 0;
    for (float[] row : victim.getArmorGrid().getGrid()) for (float v : row) total += v;
    return total;
  }
  static Class<?> pluginType(CombatEngineAPI engine) {
    Object plugin = engine.getCustomData().get("KadurSplinterPlugin");
    if (plugin == null) throw new AssertionError("Vayra plugin not installed");
    var type = plugin.getClass();
    if (!type.getName().equals("data.scripts.plugins.VayraSplinterPlugin"))
      throw new AssertionError("Unexpected Vayra plugin " + type);
    return type;
  }
  static void attach(CombatEngineAPI engine, ShipAPI source, ShipAPI victim) throws Exception {
    var type = pluginType(engine);
    boolean moved =
        java.util.Arrays.stream(type.getDeclaredMethods()).anyMatch(m -> m.getName().equals("advanceDelayedDamage"));
    if (!moved) throw new AssertionError("Vayra detonation was not bound to the simulation");
    System.out.println("[Probe] Vayra timer in sim=" + moved);
    inject(engine, source, victim, type, (param, target, result) -> {
      if (target == victim && result.getType() == DamageType.HIGH_EXPLOSIVE
          && StackWalker.getInstance().walk(s -> s.anyMatch(
              f -> f.getClassName().equals(type.getName()) && f.getMethodName().equals("advanceDelayedDamage")))) {
        applied++;
        if (firstHE < 0) firstHE = tick;
        System.out.printf(Locale.ROOT,
            "IMPACT step=%d phase=%s time=%.6f type=%s armorDamage=%.6f hullDamage=%.6f shield=%.6f%n", tick, "sim",
            engine.getTotalElapsedTime(false), result.getType(), result.getTotalDamageToArmor(),
            result.getDamageToHull(), result.getDamageToShields());
      }
    });
  }

  // Shared stimulus only. Each runner watches the actual callback on its own side of the comparison.
  static void inject(CombatEngineAPI engine, ShipAPI source, ShipAPI victim, Class<?> type, DamageListener listener)
      throws Exception {
    tick = applied = 0;
    firstHE = -1;
    try (var stream = type.getResourceAsStream("VayraSplinterPlugin.class")) {
      String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(stream.readAllBytes()));
      System.out.printf("IMPACT plugin=%s originalResourceSHA256=%s%n", type.getName(), digest);
    }
    initialArmor = armor(victim);
    initialHP = victim.getHitpoints();
    victim.addListener(listener);
    var projectile = (DamagingProjectileAPI) Proxy.newProxyInstance(Impact.class.getClassLoader(),
        new Class<?>[]{DamagingProjectileAPI.class}, (p, m, a) -> switch (m.getName()) {
          case "getSource" -> source;
          case "getFacing" -> 0f;
          case "getDamageAmount" -> 60f;
          default -> throw new AssertionError(m);
        });
    var effect = (OnHitEffectPlugin) type.getClassLoader().loadClass("data.scripts.weapons.VayraSplinterOnHitEffect")
        .getConstructor().newInstance();
    var point = new Vector2f(victim.getLocation());
    effect.onHit(projectile, victim, point, false, null, engine);
    System.out.printf(Locale.ROOT, "IMPACT start armor=%.6f hp=%.6f%n", initialArmor, initialHP);
  }
  static void end(ShipAPI victim) {
    System.out.println("[Probe] first HE damage at step=" + firstHE);
    if (firstHE < 0) throw new AssertionError("Missing Vayra detonation");
    double armor = armor(victim), hp = victim.getHitpoints();
    System.out.printf(Locale.ROOT, "IMPACT end calls=%d armor=%.6f hp=%.6f lostArmor=%.6f lostHP=%.6f%n", applied,
        armor, hp, initialArmor - armor, initialHP - hp);
  }
}
