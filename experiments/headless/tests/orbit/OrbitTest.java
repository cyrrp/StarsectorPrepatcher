import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModPlugin;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.OrbitAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator.StarSystemType;
import java.awt.Color;
import java.lang.classfile.ClassFile;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class OrbitTest extends ClassLoader {
  private static final class Selected extends RuntimeException {
    Selected(String variant) {
      super(variant);
    }
  }
  private static final List<StarSystemAPI> systems = new ArrayList<>();
  private static final List<SectorEntityToken> wrecks = new ArrayList<>();
  private static final Set<String> visited = new HashSet<>();
  private static OrbitAPI orbit;
  private static ModPlugin plugin;
  private static boolean enabled;

  private static <T> T mock(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
  }

  private static StarSystemAPI system(String id, boolean hidden, boolean detached) {
    StarSystemAPI[] owner = new StarSystemAPI[1];
    var star = mock(PlanetAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getId" -> id + "_star";
      case "getRadius" -> 1000f;
      case "getContainingLocation" -> detached ? null : owner[0];
      case "isBlackHole" -> true;
      default -> throw new AssertionError(m);
    });
    // RC10 permits a 200-unit gap from 1200 to 1900 here. Occupy the center, leaving
    // just 150 on each side so the real findGaps has to reject this attached system.
    var blocker = mock(CustomCampaignEntityAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getOrbitFocus" -> star;
      case "getCircularOrbitRadius" -> 1550f;
      case "getRadius" -> 200f;
      default -> throw new AssertionError(m);
    });
    owner[0] = mock(StarSystemAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getId" -> id;
      case "getStar" -> star;
      case "getType" -> StarSystemType.SINGLE;
      case "hasTag" -> hidden && "theme_hidden".equals(args[0]);
      case "getSecondary", "getTertiary" -> null;
      case "getAllEntities" -> wrecks;
      case "getEntities" ->
        args[0] == CustomCampaignEntityAPI.class && (id.equals("occupied") || id.equals("partial") && !wrecks.isEmpty())
            ? List.of(blocker) : List.of();
      case "getPlanets", "getJumpPoints", "getTerrainCopy", "getEntitiesWithTag" -> List.of();
      case "updateAllOrbits" -> {
        check(!hidden && visited.add(id));
        yield null;
      }
      default -> throw new AssertionError(m);
    });
    return owner[0];
  }

  private static void setup() {
    var manager = mock(ModManagerAPI.class, (p, m, args) -> switch (m.getName()) {
      case "isModEnabled" -> enabled && "GalacticConstellate".equals(args[0]);
      case "getEnabledModPlugins" -> List.of(plugin);
      default -> throw new AssertionError(m);
    });
    Global.setSettings(mock(SettingsAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getModManager" -> manager;
      case "getBoolean", "isDevMode" -> false;
      case "getInt" -> 0;
      case "getFloat" -> 0f;
      case "getColor" -> Color.WHITE;
      // Stop after the real getLocations and picker. Loot creation requires the full game.
      case "getVariant" -> throw new Selected((String) args[0]);
      default -> throw new AssertionError(m);
    }));
    var economy = mock(EconomyAPI.class, (p, m, args) -> List.of());
    Global.setSector(mock(SectorAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getEconomy" -> economy;
      case "getStarSystems" -> systems;
      default -> throw new AssertionError(m);
    }));
    Global.setFactory(mock(FactoryAPI.class, (p, m, args) -> {
      if (!m.getName().equals("createCircularOrbitWithSpin")) throw new AssertionError(m);
      orbit = mock(OrbitAPI.class, (o, call, ignored) -> {
        if (!call.getName().equals("getFocus")) throw new AssertionError(call);
        return args[0];
      });
      return orbit;
    }));
  }

  private static void requireIncomplete() {
    reject(OrbitPlacement::report);
  }

  private static void reject(Runnable action) {
    try {
      action.run();
      throw new AssertionError("Incomplete campaign accepted");
    } catch (IllegalStateException expected) {}
  }

  private static SectorEntityToken wreck(String id, StarSystemAPI owner, OrbitAPI around, String type) {
    return mock(SectorEntityToken.class, (p, m, values) -> switch (m.getName()) {
      case "getStarSystem", "getContainingLocation" -> owner;
      case "isAlive" -> true;
      case "getOrbit" -> around;
      case "getId" -> id;
      case "getCustomEntityType" -> type;
      default -> throw new AssertionError(m);
    });
  }

  private static void reload() {
    var before = wrecks.removeFirst();
    reject(OrbitPlacement.Tracker::beforeReload);
    wrecks.addFirst(before);
    OrbitPlacement.Tracker.beforeReload();
    requireIncomplete();
    reject(() -> OrbitPlacement.Tracker.begin("spawnPleiades"));
    var ids = wrecks.stream().map(SectorEntityToken::getId).toList();
    systems.clear();
    wrecks.clear();
    setup();
    var loaded = system("available", false, false);
    systems.add(loaded);
    OrbitAPI newOrbit = mock(OrbitAPI.class, (p, m, args) -> loaded.getStar());
    for (var id : ids.reversed()) wrecks.add(wreck(id, loaded, newOrbit, "wreck"));
    var last = wrecks.removeLast();
    reject(OrbitPlacement.Tracker::afterReload);
    wrecks.add(wreck(last.getId(), loaded, newOrbit, "another-type"));
    reject(OrbitPlacement.Tracker::afterReload);
    wrecks.removeLast();
    var moon = mock(PlanetAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getId" -> "moon";
      case "getContainingLocation" -> loaded;
      default -> throw new AssertionError(m);
    });
    wrecks.add(wreck(last.getId(), loaded, mock(OrbitAPI.class, (p, m, args) -> moon), "wreck"));
    reject(OrbitPlacement.Tracker::afterReload);
    wrecks.removeLast();
    wrecks.add(last);
    wrecks.add(wreck(last.getId(), loaded, newOrbit, "wreck"));
    reject(OrbitPlacement.Tracker::afterReload);
    wrecks.removeLast();
    OrbitPlacement.Tracker.afterReload();
    OrbitPlacement.report();
    reject(OrbitPlacement.Tracker::afterReload);
  }

  public static void main(String[] args) throws Exception {
    setup();
    OrbitPlacement.prepare();
    OrbitPlacement.report();
    OrbitPlacement.Tracker.beforeReload();
    OrbitPlacement.Tracker.afterReload();
    enabled = true;
    requireIncomplete();
    var loader = new OrbitTest();
    byte[] result;
    try (var in = ClassLoader.getSystemResourceAsStream(OrbitPlacement.TARGET + ".class")) {
      result = new OrbitPlacement().transform(loader, OrbitPlacement.TARGET, null, null, in.readAllBytes());
    }
    var errors = ClassFile.of().verify(result);
    check(errors.isEmpty());
    try {
      OrbitPlacement.apply(result);
      throw new AssertionError("Double transform accepted");
    } catch (IllegalStateException expected) {}
    var type = loader.defineClass(null, result, 0, result.length);
    try (var in = ClassLoader.getSystemResourceAsStream("data/scripts/gr_ModPlugin.class")) {
      var source = in.readAllBytes();
      plugin = (ModPlugin) loader.defineClass(null, source, 0, source.length).getConstructor().newInstance();
    }
    OrbitPlacement.prepare();
    try {
      OrbitPlacement.check(OrbitTest.class.getClassLoader());
      throw new AssertionError("Original class accepted");
    } catch (IllegalStateException expected) {}
    systems.add(system("hidden", true, false));
    if (!args[0].equals("empty")) {
      systems.add(system("detached1", false, true));
      systems.add(system("occupied", false, false));
    }
    var valid = system(args[0], false, false);
    boolean partial = args[0].equals("partial");
    if (args[0].equals("available") || partial) systems.add(valid);
    for (String id : List.of("Pleiades", "Hyades_Outframe", "Aldebaran")) {
      boolean available = args[0].equals("available") || partial && wrecks.isEmpty();
      visited.clear();
      orbit = null;
      try {
        type.getMethod("spawn" + id, SectorAPI.class).invoke(null, Global.getSector());
        throw new AssertionError("Early return from " + id);
      } catch (InvocationTargetException e) {
        if (available && e.getCause() instanceof Selected selected) {
          check(selected.getMessage().equals("gr_" + id + "_Standard") && orbit != null);
          var token = wreck(id, valid, orbit, "wreck");
          wrecks.add(token);
          OrbitPlacement.Tracker.complete(token);
        } else if (!available && e.getCause() instanceof IllegalStateException fail
            && fail.getMessage().startsWith("No eligible NEAR_STAR")) {
              check(visited.size() == systems.size() - 1);
              check(fail.getMessage().endsWith(partial ? "placed 1/3" : "placed 0/3"));
              requireIncomplete();
              System.out.println("PASS " + fail.getMessage());
              return;
            } else
          throw e;
      }
    }
    OrbitPlacement.report();
    reload();
    wrecks.removeFirst();
    requireIncomplete();
    System.out.println("PASS available, orbit checks across reload and removal detected");
  }

  private static void check(boolean value) {
    if (!value) throw new AssertionError();
  }
}
