package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.GraphicsLibPerSpriteNormalCache.*;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.*;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.*;
import org.json.*;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.MethodInsnNode;

/** Real CSV and auto traversals. The application bootstrap and renderer are stubbed. */
public final class GraphicsLibPreloadTest {
  public static void init() {}
  public static void refresh() {}
  private static void require(boolean value, String test) {
    if (!value) throw new AssertionError(test);
  }
  private static <T> T stub(Class<T> type, InvocationHandler h) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, h));
  }
  private static ShipHullSpecAPI hull(String id) {
    return stub(ShipHullSpecAPI.class, (o, m, a) -> switch (m.getName()) {
      case "getHullId", "getBaseHullId" -> id;
      case "getSpriteName" -> "test-hull.png";
      case "getHullSize" -> ShipAPI.HullSize.FIGHTER;
      case "isDefaultDHull" -> false;
      case "hasTag" -> id.equals("m");
      default -> throw new AssertionError(m);
    });
  }
  private int wings, missiles;
  private boolean auto, enabled, malformed;
  private String id = "a";
  private Runnable nest;
  private FighterWingSpecAPI wing(boolean second) {
    var variant = stub(ShipVariantAPI.class, (o, m, a) -> hull(id));
    return stub(FighterWingSpecAPI.class, (o, m, a) -> switch (m.getName()) {
      case "getVariant" -> variant;
      case "hasTag" -> {
        if (second && !a[0].equals("graphicslib_preload")) throw new AssertionError("not first wing");
        yield enabled && second;
      }
      default -> throw new AssertionError(m);
    });
  }
  private SettingsAPI provider(SettingsAPI base) {
    var wingList = List.of(wing(false), wing(true));
    var missile = stub(MissileSpecAPI.class, (o, m, a) -> hull("m"));
    var weapon = stub(WeaponSpecAPI.class, (o, m, a) -> missile);
    return stub(SettingsAPI.class, (o, m, a) -> switch (m.getName()) {
      case "getAllShipHullSpecs" -> List.of(hull("a"), hull("b"));
      case "getHullSpec" -> {
        if (a[0].equals("b") && nest != null) {
          var nested = nest;
          nest = null;
          nested.run();
        }
        yield hull((String) a[0]);
      }
      case "getAllFighterWingSpecs" -> {
        wings++;
        yield malformed ? Arrays.asList(wingList.get(0), wingList.get(1), null) : wingList;
      }
      case "getActuallyAllWeaponSpecs" -> {
        missiles++;
        yield auto ? List.of() : List.of(weapon, weapon);
      }
      case "loadCSV" -> {
        var list = new JSONArray();
        for (String key : List.of("a_long_style", "b", "m", "none")) list.put(
            new JSONObject().put("id", key).put("type", key.startsWith("a") || key.equals("b") ? "ship" : "missile")
                .put("map", "material").put("path", "csv-" + a[0] + key));
        yield list;
      }
      case "getSprite" -> ((String) a[0]).startsWith("csv-") ? null : m.invoke(base, a);
      default -> m.invoke(base, a);
    });
  }

  private static Object field(Class<?> data, String name) throws Exception {
    var f = data.getDeclaredField(name);
    f.setAccessible(true);
    return f.get(null);
  }
  @SuppressWarnings("unchecked")
  private void run(Class<?> data, SettingsAPI base) throws Exception {
    ((Set<String>) field(data, "allHullStyles")).addAll(List.of("long_style", "style"));
    var api = provider(base);
    Global.setSettings(api);
    var csv = data.getMethod("readTextureDataCSV", String.class);
    var flag = data.getDeclaredMethod("isAlwaysPreload", String.class, String.class, Object.class);
    flag.setAccessible(true);
    var entries = (Map<String, Object>) field(data, "materialKeyToEntry");
    var loaded =
        Class.forName("org.dark.shaders.util.TextureEntry", false, data.getClassLoader()).getField("alwaysPreload");
    StarsectorPrepatcherDocuments.begin(2);
    enabled = true;
    nest = () -> {
      try {
        csv.invoke(null, "nested");
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    };
    csv.invoke(null, "outer");
    require(nest == null && wings == 2 && missiles == 2 && entries.size() == 4,
        "nested CSV scope " + wings + "/" + missiles);
    require(
        loaded.getBoolean(entries.get("a_long_style$$$ship")) && !loaded.getBoolean(entries.get("b$$$ship"))
            && loaded.getBoolean(entries.get("m$$$missile")) && !loaded.getBoolean(entries.get("none$$$missile")),
        "CSV candidates");
    id = "b";
    csv.invoke(null, "next");
    require(wings == 3 && missiles == 3 && loaded.getBoolean(entries.get("b$$$ship")), "new pass");
    var pass = StarsectorPrepatcherPreload.create();
    for (boolean tagged : new boolean[]{true, false, true}) {
      enabled = tagged;
      require((boolean) flag.invoke(null, "b", "ship", pass) == tagged, "live wing tag");
    }
    id = "a";
    Global.setSettings(provider(base));
    require((boolean) flag.invoke(null, "a", "ship", pass) && wings == 5, "new settings");
    malformed = true;
    require((boolean) flag.invoke(null, "a", "ship", StarsectorPrepatcherPreload.create()),
        "early break on malformed tail");
    malformed = false;
    auto = true;
    wings = 0;
    data.getMethod("autoGenMissingNormalMaps").invoke(null);
    require(wings == 2, "one wing scan per auto traversal, got " + wings);
    var entry = ((Map<?, ?>) field(data, "normalKeyToEntry")).get("a$$$ship");
    require(entry != null && loaded.getBoolean(entry), "auto and force flag share the pass");
    StarsectorPrepatcherDocuments.end();
    auto = false;
    wings = missiles = 0;
    csv.invoke(null, "post-start");
    require(wings == 2 && missiles == 2, "post-start traversal");
  }

  static void check(byte[] bytes, Path jar) throws Exception {
    var owner = readClass(bytes);
    for (var m : owner.methods) for (var n : m.instructions)
      if (n instanceof MethodInsnNode c && (c.owner.equals("org/dark/shaders/util/ShaderLib") && c.name.equals("init")
          || c.owner.equals("org/dark/shaders/ShaderModPlugin") && c.name.equals("refresh")))
        c.owner = Type.getInternalName(GraphicsLibPreloadTest.class);
    var target = writeClass(owner);
    var base = Global.getSettings();
    try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}) {
      Class<?> data() {
        return defineClass(TARGET.replace('/', '.'), target, 0, target.length);
      }
    }) {
      new GraphicsLibPreloadTest().run(loader.data(), base);
    } finally {
      Global.setSettings(base);
      StarsectorPrepatcherDocuments.end();
    }
  }
}
