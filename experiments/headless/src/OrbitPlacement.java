import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;

/** Galactic Constellate 1.13.7c. One disposable sector per worker. */
public final class OrbitPlacement implements ClassFileTransformer {
  static final String TARGET = "data/campaign/gr_TagshipSpawner";
  private static final String PICK = "getRandomSystemWithBlacklist";
  private static final String API = "Lcom/fs/starfarer/api/campaign/";
  private static final String SECTOR = API + "SectorAPI;";
  private static final String SYSTEM = API + "StarSystemAPI;";
  private static final String TOKEN = API + "SectorEntityToken;";
  private static final List<String> order = List.of("spawnPleiades", "spawnHyades_Outframe", "spawnAldebaran");
  private static final ClassDesc HERE = ClassDesc.of("OrbitPlacement$Tracker");
  private static volatile Throwable failure;
  private static volatile ClassLoader transformed;

  static void register(Instrumentation inst) {
    inst.addTransformer(new OrbitPlacement());
  }

  static void prepare() throws ClassNotFoundException {
    var mods = Global.getSettings().getModManager();
    if (!mods.isModEnabled("GalacticConstellate")) return;
    var plugin =
        mods.getEnabledModPlugins().stream().filter(p -> p.getClass().getName().equals("data.scripts.gr_ModPlugin"))
            .findFirst().orElseThrow(() -> new IllegalStateException("Missing GR plugin"));
    // Load through the plugin's own loader without initializing the spawner. Stop before sector
    // generation if instrumentation declined or missed this class, leaving its unbounded loop.
    check(plugin.getClass().getClassLoader());
  }

  static void check(ClassLoader loader) throws ClassNotFoundException {
    var spawner = Class.forName(TARGET.replace('/', '.'), false, loader);
    if (failure != null) throw new IllegalStateException("GR orbit transform failed", failure);
    if (transformed == null || transformed != spawner.getClassLoader())
      throw new IllegalStateException("GR spawner loaded without orbit transform");
  }

  static void report() {
    if (failure != null) throw new IllegalStateException("GR orbit transform failed", failure);
    Tracker.report();
  }

  // Keep the game API out of premain verification.
  public static final class Tracker {
    private static final List<StarSystemAPI> tried = new ArrayList<>();
    private static final List<SectorEntityToken> placed = new ArrayList<>();
    private record Wreck(String system, String id, String focus) {
    }
    private static List<Wreck> loading;
    private static String active;
    private static int limit;

    public static void begin(String name) {
      if (loading != null || active != null || placed.size() >= order.size() || !order.get(placed.size()).equals(name))
        throw new IllegalStateException("Unexpected GR placement order " + name);
      active = name;
      tried.clear();
      limit = -1;
    }

    // This is the spawner's temporary ArrayList, after its population, tag, ID and black-hole filters.
    // Removing misses keeps the original LazyLib chooser uniform over remaining systems. Reset for
    // each wreck since previously placed entities change the available NEAR_STAR gaps.
    public static void narrow(List<StarSystemAPI> candidates) {
      if (limit == -1) limit = candidates.size();
      candidates.removeIf(system -> tried.stream().anyMatch(old -> old == system));
      if (candidates.isEmpty() || tried.size() >= limit) {
        for (var system : tried) {
          System.err.printf("[Campaign] GR unavailable system=%s type=%s gaps=%s/%s/%s%n", system.getId(),
              system.getType(), gaps(system.getStar(), 500), gaps(system.getSecondary(), 0),
              gaps(system.getTertiary(), 0));
        }
        throw new IllegalStateException("No eligible NEAR_STAR orbit for " + active + " after " + tried.size()
            + " systems, placed " + placed.size() + "/3");
      }
    }

    // Diagnostic only. Mirror the RC10 findGaps arguments for the requested 200-unit clearance.
    private static String gaps(PlanetAPI star, float extra) {
      if (star == null) return "-";
      if (star.getContainingLocation() == null) return "detached";
      return Integer
          .toString(BaseThemeGenerator.findGaps(star, 200f, 200f + (star.getRadius() + extra) + 200f, 200f).size());
    }

    public static void selected(StarSystemAPI system) {
      if (system == null || tried.size() >= limit) throw new IllegalStateException("Invalid GR candidate");
      tried.add(system);
    }

    private static void verify(SectorEntityToken wreck, StarSystemAPI system) {
      if (wreck == null || system == null || !wreck.isAlive() || wreck.getContainingLocation() != system
          || wreck.getOrbit() == null || wreck.getOrbit().getFocus() == null
          || wreck.getOrbit().getFocus().getContainingLocation() != system
          || system.getAllEntities().stream().noneMatch(entity -> entity == wreck))
        throw new IllegalStateException("Missing GR wreck or orbit");
    }

    // Called on the success return, after addDerelict and the Pleiades officer cache setup.
    public static void complete(SectorEntityToken wreck) {
      var system = tried.getLast();
      verify(wreck, system);
      if (placed.stream().anyMatch(previous -> previous == wreck))
        throw new IllegalStateException("Duplicate GR wreck");
      placed.add(wreck);
      System.out.printf("[Campaign] GR placed %s system=%s attempts=%d eligible=%d%n", active, system.getId(),
          tried.size(), limit);
      active = null;
    }

    private static boolean enabled() {
      return Global.getSettings().getModManager().isModEnabled("GalacticConstellate");
    }

    private static void verifyAll() {
      if (placed.size() != order.size() || active != null)
        throw new IllegalStateException("Incomplete GR placements " + placed.size() + "/3");
      for (var wreck : placed) {
        var system = wreck.getStarSystem();
        verify(wreck, system);
        if (Global.getSector().getStarSystems().stream().noneMatch(s -> s == system))
          throw new IllegalStateException("GR system no longer in sector");
      }
    }

    private static Wreck describe(SectorEntityToken wreck) {
      var system = wreck.getStarSystem();
      verify(wreck, system);
      var key = new Wreck(system.getId(), wreck.getId(), wreck.getOrbit().getFocus().getId());
      if (!"wreck".equals(wreck.getCustomEntityType()) || key.system == null || key.id == null || key.focus == null)
        throw new IllegalStateException("Invalid GR wreck " + key);
      return key;
    }

    // Do not retain or query any object from the discarded sector during loading.
    static void beforeReload() {
      if (!enabled()) return;
      verifyAll();
      loading = placed.stream().map(Tracker::describe).toList();
      if (loading.stream().map(Wreck::id).distinct().count() != order.size())
        throw new IllegalStateException("Duplicate GR wreck id");
      placed.clear();
      tried.clear();
      System.out.println("[Campaign] GR verified before reload 3/3");
    }

    static void afterReload() {
      if (loading == null && !enabled()) return;
      if (loading == null || !enabled()) throw new IllegalStateException("GR changed during reload");
      var loaded = new ArrayList<SectorEntityToken>();
      for (var key : loading) {
        var matches = Global.getSector().getStarSystems().stream().filter(system -> key.system.equals(system.getId()))
            .flatMap(system -> system.getAllEntities().stream()).filter(entity -> key.id.equals(entity.getId()))
            .toList();
        if (matches.size() != 1 || !key.equals(describe(matches.getFirst())))
          throw new IllegalStateException("Missing, ambiguous or changed GR wreck " + key);
        loaded.add(matches.getFirst());
      }
      placed.addAll(loaded);
      verifyAll();
      loading = null;
      System.out.println("[Campaign] GR verified after reload 3/3");
    }

    static void report() {
      if (loading != null) throw new IllegalStateException("Incomplete GR reload");
      if (!enabled()) return;
      verifyAll();
      System.out.println("[Campaign] GR verified 3/3 orbiting wrecks");
    }
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (!TARGET.equals(name)) return null;
    try {
      var result = apply(input);
      transformed = loader;
      return result;
    } catch (RuntimeException | LinkageError problem) {
      failure = problem;
      problem.printStackTrace();
      return null;
    }
  }

  static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    int[] count = {0};
    byte[] result = cf.transformClass(model, (builder, e) -> {
      if (!(e instanceof java.lang.classfile.MethodModel m)) {
        builder.with(e);
        return;
      }
      String name = m.methodName().stringValue();
      boolean picker =
          PICK.equals(name) && m.methodType().equalsString("(Ljava/util/Set;Ljava/util/Set;" + SECTOR + ")" + SYSTEM);
      if (!picker && !(order.contains(name) && m.methodType().equalsString("(" + SECTOR + ")V"))) {
        builder.with(m);
        return;
      }
      count[0]++;
      builder.transformMethod(m, java.lang.classfile.MethodTransform.transformingCode(new CodeTransform() {
        int filtered, selected, derelict, returns;
        int wreckSlot = -1;

        @Override
        public void atStart(CodeBuilder b) {
          if (!picker) b.ldc(name).invokestatic(HERE, "begin", MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)V"));
        }

        @Override
        public void accept(CodeBuilder b, CodeElement element) {
          if (derelict == 1 && element instanceof Instruction) {
            if (wreckSlot < 0) {
              if (!(element instanceof StoreInstruction store) || store.typeKind() != TypeKind.REFERENCE)
                throw new IllegalStateException("Missing GR wreck local in " + name);
              wreckSlot = store.slot();
            } else if (element instanceof StoreInstruction store && store.slot() == wreckSlot) {
              throw new IllegalStateException("Overwritten GR wreck local in " + name);
            }
          }
          if (element instanceof InvokeInstruction call) {
            String owner = call.owner().asInternalName();
            if (owner.equals("OrbitPlacement$Tracker")) throw new IllegalStateException("Repeated GR transform");
            if (picker && owner.equals("java/util/List") && call.name().equalsString("isEmpty")) {
              filtered++;
              b.dup().invokestatic(HERE, "narrow", MethodTypeDesc.ofDescriptor("(Ljava/util/List;)V"));
            }
            if (!picker && owner.equals(TARGET) && call.name().equalsString(PICK)) {
              selected++;
              b.with(call).dup().invokestatic(HERE, "selected", MethodTypeDesc.ofDescriptor("(" + SYSTEM + ")V"));
              return;
            }
            if (!picker && owner.equals(TARGET) && call.name().equalsString("addDerelict")) derelict++;
          }
          if (!picker && element instanceof Instruction i && i.opcode() == Opcode.RETURN && ++returns == 2) {
            if (wreckSlot < 0) throw new IllegalStateException("Missing GR success tail in " + name);
            b.aload(wreckSlot).invokestatic(HERE, "complete", MethodTypeDesc.ofDescriptor("(" + TOKEN + ")V"));
          }
          b.with(element);
        }

        @Override
        public void atEnd(CodeBuilder b) {
          if (picker ? filtered != 1 : selected != 1 || derelict != 1 || returns != 2)
            throw new IllegalStateException("Unexpected GR method " + name);
        }
      }));
    });
    if (count[0] != 4) throw new IllegalStateException("Missing GR placement methods");
    return result;
  }
}
