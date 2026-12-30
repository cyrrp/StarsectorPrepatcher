import com.starsector.prepatcher.headless.core.IdentityRemoval;
import com.starsector.prepatcher.headless.compat.ProjectileScan;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.util.IntervalUtil;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.entities.BallisticProjectile;
import com.fs.starfarer.combat.entities.DamagingExplosion;
import com.fs.starfarer.combat.entities.Missile;
import com.fs.starfarer.combat.entities.MovingRay;
import com.fs.starfarer.loading.specs.h;
import com.fs.starfarer.loading.specs.O00o;
import com.fs.starfarer.loading.specs.D;
import com.fs.util.container.repo.ObjectRepository;
import java.lang.reflect.*;
import java.util.*;

public final class ProjectileCheck {
  private static void require(boolean valid) {
    if (!valid) throw new AssertionError();
  }

  private static Field field(Object owner, String name) throws ReflectiveOperationException {
    var field = owner.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field;
  }

  private static MovingRay shot(String id) throws ReflectiveOperationException {
    return MovingRay.class.getConstructor(D.class).newInstance(new D(id));
  }

  @SuppressWarnings("deprecation")
  public static void main(String[] args) throws Exception {
    ProjectileFixture.constructorOnly("com/fs/starfarer/combat/entities/MovingRay", "getProjectileSpec");
    ProjectileFixture.constructorOnly("com/fs/starfarer/combat/entities/BallisticProjectile", "getProjectileSpec");
    ProjectileFixture.constructorOnly("com/fs/starfarer/loading/specs/D", "getId");
    ProjectileFixture.rejectTimerAdvance();
    var engine = CombatEngine.class.getConstructor(D.class).newInstance((Object) null);
    Global.setCombatEngine(engine);
    field(engine, "OÓ0000").set(engine, new MutableStat(1f));
    var repo = new ObjectRepository();
    field(engine, "ÖÓ0000").set(engine, repo);
    field(engine, "ôo0000").set(engine, new HashMap<>());
    for (var f : CombatEngine.class.getDeclaredFields()) {
      if (f.getType() == List.class && !Modifier.isStatic(f.getModifiers())) {
        f.setAccessible(true);
        f.set(engine, new ArrayList<>());
      }
    }
    for (var type : List.of(MovingRay.class, BallisticProjectile.class, Missile.class, DamagingExplosion.class)) {
      require(type.getMethod("equals", Object.class).getDeclaringClass() == Object.class);
      require(type.getMethod("hashCode").getDeclaringClass() == Object.class);
    }
    for (int i = 0; i < 32; i++) repo.add(shot("vulcan_shot"));
    repo.add(BallisticProjectile.class.getConstructor(D.class).newInstance(new D("lightneedler_shot")));
    var explosion = DamagingExplosion.class.getConstructor(D.class).newInstance((Object) null);
    require(explosion.getProjectileSpecId() == null);
    repo.add(explosion);
    var hull = new O00o("foiler_type_1_lrm");
    hull.setHullId("foiler_type_1_lrm");
    var spec = new h(null, hull, null, null, "", 0, 0);
    var missile = Missile.class.getConstructor(h.class).newInstance(spec);
    repo.add(missile);
    var live = engine.getProjectiles();
    require(live.getClass() == ArrayList.class && live.size() == 35 && live.contains(missile));
    var plugins = new ArrayList<EveryFrameCombatPlugin>();
    for (String name : List.of("data.utils.FM_ProjectEffect", "data.scripts.plugin.GL_WeaponPlugin",
        "data.scripts.plugins.SUN_ICE_ProjectilePlugin", "data.scripts.everyframe.yrxp_SplitterWeaponPlugin",
        "data.scripts.plugin.PLSP_WeaponPlugin", "data.scripts.plugins.KadurProjHandlerPlugin",
        "data.scripts.plugins.VayraProjHandlerPlugin", "data.scripts.everyframe.bbplus_BurstQuakePlugin",
        "data.scripts.RavonCombatHandler", "data.scripts.tania_CombatPlugin",
        "data.scripts.plugins.VayraElectroChaffAndJunkjetPlugin")) {
      var plugin = (EveryFrameCombatPlugin) Class.forName(name).getConstructor().newInstance();
      plugin.init(engine);
      plugins.add(plugin);
    }
    require(ProjectileFixture.hooks == (ProjectileFixture.APPLY ? plugins.size() : 0));
    require(IdentityRemoval.installed());
    require(ProjectileScan.filtered(engine, live, 2) == live);
    SimulationRandom.start(42L);
    ProjectileScan.start();
    checkTrails();
    long before = SimulationRandom.fingerprint();
    for (var plugin : plugins) plugin.advance(.001f, List.of());
    require(plugins.getFirst().getClass().getField("ProjectsThisFrame").get(null) == live);
    if (ProjectileFixture.APPLY) checkGuards(engine, live);

    var handlers = plugins.subList(5, plugins.size());
    ProjectileFixture.probing = true;
    int next = 0;
    for (String id : List.of("vayra_slowlrm", "vayra_biorifle_goo", "bbplus_thermal_large_shot", "Repulser7s_shot",
        "tania_porcupine_bomb", "vayra_electrochaff")) {
      var handler = handlers.get(next++);
      handler.advance(0f, List.of());
      hull.setHullId(id);
      try {
        handler.advance(0f, List.of());
        throw new AssertionError("Skipped " + id);
      } catch (RuntimeException match) {
        if (match != ProjectileFixture.MATCH) throw match;
      }
      hull.setHullId("foiler_type_1_lrm");
    }
    ProjectileFixture.probing = false;

    var yrxp = plugins.get(3);
    var timer = (IntervalUtil) field(yrxp, "RAILGUN_FX_TIMER").get(null);
    timer.setElapsed(0);
    timer.forceCurrInterval(1f);
    if (ProjectileFixture.APPLY) require(ProjectileScan.filtered(engine, live, 8).isEmpty());
    hull.setHullId("yrxp_railgun_shot");
    yrxp.advance(.001f, List.of());
    require(timer.getElapsed() == .001f);
    hull.setHullId("foiler_type_1_lrm");
    if (ProjectileFixture.APPLY) require(ProjectileScan.filtered(engine, live, 8).isEmpty());
    timer.setElapsed(0);
    var rail = shot("yrxp_railgun_shot");
    var prior = live.get(3);
    repo.remove(prior);
    repo.add(rail);
    yrxp.advance(.001f, List.of());
    require(timer.getElapsed() == .001f);
    repo.remove(rail);
    repo.add(prior);
    var data = engine.getCustomData().get("yrxp_SplitterWeapon");
    @SuppressWarnings("unchecked")
    var work = (Set<Object>) field(data, "projectileSet").get(data);
    work.add(rail);
    work.add(prior);
    yrxp.advance(.001f, List.of());
    require(timer.getElapsed() == .001f && work.equals(Set.of(prior)));

    int[] count = {0};
    var custom = (DamagingProjectileAPI) Proxy.newProxyInstance(ProjectileCheck.class.getClassLoader(),
        new Class<?>[]{DamagingProjectileAPI.class}, (p, m, a) -> {
          if (!m.getName().equals("getProjectileSpecId")) throw new AssertionError(m);
          count[0]++;
          return null;
        });
    prior = live.set(12, custom);
    yrxp.advance(.001f, List.of());
    require(count[0] == 1);
    yrxp.advance(.001f, List.of());
    require(count[0] == 2);
    live.set(12, prior);
    if (ProjectileFixture.APPLY) require(ProjectileScan.filtered(engine, live, 8).isEmpty());
    require(before == SimulationRandom.fingerprint());
    SimulationRandomCalls.INSTANCE.check();
    ProjectileScan.finish();
    require(ProjectileScan.filtered(engine, live, 2) == live);
    SimulationRandom.report();
    System.out
        .println("PASS projectile prefixes, mutable trail maps, timer rejection, cleanup and custom getter apply="
            + ProjectileFixture.APPLY);
  }

  @SuppressWarnings("unchecked")
  private static void checkTrails() throws Exception {
    ProjectileFixture.checkTrailMatcher();
    int hooks = ProjectileFixture.hooks;
    for (String name : List.of("org.magiclib.plugins.MagicAutoTrails", "data.scripts.plugins.MagicAutoTrails",
        "data.scripts.plugins.TSC_ProjectileTrailHandler")) {
      var plugin = (EveryFrameCombatPlugin) Class.forName(name).getConstructor().newInstance();
      String key = name.endsWith("MagicAutoTrails") ? "PROJ_TRAILS" : "TRAIL_SPRITES";
      var trails = (Map<String, Object>) field(plugin, key).get(null);
      require(!trails.containsKey("vulcan_shot"));
      long before = SimulationRandom.fingerprint();
      ProjectileFixture.probing = true;
      ProjectileFixture.trailReads = 0;
      plugin.advance(.001f, List.of());
      require((ProjectileFixture.trailReads == 0) == ProjectileFixture.APPLY);
      trails.put("vulcan_shot", null);
      try {
        plugin.advance(.001f, List.of());
        throw new AssertionError("Skipped a matching trail");
      } catch (RuntimeException match) {
        if (match != ProjectileFixture.MATCH) throw match;
      }
      trails.remove("vulcan_shot");
      ProjectileFixture.trailReads = 0;
      plugin.advance(.001f, List.of());
      require((ProjectileFixture.trailReads == 0) == ProjectileFixture.APPLY);
      require(before == SimulationRandom.fingerprint());
      ProjectileFixture.probing = false;
    }
    require(ProjectileFixture.hooks == hooks + (ProjectileFixture.APPLY ? 3 : 0));
  }

  private static void checkGuards(CombatEngine engine, List<DamagingProjectileAPI> live) throws Exception {
    var standard = live.get(27);
    int index = 0;
    for (String id : List.of("FM_IcicleFall_shot", "GL_KRG_shot", "sun_ice_ricochet_shot", "yrxp_railgun_shot",
        "PLSP_another_shot", "your_proj_id_3")) {
      int bit = index == 5 ? 2 : 1 << index;
      require(ProjectileScan.filtered(engine, live, bit).isEmpty());
      live.set(27, shot(id));
      require(ProjectileScan.filtered(engine, live, bit) == live);
      Collections.swap(live, 3, 27);
      require(ProjectileScan.filtered(engine, live, bit) == live);
      Collections.swap(live, 3, 27);
      live.set(27, standard);
      index++;
    }
    require(ProjectileScan.filtered(engine, live, new LinkedHashMap<>()) == live);
    var wanted = new HashMap<String, Object>();
    wanted.put("other", null);
    require(ProjectileScan.filtered(engine, live, wanted).isEmpty());
    wanted.put(null, null); // DamagingExplosion
    require(ProjectileScan.filtered(engine, live, wanted) == live);
    wanted.remove(null);
    wanted.put("vulcan_shot", null); // map changed, identical list
    require(ProjectileScan.filtered(engine, live, wanted) == live);
    wanted.remove("vulcan_shot");
    require(ProjectileScan.filtered(engine, live, wanted).isEmpty());
    live.set(27, shot("other"));
    require(ProjectileScan.filtered(engine, live, wanted) == live);
    live.set(27, null);
    require(ProjectileScan.filtered(engine, live, wanted) == live);
    require(ProjectileScan.filtered(engine, live, 8) == live);
    var spec = new D("other") {
      @Override
      public String getId() {
        throw new AssertionError();
      }
    };
    live.set(27, MovingRay.class.getConstructor(D.class).newInstance(spec));
    require(ProjectileScan.filtered(engine, live, 8) == live);
    live.set(27, standard);
    var other = new ArrayList<>(live) {
      @Override
      public int size() {
        throw new AssertionError();
      }
    };
    require(ProjectileScan.filtered(engine, other, 8) == other);
    require(ProjectileScan.filtered(new Object(), live, 8) == live);
    var offThread = new java.util.concurrent.FutureTask<>(() -> ProjectileScan.filtered(engine, live, 8));
    Thread.startVirtualThread(offThread);
    require(offThread.get() == live);
  }
}
