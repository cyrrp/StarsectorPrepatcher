import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.util.Misc;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.MethodTypeDesc;
import java.util.*;

public final class WorldFogCheck extends ClassLoader {
  private static final String FOG = "indevo/exploration/fog/FogWeatherManager";
  private static final String PETS = "indevo/industries/petshop/PetLongevity";
  private static final String SHIM = "indevo/industries/artillery/saveshim/ArtilleryTypeSaveShim";

  private byte[] bytes(String name) throws Exception {
    try (var file = getResourceAsStream(name + ".class")) {
      return file.readAllBytes();
    }
  }

  private Class<?> route(String name) throws Exception {
    var cf = ClassFile.of();
    var out = CampaignRandomCalls.apply(this, name, bytes(name));
    if (!cf.verify(out).isEmpty() || CampaignRandomCalls.apply(this, name, out) != null) throw new AssertionError(name);
    var calls = new ArrayList<String>();
    for (var m : cf.parse(out).methods()) if (m.code().isPresent()) for (var op : m.code().get())
      if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom"))
        calls.add(m.methodName().stringValue() + "/" + i.name().stringValue());
    if (!calls.equals(name.equals(FOG) ? List.of("<init>/active", "<init>/nextSeed") : List.of("entities/direct")))
      throw new AssertionError(calls);
    return defineClass(null, out, 0, out.length);
  }

  static void check() throws Exception {
    var loader = new WorldFogCheck();
    var cf = ClassFile.of();
    var explicit = cf.transformClass(cf.parse(loader.bytes(FOG)),
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("<init>"), (b, op) -> {
          if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("java/util/Random"))
            b.ldc(33L).invokespecial(i.owner().asSymbol(), "<init>", MethodTypeDesc.ofDescriptor("(J)V"));
          else b.with(op);
        }));
    if (!cf.verify(explicit).isEmpty() || CampaignRandomCalls.apply(loader, FOG, explicit) != null
        || CampaignRandomCalls.apply(loader, SHIM, loader.bytes(SHIM)) != null)
      throw new AssertionError("explicit weather seed or legacy save migration");
    var type = loader.route(FOG);
    var field = type.getDeclaredField("random");
    field.setAccessible(true);
    var register = type.getMethod("register");
    var pets = loader.route(PETS).getDeclaredMethod("entities", String.class);
    pets.setAccessible(true);
    var listeners = new ArrayList<Object>();
    var manager = WorldCheck.stub(ListenerManagerAPI.class, (p, m, args) -> switch (m.getName()) {
      case "hasListenerOfClass" -> !listeners.isEmpty();
      case "addListener" -> {
        if (!Boolean.TRUE.equals(args[1])) throw new AssertionError("persistent listener");
        listeners.add(args[0]);
        yield null;
      }
      default -> throw new AssertionError(m);
    });
    var entities = new ArrayList<SectorEntityToken>();
    for (int j = 0; j < 20; j++) {
      var kind = j % 3 == 0 ? "other" : "station";
      entities.add(WorldCheck.stub(SectorEntityToken.class, (p, m, args) -> kind));
    }
    var old = Global.getSector();
    var source = Misc.random;
    Misc.random = new Random(14L);
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getListenerManager" -> manager;
      case "getPersistentData" -> Map.of("IndEvo_fogSeeded", true);
      case "getEntitiesWithTag" -> entities;
      default -> throw new AssertionError(m);
    }));
    CampaignRandom.start(81L);
    try {
      var expected = new ArrayList<>(entities.stream().filter(e -> e.getCustomEntityType().equals("station")).toList());
      Collections.shuffle(expected, SimulationRandomStream.named(SimulationRandomStream.mix(81L),
          PETS + ".entities(Ljava/lang/String;)Ljava/util/List;/direct"));
      var actual = (List<?>) pets.invoke(null, "station");
      if (actual.size() != expected.size() || Misc.random.nextLong() != new Random(14L).nextLong())
        throw new AssertionError();
      for (int j = 0; j < expected.size(); j++) if (expected.get(j) != actual.get(j)) throw new AssertionError(j);
      for (long seed : List.of(81L, 81L ^ 0x72656c6f6164L)) {
        if (seed != 81L) CampaignRandom.enterReload();
        listeners.clear();
        register.invoke(null);
        register.invoke(null);
        if (listeners.size() != 1) throw new AssertionError();
        var rng = (Random) field.get(listeners.getFirst());
        var control = new Random(
            SimulationRandomStream.named(SimulationRandomStream.mix(seed), FOG + ".<init>()V/new").nextLong());
        if (rng.getClass() != Random.class) throw new AssertionError();
        for (int j = 0; j < 100; j++) if (rng.nextLong() != control.nextLong()) throw new AssertionError(j);
      }
    } finally {
      CampaignRandom.finish(null);
      Global.setSector(old);
      Misc.random = source;
    }
    System.out.println("PASS: transient IndEvo fog listener on creation and reload, explicit seed and salvage order");
  }
}
