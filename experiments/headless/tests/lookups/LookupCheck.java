import com.starsector.prepatcher.headless.core.RelationKeys;
import com.starsector.prepatcher.headless.core.EnabledModIndex;
import com.starsector.prepatcher.headless.core.SpecSource;
import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.launcher.ModManager.ModSpec;
import com.fs.starfarer.campaign.FactionManager;
import com.fs.starfarer.campaign.FactionManager.Relation;
import java.util.*;

public final class LookupCheck {
  private static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  private static void expectNull(Runnable call) {
    try {
      call.run();
      throw new AssertionError();
    } catch (NullPointerException expected) {}
  }

  private static ModSpec spec(String id) {
    var value = new ModSpec();
    value.setId(id);
    return value;
  }

  private static void sources() {
    var list = ModManager.getInstance().getEnabledMods();
    list.clear();
    int[] reads = {0};
    var first = new ModSpec() {
      @Override public String getDirName() {
        reads[0]++;
        return super.getDirName();
      }
    };
    var second = spec("second");
    list.addAll(List.of(first, second));
    first.setDirName("a+");
    second.setDirName("a+b");
    check(SpecStore.o00000("mods/a+b/file") == first && reads[0] == 1);
    first.setDirName("missing");
    check(SpecStore.o00000("mods/a+b/file") == first && reads[0] == 1); // existing RC10 cache
    check(SpecStore.o00000("mods/a+b/new") == second && reads[0] == 2);
    check(SpecStore.o00000("mods/other/a+b") == null && reads[0] == 3);
    first.setDirName(null);
    expectNull(() -> SpecStore.o00000("mods/a+b/last"));
    check(SpecSource.installed());
  }

  private static void mods() throws Exception {
    var manager = ModManager.getInstance();
    var list = manager.getEnabledMods();
    var luna = spec("lunalib");
    list.addAll(List.of(spec("Aa"), spec("BB"), luna, spec("lunalib")));
    check(manager.isModEnabled("lunalib") && EnabledModIndex.contains(list, new String("lunalib")));
    check(manager.isModEnabled("Aa") && manager.isModEnabled("BB") && !manager.isModEnabled(null));
    luna.setId("renamed");
    check(manager.isModEnabled("renamed") && manager.isModEnabled("lunalib"));
    list.removeLast();
    check(!manager.isModEnabled("lunalib"));
    luna.setId("lunalib");
    list.set(0, null);
    expectNull(() -> manager.isModEnabled("lunalib"));
    list.set(0, spec(null));
    expectNull(() -> manager.isModEnabled("lunalib"));
    int[] calls = {0};
    list.set(0, new ModSpec() {
      @Override
      public String getId() {
        calls[0]++;
        return "mod";
      }
    });
    check(manager.isModEnabled("lunalib") && calls[0] == 1);
    Collections.rotate(list, 1);
    check(manager.isModEnabled("lunalib") && calls[0] == 1);
    var field = ModManager.class.getDeclaredField("enabledMods");
    field.setAccessible(true);
    field.set(manager, new ArrayList<>(List.of(spec("new"))));
    check(!manager.isModEnabled("lunalib") && manager.isModEnabled("new"));
    field.set(manager, new LinkedList<>(list));
    check(manager.isModEnabled("lunalib") && !manager.isModEnabled("LunaLib"));
  }

  @SuppressWarnings("serial")
  private static final class CustomMap extends HashMap<String, Relation> {
    final List<Object> queried = new ArrayList<>();
    @Override
    public Relation get(Object key) {
      queried.add(key);
      return super.get(key);
    }
  }

  private static void relations() throws Exception {
    var manager = new FactionManager() {
      @Override
      public Object readResolve() {
        return this;
      } // no campaign resource loading
    };
    var field = FactionManager.class.getDeclaredField("relations");
    field.setAccessible(true);
    var live = new HashMap<String, Relation>();
    field.set(manager, live);
    check(manager.getRelation(null, "a") == null && manager.getRelation("b", null) == null && live.isEmpty());
    var first = manager.getRelation("a", "b");
    first.setValue(-.75f);
    check(manager.getRelation("b", "a") == first && manager.getRelation("a", "b").getValue() == -.75f);
    check(manager.getRelation("a", "a").getValue() == 1f);
    check(manager.getRelation("a_b", "c") == manager.getRelation("a", "b_c"));
    check(manager.getRelation("Aa", "b") != manager.getRelation("BB", "b"));
    live.put("a_b", new Relation());
    check(manager.getRelation("a", "b") == live.get("a_b") && manager.getRelation("b", "a") == first);
    live.remove("a_b");
    check(manager.getRelation("a", "b") != first);
    var custom = new CustomMap();
    field.set(manager, custom);
    var second = manager.getRelation("a", "b");
    check(second != first && manager.getRelation("a", "b") == second);
    check(custom.queried.size() == 2 && custom.queried.getFirst() != custom.queried.getLast());
    field.set(manager, null);
    check(manager.getRelation(null, "b") == null);
    expectNull(() -> manager.getRelation("a", "b"));
    field.set(manager, live);
    for (int i = 0; i < 700; i++) {
      var id = "Фракция_" + i;
      check(manager.getRelation("a", id) == live.get("a_" + id));
      check(manager.getRelation(id, "a") == live.get(id + "_a"));
    }
    var sparse = RelationKeys.key("one-row", "first");
    check(sparse.equals("one-row_first") && RelationKeys.key(new String("one-row"), "first") == sparse);
    check(RelationKeys.key("one-row", "second").equals("one-row_second"));
    check(RelationKeys.key("one-row", "first") == sparse);
    check(RelationKeys.key("a", "b") == RelationKeys.key("a", "b"));
  }

  public static void main(String[] args) throws Exception {
    mods();
    sources();
    relations();
    check(EnabledModIndex.installed() && RelationKeys.installed());
    System.out.println("PASS live mod IDs and faction relation keys");
  }
}
