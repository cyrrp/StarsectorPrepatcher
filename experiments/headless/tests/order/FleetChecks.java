import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.mission.FleetSide;
import com.fs.starfarer.api.mission.MissionDefinitionAPI;
import java.util.List;
import java.util.Map;

public final class FleetChecks {
  public static void premain(String args, java.lang.instrument.Instrumentation inst) {
    inst.addTransformer(new java.lang.instrument.ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> type, java.security.ProtectionDomain domain,
          byte[] input) {
        if (name == null || !name.startsWith("com/fs/")) return null;
        // jvm.sh starts Backend first. PP repairs the resulting class before Boot adds RNG.
        if ("registration".equals(args)) input = RegistrationCheck.Fixture.prepare(name, input);
        if (name.equals(OrderedMaps.MISSION)) input = OrderedMaps.fleets(input);
        else if (name.equals(OrderedMaps.CONTACTS)) input = OrderedMaps.contacts(input);
        else if (name.equals(OrderedLandings.BAY)) input = OrderedLandings.apply(input);
        else if (name.equals(OrderedThreats.EVALUATOR)) input = OrderedThreats.apply(input);
        else if (name.equals(OrderedThreats.SHIELD)) {
          input = OrderedThreats.trace(input);
          ThreatCheck.shieldHook = true;
        }
        var repaired = com.starsector.prepatcher.agent.RepairFixture.apply(name, input);
        return name.equals(OrderedThreats.EVALUATOR) ? ThreatCheck.fixture(repaired) : repaired;
      }
    });
    SimulationRandom.register(inst);
    LandingCheck.capture(inst);
  }

  static MissionDefinitionAPI mission() throws Exception {
    return (MissionDefinitionAPI) Class.forName("com.fs.starfarer.title.C.for").getConstructor().newInstance();
  }

  static Map<?, ?> fleets(MissionDefinitionAPI mission) throws Exception {
    var field = mission.getClass().getDeclaredField("return");
    field.setAccessible(true);
    return (Map<?, ?>) field.get(mission);
  }

  static void checkRegistry() throws Exception {
    try (var in = FleetChecks.class.getResourceAsStream("/" + OrderedMaps.MISSION + ".class")) {
      byte[] updated = OrderedMaps.fleets(in.readAllBytes());
      try {
        OrderedMaps.fleets(updated);
        throw new AssertionError("Accepted a different fleet registry");
      } catch (IllegalStateException expected) {
        if (!expected.getMessage().contains("Unexpected RC10 map")) throw expected;
      }
    }
  }

  static void signs() throws Exception {
    var method = Class.forName("com.fs.starfarer.prototype.Utils").getMethod("Ò00000");
    float[] expected = new float[64];
    SimulationRandom.start(42);
    for (int i = 0; i < expected.length; i++)
      expected[i] = (float) SimulationRandom.draw(SimulationRandom.Domain.SIGN.ordinal()) > 0.5f ? 1f : -1f;
    long fingerprint = SimulationRandom.fingerprint();
    SimulationRandom.report();
    SimulationRandom.start(42);
    for (float sign : expected)
      if ((float) method.invoke(null) != sign) throw new AssertionError("Wrong missile course sign");
    if (SimulationRandom.fingerprint() != fingerprint) throw new AssertionError("Unexpected random draws");
    SimulationRandom.report();
  }

  // Minimal values read by RC10's unloaded mission, terrain and officer constructors.
  static void settings() throws Exception {
    var graphics = Class.forName("com.fs.starfarer.settings.StarfarerSettings").getDeclaredField("öÓ0000");
    graphics.setAccessible(true);
    graphics.set(null, new org.json.JSONObject("{terrain:{nebula:placeholder,nebula_map:placeholder}}"));
    var settings = Class.forName("com.fs.starfarer.settings.StarfarerSettings").getDeclaredField("öØ0000");
    settings.setAccessible(true);
    settings.set(null,
        new org.json.JSONObject("{baseMaxAdmins:1,baseMaxOutposts:1,startingCommandPoints:1,baseNumOfficers:1}"));
    com.fs.starfarer.api.Global.setSettings(
        (com.fs.starfarer.api.SettingsAPI) java.lang.reflect.Proxy.newProxyInstance(FleetChecks.class.getClassLoader(),
            new Class<?>[]{com.fs.starfarer.api.SettingsAPI.class}, (proxy, method, values) -> {
              if (method.getName().equals("getFloat")) return 1f;
              if (method.getName().equals("getBoolean") || method.getName().equals("isInGame")) return false;
              if (method.getName().equals("getInt")) return 1;
              if (method.getName().equals("getColor")) return java.awt.Color.WHITE;
              throw new AssertionError(method);
            }));
  }

  public static void main(String[] args) throws Exception {
    SimulationRandom.resources(List.of());
    settings();
    signs();
    ThreatCheck.run();
    ContactCheck.run();
    LandingCheck.run();
    checkRegistry();
    for (FleetSide first : List.of(FleetSide.PLAYER, FleetSide.ENEMY)) {
      var mission = mission();
      var other = mission();
      if (fleets(mission).getClass() != java.util.LinkedHashMap.class || !fleets(mission).isEmpty())
        throw new AssertionError("Expected an empty ordered registry");
      FleetSide second = first == FleetSide.PLAYER ? FleetSide.ENEMY : FleetSide.PLAYER;
      for (var side : List.of(first, second, first)) mission.initFleet(side, "test", FleetGoal.ATTACK, true);
      var map = fleets(mission);
      if (!List.copyOf(map.values()).equals(List.of(map.get(first), map.get(second))))
        throw new AssertionError("Fleet insertion order lost");
      if (!fleets(other).isEmpty()) throw new AssertionError("State leaked across missions");
      other.initFleet(second, "other", FleetGoal.ATTACK, true);
      if (fleets(other).size() != 1 || !fleets(other).containsKey(second) || fleets(mission).size() != 2)
        throw new AssertionError("Lost an existing registration");
    }
    System.out.println("PASS mission fleet order, threat ties and simultaneous collision impulses");
  }
}
