import com.starsector.prepatcher.headless.core.Rc10RandomCalls;
import com.starsector.prepatcher.headless.core.ScriptHierarchy;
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
  private static final String QUEUE = "arc/plugin/RunnableQueuePlugin";
  private static final String SURROUND = "data/combat/AI/FSD_SurroundAI";
  private static final String ADVANCE = "(FLjava/util/List;)V";
  private static final String MISC = "com/fs/starfarer/api/util/Misc";
  private static final String LAZY = "org/lazywizard/lazylib/MathUtils";
  private static final String EXCELSIOR = "data/scripts/hullmods/SWP_ExcelsiorReactor";
  private static final String COORDS = "data/scripts/combat/hydrofoil/gunfx/PreComputedCoords";
  private static final String PROJECTILE_FX = "data/scripts/combat/hydrofoil/gunfx/PreComputedProjectileExplosion";
  private static final String SPLINTER = "data/scripts/plugins/VayraSplinterPlugin";
  private static final String STAKE = "data/scripts/everyframe/bbplus_StakeDriverPlugin";
  private static final String RANGE = "getRandomNumberInRange";
  private static final String CIRCLE = "getRandomPointInCircle";
  private static final String AI = "com/genir/aitweaks/core/shipai/";
  private static final ClassDesc HERE = ClassDesc.of("SimulationRandom");
  private static final ClassDesc RANDOM = ClassDesc.of("java.util.Random");
  static final AtomicInteger classes = new AtomicInteger();
  private static volatile Throwable failure;

  private static final GameCalls GAME = new GameCalls();

  static void resources(List<String> jars) throws IOException {
    GAME.resources(jars);
    check();
  }

  static void check() {
    if (failure != null) throw new IllegalStateException("Simulation RNG instrumentation failed", failure);
  }

  private static SimulationRandom.Domain domain(String name) {
    return switch (name) {
      case "org/histidine/chatter/combat/ChatterCombatPlugin" -> SimulationRandom.Domain.CHATTER;
      case "org/dark/graphics/plugins/ArcEffectOnOverload" -> SimulationRandom.Domain.ARC;
      case "org/dark/graphics/plugins/WeaponDamageSmoke" -> SimulationRandom.Domain.SMOKE;
      case "org/dark/graphics/plugins/ShipDestructionEffects" -> SimulationRandom.Domain.DESTRUCTION;
      case "org/magiclib/plugins/MagicTrailPlugin", "org/magiclib/plugins/MagicAutoTrails",
          "data/scripts/plugins/MagicTrailPlugin", "data/scripts/plugins/MagicAutoTrails" ->
        SimulationRandom.Domain.TRAIL;
      case "data/scripts/weapons/AL_OverloadCannonEveryFrameEffect" -> SimulationRandom.Domain.OVERLOAD;
      case "data/weapons/Jadeite_slip_beam" -> SimulationRandom.Domain.JADEITE_SLIP;
      case "data/weapons/Jadeite_stone" -> SimulationRandom.Domain.JADEITE_STONE;
      case "data/hullmods/Jadeite_self_charge" -> SimulationRandom.Domain.JADEITE_CHARGE;
      case "data/hullmods/JadeiteDefensivePlating$JadeitePlatingScript" -> SimulationRandom.Domain.JADEITE_PLATING;
      case "data/hullmods/Jadeite_amor" -> SimulationRandom.Domain.JADEITE_ARMOR;
      case "data/hullmods/Jadeite_fire" -> SimulationRandom.Domain.JADEITE_FIRE;
      case "data/shipsystems/scripts/FDS_QuantumGeneratorScript" -> SimulationRandom.Domain.FDS_QUANTUM;
      case LAZY -> SimulationRandom.Domain.LAZY;
      case AI + "global/ProjectileTracker" -> SimulationRandom.Domain.TRACKER;
      case AI + "VentModule" -> SimulationRandom.Domain.VENT;
      case AI + "movement/EngineController$Companion" -> SimulationRandom.Domain.STEERING;
      default -> group(name);
    };
  }

  private static SimulationRandom.Domain group(String name) {
    if (name.startsWith(AI) || name.startsWith("data/scripts/ai/")) return SimulationRandom.Domain.MOD_AI;
    if (name.startsWith("org/dark/graphics/") || name.startsWith("org/magiclib/plugins/MagicTrail")
        || name.startsWith("data/scripts/combat/hydrofoil/rendering/"))
      return SimulationRandom.Domain.MOD_FX;
    if (name.startsWith("data/scripts/weapons/") || name.startsWith("org/niatahl/scalartech/weapons/"))
      return SimulationRandom.Domain.MOD_WEAPON;
    if (name.startsWith("data/scripts/") || name.startsWith("data/combat/") || name.startsWith("bcom/")
        || name.startsWith("arc/plugin/") || name.startsWith("org/niatahl/scalartech/shipsystems/")
        || name.startsWith("org/magiclib/"))
      return SimulationRandom.Domain.MOD;
    return null;
  }

  private static MethodTypeDesc sig(String desc) {
    return MethodTypeDesc.ofDescriptor(desc);
  }

  private static boolean lazyMethod(String method, String desc) {
    return (method.equals(RANGE) && desc.equals("(FF)F")) || (method.equals(CIRCLE)
        && desc.equals("(Lorg/lwjgl/util/vector/Vector2f;F)Lorg/lwjgl/util/vector/Vector2f;"));
  }

  private static boolean route(SimulationRandom.Domain domain, String method) {
    return switch (domain) {
      case ARC -> method.equals(RANGE);
      case TRAIL, OVERLOAD -> true;
      default -> false;
    };
  }

  private static String routedName(String method, SimulationRandom.Domain domain) {
    return method + "$simulation$" + domain.name();
  }

  private static void routeLibrary(ClassBuilder builder, ClassModel model) {
    // Keep LazyLib's own floating-point, range and FastTrig code. The additional methods
    // change only reads immediately consumed by nextFloat/nextDouble, never the static field.
    int added = 0;
    for (var m : model.methods()) {
      String method = m.methodName().stringValue();
      if (!lazyMethod(method, m.methodType().stringValue())) continue;
      for (var domain : SimulationRandom.Domain.values()) {
        if (!route(domain, method)) continue;
        builder.withMethod(routedName(method, domain), m.methodTypeSymbol(),
            ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_SYNTHETIC,
            mb -> mb.transformCode(m.code().orElseThrow(), (b, e) -> {
              if (!modCall(b, e, domain, LAZY, method)) b.with(e);
            }));
        added++;
      }
    }
    if (added != 5) throw new IllegalStateException("Unsupported LazyLib random helpers");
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

  private static boolean modCall(CodeBuilder b, CodeElement e, SimulationRandom.Domain domain, String owner,
      String method) {
    if (e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC) {
      if (owner.equals(LAZY) && f.owner().asInternalName().equals(LAZY) && f.name().equalsString("rng")
          && f.type().equalsString("Ljava/util/Random;") && method.startsWith("getRandom")
          && !method.equals("getRandom")) {
        b.with(f).ldc(domain.ordinal()).invokestatic(HERE, "lazy", sig("(Ljava/util/Random;I)Ljava/util/Random;"));
        return true;
      }
      if (domain == SimulationRandom.Domain.TRACKER && method.equals("garbageCollection")
          && f.owner().asInternalName().equals("kotlin/random/Random") && f.name().equalsString("Default")
          && f.type().equalsString("Lkotlin/random/Random$Default;")) {
        b.with(f).invokestatic(HERE, "active", sig("()Z")).ifThenElse(
            yes -> yes.pop().ldc(domain.ordinal()).invokestatic(HERE, "stream", sig("(I)Ljava/util/Random;"))
                .invokestatic(ClassDesc.of("kotlin.random.PlatformRandomKt"), "asKotlinRandom",
                    sig("(Ljava/util/Random;)Lkotlin/random/Random;")),
            no -> no.checkcast(ClassDesc.of("kotlin.random.Random")));
        return true;
      }
    }
    if (!(e instanceof InvokeInstruction i)) return false;
    String target = i.owner().asInternalName();
    if (i.opcode() == Opcode.INVOKESTATIC) {
      if (target.equals(LAZY) && lazyMethod(i.name().stringValue(), i.type().stringValue())
          && route(domain, i.name().stringValue())) {
        b.invokestatic(ClassDesc.ofInternalName(LAZY), routedName(i.name().stringValue(), domain), i.typeSymbol());
        return true;
      }
    }
    if (((domain == SimulationRandom.Domain.VENT && method.equals("advance"))
        || (domain == SimulationRandom.Domain.STEERING && method.equals("shouldAccelerate")))
        && i.opcode() == Opcode.INVOKEVIRTUAL && target.equals("kotlin/random/Random$Default")
        && i.name().equalsString("nextFloat") && i.type().equalsString("()F")) {
      b.invokestatic(HERE, "active", sig("()Z")).ifThenElse(yes -> yes.pop().ldc(domain.ordinal())
          .invokestatic(HERE, "stream", sig("(I)Ljava/util/Random;")).invokevirtual(RANDOM, "nextFloat", sig("()F")),
          no -> no.with(i));
      return true;
    }
    return GAME.patch(b, i, domain.ordinal(), owner, method);
  }

  private static boolean calls(CodeElement e, String owner, String name, String descriptor) {
    return e instanceof InvokeInstruction i && i.owner().asInternalName().equals(owner) && i.name().equalsString(name)
        && i.type().equalsString(descriptor);
  }

  // Both keys are string concatenations with the hash of parameter 1 (missile or target).
  private static void verifySurroundKey(CodeModel body, boolean launch) {
    var code = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    for (int i = 2; i + 1 < code.size(); i++) {
      if (!calls(code.get(i), "java/lang/Object", "hashCode", "()I")) continue;
      boolean prefix = launch
          ? calls(code.get(i - 2), "com/fs/starfarer/api/combat/MissileAPI", "getProjectileSpecId",
              "()Ljava/lang/String;")
          : code.get(i - 2) instanceof FieldInstruction f && f.opcode() == Opcode.GETFIELD
              && f.owner().asInternalName().equals(SURROUND) && f.name().equalsString("missileId");
      if (prefix && code.get(i - 1).opcode() == Opcode.ALOAD_1
          && code.get(i + 1) instanceof InvokeDynamicInstruction concat
          && concat.type().equalsString("(Ljava/lang/String;I)Ljava/lang/String;"))
        return;
    }
    throw new IllegalStateException("Unexpected Farsight missile key");
  }

  // Venting: enemies.get(MathUtils.getRandom().nextInt(enemies.size())). Retain both
  // list reads, LazyLib's RNG accessor, the range check and the original candidate order.
  private static boolean excelsiorPick(String name, String method, CodeModel body) {
    if (!name.equals(EXCELSIOR) || !method.equals("advanceInCombat")
        || !body.parent().orElseThrow().methodType().equalsString("(Lcom/fs/starfarer/api/combat/ShipAPI;F)V"))
      return false;
    var code = body.elementStream().filter(Instruction.class::isInstance).toList();
    int matches = 0;
    for (int i = 0; i < code.size(); i++) {
      if (!calls(code.get(i), "java/util/Random", "nextInt", "(I)I")) continue;
      if (i < 4 || i + 1 >= code.size() || !(code.get(i - 4) instanceof LoadInstruction list)
          || !calls(code.get(i - 3), LAZY, "getRandom", "()Ljava/util/Random;")
          || !(code.get(i - 2) instanceof LoadInstruction same) || list.slot() != same.slot()
          || !calls(code.get(i - 1), "java/util/List", "size", "()I")
          || !calls(code.get(i + 1), "java/util/List", "get", "(I)Ljava/lang/Object;"))
        throw new IllegalStateException("Unexpected Excelsior target selection");
      matches++;
    }
    if (matches != 1) throw new IllegalStateException("Expected one Excelsior target selection, got " + matches);
    return true;
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain pd, byte[] input) {
    if (name == null || loader == null || previous != null && !SimulationRandom.ENCOUNTER) return null;
    if (name.contains("AL_ApproLightFluxStats") || name.contains("StingerOnHitEffect")
        || name.equals("com/fs/starfarer/renderers/damage/DebrisParticleSystem"))
      return null;
    try {
      var result = GAME.rewrite(loader, name, input);
      if (result != null) {
        if (TRACE_SITES && !name.equals(SimulationRandomVisuals.RIG) && !name.equals(SimulationRandomVisuals.LINE))
          traceSites(name, ClassFile.of().parse(result));
        classes.incrementAndGet();
      }
      return result;
    } catch (RuntimeException | LinkageError problem) {
      failure = new IllegalStateException(name, problem);
      failure.printStackTrace();
      return null;
    }
  }

  // The host keeps its v16 slots, diagnostics and the campaign's inactive branch.
  private static final class GameCalls extends Rc10RandomCalls {
    GameCalls() {
      super(HERE, SimulationRandom.Domain.class);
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
            yes -> yes.pop().ldc(slot).invokestatic(HERE, "shuffle", sig("(Ljava/util/List;I)V")),
            no -> no.with(i));
      } else if (owner.equals(MISC) && method.equals("genUID") && i.name().equalsString("gameId")
          && i.type().equalsString("()Ljava/util/UUID;")) {
        b.invokestatic(HERE, "active", sig("()Z")).ifThenElse(yes -> yes.invokestatic(HERE, "gameId", i.typeSymbol()),
            no -> no.with(i));
      } else return false;
      return true;
    }

    byte[] rewrite(ClassLoader loader, String name, byte[] input) {
      var channel = gameDomain(name);
      if (channel != null) return apply(loader, name, input, channel);
      var domain = SimulationRandomCalls.domain(name);
      boolean trace = SimulationRandom.TRACE_TIMERS > 0 && !name.equals(INTERVAL)
          && (domain != null || name.startsWith("com/genir/aitweaks/") || name.startsWith("data/")
              || name.equals("com/fs/starfarer/api/impl/hullmods/MissileAutoloader$MissileAutoloaderData")
              || name.equals("com/fs/starfarer/api/impl/hullmods/PeriodicMissileReload$PeriodicMissileReloadData")
              || loader != ClassLoader.getSystemClassLoader() && loader != ClassLoader.getPlatformClassLoader());
      boolean rig = name.equals(SimulationRandomVisuals.RIG) || name.equals(SimulationRandomVisuals.LINE);
      if (domain == null && !trace && !rig) return null;
      var cf = ScriptHierarchy.reader(loader);
      var model = cf.parse(input);
      if (rig) return SimulationRandomVisuals.rig(cf, model, name);
      boolean relevant = QUEUE.equals(name);
      for (var entry : model.constantPool()) {
        if (entry instanceof Utf8Entry u && ((trace && u.equalsString(INTERVAL))
            || domain != null && (relevant(u)
                || u.equalsString("kotlin/random/Random") || u.equalsString("kotlin/random/Random$Default")
                || u.equalsString(LAZY)))) {
          relevant = true;
          break;
        }
      }
      if (!relevant) return null;
      boolean[] edited = {false};
      int[] queueReads = {0};
      int[] surround = SURROUND.equals(name) ? new int[2] : null;
      int[] coordsSeeds = COORDS.equals(name) ? new int[1] : null;
      int[] explosionSeeds = PROJECTILE_FX.equals(name) ? new int[1] : null;
      var plan = ClassTransform.transformingMethods((mb, element) -> {
        if (!(element instanceof CodeModel body)) {
          mb.with(element);
          return;
        }
        String method = body.parent().orElseThrow().methodName().stringValue();
        if (!SimulationRandomCalls.targetMethod(domain, method, body)) {
          mb.with(element);
          return;
        }
        var lane = SimulationRandomCalls.methodDomain(name, method, body, domain);
        boolean excelsior = excelsiorPick(name, method, body);
        boolean coords = coordsSeeds != null && method.equals("<init>")
            && body.parent().orElseThrow().methodType().equalsString("(IFFFF)V");
        boolean explosion = explosionSeeds != null && method.equals("<init>") && body.parent().orElseThrow()
            .methodType().equalsString("(Ldata/scripts/combat/hydrofoil/settings/ExplodableProjectileParam;FF)V");
        boolean queue = QUEUE.equals(name) && method.equals("advance")
            && body.parent().orElseThrow().methodType().equalsString(ADVANCE);
        boolean launch = surround != null && method.equals("<init>") && body.parent().orElseThrow().methodType()
            .equalsString("(Lcom/fs/starfarer/api/combat/MissileAPI;Lcom/fs/starfarer/api/combat/ShipAPI;)V");
        boolean target = surround != null && method.equals("setTarget") && body.parent().orElseThrow().methodType()
            .equalsString("(Lcom/fs/starfarer/api/combat/CombatEntityAPI;)V");
        if (launch || target) verifySurroundKey(body, launch);
        CodeTransform code = new CodeTransform() {
          boolean direct;
          @Override
          public void accept(CodeBuilder b, CodeElement e) {
            if ((launch || target) && calls(e, "java/lang/Object", "hashCode", "()I")) {
              if (launch) b.aload(2).invokestatic(HERE, "surroundMissile",
                  sig("(Ljava/lang/Object;Lcom/fs/starfarer/api/combat/ShipAPI;)I"));
              else b.invokestatic(HERE, "surroundTarget", sig("(Ljava/lang/Object;)I"));
              surround[launch ? 0 : 1]++;
              edited[0] = true;
              return;
            }
            if (explosion && calls(e, "java/util/Random", "<init>", "()V")) {
              b.ldc(model.thisClass())
                  .invokestatic(ClassDesc.of("SimulationRandomVisuals"), "sampleSeed", sig("(Ljava/lang/Class;)J"))
                  .invokespecial(RANDOM, "<init>", sig("(J)V"));
              explosionSeeds[0]++;
              edited[0] = true;
              return;
            }
            if (coords && calls(e, "java/util/Random", "<init>", "()V")) {
              b.invokestatic(HERE, "active", sig("()Z"))
                  .ifThenElse(yes -> yes.iload(1).fload(2).fload(3).fload(4).fload(5)
                      .invokestatic(HERE, "hydrofoilCoords", sig("(IFFFF)J"))
                      .invokespecial(RANDOM, "<init>", sig("(J)V")), no -> no.with(e));
              coordsSeeds[0]++;
              edited[0] = true;
              return;
            }
            if (excelsior && calls(e, "java/util/Random", "nextInt", "(I)I")) {
              b.invokestatic(HERE, "excelsiorTarget", sig("(Ljava/util/Random;I)I"));
              edited[0] = true;
              return;
            }
            if (queue && e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC
                && f.owner().asInternalName().equals(QUEUE) && f.name().equalsString("interval")
                && f.type().equalsString("L" + INTERVAL + ";")) {
              b.with(f).invokestatic(HERE, "queueClock", sig("(L" + INTERVAL + ";)L" + INTERVAL + ";"));
              queueReads[0]++;
              edited[0] = true;
              direct = false;
              return;
            }
            // Only AL's getRandom().nextFloat(). Replacing getRandom() itself
            // could leak a battle-local stream to a static cache or another thread.
            if (direct && e instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKEVIRTUAL
                && call.owner().asInternalName().equals("java/util/Random") && call.name().equalsString("nextFloat")
                && call.type().equalsString("()F")) {
              b.ldc(lane.ordinal()).invokestatic(HERE, "lazy", sig("(Ljava/util/Random;I)Ljava/util/Random;"));
              edited[0] = true;
            }
            direct = lane == SimulationRandom.Domain.OVERLOAD && method.equals("advance")
                && e instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKESTATIC
                && call.owner().asInternalName().equals(LAZY) && call.name().equalsString("getRandom")
                && call.type().equalsString("()Ljava/util/Random;");
            if (lane != null && modCall(b, e, lane, name, method)) edited[0] = true;
            else b.with(e);
          }
        };
        mb.transformCode(body, trace ? timers(name, body, code, edited) : code);
      });
      if (name.equals(LAZY)) plan = plan.andThen(ClassTransform.endHandler(b -> routeLibrary(b, model)));
      byte[] result = cf.transformClass(model, plan);
      if (coordsSeeds != null && coordsSeeds[0] != 1)
        throw new IllegalStateException("Expected one Hydrofoil coordinate table RNG, got " + coordsSeeds[0]);
      if (explosionSeeds != null && explosionSeeds[0] != 1)
        throw new IllegalStateException("Expected one Hydrofoil explosion RNG, got " + explosionSeeds[0]);
      if (QUEUE.equals(name) && queueReads[0] != 2)
        throw new IllegalStateException("Expected both ARC clock reads in advance, got " + queueReads[0]);
      if (surround != null && (surround[0] != 1 || surround[1] != 1))
        throw new IllegalStateException("Expected Farsight warhead and target identity reads");
      return edited[0] ? result : null;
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

  private static SimulationRandom.Domain methodDomain(String name, String method, CodeModel body,
      SimulationRandom.Domain domain) {
    if (STAKE.equals(name) && method.equals("emitArcs")
        && body.parent().orElseThrow().methodType().equalsString("(Lcom/fs/starfarer/api/combat/ShipAPI;)V"))
      return SimulationRandom.Domain.STAKE_ARC;
    if (!SPLINTER.equals(name)) return domain;
    return switch (method) {
      case "emitArcs" -> SimulationRandom.Domain.SPLINTER_ARC;
      case "renderSprite" -> body.parent().orElseThrow().methodType()
          .equalsString("(Lcom/fs/starfarer/api/graphics/SpriteAPI;FFFFFLcom/fs/starfarer/api/combat/ShipAPI;)V")
              ? SimulationRandom.Domain.SPLINTER_ARC : domain;
      case "advance" -> SimulationRandom.Domain.SPLINTER_MUZZLE;
      default -> domain;
    };
  }

  private static boolean targetMethod(SimulationRandom.Domain domain, String method, CodeModel body) {
    var type = body.parent().orElseThrow().methodType();
    return switch (domain) {
      // The same Talc Lance roll triggers jitter and changes the target's angular velocity.
      case JADEITE_SLIP -> method.equals("advance") && type
          .equalsString("(FLcom/fs/starfarer/api/combat/CombatEngineAPI;Lcom/fs/starfarer/api/combat/BeamAPI;)V");
      case JADEITE_STONE -> method.equals("onFire") && type
          .equalsString("(Lcom/fs/starfarer/api/combat/DamagingProjectileAPI;Lcom/fs/starfarer/api/combat/WeaponAPI;"
              + "Lcom/fs/starfarer/api/combat/CombatEngineAPI;)V");
      case JADEITE_CHARGE, JADEITE_ARMOR, JADEITE_FIRE ->
        method.equals("advanceInCombat") && type.equalsString("(Lcom/fs/starfarer/api/combat/ShipAPI;F)V");
      case JADEITE_PLATING -> method.equals("modifyDamageTaken") && type.equalsString(
          "(Ljava/lang/Object;Lcom/fs/starfarer/api/combat/CombatEntityAPI;Lcom/fs/starfarer/api/combat/DamageAPI;"
              + "Lorg/lwjgl/util/vector/Vector2f;Z)Ljava/lang/String;");
      case FDS_QUANTUM -> method.equals("apply")
          && type.equalsString("(Lcom/fs/starfarer/api/combat/MutableShipStatsAPI;Ljava/lang/String;"
              + "Lcom/fs/starfarer/api/plugins/ShipSystemStatsScript$State;F)V");
      case null, default -> true;
    };
  }
}
