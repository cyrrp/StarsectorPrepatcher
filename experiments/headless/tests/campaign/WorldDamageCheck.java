import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.DModManager;
import com.fs.starfarer.api.loading.HullModSpecAPI;
import java.awt.Color;
import java.lang.classfile.ClassFile;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Real Starpocalypse plugin, ShipDamager, CargoUtils and RC10 DModManager, with synthetic fleet data. */
public final class WorldDamageCheck extends ClassLoader {
  private static final String SITE = "starpocalypse/helper/CargoUtils.damageShip("
      + "Ljava/lang/String;Lcom/fs/starfarer/api/fleet/FleetMemberAPI;II)V/new";

  private Class<?> define(String name) throws Exception {
    String path = name.replace('.', '/');
    byte[] source;
    try (var in = getResourceAsStream(path + ".class")) {
      source = in.readAllBytes();
    }
    byte[] out = CampaignRandomCalls.apply(this, path, source);
    if (name.endsWith(".CargoUtils")) {
      if (out == null || !ClassFile.of().verify(out).isEmpty() || CampaignRandomCalls.apply(this, path, out) != null)
        throw new AssertionError(path);
      source = out;
    } else if (out != null) throw new AssertionError(path);
    return defineClass(name, source, 0, source.length);
  }

  private static <T> T stub(Class<T> type, InvocationHandler h) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, h));
  }

  private static ShipHullSpecAPI hull(String id) {
    return stub(ShipHullSpecAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getHullName", "getHullId" -> id;
      case "isDefaultDHull" -> id.endsWith("_default_D");
      case "getHints" -> EnumSet.noneOf(ShipHullSpecAPI.ShipTypeHints.class);
      case "getNoCRLossTime" -> 100f;
      case "getDefenseType" -> ShieldAPI.ShieldType.FRONT;
      case "getFighterBays" -> 0;
      case "isPhase", "hasTag" -> false;
      default -> throw new AssertionError(m);
    });
  }

  private static final class Ship {
    ShipHullSpecAPI hull = hull("lasher");
    final List<String> mods = new ArrayList<>();
    final ShipVariantAPI variant = stub(ShipVariantAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getHullSpec" -> hull;
      case "setHullSpecAPI" -> hull = (ShipHullSpecAPI) a[0];
      case "setSource", "removeSuppressedMod" -> null;
      case "addPermaMod" -> mods.add((String) a[0]);
      case "getHullMods" -> mods;
      case "hasHullMod" -> mods.contains(a[0]);
      case "hasTag", "isCarrier" -> false;
      default -> throw new AssertionError(m);
    });
    final FleetMemberAPI member = stub(FleetMemberAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getHullSpec" -> hull;
      case "getVariant" -> variant;
      default -> throw new AssertionError(m);
    });
  }

  private final List<FleetMemberAPI> fleet = new ArrayList<>();

  private void setup() throws Exception {
    var specs = new ArrayList<HullModSpecAPI>();
    for (String id : List.of("faulty_auto", "test1", "test2", "test3", "test4", "test5")) {
      specs.add(stub(HullModSpecAPI.class, (p, m, a) -> switch (m.getName()) {
        case "getId" -> id;
        case "equals" -> p == a[0];
        case "getTags" -> Set.of("damage", "dmod");
        case "hasTag" -> Set.of("damage", "dmod").contains(a[0]);
        default -> throw new AssertionError(m);
      }));
    }
    var config = new JSONObject().put("minimumDmods", 1).put("maximumDmods", 3).put("addDmodsToStartingFleet", true)
        .put("blueprintPackageNoDrop", false);
    Global.setSettings(stub(SettingsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getBoolean" -> false;
      case "getFloat" -> 1f;
      case "setFloat" -> null;
      case "getInt" -> 1;
      case "getColor" -> Color.WHITE;
      case "getAllHullModSpecs" -> specs;
      case "getHullSpec" -> hull((String) a[0]);
      case "getMergedSpreadsheetDataForMod" -> new JSONArray();
      case "loadJSON" -> config;
      default -> throw new AssertionError(m);
    }));
    var data = stub(FleetDataAPI.class, (p, m, a) -> List.copyOf(fleet));
    var player = stub(CampaignFleetAPI.class, (p, m, a) -> data);
    var plugins = stub(GenericPluginManagerAPI.class, (p, m, a) -> null);
    Global.setSector(stub(SectorAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getGenericPlugins" -> plugins;
      case "getPlayerFleet" -> player;
      default -> throw new AssertionError(m);
    }));
  }

  public static void main(String[] args) throws Exception {
    var loader = new WorldDamageCheck();
    loader.setup();
    loader.define("starpocalypse.helper.CargoUtils");
    var apply = loader.define("starpocalypse.submarket.ShipDamager").getMethod("apply", String.class, List.class);
    var plugin = (ModPlugin) loader.define("starpocalypse.StarpocalypseMod").getConstructor().newInstance();
    plugin.onApplicationLoad();
    for (long seed : new long[]{123456, 4545, 123456}) {
      CampaignRandom.start(seed);
      var ref = SimulationRandomStream.named(SimulationRandomStream.mix(seed), SITE);
      var ships = List.of(new Ship(), new Ship(), new Ship());
      loader.fleet.clear();
      for (var ship : ships) loader.fleet.add(ship.member);
      apply.invoke(null, "market", List.of(new Ship().member));
      plugin.onNewGameAfterTimePass();
      for (var ship : ships) {
        var expected = new Ship();
        var rng = new Random(ref.nextLong());
        DModManager.setDHull(expected.variant);
        DModManager.addDMods(expected.variant, true, 1 + rng.nextInt(3), rng);
        if (!ship.hull.getHullId().equals("lasher_default_D") || ship.mods.isEmpty()
            || !ship.mods.equals(expected.mods))
          throw new AssertionError(ship.mods + " / " + expected.mods);
      }
      CampaignRandom.enterReload();
      apply.invoke(null, "player fleet", List.of(new Ship().member));
      CampaignRandom.enterSimulation();
      apply.invoke(null, "player fleet", List.of(new Ship().member));
      var table = Files.createTempFile("damage", ".tsv");
      try {
        CampaignRandom.finish(table);
        var rows = Files.readAllLines(table);
        if (rows.size() != 2 || !rows.get(1).equals("generation\t" + SITE + "\t6\t" + Long.toHexString(ref.digest())))
          throw new AssertionError(rows);
      } finally {
        Files.delete(table);
      }
    }
    System.out.println("PASS: starting damage count, D-mod selection, market and reload isolation");
  }
}
