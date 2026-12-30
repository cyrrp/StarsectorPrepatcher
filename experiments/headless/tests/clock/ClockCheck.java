import com.starsector.prepatcher.headless.core.InputQueries;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.starsector.prepatcher.headless.compat.InputClockHooks;
import com.starsector.prepatcher.headless.core.InputClock;
import data.hullmods.PolariphaseDrive;
import data.hullmods.Tr.Tr_Cradle_Controlling;
import data.hullmods.armaa_himac;
import data.hullmods.mistral_himac_big;
import data.scripts.util.armaa_utils;
import java.lang.classfile.*;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.FutureTask;
import org.lwjgl.util.vector.Vector2f;
import probe.HeldInput;
import tecrys.svc.plugins.QuickStrafeWeaponEffect;

final class ClockProbe {
  public static void premain(String args, Instrumentation inst) {
    InputClockHooks.register(inst);
    if (Boolean.getBoolean("noStubs")) InputQueries.register(inst, java.lang.constant.ClassDesc.of("probe.HeldInput"));
  }
}

public final class ClockCheck {
  private static void check(boolean ok, String reason) {
    if (!ok) throw new AssertionError(reason);
  }

  private static void reject(Runnable test) {
    try {
      test.run();
    } catch (IllegalStateException expected) {
      return;
    }
    throw new AssertionError("Unexpected success");
  }

  private static byte[] read(String owner) throws Exception {
    try (var in = ClassLoader.getSystemResourceAsStream(owner + ".class")) {
      return in.readAllBytes();
    }
  }

  private static String target(ClassModel model, byte[] code, int operand) {
    int index = Short.toUnsignedInt(ByteBuffer.wrap(code).getShort(operand));
    var call = model.constantPool().entryByIndex(index, MethodRefEntry.class);
    return call.owner().asInternalName() + "." + call.name() + call.type();
  }

  private static void scope() throws Exception {
    var loader = ClockCheck.class.getClassLoader();
    var cf = ClassFile.of();
    for (String owner : List.of("data/hullmods/Tr/Tr_Cradle_Controlling", "data/hullmods/PolariphaseDrive",
        "tecrys/svc/plugins/QuickStrafeWeaponEffect", "data/hullmods/armaa_himac", "data/hullmods/mistral_himac_big",
        "data/scripts/util/armaa_utils", "data/scripts/util/armaa_utils$armaa_purgedata")) {
      var input = read(owner);
      var output = InputClockHooks.apply(loader, owner, input);
      check(cf.verify(output).isEmpty(), owner);
      reject(() -> InputClockHooks.apply(loader, owner, output));
      var before = cf.parse(input);
      var after = cf.parse(output);
      check(before.methods().size() == after.methods().size(), owner);
      int changed = 0;
      for (int i = 0; i < before.methods().size(); i++) {
        if (before.methods().get(i).code().isEmpty()) continue;
        byte[] a = ((CodeAttribute) before.methods().get(i).code().orElseThrow()).codeArray();
        byte[] b = ((CodeAttribute) after.methods().get(i).code().orElseThrow()).codeArray();
        check(a.length == b.length, owner);
        int operand = Arrays.mismatch(a, b);
        if (operand < 0) continue;
        changed++;
        if (Byte.toUnsignedInt(a[operand - 1]) != Opcode.INVOKESTATIC.bytecode()) operand--;
        check(Byte.toUnsignedInt(a[operand - 1]) == Opcode.INVOKESTATIC.bytecode(), owner);
        check(target(before, a, operand).equals("java/lang/System.currentTimeMillis()J"), owner);
        check(target(after, b, operand).equals("com/starsector/prepatcher/headless/core/InputClock.millis()J"), owner);
        check(Arrays.equals(a, operand + 2, a.length, b, operand + 2, b.length), owner);
      }
      check(changed == 1, owner);
    }
    for (String owner : List.of("data/scripts/everyframe/bbplus_SephiranDoctrineScript", "java/lang/System",
        "org/lwjgl/input/Keyboard"))
      check(InputClockHooks.apply(loader, owner, read(owner)) == null, owner);
  }

  private static <T> T mock(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
  }

  private static Object state(Class<?> owner, String name) throws Exception {
    var ctor = Class.forName(owner.getName() + "$" + name).getDeclaredConstructor();
    ctor.setAccessible(true);
    return ctor.newInstance();
  }

  private static Object field(Object state, String name) throws Exception {
    var f = state.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(state);
  }

  private static final Map<String, Object> data = new HashMap<>();
  private static final List<ShipCommand> commands = new ArrayList<>();
  private static final MutableStat speed = new MutableStat(100);
  private static ShipAPI ship;
  private static CombatEngineAPI engine;

  private static void setup() {
    Global.setSettings(mock(SettingsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getControlStringForEnumName" -> switch ((String) a[0]) {
        case "SHIP_ACCELERATE" -> "W";
        case "SHIP_TURN_LEFT" -> "A";
        case "SHIP_TURN_RIGHT" -> "D";
        case "SHIP_ACCELERATE_BACKWARDS" -> "S";
        case "SHIP_DECELERATE" -> "C";
        default -> throw new AssertionError(a[0]);
      };
      case "getModManager" -> mock(m.getReturnType(), (q, n, b) -> {
        if (n.getName().equals("isModEnabled")) return false;
        throw new AssertionError(n);
      });
      default -> throw new AssertionError(m);
    }));
    var cloak = mock(ShipSystemAPI.class, (p, m, a) -> switch (m.getName()) {
      case "isActive", "isChargedown" -> false;
      case "getCooldownRemaining" -> 0f;
      default -> throw new AssertionError(m);
    });
    var stats = mock(MutableShipStatsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getMaxSpeed" -> speed;
      case "getTurnAcceleration", "getMaxTurnRate", "getAcceleration", "getDeceleration" -> new MutableStat(100);
      default -> throw new AssertionError(m);
    });
    ship = mock(ShipAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getId" -> "ship";
      case "getMutableStats" -> stats;
      case "getLocation", "getVelocity" -> new Vector2f();
      case "getChildModulesCopy" -> List.of();
      case "getPhaseCloak" -> cloak;
      case "getFacing" -> 30f;
      case "getCustomData" -> Map.of();
      case "giveCommand" -> {
        commands.add((ShipCommand) a[0]);
        yield null;
      }
      default -> throw new AssertionError(m);
    });
    engine = mock(CombatEngineAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getPlayerShip" -> ship;
      case "getCustomData" -> data;
      case "getCombatUI" -> mock(CombatUIAPI.class, (q, n, b) -> null);
      default -> throw new AssertionError(m);
    });
    Global.setCombatEngine(engine);
    Global.setSoundPlayer(mock(SoundPlayerAPI.class, (p, m, a) -> null));
  }

  private static final class Drive extends PolariphaseDrive {
    final List<Float> angles = new ArrayList<>();
    @Override
    public void boost(float angle, ShipAPI ship) {
      angles.add(angle);
    }
  }

  private static void replay(int gap, String second, String between) throws Exception {
    data.clear();
    HeldInput.reset();
    speed.unmodify();
    boolean compareX = gap == 17 && second.equals("W") && !between.contains("W");
    var change = between.equals("W,X") ? "" : "2\t0\t0\t" + between + "\t-\n";
    var input = Files.writeString(Path.of("keys.tsv"),
        "1\t0\t0\tW,X\t-\n" + change + (1 + gap) + "\t0\t0\t" + second + ",X\t-\n");
    var held = HeldInput.script(input, gap + 1);
    var cradle = new Tr_Cradle_Controlling();
    var module = state(cradle.getClass(), "ModuleJettisonData");
    var tap = cradle.getClass().getDeclaredMethod("handleKeyInput", ShipAPI.class, module.getClass());
    tap.setAccessible(true);
    var drive = new Drive();
    data.put("CR_booster_data_ship", state(PolariphaseDrive.class, "CRboost_data"));
    var arma = new armaa_himac();
    var mist = new mistral_himac_big();
    var a = state(arma.getClass(), "armaa_himacdata");
    var b = state(mist.getClass(), "armaa_himacdata");
    for (int tick = 1; tick <= gap + 1; tick++) {
      InputClock.advance(tick);
      held.advance(tick);
      tap.invoke(cradle, ship, module);
      drive.isKeyPressed(ship);
      data.put("armaa_booster_data_ship", a);
      arma.isKeyPressed(ship);
      data.put("armaa_booster_data_ship", b);
      mist.isKeyPressed(ship);
      boolean hit = tick == gap + 1 && gap < 18;
      boolean charge = hit && !between.contains("W") && second.equals("W");
      check(speed.getModifiedValue() == (hit && !between.contains("X") ? 85 : 100), "cradle " + tick);
      check(drive.angles.equals(charge ? List.of(30f) : List.of()), "polar " + drive.angles);
      check((boolean) field(a, "assaultBoostCharging") == charge, "arma");
      check((boolean) field(b, "assaultBoostCharging") == charge, "mist");
      // This real pause must not turn a 17-tick double tap into two isolated taps.
      if (tick == 1 && compareX) Thread.sleep(320);
    }
    if (compareX)
      System.out.printf("RedStripe (%s) W,X -> %s -> W,X at tick 18, max speed %s%n",
          Boolean.getBoolean("noStubs") ? "InputQueries" : "stubs", between, speed.getModifiedValue());
  }

  private static void purge(int first, int gap) throws Exception {
    HeldInput.reset();
    data.clear();
    check(!armaa_utils.isKeyDoubleTapped(ship, engine), "neutral initialization");
    var purge = data.get("armaa_armorEject_ship");
    check((long) field(purge, "startTime") == InputClock.millis(), "clock before tick one");
    var input = Files.writeString(Path.of("keys.tsv"),
        first + "\t0\t0\tX\t2\n" + (first + 1) + "\t0\t0\t-\t2\n" + (first + gap) + "\t0\t0\tX\t-\n");
    var held = HeldInput.script(input, first + gap);
    for (int tick = 1; tick <= first + gap; tick++) {
      InputClock.advance(tick);
      held.advance(tick);
      boolean expected = tick == first && first <= 18 || tick == first + gap && first > 18 && gap <= 18;
      check(armaa_utils.isKeyDoubleTapped(ship, engine) == expected, "purge " + tick);
      check(armaa_utils.isMiddleMouseClicked(ship, engine) == (tick == first), "middle mouse " + tick);
    }
  }

  private static void strafe(int gap, boolean left, boolean same) throws Exception {
    commands.clear();
    var effect = new QuickStrafeWeaponEffect();
    var state = state(effect.getClass(), "StrafeData");
    var method = effect.getClass().getDeclaredMethod("checkStrafe", ShipAPI.class, state.getClass(), boolean.class);
    method.setAccessible(true);
    InputClock.advance(1);
    long first = InputClock.millis();
    method.invoke(effect, ship, state, left);
    check(commands.isEmpty(), "first strafe");
    check((long) field(state, "lastStrafeTime") == first, "first strafe timestamp");
    for (int i = 2; i <= gap + 1; i++) InputClock.advance(i);
    method.invoke(effect, ship, state, same ? left : !left);
    check((long) field(state, "lastStrafeTime") == InputClock.millis(), "second strafe timestamp");
    long elapsed = InputClock.millis() - first;
    var expected = elapsed > 60 && elapsed <= 250 && same
        ? List.of(ShipCommand.TOGGLE_SHIELD_OR_PHASE_CLOAK, left ? ShipCommand.STRAFE_LEFT : ShipCommand.STRAFE_RIGHT)
        : List.of();
    check(commands.equals(expected), "strafe " + gap + " " + commands);
  }

  private interface Scenario {
    void run() throws Exception;
  }
  private static void combat(Scenario scenario) throws Exception {
    InputClock.begin(60);
    try {
      scenario.run();
    } finally {
      InputClock.end();
    }
  }

  private static void lifecycle() throws Exception {
    long start = InputClock.millis();
    reject(() -> InputClock.begin(60));
    reject(() -> InputClock.advance(2));
    long before = System.currentTimeMillis();
    var task = new FutureTask<>(() -> (long) field(state(armaa_utils.class, "armaa_purgedata"), "startTime"));
    Thread.startVirtualThread(task);
    long background = task.get();
    check(background >= before && background <= System.currentTimeMillis(), "background clock");
    for (int i = 1; i <= 3600; i++) {
      InputClock.advance(i);
      check(InputClock.millis() - start == i * 1000L / 60, "clock drift");
    }
  }

  public static void main(String[] args) throws Exception {
    scope();
    combat(() -> {
      setup();
      lifecycle();
    });
    reject(() -> InputClock.advance(1));
    check(Math.abs(InputClock.millis() - System.currentTimeMillis()) < 1000, "wall time after shutdown");
    combat(() -> purge(18, 18));
    combat(() -> purge(19, 18));
    combat(() -> purge(19, 19));
    // Same W double tap. Only re-pressing X should trigger RedStripe's speed modifier.
    combat(() -> replay(17, "W", "X"));
    combat(() -> replay(17, "W", "-"));
    combat(() -> replay(18, "W", "-"));
    combat(() -> replay(17, "W", "W,X"));
    combat(() -> replay(17, "A", "-"));
    for (int gap : new int[]{3, 4, 15, 16}) {
      combat(() -> strafe(gap, false, true));
      combat(() -> strafe(gap, true, true));
    }
    combat(() -> strafe(4, false, false));
    // The 60 Hz replay straddles the lower threshold. Check its exact value too.
    for (int gap : new int[]{60, 61, 250, 251}) {
      InputClock.begin(1000);
      try {
        strafe(gap, false, true);
      } finally {
        InputClock.end();
      }
    }
    InputClockHooks.report();
    InputQueries.check();
    System.out.println("PASS input clock: RC10 seven sites, setup, thread isolation, tap thresholds and commands");
  }
}
