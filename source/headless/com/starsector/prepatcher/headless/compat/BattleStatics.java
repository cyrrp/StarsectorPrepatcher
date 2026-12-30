package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.util.IntervalUtil;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pack-specific caches whose lifetime otherwise extends past CombatEngine.destroyInstance().
 * Discover the owners only when their original initializers actually run, even for script loaders. */
public final class BattleStatics implements ClassFileTransformer {
  static final String FSD = "data/hullmods/FSD_DeepphasedInterface$FSD_DPI_listener";
  static final String ARC = "arc/plugin/PenetrationPlugin";
  static final String FDS = "data/scripts/weapons/ai/FDS_PDMissileAI";
  static final String VAYRA = "data/scripts/weapons/VayraElectrostaticBeamOnHitEffect";
  static final String JKF = "data/scripts/combat/JKF_CombatMusicPlugin";
  static final String CHARGE = "data/hullmods/Jadeite_self_charge";
  static final String ETC = "data/scripts/plugins/ETC_CombatEveryFrame";
  static final String UAF = "data/scripts/plugins/uaf_weissFlakExplosionPlugin";
  static final String NIGHTCROSS = "data/scripts/combat/plugins/NA_CombatPlugin";
  static final String ALARMS = "data/scripts/plugins/TheScriptTBH";
  static final String TACTICAL = "yukimonsai/tactical/NA_CombatPlugin";
  private static final Map<String, List<String>> TIMERS =
      Map.of(ETC, List.of("ETC_engineClock", "ETC_purifier_shot_clock"), UAF, List.of("globalTimer", "scorcherTimer"),
          NIGHTCROSS, List.of("musicTimer"), ALARMS, List.of("interval8", "interval9"), TACTICAL,
          List.of("uiRefreshTimer", "dataRefreshTimer", "autoAssignTimer"));
  private static final Map<String, List<Timer>> clocks = new LinkedHashMap<>();
  private static final Map<String, String> FIELDS =
      Map.of(FSD, "engine", ARC, "projToLastPositions", FDS, "ANTIMISSILES", VAYRA, "FIRE_INTERVALS", JKF, "ALL_MUSIC",
          CHARGE, "ac");
  private static final Map<String, Field> loaded = new LinkedHashMap<>();
  private static ArrayList<?> playlist;
  private static Field autoAssignedRoles;
  private static volatile Throwable failure;

  BattleStatics() {}

  public static void register(Instrumentation inst) {
    inst.addTransformer(new BattleStatics());
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] input) {
    if (name == null || !FIELDS.containsKey(name) && !TIMERS.containsKey(name)) return null;
    try {
      var cf = ClassFile.of();
      var model = cf.parse(input);
      var init =
          model.methods().stream().filter(m -> m.methodName().equalsString("<clinit>")).findFirst().orElseThrow();
      var ops = init.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
          .map(Instruction.class::cast).toList();
      if (TIMERS.containsKey(name)) validateTimers(name, ops);
      else validateField(name, model, ops);
      return cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m == init, (b, e) -> {
        if (e instanceof ReturnInstruction) b.ldc(model.thisClass()).invokestatic(
            ClassDesc.of(BattleStatics.class.getName()), "initialized", MethodTypeDesc.ofDescriptor("(Ljava/lang/Class;)V"));
        b.with(e);
      }));
    } catch (Throwable problem) {
      failure = problem;
      return null;
    }
  }

  private static void validateField(String name, ClassModel model, List<Instruction> ops) {
    if (name.equals(CHARGE)) {
      // The interval is shared by all owners of this hullmod within one battle.
      // It must start from the same value again after the engine is destroyed.
      int assignments = 0;
      for (int j = 0; j < ops.size(); j++) {
        if (ops.get(j) instanceof FieldInstruction f && f.opcode() == Opcode.PUTSTATIC
            && f.owner().asInternalName().equals(name) && f.name().equalsString(FIELDS.get(name))) {
          if (j == 0 || !f.type().equalsString("F") || ops.get(j - 1).opcode() != Opcode.FCONST_0)
            throw new IllegalStateException("Changed initial charge timer");
          assignments++;
        }
      }
      if (assignments != 1) throw new IllegalStateException("Missing or repeated charge timer assignment");
      return;
    }
    boolean fsd = name.equals(FSD);
    boolean jkf = name.equals(JKF);
    String desc = fsd ? "Lcom/fs/starfarer/api/combat/CombatEngineAPI;" : jkf ? "Ljava/util/List;" : "Ljava/util/Map;";
    String owner = fsd ? "com/fs/starfarer/api/Global" : jkf ? "java/util/ArrayList" : "java/util/HashMap";
    // Each initializer ends in an assignment. Leave it intact, including the first
    // Global.getCombatEngine() or collection allocation.
    if (!model.thisClass().asInternalName().equals(name) || ops.size() != (fsd ? 3 : name.equals(VAYRA) ? 7 : 5)
        || (jkf && (!(ops.getFirst() instanceof NewObjectInstruction n) || !n.className().asInternalName().equals(owner)
            || ops.get(1).opcode() != Opcode.DUP))
        || !(ops.get(ops.size() - 3) instanceof InvokeInstruction call)
        || call.opcode() != (fsd ? Opcode.INVOKESTATIC : Opcode.INVOKESPECIAL)
        || !call.owner().asInternalName().equals(owner) || !call.name().equalsString(fsd ? "getCombatEngine" : "<init>")
        || !call.type().equalsString(fsd ? "()" + desc : "()V")
        || !(ops.get(ops.size() - 2) instanceof FieldInstruction f) || f.opcode() != Opcode.PUTSTATIC
        || !f.owner().asInternalName().equals(name) || !f.name().equalsString(FIELDS.get(name))
        || !f.type().equalsString(desc) || !(ops.getLast() instanceof ReturnInstruction r)
        || r.opcode() != Opcode.RETURN)
      throw new IllegalStateException("Unexpected initializer of " + name);
  }

  private static void validateTimers(String owner, List<Instruction> ops) {
    String type = "com/fs/starfarer/api/util/IntervalUtil";
    var remaining = new ArrayList<>(TIMERS.get(owner));
    for (int i = 0; i < ops.size(); i++) {
      if (ops.get(i) instanceof ReturnInstruction && i != ops.size() - 1)
        throw new IllegalStateException("Split clock initializer " + owner);
      if (ops.get(i) instanceof FieldInstruction f && f.opcode() == Opcode.PUTSTATIC
          && f.owner().asInternalName().equals(owner) && f.type().equalsString("L" + type + ";")) {
        if (!remaining.remove(f.name().stringValue()) || i == 0 || !(ops.get(i - 1) instanceof InvokeInstruction init)
            || init.opcode() != Opcode.INVOKESPECIAL || !init.owner().asInternalName().equals(type)
            || !init.name().equalsString("<init>") || !init.type().equalsString("(FF)V"))
          throw new IllegalStateException("Unexpected clock assignment " + owner);
      }
    }
    if (!remaining.isEmpty() || ops.getLast().opcode() != Opcode.RETURN)
      throw new IllegalStateException("Missing clock initialization " + owner + " " + remaining);
  }

  /** A fixed interval still consumes a draw on the first advance after it expires.
   * Restore the original idle object, including its latch, without calling nextInterval(). */
  private record Timer(Field slot, IntervalUtil initial, Field latch, float duration) {
    static Timer capture(Class<?> owner, String name) throws ReflectiveOperationException {
      var slot = owner.getDeclaredField(name);
      slot.setAccessible(true);
      var clock = (IntervalUtil) slot.get(null);
      var latch = IntervalUtil.class.getDeclaredField("intervalElapsed");
      latch.setAccessible(true);
      var timer = new Timer(slot, clock, latch, clock.getMinInterval());
      timer.validate();
      if (clock.getElapsed() != 0f || clock.intervalElapsed()) throw new IllegalStateException("Active " + slot);
      return timer;
    }

    void validate() {
      if (initial.getClass() != IntervalUtil.class || initial.getRandom() != null
          || !(duration > 0f && Float.isFinite(duration)) || duration != initial.getMaxInterval()
          || duration != initial.getMinInterval() || duration != initial.getIntervalDuration())
        throw new IllegalStateException("Expected a fixed interval " + slot);
    }

    void restore() throws IllegalAccessException {
      validate();
      if (slot.get(null) != initial) {
        // Nightcross changes music phases. Yuki replaces its clock after assigning escorts.
        if (!slot.getName().equals("musicTimer") && !slot.getName().equals("autoAssignTimer"))
          throw new IllegalStateException("Clock replaced " + slot);
        slot.set(null, initial);
      }
      initial.setElapsed(0f);
      latch.setBoolean(initial, false);
    }
  }

  public static synchronized void initialized(Class<?> owner) {
    String name = owner.getName().replace('.', '/');
    try {
      if (TIMERS.containsKey(name)) {
        var captured = new ArrayList<Timer>();
        for (String id : TIMERS.get(name)) captured.add(Timer.capture(owner, id));
        if (clocks.putIfAbsent(name, captured) != null)
          throw new IllegalStateException("Multiple clock owners " + owner);
        if (name.equals(TACTICAL)) {
          autoAssignedRoles = owner.getDeclaredField("autoAssignedRoles");
          autoAssignedRoles.setAccessible(true);
          if (autoAssignedRoles.getBoolean(null)) throw new IllegalStateException("Expected unassigned roles");
        }
        return;
      }
      Field field = owner.getDeclaredField(FIELDS.get(name));
      field.setAccessible(true);
      if (name.equals(CHARGE) && (java.lang.reflect.Modifier.isFinal(field.getModifiers())
          || Float.floatToRawIntBits(field.getFloat(null)) != 0))
        throw new IllegalStateException("Expected zero initial charge time");
      if (loaded.putIfAbsent(name, field) != null)
        throw new IllegalStateException("Multiple loaded copies of " + owner);
      if (name.equals(JKF)) {
        playlist = (ArrayList<?>) field.get(null);
        if (!playlist.isEmpty()) throw new IllegalStateException("Expected an empty JKF playlist");
      }
    } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
      failure = e;
    }
  }

  public static synchronized void enter(CombatEngineAPI current) {
    check();
    try {
      Field engine = loaded.get(FSD);
      if (engine != null) engine.set(null, current);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  public static synchronized void exit() {
    check();
    try {
      for (var group : clocks.values()) for (var clock : group) clock.restore();
      // Otherwise a previous assignment costs the first advance of the next battle.
      if (autoAssignedRoles != null) autoAssignedRoles.setBoolean(null, false);
      for (var entry : loaded.entrySet()) {
        var field = entry.getValue();
        if (entry.getKey().equals(FSD)) field.set(null, null);
        else if (entry.getKey().equals(CHARGE)) field.setFloat(null, 0f);
        else if (entry.getKey().equals(JKF)) {
          // init appends rows once per instance, then shuffles even on a repeated init.
          if (field.get(null) != playlist) throw new IllegalStateException("JKF playlist was replaced");
          playlist.clear();
        } else((Map<?, ?>) field.get(null)).clear();
      }
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void check() {
    if (failure != null) throw new IllegalStateException("Battle static binding failed", failure);
  }
}
