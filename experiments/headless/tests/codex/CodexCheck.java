import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.impl.items.MultiBlueprintItemPlugin;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.impl.codex.*;
import com.fs.starfarer.api.loading.*;
import com.fs.starfarer.loading.returnsuper;
import com.fs.starfarer.loading.specs.*;
import static com.fs.starfarer.api.impl.codex.CodexDataV2.*;
import java.util.*;

public final class CodexCheck {
  static final Map<String, SpecialItemSpecAPI> specials = new LinkedHashMap<>();
  static final List<ShipHullSpecAPI> ships = new ArrayList<>();
  static final List<WeaponSpecAPI> weapons = new ArrayList<>();
  static final List<FighterWingSpecAPI> fighters = new ArrayList<>();
  static final List<MultiBlueprintItemPlugin> created = new ArrayList<>();
  static final List<String> callbacks = new ArrayList<>();
  static int calls;
  public static List<ShipHullSpecAPI> getAllShipHullSpecs() {
    calls++;
    return new ArrayList<>(ships);
  }
  public static List<WeaponSpecAPI> getAllWeaponSpecs() {
    calls++;
    return new ArrayList<>(weapons);
  }
  public static List<FighterWingSpecAPI> getAllFighterWingSpecs() {
    calls++;
    return new ArrayList<>(fighters);
  }
  public static List<SpecialItemSpecAPI> getAllSpecialItemSpecs() { return new ArrayList<>(specials.values()); }
  public static SpecialItemSpecAPI getSpecialItemSpec(String id) {
    return specials.get(id);
  }
  public static Object plugin(String name) {
    var p = name.equals("custom") ? new Mod() : new MultiBlueprintItemPlugin();
    created.add(p);
    return p;
  }
  public static final class Mod extends MultiBlueprintItemPlugin {
    @Override
    public List<String> getProvidedShips() {
      callbacks.add("mod:" + getId());
      ships.getFirst().getTags().remove("tag1");
      ships.getLast().addTag("tag1");
      Collections.swap(weapons, 0, 1);
      return super.getProvidedShips();
    }
  }
  public static class Foreign extends CodexEntryV2 {
    public Foreign(String id) {
      super(id, id, null);
    }
    @Override
    public Set<String> getRelatedEntryIds() {
      callbacks.add("read:" + getId());
      return super.getRelatedEntryIds();
    }
    @Override
    public void addRelatedEntry(CodexEntryPlugin other) {
      callbacks.add("link:" + other.getId());
      weapons.getFirst().addTag("extra");
      fighters.getFirst().addTag("tag1");
      super.addRelatedEntry(other);
    }
  }
  // The mod places a non-package child in CAT_SPECIAL_ITEMS and rebuilds the id map.
  static void vulpoid(CodexEntryPlugin category) throws Exception {
    var spec = new returnsuper();
    spec.setId("special_vulpoid_codex");
    spec.addTag("codex_unlockable");
    String id = getItemEntryId(spec.getId());
    var ctor = Class.forName("vulpoids.plugins.VulpoidModPlugin$7").getDeclaredConstructors()[0];
    ctor.setAccessible(true);
    category.addChild((CodexEntryPlugin) ctor.newInstance(null, id, id, null, spec, spec));
  }
  static void require(boolean valid) {
    if (!valid) throw new AssertionError();
  }
  static CodexEntryV2 add(String id) {
    var obj = new CodexEntryV2(id, id, null);
    ENTRIES.put(id, obj);
    return obj;
  }
  static void item(String id, String params, boolean mod) {
    var spec = new returnsuper();
    spec.setId(id);
    spec.setParams(params);
    spec.addTag("package_bp");
    spec.setPluginClass(mod ? "custom" : MultiBlueprintItemPlugin.class.getName());
    specials.put(id, spec);
  }
  static void populate(int size) {
    for (var id : List.of(CAT_SHIPS, CAT_STATIONS, CAT_FIGHTERS, CAT_WEAPONS, CAT_HULLMODS, CAT_SHIP_SYSTEMS,
        CAT_STARS_AND_PLANETS, CAT_PLANETARY_CONDITIONS, CAT_SPECIAL_ITEMS, CAT_COMMODITIES, CAT_INDUSTRIES, CAT_SKILLS,
        CAT_ABILITIES))
      add(id);
    for (int i = 0; i < size; i++) {
      String tag = "tag" + (i % 8);
      var h = new O00o("s" + i);
      h.setHullId("s" + i);
      h.setHullSize(ShipAPI.HullSize.values()[i % 4]);
      h.addTag(tag);
      if (i % 3 == 0) h.addTag("extra");
      if (i % 4 == 0) h.addTag("!neg");
      if (i == 0) h.addTag("tag1");
      ships.add(h);
      add(getShipEntryId(h.getHullId()));
      var w = new BaseWeaponSpec("w" + i);
      w.setSize(WeaponAPI.WeaponSize.values()[i % 3]);
      w.addTag(tag);
      weapons.add(w);
      add(getWeaponEntryId(w.getWeaponId()));
      var f = new FighterWingSpec();
      f.setId("f" + i);
      f.addTag(tag);
      fighters.add(f);
      add(getFighterEntryId(f.getId()));
    }
    ships.add(ships.get(3));
    fighters.add(fighters.get(3));
    weapons.add(weapons.get(3));
  }
  static void run(String name) {
    created.clear();
    callbacks.clear();
    calls = 0;
    linkRelatedEntries();
    for (var p : created) {
      System.out.println(name + " " + p.getId() + " " + p.getProvidedShips() + " " + p.getProvidedFighters() + " "
          + p.getProvidedWeapons());
      require(p.getProvidedShips() == p.getProvidedShips());
    }
    System.out.println(callbacks);
    ENTRIES.forEach((id, e) -> {
      if (!e.getRelatedEntryIds().isEmpty()) System.out.println(id + " " + e.getRelatedEntryIds());
    });
    int indexedCalls = switch (name) {
      case "initial", "relink" -> 9;
      case "redirect" -> 15;
      default -> 219;
    };
    boolean index = Set.of("index", "core").contains(System.getProperty("codexLinks"));
    require(calls == (index ? indexedCalls : 219));
  }
  public static void main(String[] args) throws Exception {
    var ctor = Class.forName("com.fs.starfarer.settings.StarfarerSettings$1").getDeclaredConstructor();
    ctor.setAccessible(true);
    Global.setSettings((SettingsAPI) ctor.newInstance());
    populate(51);
    String[] cases =
        {"tag0", "tag1", "tag1, !extra", "tag3", "extra,tag0", "!tag0", "unknown", "tag2,tag1", "!", "!!neg", ""};
    for (int i = 0; i < 32; i++) item("pkg" + i, cases[i % cases.length], false);
    item("mod", "tag3", true);
    for (int i = 0; i < 40; i++) item("later" + i, cases[(i + 1) % cases.length], false);
    // Use the anonymous RC10 entries, including the actual parent child-list implementation.
    var category = getEntry(CAT_SPECIAL_ITEMS);
    populateSpecialItems(category);
    vulpoid(category);
    rebuildIdToEntryMap(category);
    require(category.getChildren().size() == 74);
    ENTRIES.put(getIndustryEntryId("foreignIndustry"), new Foreign(getIndustryEntryId("foreignIndustry")));
    run("initial");
    ships.getFirst().addTag("tag2");
    Collections.reverse(weapons);
    run("relink");
    String id = getItemEntryId("pkg1");
    var original = ENTRIES.put(id, new Foreign(id));
    require(!fighters.getFirst().hasTag("tag1"));
    run("redirect");
    require(created.get(1).getProvidedFighters().contains("f0"));
    ENTRIES.put(id, original);
    ENTRIES.put(getShipEntryId("s3"), new Foreign(getShipEntryId("s3")));
    run("custom");
    add(getShipEntryId("s3"));
    var changed = new O00o("custom") {
      @Override
      public boolean hasTag(String tag) {
        callbacks.add("has:" + tag);
        return tag.equals("tag1");
      }
    };
    changed.setHullId("custom");
    changed.setHullSize(ShipAPI.HullSize.CRUISER);
    ships.add(changed);
    add(getShipEntryId("custom"));
    run("foreignSpec");
    ships.removeLast();
    require(CodexAgent.failure == null && CodexAgent.linked == CodexAgent.enabled && CodexAgent.checked
        && CodexAgent.pp == Boolean.getBoolean("filter"));
  }
}
