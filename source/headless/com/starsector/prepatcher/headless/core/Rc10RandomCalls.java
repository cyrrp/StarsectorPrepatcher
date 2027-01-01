package com.starsector.prepatcher.headless.core;

import com.starsector.prepatcher.headless.core.CombatRandom.Domain;
import java.io.IOException;
import java.lang.classfile.*;
import java.lang.classfile.constantpool.Utf8Entry;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Select RC10 combat consumers at definition time. Leave explicit sources and library RNGs alone. */
public class Rc10RandomCalls implements ClassFileTransformer {
  private static final ClassDesc MISSION_API = ClassDesc.of("com.fs.starfarer.api.mission.MissionDefinitionAPI");
  private static final byte[] DEFINE = "defineMission".getBytes(StandardCharsets.US_ASCII);
  private static final String SHIP = "com/fs/starfarer/combat/entities/Ship";
  private static final String UTILS = "com/fs/starfarer/prototype/Utils";
  private static final String INTERVAL = "com/fs/starfarer/api/util/IntervalUtil";
  private static final String SHARDS = "com/fs/starfarer/api/impl/hullmods/ShardSpawner";
  private static final String TESSELATOR = "com/fs/starfarer/util/Tesselator";
  private static final String DRONE = "com/fs/starfarer/api/impl/combat/DroneStrikeStats$DroneMissileScript";
  private static final String RIFT = "com/fs/starfarer/api/impl/combat/RiftBeamEffect";
  private static final String SHOCK = "com/fs/starfarer/api/impl/combat/ShockRepeaterOnFireEffect";
  private static final String DISRUPTOR = "com/fs/starfarer/api/impl/combat/RealityDisruptorChargeGlow";
  private static final String EXPLOSION = "com/fs/starfarer/api/loading/DamagingExplosionSpec";
  private static final String SHIP_SPEC = "(Lcom/fs/starfarer/api/combat/ShipAPI;)L" + EXPLOSION + ";";
  private static final String TUTORIAL = "com/fs/starfarer/tutorial/E";
  private static final String LESSON = "()Lcom/fs/starfarer/title/C/for;";
  private static final String MISSILE_FACTORY = "com/fs/starfarer/loading/specs/ifsuper";
  private static final String MAKE_MISSILE = "(L" + SHIP + ";Lcom/fs/starfarer/combat/systems/Q;"
      + "Lcom/fs/starfarer/loading/specs/h;Lorg/lwjgl/util/vector/Vector2f;FLorg/lwjgl/util/vector/Vector2f;)"
      + "Lcom/fs/starfarer/combat/entities/Missile;";
  private static final String MISC = "com/fs/starfarer/api/util/Misc";
  private static final ClassDesc RANDOM = ClassDesc.of("java.util.Random");

  protected final ClassDesc runtime;
  private final int[] slots = new int[Domain.values().length];
  private String campaign;
  private volatile boolean shipDamage, randomSign, explosionDamage;
  private volatile Throwable failure;

  public Rc10RandomCalls() {
    this(ClassDesc.of(CombatRandom.class.getName()), Domain.class);
  }

  /** A host may route the same instructions to its own runtime with additional named streams. */
  protected <D extends Enum<D>> Rc10RandomCalls(ClassDesc runtime, Class<D> channels) {
    this.runtime = runtime;
    for (var domain : Domain.values()) slots[domain.ordinal()] = Enum.valueOf(channels, domain.name()).ordinal();
  }

  /** Before registration, bind the preceding campaign transformer's runtime for shared encounter sites. */
  public final void afterCampaign(ClassDesc owner) {
    if (campaign != null || !owner.isClassOrInterface()) throw new IllegalArgumentException("Expected one campaign owner");
    var descriptor = owner.descriptorString();
    campaign = descriptor.substring(1, descriptor.length() - 1);
  }

  /** In encounters join the preceding campaign transformer in the retransform-capable group. */
  public final void register(Instrumentation inst, ClassDesc campaignOwner) {
    if (campaignOwner != null) afterCampaign(campaignOwner);
    inst.addTransformer(this, campaign != null);
  }

  /** Call after transformer registration and before loading scripts. */
  public final void resources(List<String> jars) throws IOException {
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

  /** Surface errors that Instrumentation otherwise discards during class definition. */
  public final void check() {
    if (failure != null) throw new IllegalStateException("Simulation RNG instrumentation failed", failure);
  }

  protected static Domain gameDomain(String name) {
    if (name.equals("com/fs/starfarer/renderers/damage/DebrisParticleSystem")) return null;
    return switch (name) {
      case TUTORIAL -> Domain.ENGINE;
      case UTILS -> Domain.SIGN;
      case EXPLOSION -> Domain.SHIP_EXPLOSION;
      case MISSILE_FACTORY -> Domain.BOMB_DRIFT;
      case INTERVAL -> Domain.TIMER;
      case "com/fs/starfarer/api/util/WeightedRandomPicker" -> Domain.PICKER;
      case "com/fs/starfarer/api/impl/hullmods/StealthMinefield" -> Domain.MINE;
      case SHARDS, SHARDS + "$ShardSpawnerData", SHARDS + "$ShardFadeInPlugin" -> Domain.SHARD;
      // Particle draws must not affect shard timing, composition or initial facing.
      case SHARDS + "$1" -> Domain.SHARD_FX;
      default -> group(name);
    };
  }

  private static Domain group(String name) {
    if (name.startsWith("com/fs/graphics/") || name.startsWith("com/fs/starfarer/renderers/"))
      return Domain.RENDER;
    if (name.startsWith("com/fs/starfarer/combat/ai/")) return Domain.AI;
    if (name.startsWith("com/fs/starfarer/combat/systems/") || name.startsWith("com/fs/starfarer/api/impl/combat/"))
      return Domain.WEAPON;
    if (name.startsWith("com/fs/starfarer/combat/") || name.startsWith("com/fs/starfarer/api/util/")
        || name.startsWith("com/fs/starfarer/util/") || name.startsWith("com/fs/util/"))
      return Domain.ENGINE;
    return null;
  }

  private static MethodTypeDesc sig(String desc) {
    return MethodTypeDesc.ofDescriptor(desc);
  }

  protected boolean relevant(Utf8Entry u) {
    return u.equalsString("random") || u.equalsString("shuffle") || u.equalsString("java/util/Random")
        || u.equalsString("genRandomSeed") || u.equalsString("randomUUID")
        || campaign != null && u.equalsString(campaign);
  }

  protected void draw(CodeBuilder b, int slot, String owner, String method) {
    b.ldc(slot).invokestatic(runtime, "draw", sig("(I)D"));
  }

  protected void beforeSeed(CodeBuilder b, int slot, String owner, String method, String source) {}

  // Keep the campaign call and its exact consumer key outside combat. Random() still
  // has its original inactive branch, and Misc.genRandomSeed still exposes its source.
  private boolean shared(CodeBuilder b, InvokeInstruction i, int slot, String owner, String method) {
    if ((i.name().equalsString("draw") || i.name().equalsString("libraryDraw"))
        && i.type().equalsString("(Ljava/lang/String;)D")) {
      b.invokestatic(runtime, "active", sig("()Z")).ifThenElse(yes -> draw(yes.pop(), slot, owner, method),
          no -> no.with(i));
    } else if (i.name().equalsString("shuffle") && i.type().equalsString("(Ljava/util/List;Ljava/lang/String;)V")) {
      b.invokestatic(runtime, "active", sig("()Z")).ifThenElse(
          yes -> yes.pop().ldc(slot).invokestatic(runtime, "shuffle", sig("(Ljava/util/List;I)V")), no -> no.with(i));
    } else if (owner.equals(MISC) && method.equals("genUID") && i.name().equalsString("gameId")
        && i.type().equalsString("()Ljava/util/UUID;")) {
      b.invokestatic(runtime, "active", sig("()Z"))
          .ifThenElse(yes -> yes.invokestatic(runtime, "gameId", i.typeSymbol()), no -> no.with(i));
    } else return false;
    return true;
  }

  protected boolean patch(CodeBuilder b, InvokeInstruction i, int slot, String owner, String method) {
    String target = i.owner().asInternalName();
    if (i.opcode() == Opcode.INVOKESTATIC) {
      if (target.equals(campaign)) return shared(b, i, slot, owner, method);
      if (target.equals(MISC) && i.name().equalsString("genRandomSeed") && i.type().equalsString("()J")) {
        b.with(i);
        beforeSeed(b, slot, owner, method, "genRandomSeed");
        b.ldc(slot).invokestatic(runtime, "gameSeed", sig("(JI)J"));
        return true;
      }
      if (target.equals("java/lang/Math") && i.name().equalsString("random") && i.type().equalsString("()D")) {
        draw(b, slot, owner, method);
        return true;
      }
      if (target.equals("java/util/Collections") && i.name().equalsString("shuffle")
          && i.type().equalsString("(Ljava/util/List;)V")) {
        b.ldc(slot).invokestatic(runtime, "shuffle", sig("(Ljava/util/List;I)V"));
        return true;
      }
      if (owner.equals(MISC) && method.equals("genUID") && target.equals("java/util/UUID")
          && i.name().equalsString("randomUUID") && i.type().equalsString("()Ljava/util/UUID;")) {
        b.invokestatic(runtime, "gameId", sig("()Ljava/util/UUID;"));
        return true;
      }
    }
    if (!method.equals("<clinit>") && i.opcode() == Opcode.INVOKESPECIAL && target.equals("java/util/Random")
        && i.name().equalsString("<init>") && i.type().equalsString("()V")) {
      beforeSeed(b, slot, owner, method, "new");
      b.invokestatic(runtime, "active", sig("()Z")).ifThenElse(yes -> yes.ldc(slot)
          .invokestatic(runtime, "nextSeed", sig("(I)J")).invokespecial(RANDOM, "<init>", sig("(J)V")), no -> no.with(i));
      return true;
    }
    return false;
  }

  private static Domain pointSource(String owner, String method, MethodModel declaration) {
    if (owner.equals(DRONE) && method.equals("advance") && declaration.methodType().equalsString("(F)V"))
      return Domain.DRONE_IMPACT;
    if (!method.equals("pickNoTargetDest")) return null;
    return switch (owner) {
      case RIFT -> Domain.RIFT_OFFSET;
      case SHOCK, DISRUPTOR -> Domain.ARC_ENDPOINT;
      default -> null;
    };
  }

  private static boolean calls(CodeElement e, String owner, String name, String descriptor) {
    return e instanceof InvokeInstruction i && i.owner().asInternalName().equals(owner) && i.name().equalsString(name)
        && i.type().equalsString(descriptor);
  }

  /** A wrapper inserting its own instructions must set edited[0] even when the method has no draw. */
  protected CodeTransform wrap(String owner, CodeModel body, CodeTransform code, boolean[] edited) {
    return code;
  }

  protected void failed(IllegalStateException problem) {}

  @Override
  public final byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain pd, byte[] input) {
    if (name == null || loader == null || previous != null && campaign == null) return null;
    try {
      return transformCombat(loader, name, input);
    } catch (RuntimeException | LinkageError problem) {
      var reported = new IllegalStateException(name, problem);
      failure = reported;
      failed(reported);
      return null;
    }
  }

  /** Geometry consumes the current RNG rewrite and verifies the selected stream before and after the edit. */
  public final byte[] transformCombat(ClassLoader loader, String name, byte[] input) {
    byte[] sampled = rewrite(loader, name, input);
    if (sampled != null) sampled(name, sampled);
    return ArcGeometry.apply(loader, name, input, sampled, runtime, slots[Domain.ARC_GEOMETRY.ordinal()]);
  }

  protected void sampled(String name, byte[] output) {}

  protected byte[] rewrite(ClassLoader loader, String name, byte[] input) {
    return apply(loader, name, input, gameDomain(name), missionMethods(input));
  }

  protected final byte[] apply(ClassLoader loader, String name, byte[] input, Domain domain, Set<String> mission) {
    if (domain == null && mission.isEmpty()) return null;
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    boolean found = SHOCK.equals(name) || DRONE.equals(name) || TUTORIAL.equals(name);
    for (var entry : model.constantPool()) {
      if (entry instanceof Utf8Entry u && relevant(u)) {
        found = true;
        break;
      }
    }
    if (!found) return null;
    boolean[] edited = {false};
    int[] glow = name.equals("com/fs/starfarer/combat/entities/G$Oo") ? new int[1] : null;
    int[] splitReads = {0};
    int[] impacts = {0};
    var plan = ClassTransform.transformingMethods((mb, element) -> {
      if (!(element instanceof CodeModel body)) {
        mb.with(element);
        return;
      }
      var declaration = body.parent().orElseThrow();
      String method = declaration.methodName().stringValue();
      if (TUTORIAL.equals(name)) {
        // Fleet Command chooses each of its fifteen nebulae with three implicit draws.
        if (method.equals("Òo0000") && declaration.methodType().equalsString(LESSON)) {
          mb.transformCode(body, (b, e) -> {
            if (calls(e, "java/lang/Math", "random", "()D")) {
              draw(b, slots[Domain.ENGINE.ordinal()], name, method);
              edited[0] = true;
            } else b.with(e);
          });
        } else mb.with(element);
        return;
      }
      var selected = missionMethod(mission, declaration) ? Domain.ENGINE : domain;
      // MissileAI.updateCourseOffset uses a separate random sign after the AI draw.
      if (selected == null || !targetMethod(selected, method, body)) {
        mb.with(element);
        return;
      }
      int slot = slots[methodDomain(name, method, body, selected).ordinal()];
      boolean engineGlow = glow != null && method.equals("<init>")
          && body.parent().orElseThrow().methodType().equalsString("(Lcom/fs/starfarer/combat/entities/G;)V");
      Domain point = pointSource(name, method, declaration);
      var transform = wrap(name, body, (b, e) -> {
        // Only change the selected destinations and drone damage locations.
        // RC10's overload keeps the original sampling algorithm and leaves Misc.random alone.
        if (point != null && e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
            && calls(i, MISC, "getPointWithinRadius", "(Lorg/lwjgl/util/vector/Vector2f;F)Lorg/lwjgl/util/vector/Vector2f;")) {
          b.invokestatic(runtime, "active", sig("()Z")).ifThenElse(
              yes -> yes.ldc(slots[point.ordinal()]).invokestatic(runtime, "stream", sig("(I)Ljava/util/Random;"))
                  .invokestatic(ClassDesc.ofInternalName(MISC), "getPointWithinRadius",
                      i.typeSymbol().insertParameterTypes(2, RANDOM)),
              no -> no.with(i));
          if (point == Domain.DRONE_IMPACT) impacts[0]++;
          edited[0] = true;
          return;
        }
        if (engineGlow && calls(e, "java/lang/Math", "random", "()D")) {
          glow[0]++;
          b.invokestatic(runtime, "engineGlowPhase", sig("()D"));
          edited[0] = true;
          return;
        }
        // The normal RC10 split path shares a static Random between the cutting
        // line, edge offsets and midpoint displacement. Never replace the field.
        if (TESSELATOR.equals(name) && method.equals("super") && e instanceof FieldInstruction f
            && f.opcode() == Opcode.GETSTATIC && f.owner().asInternalName().equals(TESSELATOR)
            && f.name().equalsString("class") && f.type().equalsString("Ljava/util/Random;")) {
          b.with(f).invokestatic(runtime, "splitSource", sig("(Ljava/util/Random;)Ljava/util/Random;"));
          splitReads[0]++;
          edited[0] = true;
          return;
        }
        if (e instanceof InvokeInstruction i && patch(b, i, slot, name, method)) edited[0] = true;
        else b.with(e);
      }, edited);
      if (name.equals("com/fs/starfarer/combat/ai/attack/AttackAIModule") && method.equals("super")
          && body.parent().orElseThrow().methodType()
              .equalsString("(IL" + SHIP + ";)Lcom/fs/starfarer/combat/ai/attack/A;"))
        transform = attackLocals(body, transform);
      mb.transformCode(body, transform);
    });
    byte[] result = cf.transformClass(model, plan);
    if (TUTORIAL.equals(name) && draws(cf.parse(result), "Òo0000", LESSON) != 3)
      throw new IllegalStateException("Expected three RC10 Fleet Command nebula draws");
    if (MISSILE_FACTORY.equals(name) && draws(cf.parse(result), "super", MAKE_MISSILE) != 1)
      throw new IllegalStateException("Expected one RC10 bomb launch direction");
    if (DRONE.equals(name) && impacts[0] != 2)
      throw new IllegalStateException("Expected two RC10 drone damage locations, got " + impacts[0]);
    if (glow != null && glow[0] != 1) throw new IllegalStateException("Expected one RC10 engine glow phase");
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
    return result;
  }

  // Keep the 17 AI draws and every operation in order. Short local opcodes and iconst_1
  // instead of ldc_w for the channel put RC10's 8195-byte method below HotSpot's 8000-byte limit.
  private static CodeTransform attackLocals(CodeModel body, CodeTransform rng) {
    var method = body.parent().orElseThrow();
    if (method.flags().has(AccessFlag.STATIC) || body.attributes().stream().anyMatch(
        a -> a.attributeMapper() != Attributes.stackMapTable() && a.attributeMapper() != Attributes.lineNumberTable()))
      return rng;
    // Load/store codes have dedicated forms for slots 0..3. Keep this and the Ship parameter in place.
    int[] uses = new int[256];
    for (var op : body) {
      if (op instanceof LoadInstruction l && l.typeKind().slotSize() != 1
          || op instanceof StoreInstruction s && s.typeKind().slotSize() != 1)
        return rng;
      int slot = op instanceof LoadInstruction l ? l.slot() : op instanceof StoreInstruction s ? s.slot() : -1;
      if (slot > 0 && slot < uses.length) uses[slot]++;
    }
    int first = 0, second = 0;
    for (int k = 4; k < uses.length; k++) {
      if (uses[k] > uses[first]) {
        second = first;
        first = k;
      } else if (uses[k] > uses[second]) second = k;
    }
    if (second == 0 || uses[first] + uses[second] <= uses[1] + uses[3] + 3) return rng;
    int a = first, c = second;
    return rng.andThen(new CodeTransform() {
      private int slot(int k) {
        return k == 1 ? a : k == a ? 1 : k == 3 ? c : k == c ? 3 : k;
      }

      @Override
      public void atStart(CodeBuilder b) {
        b.iload(1).istore(a); // slot 1 is the incoming weapon group index
      }

      @Override
      public void accept(CodeBuilder b, CodeElement e) {
        if (e instanceof LoadInstruction l) b.loadLocal(l.typeKind(), slot(l.slot()));
        else if (e instanceof StoreInstruction s) b.storeLocal(s.typeKind(), slot(s.slot()));
        else if (e instanceof IncrementInstruction i) b.iinc(slot(i.slot()), i.constant());
        else if (e instanceof ConstantInstruction k && k.constantValue() instanceof Integer n)
          b.loadConstant(n.intValue());
        else b.with(e);
      }
    });
  }

  private static Domain methodDomain(String name, String method, CodeModel body, Domain domain) {
    // A rendered weapon can update its damage marks more often. Their brightness must not advance EMP timers.
    if (name.equals("com/fs/starfarer/renderers/damage/G") && method.equals("o00000")
        && body.parent().orElseThrow().methodType().equalsString("(FF)V")) return Domain.DAMAGE_LIGHT;
    if (ArcGeometry.GRAPHIC.equals(name) && method.equals("super")
        && body.parent().orElseThrow().methodType().equalsString("(Ljava/util/List;Z)V"))
      return Domain.ARC_GEOMETRY;
    if (DISRUPTOR.equals(name) && method.equals("pickNoTargetDest")) return Domain.ARC_ENDPOINT;
    return domain;
  }

  // Avoid parsing every unrelated class. The marker alone grants no transformation.
  protected static Set<String> missionMethods(byte[] bytes) {
    for (int p = 0; p <= bytes.length - DEFINE.length; p++)
      if (bytes[p] == 'd' && Arrays.equals(bytes, p, p + DEFINE.length, DEFINE, 0, DEFINE.length))
        return missionMethods(ClassFile.of().parse(bytes));
    return Set.of();
  }

  protected static boolean missionMethod(Set<String> mission, MethodModel m) {
    return !mission.isEmpty() && mission.contains(m.methodName().stringValue() + m.methodType().stringValue());
  }

  // An override can inherit MissionDefinitionPlugin. Match the public instance entry point
  // without loading its supertypes, then only its direct local helpers taking the same API.
  private static Set<String> missionMethods(ClassModel model) {
    for (var m : model.methods()) {
      if (!m.methodName().equalsString("defineMission")
          || !m.methodType().equalsString("(" + MISSION_API.descriptorString() + ")V")
          || !m.flags().has(AccessFlag.PUBLIC) || m.flags().has(AccessFlag.STATIC) || m.code().isEmpty()) continue;
      var methods = new HashSet<String>();
      methods.add("defineMission" + m.methodType().stringValue());
      for (var e : m.code().orElseThrow()) {
        if (!(e instanceof InvokeInstruction call) || !call.owner().equals(model.thisClass())
            || call.name().equalsString("<init>")) continue;
        if (call.typeSymbol().parameterList().contains(MISSION_API))
          methods.add(call.name().stringValue() + call.type().stringValue());
      }
      return methods;
    }
    return Set.of();
  }

  private static boolean targetMethod(Domain domain, String method, CodeModel body) {
    var type = body.parent().orElseThrow().methodType();
    return switch (domain) {
      case SIGN -> method.equals("Ò00000") && type.equalsString("()F");
      case SHIP_EXPLOSION -> method.equals("explosionSpecForShip") && type.equalsString(SHIP_SPEC);
      // BOMB and BOMB_WITH_SLOW add a random vector only when no mod overrides missile AI.
      case BOMB_DRIFT -> method.equals("super") && type.equalsString(MAKE_MISSILE);
      default -> true;
    };
  }

  private int draws(ClassModel model, String method, String descriptor) {
    int calls = 0;
    for (var m : model.methods()) {
      if (!m.methodName().equalsString(method) || !m.methodType().equalsString(descriptor) || m.code().isEmpty())
        continue;
      for (var e : m.code().get()) {
        if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC && i.owner().asSymbol().equals(runtime)
            && i.name().equalsString("draw") && i.type().equalsString("(I)D"))
          calls++;
      }
    }
    return calls;
  }
}
