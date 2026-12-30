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
  private static final String SHIP = "com/fs/starfarer/combat/entities/Ship";
  private static final String UTILS = "com/fs/starfarer/prototype/Utils";
  private static final String INTERVAL = "com/fs/starfarer/api/util/IntervalUtil";
  private static final String QUEUE = "arc/plugin/RunnableQueuePlugin";
  private static final String SURROUND = "data/combat/AI/FSD_SurroundAI";
  private static final String SHARDS = "com/fs/starfarer/api/impl/hullmods/ShardSpawner";
  private static final String TESSELATOR = "com/fs/starfarer/util/Tesselator";
  private static final String RIFT = "com/fs/starfarer/api/impl/combat/RiftBeamEffect";
  private static final String SHOCK = "com/fs/starfarer/api/impl/combat/ShockRepeaterOnFireEffect";
  private static final String DISRUPTOR = "com/fs/starfarer/api/impl/combat/RealityDisruptorChargeGlow";
  // RC10 EmpArcVisual.graphic. Segment count depends on the arc length.
  private static final String ARC_GRAPHIC = "com/fs/starfarer/combat/systems/O0" + "O".repeat(254) + "$oo";
  private static final String ADVANCE = "(FLjava/util/List;)V";
  private static final String EXPLOSION = "com/fs/starfarer/api/loading/DamagingExplosionSpec";
  private static final String SHIP_SPEC = "(Lcom/fs/starfarer/api/combat/ShipAPI;)L" + EXPLOSION + ";";
  private static final String MISSILE_FACTORY = "com/fs/starfarer/loading/specs/ifsuper";
  private static final String MAKE_MISSILE = "(L" + SHIP + ";Lcom/fs/starfarer/combat/systems/Q;"
      + "Lcom/fs/starfarer/loading/specs/h;Lorg/lwjgl/util/vector/Vector2f;FLorg/lwjgl/util/vector/Vector2f;)"
      + "Lcom/fs/starfarer/combat/entities/Missile;";
  private static volatile boolean shipDamage, randomSign, explosionDamage;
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

  static void resources(List<String> jars) throws IOException {
    ScriptHierarchy.resources(jars);
    // RC10 can otherwise define Ship recursively during another transformation, bypassing
    // this transformer. Define these classes on the normal load path without initializing them.
    try {
      for (String target : List.of(SHIP, UTILS, EXPLOSION))
        Class.forName(target.replace('/', '.'), false, ClassLoader.getSystemClassLoader());
    } catch (ClassNotFoundException e) {
      throw new IOException("Missing RC10 RNG target", e);
    }
    check();
    if (!shipDamage || !randomSign || !explosionDamage)
      throw new IllegalStateException("Incomplete RC10 RNG hooks: Ship.applyDamageInner=" + shipDamage + ", Utils sign="
          + randomSign + ", explosionSpecForShip=" + explosionDamage);
  }

  static void check() {
    if (failure != null) throw new IllegalStateException("Simulation RNG instrumentation failed", failure);
  }

  private static SimulationRandom.Domain domain(String name) {
    return switch (name) {
      case UTILS -> SimulationRandom.Domain.SIGN;
      case EXPLOSION -> SimulationRandom.Domain.SHIP_EXPLOSION;
      case MISSILE_FACTORY -> SimulationRandom.Domain.BOMB_DRIFT;
      case INTERVAL -> SimulationRandom.Domain.TIMER;
      case "com/fs/starfarer/api/util/WeightedRandomPicker" -> SimulationRandom.Domain.PICKER;
      case "org/histidine/chatter/combat/ChatterCombatPlugin" -> SimulationRandom.Domain.CHATTER;
      case "org/dark/graphics/plugins/ArcEffectOnOverload" -> SimulationRandom.Domain.ARC;
      case "org/dark/graphics/plugins/WeaponDamageSmoke" -> SimulationRandom.Domain.SMOKE;
      case "org/dark/graphics/plugins/ShipDestructionEffects" -> SimulationRandom.Domain.DESTRUCTION;
      case "com/fs/starfarer/api/impl/hullmods/StealthMinefield" -> SimulationRandom.Domain.MINE;
      case SHARDS, SHARDS + "$ShardSpawnerData", SHARDS + "$ShardFadeInPlugin" -> SimulationRandom.Domain.SHARD;
      // Particle draws must not affect shard timing, composition or initial facing.
      case SHARDS + "$1" -> SimulationRandom.Domain.SHARD_FX;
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
    if (name.startsWith("com/fs/graphics/") || name.startsWith("com/fs/starfarer/renderers/"))
      return SimulationRandom.Domain.RENDER;
    if (name.startsWith("com/fs/starfarer/combat/ai/")) return SimulationRandom.Domain.AI;
    if (name.startsWith("com/fs/starfarer/combat/systems/") || name.startsWith("com/fs/starfarer/api/impl/combat/"))
      return SimulationRandom.Domain.WEAPON;
    if (name.startsWith("com/fs/starfarer/combat/") || name.startsWith("com/fs/starfarer/api/util/")
        || name.startsWith("com/fs/starfarer/util/") || name.startsWith("com/fs/util/"))
      return SimulationRandom.Domain.ENGINE;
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
              if (!patch(b, e, domain, LAZY, method)) b.with(e);
            }));
        added++;
      }
    }
    if (added != 5) throw new IllegalStateException("Unsupported LazyLib random helpers");
  }

  private static void draw(CodeBuilder b, SimulationRandom.Domain domain, String owner, String method) {
    if (SimulationRandom.TRACE_LIMIT > 0 && domain == SimulationRandom.Domain.WEAPON)
      b.ldc(owner + "." + method).invokestatic(HERE, "weaponDraw", sig("(Ljava/lang/String;)V"));
    if (SimulationRandom.TRACE_TIMERS > 0 && owner.equals(INTERVAL)) {
      for (String field : List.of("minInterval", "maxInterval", "currInterval", "elapsed"))
        b.aload(0).getfield(ClassDesc.ofInternalName(INTERVAL), field, java.lang.constant.ConstantDescs.CD_float);
      b.ldc(method).invokestatic(HERE, "intervalDraw", sig("(FFFFLjava/lang/String;)V"));
    }
    b.ldc(domain.ordinal()).invokestatic(HERE, "draw", sig("(I)D"));
  }

  // CampaignRandomCalls already handled the shared sites. Retain its exact call and
  // consumer key outside battle. The constructor still has a vanilla inactive branch,
  // and both LazyLib and Misc.genRandomSeed still expose the original source.
  private static boolean shared(CodeBuilder b, InvokeInstruction i, SimulationRandom.Domain domain, String owner,
      String method) {
    if ((i.name().equalsString("draw") || i.name().equalsString("libraryDraw"))
        && i.type().equalsString("(Ljava/lang/String;)D")) {
      b.invokestatic(HERE, "active", sig("()Z")).ifThenElse(yes -> draw(yes.pop(), domain, owner, method),
          no -> no.with(i));
    } else if (i.name().equalsString("shuffle") && i.type().equalsString("(Ljava/util/List;Ljava/lang/String;)V")) {
      b.invokestatic(HERE, "active", sig("()Z")).ifThenElse(
          yes -> yes.pop().ldc(domain.ordinal()).invokestatic(HERE, "shuffle", sig("(Ljava/util/List;I)V")),
          no -> no.with(i));
    } else if (owner.equals(MISC) && method.equals("genUID") && i.name().equalsString("gameId")
        && i.type().equalsString("()Ljava/util/UUID;")) {
          b.invokestatic(HERE, "active", sig("()Z")).ifThenElse(yes -> yes.invokestatic(HERE, "gameId", i.typeSymbol()),
              no -> no.with(i));
        } else
      return false;
    return true;
  }

  private static boolean patch(CodeBuilder b, CodeElement e, SimulationRandom.Domain domain, String owner,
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
      if (SimulationRandom.ENCOUNTER && target.equals("CampaignRandom")) return shared(b, i, domain, owner, method);
      // These points feed spawnMine (Rift) or spawnEmpArcVisual (Shock, Disruptor).
      // Select RC10's explicit-Random overload, leaving the shared Misc.random alone.
      if ((owner.equals(RIFT) || owner.equals(SHOCK) || owner.equals(DISRUPTOR)) && method.equals("pickNoTargetDest")
          && target.equals(MISC) && i.name().equalsString("getPointWithinRadius")
          && i.type().equalsString("(Lorg/lwjgl/util/vector/Vector2f;F)Lorg/lwjgl/util/vector/Vector2f;")) {
        var which = owner.equals(RIFT) ? SimulationRandom.Domain.RIFT_OFFSET : SimulationRandom.Domain.ARC_ENDPOINT;
        b.invokestatic(HERE, "active", sig("()Z")).ifThenElse(
            yes -> yes.ldc(which.ordinal()).invokestatic(HERE, "stream", sig("(I)Ljava/util/Random;")).invokestatic(
                ClassDesc.ofInternalName(MISC), "getPointWithinRadius", i.typeSymbol().insertParameterTypes(2, RANDOM)),
            no -> no.with(i));
        return true;
      }
      if (target.equals(MISC) && i.name().equalsString("genRandomSeed") && i.type().equalsString("()J")) {
        b.with(i);
        if (SimulationRandom.TRACE_STREAMS && domain == SimulationRandom.Domain.MOD)
          b.ldc(owner + "." + method + "/genRandomSeed").invokestatic(HERE, "traceModSeed",
              sig("(Ljava/lang/String;)V"));
        b.ldc(domain.ordinal()).invokestatic(HERE, "gameSeed", sig("(JI)J"));
        return true;
      }
      if (target.equals(LAZY) && lazyMethod(i.name().stringValue(), i.type().stringValue())
          && route(domain, i.name().stringValue())) {
        b.invokestatic(ClassDesc.ofInternalName(LAZY), routedName(i.name().stringValue(), domain), i.typeSymbol());
        return true;
      }
      if (target.equals("java/lang/Math") && i.name().equalsString("random") && i.type().equalsString("()D")) {
        draw(b, domain, owner, method);
        return true;
      }
      if (target.equals("java/util/Collections") && i.name().equalsString("shuffle")
          && i.type().equalsString("(Ljava/util/List;)V")) {
        b.ldc(domain.ordinal()).invokestatic(HERE, "shuffle", sig("(Ljava/util/List;I)V"));
        return true;
      }
      if (owner.equals(MISC) && method.equals("genUID") && target.equals("java/util/UUID")
          && i.name().equalsString("randomUUID") && i.type().equalsString("()Ljava/util/UUID;")) {
        b.invokestatic(HERE, "gameId", sig("()Ljava/util/UUID;"));
        return true;
      }
    }
    if (!method.equals("<clinit>") && i.opcode() == Opcode.INVOKESPECIAL && target.equals("java/util/Random")
        && i.name().equalsString("<init>") && i.type().equalsString("()V")) {
      if (SimulationRandom.TRACE_STREAMS && domain == SimulationRandom.Domain.MOD)
        b.ldc(owner + "." + method + "/new").invokestatic(HERE, "traceModSeed", sig("(Ljava/lang/String;)V"));
      b.invokestatic(HERE, "active", sig("()Z")).ifThenElse(yes -> yes.ldc(domain.ordinal())
          .invokestatic(HERE, "nextSeed", sig("(I)J")).invokespecial(RANDOM, "<init>", sig("(J)V")), no -> no.with(i));
      return true;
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
    return false;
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
    var domain = domain(name);
    boolean trace = SimulationRandom.TRACE_TIMERS > 0 && !name.equals(INTERVAL)
        && (domain != null || name.startsWith("com/genir/aitweaks/") || name.startsWith("data/")
            || name.equals("com/fs/starfarer/api/impl/hullmods/MissileAutoloader$MissileAutoloaderData")
            || name.equals("com/fs/starfarer/api/impl/hullmods/PeriodicMissileReload$PeriodicMissileReloadData")
            || loader != ClassLoader.getSystemClassLoader() && loader != ClassLoader.getPlatformClassLoader());
    boolean rig = name.equals(SimulationRandomVisuals.RIG) || name.equals(SimulationRandomVisuals.LINE);
    if (domain == null && !trace && !rig) return null;
    try {
      var cf = ScriptHierarchy.reader(loader);
      var model = cf.parse(input);
      if (rig) {
        var result = SimulationRandomVisuals.rig(cf, model, name);
        classes.incrementAndGet();
        return result;
      }
      boolean relevant = QUEUE.equals(name) || SHOCK.equals(name);
      for (var entry : model.constantPool()) {
        if (entry instanceof Utf8Entry u && ((trace && u.equalsString(INTERVAL))
            || domain != null && (SimulationRandom.ENCOUNTER && u.equalsString("CampaignRandom")
                || u.equalsString("random") || u.equalsString("shuffle") || u.equalsString("java/util/Random")
                || u.equalsString("kotlin/random/Random") || u.equalsString("kotlin/random/Random$Default")
                || u.equalsString("genRandomSeed") || u.equalsString("randomUUID") || u.equalsString(LAZY)))) {
          relevant = true;
          break;
        }
      }
      if (!relevant) return null;
      boolean[] edited = {false};
      int[] glow = name.equals("com/fs/starfarer/combat/entities/G$Oo") ? new int[1] : null;
      int[] queueReads = {0};
      int[] surround = SURROUND.equals(name) ? new int[2] : null;
      int[] splitReads = {0};
      int[] coordsSeeds = COORDS.equals(name) ? new int[1] : null;
      int[] explosionSeeds = PROJECTILE_FX.equals(name) ? new int[1] : null;
      var plan = ClassTransform.transformingMethods((mb, element) -> {
        if (!(element instanceof CodeModel body)) {
          mb.with(element);
          return;
        }
        String method = body.parent().orElseThrow().methodName().stringValue();
        // MissileAI.updateCourseOffset uses a separate random sign after the AI draw.
        if (!targetMethod(domain, method, body)) {
          mb.with(element);
          return;
        }
        var lane = methodDomain(name, method, body, domain);
        boolean excelsior = excelsiorPick(name, method, body);
        boolean engineGlow = glow != null && method.equals("<init>")
            && body.parent().orElseThrow().methodType().equalsString("(Lcom/fs/starfarer/combat/entities/G;)V");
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
        mb.transformCode(body, new CodeTransform() {
          boolean direct;
          int intervalSite;
          @Override
          public void accept(CodeBuilder b, CodeElement e) {
            if (engineGlow && calls(e, "java/lang/Math", "random", "()D")) {
              glow[0]++;
              b.invokestatic(HERE, "engineGlowPhase", sig("()D"));
              edited[0] = true;
              return;
            }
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
            // The normal RC10 split path shares a static Random between the cutting
            // line, edge offsets and midpoint displacement. Never replace the field.
            if (TESSELATOR.equals(name) && method.equals("super") && e instanceof FieldInstruction f
                && f.opcode() == Opcode.GETSTATIC && f.owner().asInternalName().equals(TESSELATOR)
                && f.name().equalsString("class") && f.type().equalsString("Ljava/util/Random;")) {
              b.with(f).invokestatic(HERE, "splitSource", sig("(Ljava/util/Random;)Ljava/util/Random;"));
              splitReads[0]++;
              edited[0] = true;
              direct = false;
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
            if (trace && e instanceof InvokeInstruction timer && timer.owner().asInternalName().equals(INTERVAL)
                && switch (timer.name().stringValue()) {
                  case "<init>", "advance", "nextInterval", "randomize", "setInterval" -> true;
                  default -> false;
                }) {
              var site = name + "." + method + body.parent().orElseThrow().methodType().stringValue() + "@"
                  + (++intervalSite) + "/" + timer.name().stringValue();
              var descriptor = sig("(Ljava/lang/String;)V");
              b.ldc(site).invokestatic(HERE, "intervalCaller", descriptor).with(e).aconst_null().invokestatic(HERE,
                  "intervalCaller", descriptor);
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
            if (lane != null && patch(b, e, lane, name, method)) edited[0] = true;
            else b.with(e);
          }
        });
      });
      if (name.equals(LAZY)) plan = plan.andThen(ClassTransform.endHandler(b -> routeLibrary(b, model)));
      byte[] result = cf.transformClass(model, plan);
      if (MISSILE_FACTORY.equals(name) && draws(cf.parse(result), "super", MAKE_MISSILE) != 1)
        throw new IllegalStateException("Expected one RC10 bomb launch direction");
      if (glow != null && glow[0] != 1) throw new IllegalStateException("Expected one RC10 engine glow phase");
      if (coordsSeeds != null && coordsSeeds[0] != 1)
        throw new IllegalStateException("Expected one Hydrofoil coordinate table RNG, got " + coordsSeeds[0]);
      if (explosionSeeds != null && explosionSeeds[0] != 1)
        throw new IllegalStateException("Expected one Hydrofoil explosion RNG, got " + explosionSeeds[0]);
      if (QUEUE.equals(name) && queueReads[0] != 2)
        throw new IllegalStateException("Expected both ARC clock reads in advance, got " + queueReads[0]);
      if (surround != null && (surround[0] != 1 || surround[1] != 1))
        throw new IllegalStateException("Expected Farsight warhead and target identity reads");
      if (TESSELATOR.equals(name) && splitReads[0] != 3)
        throw new IllegalStateException("Expected three RC10 Tesselator random reads, got " + splitReads[0]);
      if (!edited[0]) return null;
      if (loader == ClassLoader.getSystemClassLoader()) {
        if (name.equals(SHIP)) shipDamage = draws(cf.parse(result), "applyDamageInner",
            "(Lorg/lwjgl/util/vector/Vector2f;Lcom/fs/starfarer/combat/E/F;ZZFLjava/lang/Object;)"
                + "Lcom/fs/starfarer/combat/entities/ship/oOoO;") == 4;
        if (name.equals(UTILS)) randomSign = draws(cf.parse(result), "Ò00000", "()F") == 1;
        if (name.equals(EXPLOSION)) explosionDamage = draws(cf.parse(result), "explosionSpecForShip", SHIP_SPEC) == 1;
      }
      if (TRACE_SITES) traceSites(name, cf.parse(result));
      classes.incrementAndGet();
      return result;
    } catch (RuntimeException | LinkageError problem) {
      failure = new IllegalStateException(name, problem);
      failure.printStackTrace();
      return null;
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
    if (ARC_GRAPHIC.equals(name) && method.equals("super")
        && body.parent().orElseThrow().methodType().equalsString("(Ljava/util/List;Z)V"))
      return SimulationRandom.Domain.ARC_GEOMETRY;
    if (DISRUPTOR.equals(name) && method.equals("pickNoTargetDest")) return SimulationRandom.Domain.ARC_ENDPOINT;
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
      case SIGN -> method.equals("Ò00000") && type.equalsString("()F");
      case SHIP_EXPLOSION -> method.equals("explosionSpecForShip") && type.equalsString(SHIP_SPEC);
      // BOMB and BOMB_WITH_SLOW add a random vector only when no mod overrides missile AI.
      case BOMB_DRIFT -> method.equals("super") && type.equalsString(MAKE_MISSILE);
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

  private static int draws(ClassModel model, String method, String descriptor) {
    int calls = 0;
    for (var m : model.methods()) {
      if (!m.methodName().equalsString(method) || !m.methodType().equalsString(descriptor) || m.code().isEmpty())
        continue;
      for (var e : m.code().get()) {
        if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC && i.owner().asSymbol().equals(HERE)
            && i.name().equalsString("draw") && i.type().equalsString("(I)D"))
          calls++;
      }
    }
    return calls;
  }
}
