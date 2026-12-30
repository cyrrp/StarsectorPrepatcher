import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.util.container.repo.ObjectRepository;
import java.io.*;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.*;

public final class WorldMeteorCheck extends ClassLoader {
  private static final String MANAGER = "indevo/exploration/meteor/MeteorSwarmManager";
  private static final String SITE = MANAGER + ".getRandom()Ljava/util/Random;/new";
  private static final String KEY = "$IndEvo_MeteorRandom";

  private Class<?> route() throws Exception {
    byte[] source;
    try (var file = getResourceAsStream(MANAGER + ".class")) {
      source = file.readAllBytes();
    }
    var cf = ClassFile.of();
    var out = CampaignRandomCalls.apply(this, MANAGER, source);
    if (out == null || !cf.verify(out).isEmpty() || CampaignRandomCalls.apply(this, MANAGER, out) != null)
      throw new AssertionError(MANAGER);
    var calls = new ArrayList<String>();
    for (var m : cf.parse(out).methods()) if (m.code().isPresent()) for (var op : m.code().get())
      if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom"))
        calls.add(m.methodName().stringValue() + "/" + i.name().stringValue());
    if (!calls.equals(List.of("getRandom/active", "getRandom/nextSeed"))) throw new AssertionError(calls);
    return defineClass(null, out, 0, out.length);
  }

  private static Random restore(Random source) throws Exception {
    var data = new ByteArrayOutputStream();
    try (var out = new ObjectOutputStream(data)) {
      out.writeObject(source);
    }
    try (var in = new ObjectInputStream(new ByteArrayInputStream(data.toByteArray()))) {
      return (Random) in.readObject();
    }
  }

  private void run() throws Exception {
    var persistent = new HashMap<String, Object>();
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, a) -> {
      if (m.getName().equals("getPersistentData")) return persistent;
      throw new AssertionError(m);
    }));
    var manager = route();
    var plugin = manager.getConstructor().newInstance();
    var random = manager.getMethod("getRandom");
    var pick = manager.getMethod("pickRogueType", Random.class);
    Object existing = random.invoke(plugin);
    if (existing.getClass() != Random.class || existing != persistent.get(KEY)) throw new AssertionError("Inactive");
    for (long seed : List.of(19L, 123456L)) {
      var stream = SimulationRandomStream.named(SimulationRandomStream.mix(seed), SITE);
      CampaignRandom.start(seed);
      try {
        if (random.invoke(plugin) != existing || CampaignRandom.draws() != 0) throw new AssertionError("Existing");
        persistent.clear();
        var created = (Random) random.invoke(plugin);
        if (created.getClass() != Random.class || created != persistent.get(KEY) || created != random.invoke(plugin))
          throw new AssertionError("Stored generator");
        var reference = new Random(stream.nextLong());
        for (int i = 0; i < 128; i++) {
          if (pick.invoke(null, created) != pick.invoke(null, reference)) throw new AssertionError("Meteor type");
          if (created.nextLong() != reference.nextLong()) throw new AssertionError("Draw count");
        }
        if (CampaignRandom.draws(SITE) != 2) throw new AssertionError("Seed count");
        CampaignRandom.enterReload();
        var copy = restore(created);
        persistent.put(KEY, copy);
        if (random.invoke(plugin) != copy || copy.nextLong() != reference.nextLong() || CampaignRandom.draws() != 0)
          throw new AssertionError("Restored generator");
        CampaignRandom.enterSimulation();
        existing = copy;
        if (random.invoke(plugin) != existing || CampaignRandom.draws() != 0) throw new AssertionError("Simulation");
      } finally {
        CampaignRandom.finish(null);
      }
    }
  }

  private static final class Repository extends ObjectRepository {
    @Override
    public List getList(Class type) {
      throw new AssertionError("Lazy getList");
    }
    void check(Class<?> entity) {
      if (!lists.isEmpty() || CampaignGenerators.CustomCounts.count(this) != 0 || !lists.isEmpty())
        throw new AssertionError("Installed empty list");
      var entries = List.of(new Object(), new Object());
      lists = Map.of(entity, entries, String.class, List.of("other"));
      if (CampaignGenerators.CustomCounts.count(this) != 2 || lists.get(entity) != entries)
        throw new AssertionError("Custom count");
    }
  }

  public static void main(String[] args) throws Exception {
    var loader = new WorldMeteorCheck();
    // The raw game superclass requires PP. Use the same binary name in this isolated
    // loader with a rejecting class initializer to verify passive key inspection.
    var bytes = ClassFile.of().build(java.lang.constant.ClassDesc.of("com.fs.starfarer.campaign.CustomCampaignEntity"),
        c -> c.withMethodBody("<clinit>",
            java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void), ClassFile.ACC_STATIC,
            b -> b.aconst_null().athrow()));
    new Repository().check(loader.defineClass(null, bytes, 0, bytes.length));
    var sector = Global.getSector();
    try {
      loader.run();
    } finally {
      Global.setSector(sector);
    }
    System.out.println("PASS: real persistent meteor source, explicit rolls, restored RNG and read-only custom lists");
  }
}
