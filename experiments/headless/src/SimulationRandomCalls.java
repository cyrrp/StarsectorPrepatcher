import com.starsector.prepatcher.headless.compat.ModRandomCalls;
import com.starsector.prepatcher.headless.compat.ModRandomVisuals;
import java.lang.classfile.*;
import java.lang.classfile.constantpool.Utf8Entry;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.io.IOException;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Select specific game and mod consumers at definition time. Never transform library RNG implementations. */
final class SimulationRandomCalls implements ClassFileTransformer {
  private static final boolean TRACE_SITES = Boolean.getBoolean("traceRngSites");
  private static final String INTERVAL = "com/fs/starfarer/api/util/IntervalUtil";
  private static final String MISC = "com/fs/starfarer/api/util/Misc";
  private static final ClassDesc HERE = ClassDesc.of("SimulationRandom");
  private static final ClassDesc RANDOM = ClassDesc.of("java.util.Random");
  static final AtomicInteger classes = new AtomicInteger();
  private static volatile Throwable failure;
  static volatile boolean arcInstalled;

  private static final GameCalls GAME = new GameCalls();

  static void resources(List<String> jars) throws IOException {
    GAME.resources(jars);
    check();
  }

  static void check() {
    if (failure != null) throw new IllegalStateException("Simulation RNG instrumentation failed", failure);
  }

  private static MethodTypeDesc sig(String desc) {
    return MethodTypeDesc.ofDescriptor(desc);
  }

  private static CodeTransform timers(String name, CodeModel body, CodeTransform code, boolean[] edited) {
    String method = body.parent().orElseThrow().methodName().stringValue();
    return new CodeTransform() {
      int intervalSite;

      @Override
      public void accept(CodeBuilder b, CodeElement e) {
        if (e instanceof InvokeInstruction timer && timer.owner().asInternalName().equals(INTERVAL)
            && switch (timer.name().stringValue()) {
              case "<init>", "advance", "nextInterval", "randomize", "setInterval" -> true;
              default -> false;
            }) {
          var site = name + "." + method + body.parent().orElseThrow().methodType().stringValue() + "@"
              + (++intervalSite) + "/" + timer.name().stringValue();
          var descriptor = sig("(Ljava/lang/String;)V");
          b.ldc(site).invokestatic(HERE, "intervalCaller", descriptor);
          code.accept(b, e);
          b.aconst_null().invokestatic(HERE, "intervalCaller", descriptor);
          edited[0] = true;
        } else code.accept(b, e);
      }
    };
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain pd, byte[] input) {
    if (name == null || loader == null || previous != null && !SimulationRandom.ENCOUNTER) return null;
    try {
      return GAME.transformCombat(loader, name, input);
    } catch (RuntimeException | LinkageError problem) {
      failure = new IllegalStateException(name, problem);
      failure.printStackTrace();
      return null;
    }
  }

  // The host keeps its v16 slots, diagnostics and the campaign's inactive branch.
  private static final class GameCalls extends ModRandomCalls {
    GameCalls() {
      super(HERE);
    }

    @Override
    protected void sampled(String name, byte[] output) {
      if (TRACE_SITES && !name.equals(ModRandomVisuals.RIG) && !name.equals(ModRandomVisuals.LINE))
        traceSites(name, ClassFile.of().parse(output));
      if (com.starsector.prepatcher.headless.core.ArcGeometry.GRAPHIC.equals(name)) arcInstalled = true;
      classes.incrementAndGet();
    }

    @Override
    protected boolean relevant(Utf8Entry u) {
      return super.relevant(u) || SimulationRandom.ENCOUNTER && u.equalsString("CampaignRandom")
          || SimulationRandom.TRACE_TIMERS > 0 && u.equalsString(INTERVAL);
    }

    @Override
    protected void draw(CodeBuilder b, int slot, String owner, String method) {
      if (SimulationRandom.TRACE_LIMIT > 0 && slot == SimulationRandom.Domain.WEAPON.ordinal())
        b.ldc(owner + "." + method).invokestatic(HERE, "weaponDraw", sig("(Ljava/lang/String;)V"));
      if (SimulationRandom.TRACE_TIMERS > 0 && owner.equals(INTERVAL)) {
        for (String field : List.of("minInterval", "maxInterval", "currInterval", "elapsed"))
          b.aload(0).getfield(ClassDesc.ofInternalName(INTERVAL), field, java.lang.constant.ConstantDescs.CD_float);
        b.ldc(method).invokestatic(HERE, "intervalDraw", sig("(FFFFLjava/lang/String;)V"));
      }
      super.draw(b, slot, owner, method);
    }

    @Override
    protected void beforeSeed(CodeBuilder b, int slot, String owner, String method, String source) {
      if (SimulationRandom.TRACE_STREAMS && slot == SimulationRandom.Domain.MOD.ordinal())
        b.ldc(owner + "." + method + "/" + source).invokestatic(HERE, "traceModSeed", sig("(Ljava/lang/String;)V"));
    }

    @Override
    protected CodeTransform wrap(String owner, CodeModel body, CodeTransform code, boolean[] edited) {
      if (SimulationRandom.TRACE_TIMERS <= 0 || owner.equals(INTERVAL)) return code;
      return timers(owner, body, code, edited);
    }

    // CampaignRandomCalls already handled the shared sites. Retain its exact call and
    // consumer key outside battle. The constructor still has a vanilla inactive branch,
    // and both LazyLib and Misc.genRandomSeed still expose the original source.
    @Override
    protected boolean patch(CodeBuilder b, InvokeInstruction i, int slot, String owner, String method) {
      if (!SimulationRandom.ENCOUNTER || i.opcode() != Opcode.INVOKESTATIC
          || !i.owner().name().equalsString("CampaignRandom"))
        return super.patch(b, i, slot, owner, method);
      if ((i.name().equalsString("draw") || i.name().equalsString("libraryDraw"))
          && i.type().equalsString("(Ljava/lang/String;)D")) {
        b.invokestatic(HERE, "active", sig("()Z")).ifThenElse(yes -> draw(yes.pop(), slot, owner, method),
            no -> no.with(i));
      } else if (i.name().equalsString("shuffle") && i.type().equalsString("(Ljava/util/List;Ljava/lang/String;)V")) {
        b.invokestatic(HERE, "active", sig("()Z")).ifThenElse(
            yes -> yes.pop().ldc(slot).invokestatic(HERE, "shuffle", sig("(Ljava/util/List;I)V")), no -> no.with(i));
      } else if (owner.equals(MISC) && method.equals("genUID") && i.name().equalsString("gameId")
          && i.type().equalsString("()Ljava/util/UUID;")) {
            b.invokestatic(HERE, "active", sig("()Z"))
                .ifThenElse(yes -> yes.invokestatic(HERE, "gameId", i.typeSymbol()), no -> no.with(i));
          } else
        return false;
      return true;
    }

    @Override
    protected boolean traceTimers(ClassLoader loader, String name, boolean classified) {
      return SimulationRandom.TRACE_TIMERS > 0 && !name.equals(INTERVAL)
          && (classified || name.startsWith("com/genir/aitweaks/") || name.startsWith("data/")
              || name.equals("com/fs/starfarer/api/impl/hullmods/MissileAutoloader$MissileAutoloaderData")
              || name.equals("com/fs/starfarer/api/impl/hullmods/PeriodicMissileReload$PeriodicMissileReloadData")
              || loader != ClassLoader.getSystemClassLoader() && loader != ClassLoader.getPlatformClassLoader());
    }
  }

  // Observe the actual outgoing call sites before any client-specific rendering controls.
  // The preceding constant identifies the selected stream at direct draw sites.
  private static void traceSites(String owner, ClassModel result) {
    var lines = new StringBuilder("[Adapter] ").append(owner).append('\n');
    for (var method : result.methods()) {
      if (method.code().isEmpty()) continue;
      String prior = "-";
      int number = 0;
      for (var e : method.code().orElseThrow()) {
        if (e instanceof InvokeInstruction i && i.owner().asSymbol().equals(HERE)) {
          lines.append("[Site] ").append(owner).append(' ').append(method.methodName().stringValue())
              .append(method.methodType().stringValue()).append(' ').append(++number).append(' ')
              .append(i.name().stringValue()).append(i.type().stringValue()).append(' ').append(prior).append('\n');
        }
        if (e instanceof Instruction op)
          prior = e instanceof ConstantInstruction k && k.constantValue() instanceof Integer n ? n.toString()
              : op.opcode().name();
      }
    }
    System.out.print(lines);
  }
}
