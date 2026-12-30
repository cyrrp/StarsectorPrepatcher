package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.util.IntervalUtil;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.Random;

/** Visual caches with lifetimes different from the gameplay random streams. */
public final class ModRandomVisuals {
  // Hydrofoil 1.24 builds the sample arrays just once. Repeated samples intentionally have
  // identical constructor parameters. Use the build sequence within this defining class,
  // independent of which combat first requests it and of later battles reusing the table.
  private static final ClassValue<Random> SAMPLES = new ClassValue<>() {
    @Override
    protected Random computeValue(Class<?> owner) {
      return new Random(SimulationRandomStream.mix(0x485944524F50524AL)); // HYDROPRJ
    }
  };

  public static long sampleSeed(Class<?> owner) {
    return SAMPLES.get(owner).nextLong();
  }

  // RigSec stores the particle lists in per-engine data, but its three clocks are static.
  // Keep timer2 (target rings) and timer3 (lines) shared by all groups of this battle.
  private final long seed;
  private final Random particles;
  private final IntervalUtil[] timers = new IntervalUtil[3];

  ModRandomVisuals(long combatSeed) {
    seed = SimulationRandomStream.mix(combatSeed ^ 0x524947535741524DL); // RIGSWARM
    particles = new Random(seed);
  }

  /** RC10 consults its explicit Random on every nextInterval(), including the virtual call
   * from the constructor. Supply it before the very first draw, without touching TIMER. */
  public static final class Timer extends IntervalUtil {
    private final int index;

    public Timer(float min, float max, int index) {
      this.index = index;
      super(min, max);
    }

    @Override
    public void nextInterval() {
      if (getRandom() == null && ModRandom.active())
        setRandom(new Random(SimulationRandomStream.mix(ModRandom.visuals().seed + index + 1)));
      super.nextInterval();
    }
  }

  public static IntervalUtil clock(IntervalUtil original, int index) {
    if (!ModRandom.active()) return original;
    var timers = ModRandom.visuals().timers;
    if (timers[index] == null) timers[index] = new Timer(original.getMinInterval(), original.getMaxInterval(), index);
    return timers[index];
  }

  public static Random particles(Random original) {
    return ModRandom.active() ? ModRandom.visuals().particles : original;
  }

  public static final String RIG = "data/visual/RigSec_NanoswarmVisual";
  public static final String LINE = RIG + "$ParticleLineData";
  private static final String INTERVAL = "com/fs/starfarer/api/util/IntervalUtil";
  private static final String ENTITY = "Lcom/fs/starfarer/api/combat/CombatEntityAPI;";
  private static final ClassDesc HERE = ModRandomVisuals.class.describeConstable().orElseThrow();
  private static final ClassDesc TIMER = HERE.nested("Timer");

  public static byte[] rig(ClassFile cf, ClassModel model, String name) {
    boolean line = name.equals(LINE);
    int[] news = {0}, clocks = {0}, reads = {0}, counts = new int[3];
    byte[] result = cf.transformClass(model, ClassTransform.transformingMethods((mb, element) -> {
      if (!(element instanceof CodeModel body)) {
        mb.with(element);
        return;
      }
      var m = body.parent().orElseThrow();
      boolean init = !line && m.methodName().equalsString("<clinit>");
      boolean particle = line
          ? m.methodName().equalsString("<init>") && m.methodType().equalsString("(" + ENTITY + ENTITY + "FFFFFFFFF)V")
          : m.methodName().equalsString("advance") && m.methodType().equalsString("(F)V");
      if (!init && !particle) {
        mb.with(body);
        return;
      }
      mb.transformCode(body, new CodeTransform() {
        boolean pending;
        @Override
        public void accept(CodeBuilder b, CodeElement e) {
          if (pending && e instanceof Instruction) {
            if (!(e instanceof InvokeInstruction i) || !i.owner().asInternalName().equals("java/util/Random")
                || !i.name().equalsString("nextFloat") || !i.type().equalsString("()F"))
              throw new IllegalStateException("Unexpected RigSec random consumer");
            pending = false;
          }
          if (init && e instanceof NewObjectInstruction n && n.className().asInternalName().equals(INTERVAL)) {
            b.new_(TIMER);
            news[0]++;
          } else if (init && e instanceof InvokeInstruction i && i.owner().asInternalName().equals(INTERVAL)
              && i.name().equalsString("<init>") && i.type().equalsString("(FF)V")) {
                b.ldc(clocks[0]++).invokespecial(TIMER, "<init>", MethodTypeDesc.ofDescriptor("(FFI)V"));
              } else
            if (particle && e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC
                && f.owner().asInternalName().equals(RIG) && f.type().equalsString("L" + INTERVAL + ";")) {
                  int slot = switch (f.name().stringValue()) {
                    case "timer2" -> 1;
                    case "timer3" -> 2;
                    default -> throw new IllegalStateException("Unexpected RigSec clock");
                  };
                  counts[slot]++;
                  b.with(f).ldc(slot).invokestatic(HERE, "clock",
                      MethodTypeDesc.ofDescriptor("(L" + INTERVAL + ";I)L" + INTERVAL + ";"));
                } else
              if (particle && e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC
                  && f.owner().asInternalName().equals("com/fs/starfarer/api/util/Misc")
                  && f.name().equalsString("random") && f.type().equalsString("Ljava/util/Random;")) {
                    reads[0]++;
                    pending = true;
                    b.with(f).invokestatic(HERE, "particles",
                        MethodTypeDesc.ofDescriptor("(Ljava/util/Random;)Ljava/util/Random;"));
                  } else
                b.with(e);
        }
      });
    }));
    int timers = line ? 0 : 3;
    int uses = line ? 0 : 2;
    if (news[0] != timers || clocks[0] != timers || counts[1] != uses || counts[2] != uses || reads[0] != 4)
      throw new IllegalStateException("Unexpected particle clocks or draws in " + name);
    return result;
  }
}
