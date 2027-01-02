import com.fs.starfarer.api.campaign.listeners.EconomyTickListener;
import com.starsector.prepatcher.headless.SimulationRandomStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.constant.ClassDesc;
import java.util.Random;

public final class WorldEconomyCheck extends WorldLoader {
  public static class Listener implements EconomyTickListener {
    public long result;

    public void reportEconomyMonthEnd() {
      result = new Random(17).nextLong();
    }

    public void reportEconomyTick(int tick) {
      result = tick == 2 ? Double.doubleToRawLongBits(Math.random()) : new Random().nextLong();
    }

    public void reportEconomyTick() {
      result = new Random().nextLong();
    }
  }

  public static class Mixed implements EconomyTickListener {
    public long result;
    public void reportEconomyTick(int tick) {
      var explicit = new Random(tick);
      result = explicit.nextLong() ^ (tick == 0 ? new Random().nextLong() : Double.doubleToRawLongBits(Math.random()));
    }
    public void reportEconomyMonthEnd() {
      var random = new Random();
      random.setSeed(42);
      result = random.nextLong();
      Math.random();
    }
  }

  public static class Unrelated {
    public long result;
    public void reportEconomyMonthEnd() {
      result = new Random().nextLong();
    }
  }

  private byte[] transform(String name, String callback, int count) throws Exception {
    if (count == 0) {
      unchanged(name);
      return null;
    }
    var out = routed(name);
    int seeds = 0, generation = 0, simulation = 0;
    for (var call : randomCalls(ClassFile.of().parse(out))) {
      if (!(call.method() + call.descriptor()).equals(callback)) throw new AssertionError(call);
      if (call.target().equals("nextSeed")) seeds++;
      else if (call.target().equals("generating")) generation++;
      else if (call.target().equals("simulating")) simulation++;
      else throw new AssertionError(call);
    }
    if (seeds != count || generation != count || simulation != count) throw new AssertionError(name);
    return out;
  }

  // Exercise the same handlers under a broad campaign package without copying their implementations.
  private byte[] packaged(Class<?> type) throws Exception {
    var cf = ClassFile.of();
    var name = "data/scripts/campaign/" + type.getSimpleName();
    var target = ClassDesc.ofInternalName(name);
    try (var in = getResourceAsStream(type.getName() + ".class")) {
      var raw = cf.transformClass(cf.parse(in.readAllBytes()), target, ClassTransform.transformingMethodBodies((b, e) -> {
        if (e instanceof FieldInstruction f && f.name().equalsString("result"))
          b.fieldAccess(f.opcode(), target, f.name().stringValue(), f.typeSymbol());
        else b.with(e);
      }));
      if (!cf.verify(raw).isEmpty()) throw new AssertionError(name);
      return CampaignRandomCalls.apply(this, name, raw);
    }
  }

  private record Sample(long generation, long simulation) {}

  private static Sample run(EconomyTickListener listener, long seed) throws Exception {
    var result = listener.getClass().getField("result");
    listener.reportEconomyTick(1);
    CampaignRandom.start(seed);
    try {
      listener.reportEconomyTick(1);
      if (CampaignRandom.draws() != 2) throw new AssertionError("generation");
      long generated = result.getLong(listener);
      CampaignRandom.enterReload();
      listener.reportEconomyTick(1);
      if (CampaignRandom.draws() != 0) throw new AssertionError("reload");
      CampaignRandom.enterSimulation();
      listener.reportEconomyMonthEnd();
      if (result.getLong(listener) != new Random(17).nextLong()) throw new AssertionError("explicit seed");
      var worker = new java.util.concurrent.FutureTask<Void>(() -> listener.reportEconomyTick(1), null);
      Thread.ofPlatform().start(worker);
      worker.get();
      CampaignRandom.enterEncounter();
      listener.reportEconomyTick(1);
      CampaignRandom.leaveEncounter();
      if (CampaignRandom.draws() != 0) throw new AssertionError("outside campaign");
      listener.reportEconomyTick(1);
      if (CampaignRandom.draws() != 2) throw new AssertionError("campaign");
      long sampled = result.getLong(listener);
      // A regular package choice in the same method retains its previous route.
      listener.reportEconomyTick(2);
      long draws = listener.getClass().getPackageName().isEmpty() ? 2 : 4;
      if (CampaignRandom.draws() != draws) throw new AssertionError("package route");
      if (generated == sampled) throw new AssertionError("phase streams");
      return new Sample(generated, sampled);
    } finally {
      CampaignRandom.finish(null);
    }
  }

  private void replay(byte[] out) throws Exception {
    if (out == null) throw new AssertionError("Missing listener");
    var listener = (EconomyTickListener) define(out).getConstructor().newInstance();
    var a = run(listener, 23);
    if (!a.equals(run(listener, 23))) throw new AssertionError("repeat seed");
    var b = run(listener, 24);
    if (a.generation() == b.generation() || a.simulation() == b.simulation())
      throw new AssertionError("campaign seed");
  }

  private void mixed() throws Exception {
    var code = packaged(Mixed.class);
    if (code == null || !ClassFile.of().verify(code).isEmpty()) throw new AssertionError("Missing mixed draws");
    var listener = (EconomyTickListener) define(code).getConstructor().newInstance();
    var result = listener.getClass().getField("result");
    long expected = 0;
    for (int pass = 0; pass < 2; pass++) {
      CampaignRandom.start(23);
      try {
        CampaignRandom.enterSimulation();
        listener.reportEconomyTick(0);
        if (CampaignRandom.draws() != 0) throw new AssertionError("Seeded callback constructor");
        listener.reportEconomyTick(17);
        if (CampaignRandom.draws() != 2) throw new AssertionError("Independent draw");
        if (pass == 0) expected = result.getLong(listener);
        else if (result.getLong(listener) != expected) throw new AssertionError("Mixed replay");
        listener.reportEconomyMonthEnd();
        if (result.getLong(listener) != new Random(42).nextLong() || CampaignRandom.draws() != 4)
          throw new AssertionError("Explicit reset and independent draw");
      } finally {
        CampaignRandom.finish(null);
      }
    }
  }

  private void eventSource(String name, boolean demand) throws Exception {
    if (demand) define(bytes(name + "$1")); // enum switch in the same runtime package
    var type = define(routed(name));
    var getter = type.getDeclaredMethod("getRandom");
    getter.setAccessible(true);
    String site = name + ".getRandom()Ljava/util/Random;/new";
    var seeds = SimulationRandomStream.named(SimulationRandomStream.mix(~42L), site);
    CampaignRandom.start(42L);
    try {
      for (int pass = 1; pass <= 2; pass++) {
        if (pass == 2) CampaignRandom.enterCheckpointReload();
        CampaignRandom.enterSimulation();
        var event = demand ? type.getConstructor(boolean.class).newInstance(false) : type.getConstructor().newInstance();
        var random = (Random) getter.invoke(event);
        if (random.nextLong() != new Random(seeds.nextLong()).nextLong() || getter.invoke(event) != random
            || CampaignRandom.draws(site) != pass * 2L) throw new AssertionError(site + " pass " + pass);
      }
    } finally {
      CampaignRandom.finish(null);
    }
  }

  public static void main(String[] args) throws Exception {
    var loader = new WorldEconomyCheck();
    loader.transform("second_in_command/scripts/ExecutiveOfficerCommAdder", "reportEconomyMonthEnd()V", 4);
    loader.transform(Mixed.class.getName(), null, 0);
    loader.transform(Unrelated.class.getName(), null, 0);
    loader.replay(loader.transform(Listener.class.getName(), "reportEconomyTick(I)V", 1));
    loader.replay(loader.packaged(Listener.class));
    loader.mixed();
    loader.eventSource("ashlib/data/plugins/events/AshlibBaseEventManager", false);
    loader.eventSource("data/kaysaar/aotd/tot/events/AoTDTradeDemandEvent", true);
  }
}
