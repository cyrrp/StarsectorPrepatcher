import com.fs.starfarer.api.campaign.listeners.EconomyTickListener;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.Random;

public final class WorldEconomyCheck extends ClassLoader {
  public static class Listener implements EconomyTickListener {
    public long result;

    public void reportEconomyMonthEnd() {
      result = new Random(17).nextLong();
    }

    public void reportEconomyTick(int tick) {
      result = new Random().nextLong();
    }

    public void reportEconomyTick() {
      result = new Random().nextLong();
    }
  }

  public static class Mixed implements EconomyTickListener {
    public long result;
    public void reportEconomyTick(int tick) {
      result = new Random().nextLong() + new Random(tick).nextLong();
    }
    public void reportEconomyMonthEnd() {
      var random = new Random();
      random.setSeed(42);
      result = random.nextLong();
    }
  }

  public static class Unrelated {
    public long result;
    public void reportEconomyMonthEnd() {
      result = new Random().nextLong();
    }
  }

  private byte[] transform(String name, String callback, int count) throws Exception {
    byte[] raw;
    try (var in = getResourceAsStream(name + ".class")) {
      raw = in.readAllBytes();
    }
    var out = CampaignRandomCalls.apply(this, name, raw);
    if (out == null && count == 0) return null;
    var cf = ClassFile.of();
    if (out == null || count == 0 || !cf.verify(out).isEmpty() || CampaignRandomCalls.apply(this, name, out) != null)
      throw new AssertionError(name);
    int seeds = 0, guards = 0;
    for (var m : cf.parse(out).methods()) if (m.code().isPresent()) for (var op : m.code().get()) {
      if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom")) {
        if (!(m.methodName().stringValue() + m.methodType().stringValue()).equals(callback)) throw new AssertionError(m);
        if (i.name().equalsString("nextSeed")) seeds++;
        else if (i.name().equalsString("simulating")) guards++;
        else throw new AssertionError(i);
      }
    }
    if (seeds != count || guards != count) throw new AssertionError(name);
    return out;
  }

  private static long run(EconomyTickListener listener, long seed) throws Exception {
    var result = listener.getClass().getField("result");
    listener.reportEconomyTick(1);
    CampaignRandom.start(seed);
    try {
      listener.reportEconomyTick(1);
      if (CampaignRandom.draws() != 0) throw new AssertionError("generation");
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
      return result.getLong(listener);
    } finally {
      CampaignRandom.finish(null);
    }
  }

  public static void main(String[] args) throws Exception {
    var loader = new WorldEconomyCheck();
    loader.transform("second_in_command/scripts/ExecutiveOfficerCommAdder", "reportEconomyMonthEnd()V", 4);
    loader.transform(Mixed.class.getName(), null, 0);
    loader.transform(Unrelated.class.getName(), null, 0);
    var out = loader.transform(Listener.class.getName(), "reportEconomyTick(I)V", 1);
    var listener = (EconomyTickListener) loader.defineClass(null, out, 0, out.length).getConstructor().newInstance();
    long a = run(listener, 23);
    if (run(listener, 23) != a || run(listener, 24) == a) throw new AssertionError("simulation seed");
  }
}
