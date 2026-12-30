import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.ShipCondition;
import com.fs.starfarer.api.util.Misc;
import data.enums.PlanetType;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Exercise both branches of placement up to the point where a wreck would be added. */
public final class WorldFoxTwoCheck extends ClassLoader {
  private static final String OWNER = "data/hullmods/gcsModPlugin";
  private static final String ADD = "addDerelictNearPlanet";
  private static final String POINT = "generateLocationNearPlanet";
  private static LocationAPI site;
  private static ShipCondition condition;
  private static Vector2f position;

  public static boolean safe(StarSystemAPI system) {
    return true;
  }

  public static SectorEntityToken capture(String id, LocationAPI system, Vector2f location, String a, String b,
      String c, String d, ShipCondition state, String e) {
    site = system;
    position = location;
    condition = state;
    return null;
  }

  private Class<?> fixture() throws Exception {
    byte[] raw;
    try (var in = getResourceAsStream(OWNER + ".class")) {
      raw = in.readAllBytes();
    }
    var cf = ClassFile.of();
    var model = cf.parse(Objects.requireNonNull(CampaignRandomCalls.apply(this, OWNER, raw)));
    var bytes = cf.build(model.thisClass().asSymbol(), builder -> {
      for (var m : model.methods()) {
        if (!Set.of(ADD, POINT, "getPlanet").contains(m.methodName().stringValue())) continue;
        builder.transformMethod(m, MethodTransform.transformingCode((b, e) -> {
          if (e instanceof InvokeInstruction i && i.name().equalsString("createDerelict"))
            b.invokestatic(ClassDesc.of("WorldFoxTwoCheck"), "capture", i.typeSymbol());
          else if (e instanceof InvokeInstruction i && i.name().equalsString("isSafeSystem"))
            b.invokestatic(ClassDesc.of("WorldFoxTwoCheck"), "safe", i.typeSymbol());
          else b.with(e);
        }));
      }
    });
    return defineClass(null, bytes, 0, bytes.length);
  }

  public static void main(String[] args) throws Exception {
    Global.setSettings(WorldCheck.stub(SettingsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getBoolean", "isDevMode" -> false;
      case "getCurrentState" -> com.fs.starfarer.api.GameState.CAMPAIGN;
      case "loadJSON" -> new org.json.JSONObject();
      case "getColor" -> java.awt.Color.WHITE;
      case "getInt" -> 1;
      case "getFloat" -> 1f;
      default -> throw new AssertionError(m);
    }));
    var add = new WorldFoxTwoCheck().fixture().getMethod(ADD, String.class, PlanetType.class, PlanetType.class,
        String.class, String.class, String.class, boolean.class);
    var systems = new ArrayList<StarSystemAPI>();
    var sector = Global.getSector();
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, a) -> {
      if (m.getName().equals("getStarSystems")) return systems;
      if (m.getName().equals("isExtMode")) return false;
      throw new AssertionError(m);
    }));
    try {
      for (long seed : List.of(19L, 123456L)) {
        CampaignRandom.start(seed);
        try {
          var choices = SimulationRandomStream.named(SimulationRandomStream.mix(seed), OWNER + "." + ADD
              + java.lang.invoke.MethodType.methodType(add.getReturnType(), add.getParameterTypes()).descriptorString()
              + "/new");
          var orbit = SimulationRandomStream.named(SimulationRandomStream.mix(seed),
              OWNER + "." + POINT + "(Lcom/fs/starfarer/api/campaign/PlanetAPI;)Lorg/lwjgl/util/vector/Vector2f;/draw");
          for (int i = 0; i < 64; i++) {
            boolean hole = i % 2 == 0;
            PlanetType type = hole ? PlanetType.Star_black_hole : PlanetType.Star_yellow;
            var planet = WorldCheck.stub(PlanetAPI.class, (p, m, a) -> switch (m.getName()) {
              case "getTypeId" -> type.getId();
              case "getRadius" -> 1024f;
              case "getLocation" -> new Vector2f(123f, -234f);
              default -> throw new AssertionError(m);
            });
            systems.clear();
            for (int n = 0; n < 17; n++) systems.add(WorldCheck.stub(StarSystemAPI.class, (p, m, a) -> {
              if (m.getName().equals("getPlanets")) return List.of(planet);
              throw new AssertionError(m);
            }));
            site = null;
            add.invoke(null, "test", PlanetType.Star_black_hole, PlanetType.Star_yellow, "a", "b", "c", false);
            var local = new Random(choices.nextLong());
            float k = hole ? 4 : 2;
            float length = 1024f * (k + (float) orbit.nextDouble() * k);
            var offset = Misc.getUnitVectorAtDegreeAngle((float) (orbit.nextDouble() * 360));
            offset.scale(length);
            if (site != systems.get(local.nextInt(systems.size()))
                || condition != DerelictShipEntityPlugin.pickDerelictCondition(local) || position.x != 123f + offset.x
                || position.y != -234f + offset.y)
              throw new AssertionError("Wrong wreck at " + i);
          }
        } finally {
          CampaignRandom.finish(null);
        }
      }
    } finally {
      Global.setSector(sector);
    }
    System.out.println("PASS: real FoxTwo system, condition and orbit for 128 wrecks");
  }
}
