import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.Random;

public final class StarAuditCheck extends ClassLoader {
  private byte[] audit(String name) throws Exception {
    byte[] source;
    try (var file = getResourceAsStream(name + ".class")) {
      source = file.readAllBytes();
    }
    var transformer = new CampaignRandomCalls();
    var out = transformer.transform(this, name, null, null, source);
    if (out == null || !ClassFile.of().verify(out).isEmpty()
        || transformer.transform(this, name, null, null, out) != null)
      throw new AssertionError(name);
    return out;
  }

  public static void main(String[] args) throws Exception {
    var loader = new StarAuditCheck();
    Global.setSettings((SettingsAPI) java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[]{SettingsAPI.class},
        (proxy, method, params) -> switch (method.getName()) {
          case "getBoolean", "isDevMode" -> false;
          case "getColor" -> java.awt.Color.WHITE;
          case "getFloat" -> 1f;
          case "getInt" -> 1;
          default -> throw new AssertionError(method);
        }));
    var theme =
        ClassFile.of().parse(loader.audit("com/fs/starfarer/api/impl/campaign/procgen/themes/BaseThemeGenerator"));
    var findGaps = theme.methods().stream().filter(m -> m.methodName().equalsString("findGaps")).findFirst()
        .orElseThrow().code().orElseThrow();
    if (findGaps.elementStream().filter(e -> e instanceof InvokeInstruction i && i.name().equalsString("traceOrbit"))
        .count() != 1)
      throw new AssertionError("Gap observer");
    if (theme.methods().stream().filter(m -> m.methodName().equalsString("getLocations"))
        .flatMap(m -> m.code().orElseThrow().elementStream())
        .filter(e -> e instanceof InvokeInstruction i && i.name().equalsString("traceLocations")).count() != 1)
      throw new AssertionError("Location observer");
    String engine = "com/fs/starfarer/campaign/CampaignEngine";
    try (var file = loader.getResourceAsStream(engine + ".class")) {
      byte[] traced = CampaignRandomCalls.audit(loader, engine, file.readAllBytes());
      var uid = ClassFile.of().parse(traced).methods().stream().filter(m -> m.methodName().equalsString("genUID"))
          .findFirst().orElseThrow();
      var calls = uid.code().orElseThrow().elementStream().filter(InvokeInstruction.class::isInstance)
          .map(e -> ((InvokeInstruction) e).name().stringValue()).toList();
      if (!calls.equals(java.util.List.of("traceEngineId", "toHexString"))) throw new AssertionError(calls);
    }
    var misc = ClassFile.of().parse(loader.audit("com/fs/starfarer/api/util/Misc"));
    int writes = 0;
    for (var m : misc.methods()) if (m.code().isPresent()) {
      for (var op : m.code().get())
        if (op instanceof InvokeInstruction i && i.name().equalsString("traceSalvageWrite")) {
          if (!m.methodName().equalsString("setSalvageSpecial")) throw new AssertionError(m);
          writes++;
        }
    }
    if (writes != 1) throw new AssertionError(writes);
    loader.audit("lostsector/ModPlugin");
    loader.audit("indevo/utils/ModPlugin");
    loader.audit("indevo/industries/artillery/utils/ArtilleryStationPlacer");
    var nomads = ClassFile.of().parse(loader.audit("roiderUnion/nomads/NomadsHelper"));
    int locations = 0;
    for (var m : nomads.methods()) if (m.code().isPresent()) for (var op : m.code().get())
      if (op instanceof InvokeInstruction i && i.name().equalsString("traceNomad")) locations++;
    if (locations != 1) throw new AssertionError(locations);
    int targets = 0;
    for (String name : new String[]{"indevo/exploration/stations/DerelictStationPlacer",
        "indevo/exploration/salvage/utils/IndEvo_SalvageSpecialAssigner"}) {
      var model = ClassFile.of().parse(loader.audit(name));
      for (var m : model.methods()) if (m.code().isPresent()) for (var op : m.code().get())
        if (op instanceof InvokeInstruction i && i.name().equalsString("traceSalvage")) targets++;
    }
    if (targets != 3) throw new AssertionError(targets);
    var code = loader.audit("lostsector/StarOperations");
    var probe = loader.defineClass(null, code, 0, code.length).getMethod("draw", Random.class);
    var manager = "com/fs/starfarer/campaign/save/CampaignGameManager";
    try (var file = loader.getResourceAsStream(manager + ".class")) {
      var out = new CampaignGenerators().transform(loader, manager, null, null, file.readAllBytes());
      var cf = ClassFile.of();
      if (out == null) throw new AssertionError(manager);
      // The RC10 input contains unused, invalid obfuscator references. Verify
      // the result of the same PP and world-stream passes as CampaignBootCheck.
      var patched =
          com.starsector.prepatcher.agent.CampaignPipelineCheck.verify(manager, out, java.nio.file.Path.of(args[0]));
      var routed = CampaignRandomCalls.apply(loader, manager, patched);
      var errors = cf.verify(routed);
      if (!errors.isEmpty()) throw new AssertionError(errors.getFirst());
      int hooks = 0;
      for (var m : cf.parse(routed).methods()) if (m.code().isPresent()) {
        for (var op : m.code().get())
          if (op instanceof InvokeInstruction i && i.name().equalsString("beginUidTrace")) hooks++;
      }
      if (hooks != 9) throw new AssertionError(hooks);
    }
    var sequence = CampaignGenerators.class.getDeclaredField("sequence");
    sequence.setAccessible(true);
    var original = System.out;
    var captured = new ByteArrayOutputStream();
    CampaignRandom.start(123456L);
    try {
      var ids = new java.util.HashSet<java.util.UUID>();
      for (int i = 0; i < 1000; i++) {
        if (CampaignRandom.generatedIds() != i || !ids.add(CampaignRandom.gameId()))
          throw new AssertionError("UID trace");
      }
      if (CampaignRandom.generatedIds() != 1000) throw new AssertionError("UID count");
      var star = StarSystemGenerator.random;
      var expected = new Random();
      var wreck = java.lang.reflect.Proxy.newProxyInstance(loader,
          new Class<?>[]{com.fs.starfarer.api.campaign.SectorEntityToken.class},
          (p, method, params) -> switch (method.getName()) {
            case "getCustomEntityType" -> "wreck";
            case "getId" -> "test";
            default -> throw new AssertionError(method);
          });
      System.setOut(new PrintStream(captured));
      CampaignGenerators.traceOrbits();
      String site = "com/fs/starfarer/campaign/CircularOrbit";
      String entities = ".<init>(Lcom/fs/starfarer/api/campaign/SectorEntityToken;"
          + "Lcom/fs/starfarer/api/campaign/SectorEntityToken;";
      CampaignRandom.draw(site + entities + "F)V/draw");
      for (int i = 0; i < 6; i++) CampaignRandom.draw(site + "WithSpin" + entities + "FFFF)V/draw");
      long draws = CampaignRandom.draws();
      CampaignGenerators.traceOrbits();
      CampaignGenerators.traceOrbits();
      if (!captured.toString().strip().equals("[OrbitCalls] n=1 circular=1 spin=2") || CampaignRandom.draws() != draws)
        throw new AssertionError("Orbit counts");
      CampaignGenerators.traceSkills();
      String skills = "com/fs/starfarer/api/impl/campaign/OfficerLevelupPluginImpl."
          + "pickLevelupSkillsV3(Lcom/fs/starfarer/api/characters/PersonAPI;Ljava/util/Random;)Ljava/util/List;/new";
      CampaignRandom.nextSeed(skills);
      CampaignRandom.nextSeed(skills);
      CampaignGenerators.traceSkills();
      CampaignGenerators.traceSkills();
      if (captured.toString().lines().filter(s -> s.startsWith("[SkillCalls]")).count() != 1
          || !captured.toString().contains("[SkillCalls] n=1 defaults=2") || CampaignRandom.draws() != draws + 4)
        throw new AssertionError("Officer defaults");
      draws += 4;
      for (int id = 0; id <= 0x3000; id++) CampaignGenerators.traceEngineId(id);
      if (captured.toString().lines().filter(s -> s.startsWith("[EngineId]")).count() != 476
          || !captured.toString().contains(" id=57f ") || captured.toString().contains(" id=1eac ")
          || captured.toString().contains(" id=2000 "))
        throw new AssertionError("Campaign ID trace bounds");
      var system = java.lang.reflect.Proxy.newProxyInstance(loader,
          new Class<?>[]{com.fs.starfarer.api.campaign.StarSystemAPI.class}, (p, m, a) -> {
            if (!m.getName().equals("getBaseName")) throw new AssertionError(m);
            return "Basan";
          });
      var item = new com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator.OrbitItem();
      item.item = (com.fs.starfarer.api.campaign.SectorEntityToken) wreck;
      item.orbitRadius = 250;
      item.orbitalWidth = 100;
      var gap = new com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator.OrbitGap();
      gap.start = 300;
      gap.end = 700;
      var picker = new com.fs.starfarer.api.util.WeightedRandomPicker<Object>(new java.util.Random(1) {
        public float nextFloat() {
          throw new AssertionError("Observer picked a location");
        }
      });
      var loc = new com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator.EntityLocation();
      loc.type = com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator.LocationType.STAR_ORBIT;
      loc.orbit = (com.fs.starfarer.api.campaign.OrbitAPI) java.lang.reflect.Proxy.newProxyInstance(loader,
          new Class<?>[]{com.fs.starfarer.api.campaign.OrbitAPI.class}, (p, m, a) -> {
            if (!m.getName().equals("getFocus")) throw new AssertionError(m);
            return wreck;
          });
      picker.add(loc, 3f);
      for (int previous : java.util.List.of(0, 906, 906)) {
        sequence.setInt(null, previous);
        CampaignGenerators.traceOrbit(java.util.List.of(gap), wreck, system, java.util.List.of(item), 100, 700, 200);
        CampaignGenerators.traceOrbit(java.util.List.of(gap), wreck, system, java.util.List.of(item), 50, 700, 50);
        CampaignGenerators.traceLocations(picker, system, 50);
        CampaignGenerators.traceLocations(picker, system, 173.5f);
      }
      sequence.setInt(null, 0);
      if (captured.toString().lines().filter(s -> s.startsWith("[LocationChoices]")).count() != 4
          || !captured.toString().contains(
              "[LocationChoices] n=907 index=1 spin=2 width=50.0 size=1 options=STAR_ORBIT@test/3.0, system=Basan")
          || !captured.toString().contains(
              "[LocationChoices] n=907 index=4 spin=2 width=173.5 size=1 options=STAR_ORBIT@test/3.0, system=Basan")
          || picker.getItems().size() != 1 || picker.getItems().getFirst() != loc || picker.getWeight(0) != 3f
          || CampaignRandom.draws() != draws)
        throw new AssertionError("Location sampling");
      if (captured.toString().lines().filter(s -> s.startsWith("[OrbitGap]")).count() != 2
          || !captured.toString().contains("[OrbitGap] n=907 "))
        throw new AssertionError("Orbit sampling");
      if (!captured.toString().contains("gaps=[300.0..700.0]") || !captured.toString().contains("test@250.0/100.0")
          || gap.start != 300 || item.orbitalWidth != 100)
        throw new AssertionError("Observed orbit");
      captured.reset();
      var candidate = java.lang.reflect.Proxy.newProxyInstance(loader,
          new Class<?>[]{com.fs.starfarer.api.campaign.StarSystemAPI.class}, (p, method, params) -> {
            if (!method.getName().equals("getBaseName")) throw new AssertionError(method);
            return "Kreja";
          });
      var direct = SimulationRandomStream.named(123, "test");
      var control = SimulationRandomStream.named(123, "test");
      direct.nextFloat();
      control.nextFloat();
      CampaignGenerators.traceNomad(star, candidate);
      CampaignGenerators.traceNomad(direct, candidate);
      if (direct.nextLong() != control.nextLong()) throw new AssertionError("Nomad trace");
      for (int index : new int[]{657, 658, 667, 668, 1059, 1060, 1061}) {
        sequence.setInt(null, index);
        CampaignGenerators.traceSalvage(null);
        CampaignGenerators.traceSalvageWrite(wreck, "recovery");
        probe.invoke(null, new Random());
        if ((long) probe.invoke(null, star) != lostsector.StarOperations.draw(expected)
            || star.nextLong() != expected.nextLong())
          throw new AssertionError("Changed star RNG");
      }
    } finally {
      System.setOut(original);
      CampaignRandom.finish(null);
    }
    CampaignRandom.start(53L);
    try {
      var control = SimulationRandomStream.named(SimulationRandomStream.mix(53L), "Misc.genUID");
      System.setOut(new PrintStream(captured));
      for (int n : new int[]{906, 907, 908, 925}) {
        sequence.setInt(null, n - 1);
        CampaignGenerators.beginUidTrace();
        for (int j = 0; j < (n == 907 ? 132 : 1); j++)
          if (!control.entityId().equals(CampaignRandom.gameId())) throw new AssertionError("UID changed");
        CampaignRandom.beginUidGap();
        if (!control.entityId().equals(CampaignRandom.gameId())) throw new AssertionError("UID after callback");
      }
      sequence.setInt(null, 925);
      for (int j = 0; j < 4200; j++)
        if (!control.entityId().equals(CampaignRandom.gameId())) throw new AssertionError("UID gap");
      CampaignGenerators.beginUidTrace();
      CampaignRandom.beginUidGap();
      CampaignGenerators.beginUidTrace();
      sequence.setInt(null, 924);
      CampaignRandom.enterReload();
      CampaignGenerators.beginUidTrace();
      CampaignRandom.gameId();
      CampaignRandom.enterSimulation();
      CampaignGenerators.beginUidTrace();
      CampaignRandom.gameId();
    } finally {
      System.setOut(original);
      CampaignRandom.finish(null);
    }
    var traces = captured.toString().lines().filter(s -> s.startsWith("[UIDCall]")).toList();
    if (!captured.toString().contains("[UIDSites] n=907 ids=132 sampled=132")
        || !captured.toString().contains("[UIDSite] n=907 count=132 stack=")
        || captured.toString().lines().filter(s -> s.startsWith("[UIDSite]")).count() != 1)
      throw new AssertionError("Grouped UID trace");
    if (traces.size() != 130 || !traces.getFirst().contains("n=907 index=1 total=3 ")
        || !traces.getFirst().contains("stack=[StarAuditCheck.main@")
        || !traces.get(128).equals("[UIDCall] n=907 truncated=true")
        || !traces.getLast().contains("n=925 index=1 total=138 "))
      throw new AssertionError(traces.size());
    var starts = captured.toString().lines().filter(s -> s.startsWith("[UIDStart]")).toList();
    if (!starts.equals(java.util.List.of("[UIDStart] n=907 total=2", "[UIDStart] n=925 total=137")))
      throw new AssertionError(starts);
    var gaps = captured.toString().lines().filter(s -> s.startsWith("[UIDGap]")).toList();
    if (gaps.size() != 4 || !gaps.getFirst().equals("[UIDGap] n=907 start=1 total=2 ids=1 sampled=1")
        || !gaps.getLast().equals("[UIDGap] n=926 start=138 total=4339 ids=4201 sampled=4096")
        || captured.toString().lines().filter(s -> s.startsWith("[UIDGapSite]")).count() != 5)
      throw new AssertionError(gaps);
    System.out.println(
        "PASS: bounded UID callback and inter-stage allocation trace, original IDs, no reload or simulation trace");
    var lines = captured.toString().lines().filter(s -> s.startsWith("[StarCall]")).toList();
    if (!captured.toString().lines().filter(s -> s.startsWith("[NomadCall]")).toList()
        .equals(java.util.List.of("[NomadCall] n=1 index=0 directCalls=1 system=Kreja")))
      throw new AssertionError("Nomads");
    if (captured.toString().lines()
        .filter(s -> s.startsWith("[SalvageWrite]") && s.contains("id=test type=java.lang.String ")).count() != 5)
      throw new AssertionError("Wreck trace");
    if (captured.toString().lines().filter(s -> s.startsWith("[SalvageCall] n=1061 ")).count() != 1
        || lines.stream().filter(s -> s.contains(" n=1061 ")).count() != 5 || lines.size() != 15
        || lines.stream().filter(s -> s.contains(" n=659 ")).count() != 5
        || lines.stream().filter(s -> s.contains(" n=668 ")).count() != 5)
      throw new AssertionError(lines);
    System.out.println("PASS: star RNG audit window, aliases, arguments and receiver identity");
  }
}
