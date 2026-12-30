import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.lwjgl.util.vector.Vector2f;

public final class WorldFreeholdCheck {
  private static final String TYPE = "TM_EF.modname.FreeholdBaseSpawner";

  static void check() throws Exception {
    var cf = ClassFile.of();
    String path = TYPE.replace('.', '/');
    try (var file = WorldFreeholdCheck.class.getResourceAsStream("/" + path + ".class")) {
      var seeded = cf.transformClass(cf.parse(file.readAllBytes()),
          ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("<clinit>"), (b, e) -> {
            if (e instanceof InvokeInstruction i && i.name().equalsString("<init>")
                && i.owner().asInternalName().equals("java/util/Random"))
              b.lconst_1().invokespecial(i.owner().asSymbol(), "<init>", MethodTypeDesc.ofDescriptor("(J)V"));
            else b.with(e);
          }));
      if (!cf.verify(seeded).isEmpty() || CampaignRandomCalls.apply(new WorldCheck(), path, seeded) != null)
        throw new AssertionError("Explicit Freehold seed");
    }
    var sector = Global.getSector();
    var factory = Global.getFactory();
    try {
      run(false);
      run(true);
    } finally {
      Global.setSector(sector);
      Global.setFactory(factory);
    }
    System.out.println("PASS: Freehold placement, base identity, orbits, respawn timer and explicit seed");
  }

  private static void run(boolean active) throws Exception {
    var type = new WorldCheck().route(TYPE);
    var script = (EveryFrameScript) type.getConstructor().newInstance();
    var source = type.getDeclaredField("random");
    source.setAccessible(true);
    var original = (Random) source.get(null);
    original.setSeed(79);
    var names = type.getDeclaredField("BASE_NAMES");
    names.setAccessible(true);
    var pool = (List<?>) names.get(null);
    var timer = type.getDeclaredField("respawnTimer");
    timer.setAccessible(true);
    var clock = WorldCheck.stub(CampaignClockAPI.class, (p, m, a) -> a[0]);
    var economy = WorldCheck.stub(EconomyAPI.class, (p, m, a) -> null);
    var market = WorldCheck.stub(MarketAPI.class, (p, m, a) -> null);
    Global.setFactory(WorldCheck.stub(FactoryAPI.class, (p, m, a) -> market));
    var anchor = WorldCheck.stub(SectorEntityToken.class, (p, m, a) -> null);
    var events = new ArrayList<Object>();
    var systems = new ArrayList<StarSystemAPI>();
    for (String id : List.of("test_A", "test_B", "test_C")) {
      systems.add(WorldCheck.stub(StarSystemAPI.class, (p, m, a) -> switch (m.getName()) {
        case "getId", "getName" -> id;
        case "getLocation" -> new Vector2f();
        case "hasTag" -> false;
        case "getEntitiesWithTag" -> List.of(anchor);
        case "addCustomEntity" -> {
          events.addAll(List.of(id, a[1], a[2], a[3]));
          yield WorldCheck.stub(CustomCampaignEntityAPI.class, (q, method, args) -> switch (method.getName()) {
            case "getStarSystem" -> p;
            case "getId" -> a[0];
            case "setCircularOrbit" -> events.addAll(List.of(args[1], args[2], args[3]));
            default -> null;
          });
        }
        case "removeEntity" -> events.add("removed");
        default -> throw new AssertionError(m);
      }));
    }
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getClock" -> clock;
      case "getStarSystem" -> systems.getFirst();
      case "getStarSystems" -> systems;
      case "getCurrentLocation" -> null;
      case "getEconomy" -> economy;
      default -> throw new AssertionError(m);
    }));
    if (active) {
      CampaignRandom.start(42);
      CampaignRandom.enterSimulation();
    }
    try {
      Random expected = active
          ? SimulationRandomStream.named(SimulationRandomStream.mix(~42L), TYPE.replace('.', '/') + ".random/direct")
          : new Random(79);
      var system = systems.get(expected.nextInt(3));
      var name = pool.get(expected.nextInt(pool.size()));
      var kind = List.of("asteroid_base", "asteroid_base_small", "FH_starbase").get(expected.nextInt(3));
      float radius = 2000f + expected.nextFloat() * 3000f;
      float angle = expected.nextFloat() * 360f;
      float period = 120f + expected.nextFloat() * 180f;
      script.advance(0);
      script.advance(16);
      script.advance(1);
      if (!events.equals(List.of(system.getId(), name, kind, "FH", angle, radius, period, "removed"))
          || timer.getFloat(script) != 5 + expected.nextInt(31)
          || original.nextLong() != (active ? new Random(79) : expected).nextLong())
        throw new AssertionError(events);
    } finally {
      if (active) CampaignRandom.finish(null);
    }
  }
}
