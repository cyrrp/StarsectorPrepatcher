import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.util.IntervalUtil;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.WeightedRandomPicker;
import data.scripts.world.BridgeConsumer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.concurrent.FutureTask;
import org.lazywizard.lazylib.MathUtils;

public final class BridgeCheck {
  private static final boolean WORLD = Boolean.getBoolean("worldStreams");
  private static final boolean BOTH = Boolean.getBoolean("encounter");
  private static Instrumentation instrumentation;

  public static void premain(String args, Instrumentation inst) {
    instrumentation = inst;
    inst.addTransformer(new java.lang.instrument.ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> type, java.security.ProtectionDomain domain,
          byte[] input) {
        if (name == null || !name.startsWith("com/fs/")) return null;
        return com.starsector.prepatcher.agent.RepairFixture.apply(name, input);
      }
    });
    if (WORLD) CampaignRandom.register(inst);
    if (!WORLD || BOTH) {
      SimulationRandom.register(inst);
      inst.addTransformer(new ArcGeometry(), SimulationRandom.ENCOUNTER);
    }
  }

  private static void require(boolean valid) {
    if (!valid) throw new AssertionError();
  }

  private static void reject(Runnable action) {
    try {
      action.run();
      throw new AssertionError("Unexpected transition");
    } catch (IllegalStateException expected) {}
  }

  private static List<?> sample() {
    var clock = new IntervalUtil(1f, 4f);
    clock.randomize();
    float elapsed = clock.getElapsed();
    var picker = new WeightedRandomPicker<String>();
    picker.add("a", 1f);
    picker.add("b", 2f);
    var explicit = new Random(733);
    clock.setRandom(explicit);
    clock.nextInterval();
    var reference = new Random(733);
    reference.nextFloat();
    require(explicit.nextLong() == reference.nextLong());
    return List.of(elapsed, picker.pick(), MathUtils.getRandomNumberInRange(1, 200),
        MathUtils.getRandomNumberInRange(1f, 4f), Misc.genUID(), BridgeConsumer.draw(), BridgeConsumer.shuffled(),
        BridgeConsumer.implicit(), BridgeConsumer.explicit(), BridgeConsumer.gameSeed());
  }

  private static void outside() throws Exception {
    var task = new FutureTask<>(() -> {
      require(!CampaignRandom.active() && !SimulationRandom.active());
      sample();
      reject(CampaignRandom::enterEncounter);
      reject(CampaignRandom::leaveEncounter);
      return true;
    });
    Thread.ofPlatform().start(task);
    require(task.get());
  }

  private static void combat() throws Exception {
    if (BOTH) CampaignRandom.enterEncounter();
    try {
      require(!CampaignRandom.active());
      if (BOTH) {
        reject(CampaignRandom::enterEncounter);
        reject(() -> CampaignRandom.finish(null));
        reject(() -> CampaignRandom.nextSeed("blocked"));
      }
      SimulationRandom.start(42);
      try {
        System.out.println("Battle " + sample());
        long before = SimulationRandom.fingerprint();
        SimulationRandom.pause();
        try {
          require(!SimulationRandom.active() && !CampaignRandom.active());
          sample();
        } finally {
          SimulationRandom.resume();
        }
        outside();
        require(before == SimulationRandom.fingerprint());
        System.out.println("Battle " + sample());
        SimulationRandom.dump(2);
        System.out.println("Battle " + SimulationRandom.fingerprint());
      } finally {
        SimulationRandom.report();
      }
    } finally {
      if (BOTH) CampaignRandom.leaveEncounter();
    }
    require(CampaignRandom.active() == BOTH && !SimulationRandom.active());
  }

  public static void main(String[] args) throws Exception {
    if (!WORLD || BOTH) {
      SimulationRandom.resources(List.of());
      Class.forName(ArcGeometry.GRAPHIC.replace('/', '.'), false, ClassLoader.getSystemClassLoader());
      ArcGeometry.report();
    }
    Global.setSettings((SettingsAPI) Proxy.newProxyInstance(BridgeCheck.class.getClassLoader(),
        new Class<?>[]{SettingsAPI.class}, (p, method, params) -> switch (method.getName()) {
          case "getBoolean", "isDevMode", "isInGame" -> false;
          case "getColor" -> java.awt.Color.WHITE;
          case "getInt" -> 1;
          case "getFloat" -> 1f;
          default -> throw new AssertionError(method);
        }));
    sample(); // complete static initialization outside either lifetime
    if (WORLD) {
      CampaignRandom.start(137);
      reject(CampaignRandom::enterEncounter);
      System.out.println("Sector " + sample());
      CampaignRandom.enterReload();
      reject(CampaignRandom::enterEncounter);
      System.out.println("Sector " + sample());
      CampaignRandom.enterSimulation();
      reject(CampaignRandom::leaveEncounter);
      System.out.println("Sector " + sample());
      outside();
    }
    if (!WORLD || BOTH) combat();
    if (BOTH) instrumentation.retransformClasses(IntervalUtil.class, WeightedRandomPicker.class, Misc.class,
        MathUtils.class, BridgeConsumer.class);
    if (WORLD) System.out.println("Sector " + sample());
    if (!WORLD || BOTH) combat();
    if (WORLD) {
      System.out.println("Sector " + sample());
      CampaignRandom.finish(Path.of(args[0]));
    }
    require(!CampaignRandom.active() && !SimulationRandom.active());
  }
}
