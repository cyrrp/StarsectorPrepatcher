import com.starsector.prepatcher.headless.core.ArcGeometry;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI;
import com.starsector.prepatcher.headless.SimulationRandomStream;
import originem.al.scripts.plugins.AL_FieryCorrosionPlugin;
import originem.utils.al.MyMath;
import originem.al.scripts.weapons.WeaponDefaults;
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
  private static final Random seeded = new Random(733);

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
    new com.starsector.prepatcher.headless.core.SimulationHooks(
        WORLD ? CampaignRandom.CALLS : null, !WORLD || BOTH ? SimulationRandom.CALLS : null)
        .register(inst, false, null);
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
      MyMath.getRandomAngle();
      reject(CampaignRandom::enterEncounter);
      reject(CampaignRandom::leaveEncounter);
      return true;
    });
    Thread.ofPlatform().start(task);
    require(task.get());
  }

  private static void staticSources() {
    var ship = (ShipAPI) Proxy.newProxyInstance(BridgeCheck.class.getClassLoader(), new Class<?>[]{ShipAPI.class},
        (p, method, params) -> {
          throw new AssertionError(method);
        });
    var reference = SimulationRandomStream.named(42, "MOD_WEAPON");
    var explicit = new Random(733);
    var expected = new Random(733);
    var before = SimulationRandom.fingerprint();
    require(!AL_FieryCorrosionPlugin.couldAddCorrosion(ship, true, .5f));
    require(MyMath.rollChance(1f));
    for (int i = 0; i < 32; i++) require(MyMath.rollChance(.5f, explicit) == (expected.nextFloat() < .5f));
    require(MyMath.rollChance(.5f, new Random(1) {
      @Override
      public float nextFloat() {
        return .25f;
      }
      @Override
      public boolean equals(Object other) {
        throw new AssertionError();
      }
      @Override
      public int hashCode() {
        throw new AssertionError();
      }
    }));
    require(SimulationRandom.fingerprint() == before);
    for (int i = 0; i < 32; i++) {
      require(AL_FieryCorrosionPlugin.couldAddCorrosion(ship, false, .5f) == (reference.nextFloat() < .5f));
      require(MyMath.getRandomAngle() == reference.nextFloat() * 360f);
      require(MyMath.roll() == reference.nextBoolean());
    }
    require(WeaponDefaults.original().getClass() == Random.class);
    require(WeaponDefaults.bounded() == reference.nextInt(19));
    WeaponDefaults.verify(seeded);
    require(SimulationRandom.fingerprint() != before && MyMath.RANDOM.getClass() == Random.class);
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
        staticSources();
        System.out.println("Battle " + sample());
        long before = SimulationRandom.fingerprint();
        SimulationRandom.pause();
        try {
          require(!SimulationRandom.active() && !CampaignRandom.active());
          MyMath.getRandomAngle();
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
      SimulationRandom.reportArcs();
    }
    Global.setSettings((SettingsAPI) Proxy.newProxyInstance(BridgeCheck.class.getClassLoader(),
        new Class<?>[]{SettingsAPI.class}, (p, method, params) -> switch (method.getName()) {
          case "getBoolean", "isDevMode", "isInGame" -> false;
          case "getColor" -> java.awt.Color.WHITE;
          case "getInt" -> 1;
          case "getFloat" -> 1f;
          default -> throw new AssertionError(method);
        }));
    MyMath.getRandomAngle(); // initialize one static RNG outside combat, the other at the first hit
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
        MathUtils.class, BridgeConsumer.class, MyMath.class, AL_FieryCorrosionPlugin.class, WeaponDefaults.class);
    if (WORLD) System.out.println("Sector " + sample());
    if (!WORLD || BOTH) combat();
    if (WORLD) {
      System.out.println("Sector " + sample());
      CampaignRandom.finish(Path.of(args[0]));
    }
    require(!CampaignRandom.active() && !SimulationRandom.active());
  }
}
