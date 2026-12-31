package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.Rc10RandomCalls;
import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.*;
import java.lang.classfile.constantpool.Utf8Entry;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.List;

/** The full profile extends the game transformer so shared calls are rewritten only once. */
public class ModRandomCalls extends Rc10RandomCalls {
  private static final String INTERVAL = "com/fs/starfarer/api/util/IntervalUtil";
  private static final String QUEUE = "arc/plugin/RunnableQueuePlugin";
  private static final String SURROUND = "data/combat/AI/FSD_SurroundAI";
  private static final String ADVANCE = "(FLjava/util/List;)V";
  private static final String LAZY = "org/lazywizard/lazylib/MathUtils";
  private static final String EXCELSIOR = "data/scripts/hullmods/SWP_ExcelsiorReactor";
  private static final String COORDS = "data/scripts/combat/hydrofoil/gunfx/PreComputedCoords";
  private static final String PROJECTILE_FX = "data/scripts/combat/hydrofoil/gunfx/PreComputedProjectileExplosion";
  private static final String SPLINTER = "data/scripts/plugins/VayraSplinterPlugin";
  private static final String STAKE = "data/scripts/everyframe/bbplus_StakeDriverPlugin";
  private static final String RANGE = "getRandomNumberInRange";
  private static final String CIRCLE = "getRandomPointInCircle";
  private static final String AI = "com/genir/aitweaks/core/shipai/";
  private static final ClassDesc RANDOM = ClassDesc.of("java.util.Random");

  public ModRandomCalls() {
    this(ModRandom.class.describeConstable().orElseThrow());
  }

  protected ModRandomCalls(ClassDesc runtime) {
    super(runtime, ModRandom.Domain.class);
  }

  protected boolean traceTimers(ClassLoader loader, String name, boolean classified) {
    return false;
  }

  private static boolean weaponScripts(String name) {
    return name.startsWith("originem/al/scripts/weapons/") || name.startsWith("originem/al/scripts/plugins/")
        || name.startsWith("originem/al/scripts/utils/") || name.equals("originem/utils/al/MyMath");
  }

  private static ModRandom.Domain domain(String name) {
    if (weaponScripts(name)) return ModRandom.Domain.MOD_WEAPON;
    return switch (name) {
      case "org/histidine/chatter/combat/ChatterCombatPlugin" -> ModRandom.Domain.CHATTER;
      case "org/dark/graphics/plugins/ArcEffectOnOverload" -> ModRandom.Domain.ARC;
      case "org/dark/graphics/plugins/WeaponDamageSmoke" -> ModRandom.Domain.SMOKE;
      case "org/dark/graphics/plugins/ShipDestructionEffects" -> ModRandom.Domain.DESTRUCTION;
      case "org/magiclib/plugins/MagicTrailPlugin", "org/magiclib/plugins/MagicAutoTrails",
          "data/scripts/plugins/MagicTrailPlugin", "data/scripts/plugins/MagicAutoTrails" ->
        ModRandom.Domain.TRAIL;
      case "data/scripts/weapons/AL_OverloadCannonEveryFrameEffect" -> ModRandom.Domain.OVERLOAD;
      case "originem/al/hullmods/AL_DeuStove" -> ModRandom.Domain.DEU_RING;
      case "data/weapons/Jadeite_slip_beam" -> ModRandom.Domain.JADEITE_SLIP;
      case "data/weapons/Jadeite_stone" -> ModRandom.Domain.JADEITE_STONE;
      case "data/hullmods/Jadeite_self_charge" -> ModRandom.Domain.JADEITE_CHARGE;
      case "data/hullmods/JadeiteDefensivePlating$JadeitePlatingScript" -> ModRandom.Domain.JADEITE_PLATING;
      case "data/hullmods/Jadeite_amor" -> ModRandom.Domain.JADEITE_ARMOR;
      case "data/hullmods/Jadeite_fire" -> ModRandom.Domain.JADEITE_FIRE;
      case "data/shipsystems/scripts/FDS_QuantumGeneratorScript" -> ModRandom.Domain.FDS_QUANTUM;
      case LAZY -> ModRandom.Domain.LAZY;
      case AI + "global/ProjectileTracker" -> ModRandom.Domain.TRACKER;
      case AI + "VentModule" -> ModRandom.Domain.VENT;
      case AI + "movement/EngineController$Companion" -> ModRandom.Domain.STEERING;
      default -> group(name);
    };
  }

  private static ModRandom.Domain group(String name) {
    if (name.startsWith(AI) || name.startsWith("data/scripts/ai/")) return ModRandom.Domain.MOD_AI;
    if (name.startsWith("org/dark/graphics/") || name.startsWith("org/magiclib/plugins/MagicTrail")
        || name.startsWith("data/scripts/combat/hydrofoil/rendering/"))
      return ModRandom.Domain.MOD_FX;
    if (name.startsWith("data/scripts/weapons/") || name.startsWith("org/niatahl/scalartech/weapons/"))
      return ModRandom.Domain.MOD_WEAPON;
    if (name.startsWith("data/scripts/") || name.startsWith("data/combat/") || name.startsWith("bcom/")
        || name.startsWith("arc/plugin/") || name.startsWith("org/niatahl/scalartech/shipsystems/")
        || name.startsWith("org/magiclib/"))
      return ModRandom.Domain.MOD;
    return null;
  }

  private static MethodTypeDesc sig(String desc) {
    return MethodTypeDesc.ofDescriptor(desc);
  }

  private static boolean lazyMethod(String method, String desc) {
    return (method.equals(RANGE) && desc.equals("(FF)F")) || (method.equals(CIRCLE)
        && desc.equals("(Lorg/lwjgl/util/vector/Vector2f;F)Lorg/lwjgl/util/vector/Vector2f;"));
  }

  private static boolean route(ModRandom.Domain domain, String method) {
    return switch (domain) {
      case ARC -> method.equals(RANGE);
      case TRAIL, OVERLOAD -> true;
      default -> false;
    };
  }

  private static String routedName(String method, ModRandom.Domain domain) {
    return method + "$simulation$" + domain.name();
  }

  private void routeLibrary(ClassBuilder builder, ClassModel model) {
    // Keep LazyLib's own floating-point, range and FastTrig code. The additional methods
    // change only reads immediately consumed by nextFloat/nextDouble, never the static field.
    int added = 0;
    for (var m : model.methods()) {
      String method = m.methodName().stringValue();
      if (!lazyMethod(method, m.methodType().stringValue())) continue;
      for (var domain : ModRandom.Domain.values()) {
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

  // Only an uninterrupted new Random() immediately stored to this class's static final field.
  // Leave the original field, all aliases and any delegation (e.g. rollChance(float, Random)) intact.
  private static boolean defaultStore(ClassModel model, CodeElement e, int state) {
    return state == 3 && e instanceof FieldInstruction f && f.opcode() == Opcode.PUTSTATIC
        && f.owner().equals(model.thisClass()) && f.typeSymbol().equals(RANDOM)
        && model.fields().stream()
            .anyMatch(field -> field.fieldName().equals(f.name()) && field.fieldTypeSymbol().equals(RANDOM)
                && field.flags().has(java.lang.reflect.AccessFlag.STATIC)
                && field.flags().has(java.lang.reflect.AccessFlag.FINAL));
  }

  private boolean defaultDraw(CodeBuilder b, CodeElement e, int slot) {
    if (!(e instanceof InvokeInstruction i) || i.opcode() != Opcode.INVOKEVIRTUAL
        || !i.owner().asSymbol().equals(RANDOM))
      return false;
    boolean bounded = i.name().equalsString("nextInt") && i.type().equalsString("(I)I");
    if (!bounded && !switch (i.name().stringValue() + i.type().stringValue()) {
      case "nextBoolean()Z", "nextFloat()F", "nextDouble()D", "nextLong()J", "nextInt()I", "nextGaussian()D" -> true;
      default -> false;
    }) return false;
    if (bounded) b.swap();
    b.ldc(slot).invokestatic(runtime, "battleSource", sig("(Ljava/util/Random;I)Ljava/util/Random;"));
    if (bounded) b.swap();
    return true;
  }

  private boolean modCall(CodeBuilder b, CodeElement e, ModRandom.Domain domain, String owner, String method) {
    if (e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC) {
      if (owner.equals(LAZY) && f.owner().asInternalName().equals(LAZY) && f.name().equalsString("rng")
          && f.type().equalsString("Ljava/util/Random;") && method.startsWith("getRandom")
          && !method.equals("getRandom")) {
        b.with(f).ldc(domain.ordinal()).invokestatic(runtime, "lazy", sig("(Ljava/util/Random;I)Ljava/util/Random;"));
        return true;
      }
      if (domain == ModRandom.Domain.TRACKER && method.equals("garbageCollection")
          && f.owner().asInternalName().equals("kotlin/random/Random") && f.name().equalsString("Default")
          && f.type().equalsString("Lkotlin/random/Random$Default;")) {
        b.with(f).invokestatic(runtime, "active", sig("()Z")).ifThenElse(
            yes -> yes.pop().ldc(domain.ordinal()).invokestatic(runtime, "stream", sig("(I)Ljava/util/Random;"))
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
    if (((domain == ModRandom.Domain.VENT && method.equals("advance"))
        || (domain == ModRandom.Domain.STEERING && method.equals("shouldAccelerate")))
        && i.opcode() == Opcode.INVOKEVIRTUAL && target.equals("kotlin/random/Random$Default")
        && i.name().equalsString("nextFloat") && i.type().equalsString("()F")) {
      b.invokestatic(runtime, "active", sig("()Z")).ifThenElse(yes -> yes.pop().ldc(domain.ordinal())
          .invokestatic(runtime, "stream", sig("(I)Ljava/util/Random;")).invokevirtual(RANDOM, "nextFloat", sig("()F")),
          no -> no.with(i));
      return true;
    }
    return patch(b, i, domain.ordinal(), owner, method);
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

  /** Shared with hosts that add their own recording around the outgoing class. */
  @Override
  public final byte[] rewrite(ClassLoader loader, String name, byte[] input) {
    var mission = missionMethods(input);
    if (name.contains("AL_ApproLightFluxStats") || name.contains("StingerOnHitEffect")
        || name.equals("com/fs/starfarer/renderers/damage/DebrisParticleSystem"))
      return apply(loader, name, input, null, mission);
    var channel = gameDomain(name);
    if (channel != null) return apply(loader, name, input, channel, mission);
    var domain = ModRandomCalls.domain(name);
    if (domain == null && !mission.isEmpty()) return apply(loader, name, input, null, mission);
    boolean trace = traceTimers(loader, name, domain != null);
    boolean rig = name.equals(ModRandomVisuals.RIG) || name.equals(ModRandomVisuals.LINE);
    if (domain == null && !trace && !rig) return null;
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    if (rig) return ModRandomVisuals.rig(cf, model, name);
    boolean relevant = QUEUE.equals(name);
    for (var entry : model.constantPool()) {
      if (entry instanceof Utf8Entry u && ((trace && u.equalsString(INTERVAL))
          || domain != null && (relevant(u) || u.equalsString("kotlin/random/Random")
              || u.equalsString("kotlin/random/Random$Default") || u.equalsString(LAZY)))) {
        relevant = true;
        break;
      }
    }
    if (!relevant) return null;
    int[] ring = domain == ModRandom.Domain.DEU_RING ? new int[1] : null;
    boolean defaults = weaponScripts(name);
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
      var declaration = body.parent().orElseThrow();
      String method = declaration.methodName().stringValue();
      var selected = missionMethod(mission, declaration) ? ModRandom.Domain.ENGINE : domain;
      if (!ModRandomCalls.targetMethod(selected, method, body)) {
        mb.with(element);
        return;
      }
      var lane = ModRandomCalls.methodDomain(name, method, body, selected);
      boolean excelsior = excelsiorPick(name, method, body);
      boolean coords = coordsSeeds != null && method.equals("<init>")
          && body.parent().orElseThrow().methodType().equalsString("(IFFFF)V");
      boolean explosion = explosionSeeds != null && method.equals("<init>") && body.parent().orElseThrow().methodType()
          .equalsString("(Ldata/scripts/combat/hydrofoil/settings/ExplodableProjectileParam;FF)V");
      boolean queue = QUEUE.equals(name) && method.equals("advance")
          && body.parent().orElseThrow().methodType().equalsString(ADVANCE);
      boolean launch = surround != null && method.equals("<init>") && body.parent().orElseThrow().methodType()
          .equalsString("(Lcom/fs/starfarer/api/combat/MissileAPI;Lcom/fs/starfarer/api/combat/ShipAPI;)V");
      boolean target = surround != null && method.equals("setTarget")
          && body.parent().orElseThrow().methodType().equalsString("(Lcom/fs/starfarer/api/combat/CombatEntityAPI;)V");
      if (launch || target) verifySurroundKey(body, launch);
      boolean init = defaults && method.equals("<clinit>")
          && model.fields().stream().anyMatch(f -> f.fieldTypeSymbol().equals(RANDOM))
          && model.methods().stream().flatMap(m -> m.code().stream())
              .noneMatch(c -> c.elementStream().anyMatch(e -> calls(e, "java/util/Random", "setSeed", "(J)V")));
      boolean draws = defaults && !method.equals("<clinit>") && (body.parent().orElseThrow().methodTypeSymbol()
          .parameterList().contains(RANDOM)
          || body.elementStream().anyMatch(
              e -> e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC && f.typeSymbol().equals(RANDOM)));
      CodeTransform code = new CodeTransform() {
        int allocation;
        boolean direct;
        @Override
        public void accept(CodeBuilder b, CodeElement e) {
          if (ring != null) {
            // Keep the shared MyMath sequence intact. Replace only the ring's flip, tint and angle.
            b.with(e);
            if (e instanceof ConstantInstruction k && "AL_ring0".equals(k.constantValue())) {
              if (ring[0] != 0) throw new IllegalStateException("Duplicate reactor ring");
              ring[0] = 1;
            }
            if (direct) {
              boolean flip = ring[0] == 1;
              if (!(e instanceof InvokeInstruction i) || i.opcode() != Opcode.INVOKEVIRTUAL
                  || !calls(e, "java/util/Random", flip ? "nextBoolean" : "nextFloat", flip ? "()Z" : "()F"))
                throw new IllegalStateException("Changed reactor ring draw");
              b.invokestatic(runtime, "active", sig("()Z")).ifThen(yes -> yes.pop().ldc(lane.ordinal())
                  .invokestatic(runtime, "stream", sig("(I)Ljava/util/Random;")).with(e));
              ring[0]++;
              edited[0] = true;
            }
            direct = ring[0] > 0 && e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC
                && f.owner().asInternalName().equals("originem/utils/al/MyMath") && f.name().equalsString("RANDOM");
            if (ring[0] == 4 && e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
                && i.owner().asInternalName().equals("org/magiclib/util/MagicRender") && i.name().equalsString("objectspace")) ring[0] = -1;
            return;
          }
          if (init) {
            if (defaultStore(model, e, allocation)) {
              b.dup().invokestatic(runtime, "registerDefault", sig("(Ljava/util/Random;)V"));
              edited[0] = true;
            }
            allocation = e instanceof NewObjectInstruction n && n.className().asSymbol().equals(RANDOM) ? 1
                : allocation == 1 && e instanceof Instruction op && op.opcode() == Opcode.DUP ? 2
                    : allocation == 2 && calls(e, "java/util/Random", "<init>", "()V") ? 3 : 0;
          }
          if (draws && defaultDraw(b, e, lane.ordinal())) edited[0] = true;
          if ((launch || target) && calls(e, "java/lang/Object", "hashCode", "()I")) {
            if (launch) b.aload(2).invokestatic(runtime, "surroundMissile",
                sig("(Ljava/lang/Object;Lcom/fs/starfarer/api/combat/ShipAPI;)I"));
            else b.invokestatic(runtime, "surroundTarget", sig("(Ljava/lang/Object;)I"));
            surround[launch ? 0 : 1]++;
            edited[0] = true;
            return;
          }
          if (explosion && calls(e, "java/util/Random", "<init>", "()V")) {
            b.ldc(model.thisClass()).invokestatic(ModRandomVisuals.class.describeConstable().orElseThrow(),
                "sampleSeed", sig("(Ljava/lang/Class;)J")).invokespecial(RANDOM, "<init>", sig("(J)V"));
            explosionSeeds[0]++;
            edited[0] = true;
            return;
          }
          if (coords && calls(e, "java/util/Random", "<init>", "()V")) {
            b.invokestatic(runtime, "active", sig("()Z"))
                .ifThenElse(yes -> yes.iload(1).fload(2).fload(3).fload(4).fload(5)
                    .invokestatic(runtime, "hydrofoilCoords", sig("(IFFFF)J"))
                    .invokespecial(RANDOM, "<init>", sig("(J)V")), no -> no.with(e));
            coordsSeeds[0]++;
            edited[0] = true;
            return;
          }
          if (excelsior && calls(e, "java/util/Random", "nextInt", "(I)I")) {
            b.invokestatic(runtime, "excelsiorTarget", sig("(Ljava/util/Random;I)I"));
            edited[0] = true;
            return;
          }
          if (queue && e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC
              && f.owner().asInternalName().equals(QUEUE) && f.name().equalsString("interval")
              && f.type().equalsString("L" + INTERVAL + ";")) {
            b.with(f).invokestatic(runtime, "queueClock", sig("(L" + INTERVAL + ";)L" + INTERVAL + ";"));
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
            b.ldc(lane.ordinal()).invokestatic(runtime, "lazy", sig("(Ljava/util/Random;I)Ljava/util/Random;"));
            edited[0] = true;
          }
          direct = lane == ModRandom.Domain.OVERLOAD && method.equals("advance") && e instanceof InvokeInstruction call
              && call.opcode() == Opcode.INVOKESTATIC && call.owner().asInternalName().equals(LAZY)
              && call.name().equalsString("getRandom") && call.type().equalsString("()Ljava/util/Random;");
          if (lane != null && modCall(b, e, lane, name, method)) edited[0] = true;
          else b.with(e);
        }
      };
      mb.transformCode(body, trace ? wrap(name, body, code, edited) : code);
    });
    if (name.equals(LAZY)) plan = plan.andThen(ClassTransform.endHandler(b -> routeLibrary(b, model)));
    byte[] result = cf.transformClass(model, plan);
    if (ring != null && ring[0] != -1) throw new IllegalStateException("Expected three reactor ring draws");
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

  private static ModRandom.Domain methodDomain(String name, String method, CodeModel body, ModRandom.Domain domain) {
    if (STAKE.equals(name) && method.equals("emitArcs")
        && body.parent().orElseThrow().methodType().equalsString("(Lcom/fs/starfarer/api/combat/ShipAPI;)V"))
      return ModRandom.Domain.STAKE_ARC;
    if (!SPLINTER.equals(name)) return domain;
    return switch (method) {
      case "emitArcs" -> ModRandom.Domain.SPLINTER_ARC;
      case "renderSprite" -> body.parent().orElseThrow().methodType()
          .equalsString("(Lcom/fs/starfarer/api/graphics/SpriteAPI;FFFFFLcom/fs/starfarer/api/combat/ShipAPI;)V")
              ? ModRandom.Domain.SPLINTER_ARC : domain;
      case "advance" -> ModRandom.Domain.SPLINTER_MUZZLE;
      default -> domain;
    };
  }

  private static boolean targetMethod(ModRandom.Domain domain, String method, CodeModel body) {
    var type = body.parent().orElseThrow().methodType();
    return switch (domain) {
      // The same Talc Lance roll triggers jitter and changes the target's angular velocity.
      case JADEITE_SLIP -> method.equals("advance") && type
          .equalsString("(FLcom/fs/starfarer/api/combat/CombatEngineAPI;Lcom/fs/starfarer/api/combat/BeamAPI;)V");
      case JADEITE_STONE -> method.equals("onFire") && type
          .equalsString("(Lcom/fs/starfarer/api/combat/DamagingProjectileAPI;Lcom/fs/starfarer/api/combat/WeaponAPI;"
              + "Lcom/fs/starfarer/api/combat/CombatEngineAPI;)V");
      case JADEITE_CHARGE, JADEITE_ARMOR, JADEITE_FIRE, DEU_RING ->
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
