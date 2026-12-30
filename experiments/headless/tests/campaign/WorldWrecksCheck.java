import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.*;

/** Run the real placement code up to the first game mutation after choosing candidates. */
public final class WorldWrecksCheck extends ClassLoader {
  private static final String ORK = "com/fs/starfarer/api/impl/campaign/bt_DerelictSpawner";
  private static final String MADOKA = "Jaydee8652/JaydeePiracy/campaign/world/jdp_MiscEventGenerator";
  private static class Observed extends RuntimeException {}
  private static List<?> selected;
  public static void capture(List<?> result) {
    selected = List.copyOf(result);
    throw new Observed();
  }

  private Class<?> route(String name, String method, int slot) throws Exception {
    byte[] source;
    try (var file = getResourceAsStream(name + ".class")) {
      source = file.readAllBytes();
    }
    var cf = ClassFile.of();
    if (name.equals(ORK)) {
      // Moving even the same RNG through a local makes it an alias we cannot own.
      var alias = cf.transformClass(cf.parse(source), ClassTransform
          .transformingMethods(m -> m.methodName().equalsString(method), MethodTransform.transformingCode((b, e) -> {
            b.with(e);
            if (e instanceof InvokeInstruction i && i.name().equalsString("getRandom")) {
              int temp = b.allocateLocal(TypeKind.REFERENCE);
              b.astore(temp).aload(temp);
            }
          })));
      if (!cf.verify(alias).isEmpty() || CampaignRandomCalls.apply(this, name, alias) != null)
        throw new AssertionError("Unexpected alias interception");
    }
    var out = CampaignRandomCalls.apply(this, name, source);
    if (out == null || !cf.verify(out).isEmpty() || CampaignRandomCalls.apply(this, name, out) != null)
      throw new AssertionError(name);
    var calls = new ArrayList<String>();
    for (var m : cf.parse(out).methods()) if (m.code().isPresent()) for (var op : m.code().get())
      if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom"))
        calls.add(m.methodName().stringValue() + "/" + i.name().stringValue());
    if (!calls.equals(List.of(method + (name.equals(ORK) ? "/direct" : "/shuffle")))) throw new AssertionError(calls);
    byte[] inspected = cf.transformClass(cf.parse(out), ClassTransform
        .transformingMethods(m -> m.methodName().equalsString(method), MethodTransform.transformingCode((b, e) -> {
          b.with(e);
          if (e instanceof InvokeInstruction i && i.name().equalsString("shuffle"))
            b.aload(slot).invokestatic(ClassDesc.of("WorldWrecksCheck"), "capture",
                MethodTypeDesc.ofDescriptor("(Ljava/util/List;)V"));
        })));
    return defineClass(null, inspected, 0, inspected.length);
  }

  private static void observed(java.lang.reflect.Method method, Object target, List<?> control) throws Exception {
    selected = null;
    try {
      method.invoke(target);
      throw new AssertionError("Missing shuffle");
    } catch (java.lang.reflect.InvocationTargetException e) {
      if (!(e.getCause() instanceof Observed)) throw e;
    }
    if (control.size() != selected.size()) throw new AssertionError("Different candidate count");
    for (int i = 0; i < control.size(); i++)
      if (selected.get(i) != control.get(i)) throw new AssertionError("Different order " + i);
  }

  private void run() throws Exception {
    var planets = new ArrayList<PlanetAPI>();
    var systems = new ArrayList<StarSystemAPI>();
    for (int i = 0; i < 250; i++) {
      var planet = WorldCheck.stub(PlanetAPI.class, (p, m, a) -> {
        if (m.getName().equals("hasCondition")) return true;
        throw new AssertionError(m);
      });
      planets.add(planet);
      systems.add(WorldCheck.stub(StarSystemAPI.class, (p, m, a) -> switch (m.getName()) {
        case "isProcgen" -> true;
        case "getPlanets" -> List.of(planet);
        default -> throw new AssertionError(m);
      }));
    }
    var memory = WorldCheck.stub(MemoryAPI.class, (p, m, a) -> {
      if (m.getName().equals("contains")) return false;
      throw new AssertionError(m);
    });
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getStarSystems" -> systems;
      case "getMemoryWithoutUpdate" -> memory;
      default -> throw new AssertionError(m);
    }));
    String lazy = "org/lazywizard/lazylib/MathUtils";
    Random ambientSource;
    try (var file = getResourceAsStream(lazy + ".class")) {
      var bytes = CampaignRandomCalls.apply(this, lazy, file.readAllBytes());
      var library = defineClass(null, bytes, 0, bytes.length);
      ambientSource = (Random) library.getMethod("getRandom").invoke(null);
    }
    var ork = route(ORK, "spawnDerelicts", 0).getMethod("spawnDerelicts");
    var jaydee = route(MADOKA, "addMadokaBuffalo", 2);
    var plugin = jaydee.getConstructor().newInstance();
    var madoka = jaydee.getMethod("addMadokaBuffalo");
    for (long seed : List.of(19L, 123456L)) {
      var sectorSeed = SimulationRandomStream.mix(seed);
      var ambient = new Random(710);
      ambientSource.setSeed(710);
      for (int phase = 0; phase <= 2; phase++) {
        if (phase == 1) CampaignRandom.start(seed);
        try {
          var choices = new ArrayList<PlanetAPI>();
          Random range = phase != 1 ? ambient : SimulationRandomStream.named(sectorSeed,
              lazy + ".getRandomNumberInRange(FF)F/direct@" + ORK.replace('/', '.') + ".spawnDerelicts");
          for (var p : planets) if (range.nextFloat() * 100f > 90) choices.add(p);
          if (choices.size() < 9) throw new AssertionError("Too few planets");
          Collections.shuffle(choices,
              phase == 1 ? SimulationRandomStream.named(sectorSeed, ORK + ".spawnDerelicts()V/direct") : ambient);
          observed(ork, null, choices);
          if (ambientSource.nextLong() != ambient.nextLong()) throw new AssertionError("LazyLib state");
          if (phase == 1) {
            var order = new ArrayList<>(systems);
            Collections.shuffle(order,
                SimulationRandomStream.named(sectorSeed, MADOKA + ".addMadokaBuffalo()V/shuffle"));
            observed(madoka, plugin, order);
          }
        } finally {
          if (phase == 1) CampaignRandom.finish(null);
        }
      }
    }
  }

  public static void main(String[] args) throws Exception {
    Global.setSettings(WorldCheck.stub(SettingsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getBoolean", "isDevMode" -> false;
      case "getColor" -> java.awt.Color.WHITE;
      case "getInt" -> 1;
      case "getFloat" -> 1f;
      default -> throw new AssertionError(m);
    }));
    var sector = Global.getSector();
    try {
      new WorldWrecksCheck().run();
    } finally {
      Global.setSector(sector);
    }
    System.out.println("PASS: real Bultach and Jaydee candidate selection, active and vanilla LazyLib state");
  }
}
