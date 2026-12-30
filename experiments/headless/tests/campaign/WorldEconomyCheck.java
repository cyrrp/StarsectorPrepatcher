import com.fs.starfarer.api.campaign.listeners.EconomyTickListener;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.util.Random;

public final class WorldEconomyCheck extends ClassLoader {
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
      long sampled = result.getLong(listener);
      // A regular package choice in the same method retains its previous route.
      listener.reportEconomyTick(2);
      long draws = listener.getClass().getPackageName().isEmpty() ? 2 : 4;
      if (CampaignRandom.draws() != draws) throw new AssertionError("package route");
      return sampled;
    } finally {
      CampaignRandom.finish(null);
    }
  }

  private void replay(byte[] out) throws Exception {
    if (out == null) throw new AssertionError("Missing listener");
    var listener = (EconomyTickListener) defineClass(null, out, 0, out.length).getConstructor().newInstance();
    long a = run(listener, 23);
    if (run(listener, 23) != a || run(listener, 24) == a) throw new AssertionError("simulation seed");
  }

  private void mixed() throws Exception {
    var code = packaged(Mixed.class);
    if (code == null || !ClassFile.of().verify(code).isEmpty()) throw new AssertionError("Missing mixed draws");
    var listener = (EconomyTickListener) defineClass(null, code, 0, code.length).getConstructor().newInstance();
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

  public static void main(String[] args) throws Exception {
    var loader = new WorldEconomyCheck();
    loader.transform("second_in_command/scripts/ExecutiveOfficerCommAdder", "reportEconomyMonthEnd()V", 4);
    loader.transform(Mixed.class.getName(), null, 0);
    loader.transform(Unrelated.class.getName(), null, 0);
    loader.replay(loader.transform(Listener.class.getName(), "reportEconomyTick(I)V", 1));
    loader.replay(loader.packaged(Listener.class));
    loader.mixed();
  }
}
