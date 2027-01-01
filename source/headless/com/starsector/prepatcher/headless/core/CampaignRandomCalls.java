package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.constantpool.Utf8Entry;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;

/** RC10 campaign sources. Explicit seeds and passed generators retain their original semantics. */
public class CampaignRandomCalls implements ClassFileTransformer {
  protected static final String MISC = "com/fs/starfarer/api/util/Misc";
  private static final String SHIP_NAMES = "com/fs/starfarer/loading/ShipNameStore";
  private static final String FLEET_SPEC = "com/fs/starfarer/loading/FleetCreationSpec";
  // BackgroundAndStars shares the parallax renderer with combat. Its strip count and particles
  // are chosen both during sector creation and when the recorded camera uncovers a new strip.
  private static final String STARFIELD = "com/fs/starfarer/combat/oo0" + "O".repeat(253);
  private static final String INTERVAL = "com/fs/starfarer/api/util/IntervalUtil";
  protected static final String PICKER = "com/fs/starfarer/api/util/WeightedRandomPicker";
  protected static final String RANDOM = "java/util/Random";
  protected static final ClassDesc RNG = ClassDesc.ofInternalName(RANDOM);

  protected final ClassDesc runtime;
  private volatile Throwable failure;

  public CampaignRandomCalls(ClassDesc owner) {
    runtime = java.util.Objects.requireNonNull(owner);
  }

  /** Run after Prepatcher's seeded terrain edits. Return the runtime used at shared encounter sites. */
  public final ClassDesc register(Instrumentation inst) {
    inst.addTransformer(this, true);
    return runtime;
  }

  public final void check() {
    if (failure != null) throw new IllegalStateException("World RNG transform failed", failure);
  }

  protected void failed(IllegalStateException problem) {}

  @Override
  public final byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain pd, byte[] input) {
    if (loader == null || name == null) return null;
    try {
      return rewrite(loader, name, input);
    } catch (RuntimeException | LinkageError error) {
      var reported = new IllegalStateException(name, error);
      failure = reported;
      failed(reported);
      return null;
    }
  }

  protected static boolean eligible(String name) {
    return name.startsWith("com/fs/starfarer/campaign/") || name.startsWith("com/fs/starfarer/api/impl/campaign/")
        || name.startsWith("com/fs/starfarer/api/util/") || name.startsWith("com/fs/starfarer/util/")
        || name.equals(FLEET_SPEC) || name.equals(SHIP_NAMES) || name.equals(STARFIELD);
  }

  protected static boolean hasCalls(ClassModel model) {
    for (var entry : model.constantPool()) {
      if (entry instanceof Utf8Entry u && (u.equalsString("random") || u.equalsString("shuffle")
          || u.equalsString(RANDOM) || u.equalsString("genRandomSeed") || u.equalsString("randomUUID")))
        return true;
    }
    return false;
  }

  protected static MethodTypeDesc sig(String desc) {
    return MethodTypeDesc.ofDescriptor(desc);
  }

  // A retransform normally provides fresh bytes. A redefine may supply an already routed
  // method, including the original Random() call in its inactive branch.
  protected final boolean routed(CodeModel body) {
    for (var e : body) if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
        && i.owner().asSymbol().equals(runtime))
      return true;
    return false;
  }

  protected static boolean miscRandom(FieldInstruction f) {
    return f.opcode() == Opcode.GETSTATIC && f.owner().asInternalName().equals(MISC) && f.name().equalsString("random")
        && f.type().equalsString("Ljava/util/Random;");
  }

  protected boolean directSource(String caller, FieldInstruction field) {
    return miscRandom(field);
  }

  protected final boolean route(CodeBuilder b, String name, String method, String key, InvokeInstruction call) {
    var owner = call.owner().asInternalName();
    if (call.opcode() == Opcode.INVOKESTATIC) {
      if (owner.equals("java/lang/Math") && call.name().equalsString("random") && call.type().equalsString("()D")) {
        // RC10 computes a fallback even when the explicit generator will override its index.
        // Leave that discarded draw outside the implicit name sequence.
        if (name.equals(SHIP_NAMES) && method.equals("o00000") && key.endsWith(
            "(Lcom/fs/starfarer/campaign/fleet/FleetMember;Ljava/lang/String;Ljava/util/List;)Ljava/lang/String;")) {
          b.getstatic(ClassDesc.ofInternalName(SHIP_NAMES), "class", RNG).ifThenElse(Opcode.IFNULL,
              yes -> yes.ldc(key + "/draw").invokestatic(runtime, "draw", sig("(Ljava/lang/String;)D")),
              no -> no.with(call));
          return true;
        }
        boolean shared = name.equals(INTERVAL) && (method.equals("nextInterval") || method.equals("randomize"))
            || name.equals(PICKER) && method.equals("pick");
        b.ldc(key + "/draw").invokestatic(runtime, shared ? "libraryDraw" : "draw", sig("(Ljava/lang/String;)D"));
        return true;
      }
      if (owner.equals("java/util/Collections") && call.name().equalsString("shuffle")
          && call.type().equalsString("(Ljava/util/List;)V")) {
        b.ldc(key + "/shuffle").invokestatic(runtime, "shuffle", sig("(Ljava/util/List;Ljava/lang/String;)V"));
        return true;
      }
      if (name.equals(MISC) && method.equals("genUID") && owner.equals("java/util/UUID")
          && call.name().equalsString("randomUUID") && call.type().equalsString("()Ljava/util/UUID;")) {
        b.invokestatic(runtime, "gameId", call.typeSymbol());
        return true;
      }
    }
    if (call.opcode() == Opcode.INVOKESPECIAL && owner.equals(RANDOM) && call.name().equalsString("<init>")
        && call.type().equalsString("()V")) {
      b.invokestatic(runtime, "active", sig("()Z"));
      seedConstructor(b, key, call);
      return true;
    }
    return false;
  }

  protected final void seedConstructor(CodeBuilder b, String key, InvokeInstruction call) {
    b.ifThenElse(yes -> yes.ldc(key + "/new").invokestatic(runtime, "nextSeed", sig("(Ljava/lang/String;)J"))
        .invokespecial(RNG, "<init>", sig("(J)V")), no -> no.with(call));
  }

  /** Shared instruction walk. A branch target, a line marker or a local store breaks adjacency. */
  protected class Choices implements CodeTransform {
    private final String caller, member;
    protected final String key;
    protected CodeElement previous;
    protected boolean miscBound;
    private final boolean[] changed;

    protected Choices(String name, String method, String key, boolean[] changed) {
      caller = name;
      member = method;
      this.key = key;
      this.changed = changed;
    }

    protected String direct(InvokeInstruction call) {
      // The two-argument overload passes the menu's Misc.random straight to the seeded overload.
      if (caller.equals(MISC) && member.equals("getPointWithinRadius") && HeadlessAgent.hasPilotInput()
          && key.endsWith("(Lorg/lwjgl/util/vector/Vector2f;F)Lorg/lwjgl/util/vector/Vector2f;")
          && previous instanceof FieldInstruction f && miscRandom(f)
          && call.opcode() == Opcode.INVOKESTATIC && call.owner().asInternalName().equals(MISC)
          && call.name().equalsString("getPointWithinRadius")
          && call.type().equalsString("(Lorg/lwjgl/util/vector/Vector2f;FLjava/util/Random;)Lorg/lwjgl/util/vector/Vector2f;"))
        return "direct";
      return previous instanceof FieldInstruction f && directSource(caller, f) && draw(call) ? "direct" : null;
    }

    private static boolean draw(InvokeInstruction call) {
      return call.opcode() == Opcode.INVOKEVIRTUAL && call.owner().asInternalName().equals(RANDOM)
          && call.name().stringValue().startsWith("next") && call.type().stringValue().startsWith("()");
    }

    protected boolean replace(CodeBuilder b, InvokeInstruction call) {
      return route(b, caller, member, key, call);
    }

    @Override
    public void accept(CodeBuilder b, CodeElement e) {
      if (e instanceof InvokeInstruction call) {
        if (miscBound && call.opcode() == Opcode.INVOKEVIRTUAL && call.owner().asInternalName().equals(RANDOM)
            && call.name().equalsString("nextInt") && call.type().equalsString("(I)I")) {
          // Keep the literal and the original nextInt, including invalid-bound exceptions.
          b.swap().ldc(key + "/direct")
              .invokestatic(runtime, "direct", sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;")).swap();
          changed[0] = true;
        } else {
          String source = direct(call);
          if (source != null) {
            b.ldc(key + "/direct")
                .invokestatic(runtime, source, sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
            changed[0] = true;
          }
        }
        miscBound = false;
        previous = call;
        if (replace(b, call)) {
          changed[0] = true;
          return;
        }
      } else {
        miscBound = previous instanceof FieldInstruction f && miscRandom(f) && e instanceof ConstantInstruction k
            && k.constantValue() instanceof Integer;
        previous = e instanceof FieldInstruction f ? f : null;
      }
      b.with(e);
    }
  }

  protected byte[] rewrite(ClassLoader loader, String name, byte[] input) {
    // Bundled world scripts are outside the campaign packages. Mod profiles already handle them.
    boolean galatia = name.equals("data/scripts/world/systems/Galatia");
    if (!eligible(name) && !galatia) return null;
    var model = ClassFile.of().parse(input);
    if (!hasCalls(model)) return null;
    boolean[] changed = {false};
    byte[] out = ScriptHierarchy.reader(loader).transformClass(model, ClassTransform.transformingMethods((mb, element) -> {
      if (!(element instanceof CodeModel body)) {
        mb.with(element);
        return;
      }
      var owner = body.parent().orElseThrow();
      String method = owner.methodName().stringValue();
      // The stock shuttle fleet is built outside the campaign packages.
      if (method.equals("<clinit>") || routed(body)
          || galatia && !(method.equals("addDerelict") && owner.methodType().equalsString(
              "(Lcom/fs/starfarer/api/campaign/StarSystemAPI;Lcom/fs/starfarer/api/campaign/SectorEntityToken;"
              + "Ljava/lang/String;Lcom/fs/starfarer/api/impl/campaign/rulecmd/salvage/special/"
              + "ShipRecoverySpecial$ShipCondition;FZ)V"))
          || name.equals(FLEET_SPEC) && !method.equals("createFleetFromSpec")
          || name.equals(STARFIELD) && !(method.equals("super")
              && (owner.methodType().equalsString("(F)I") || owner.methodType().equalsString("(FFFFI)V")))) {
        mb.with(element);
        return;
      }
      String key = name + "." + method + owner.methodType().stringValue();
      if (galatia || name.equals(STARFIELD)) {
        draws(mb, body, key, galatia ? 2 : owner.methodType().equalsString("(F)I") ? 1 : 7);
        changed[0] = true;
        return;
      }
      if (name.equals(MISC) && method.equals("genRandomSeed") && owner.methodType().equalsString("()J")) {
        var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
        if (ops.size() != 4 || !longCall(ops.get(0), MISC, "seedUniquifier")
            || !longCall(ops.get(1), "java/lang/System", "nanoTime") || ops.get(2).opcode() != Opcode.LXOR
            || ops.get(3).opcode() != Opcode.LRETURN)
          throw new IllegalStateException("Unknown Misc.genRandomSeed source");
        mb.transformCode(body, (b, e) -> {
          if (e instanceof ReturnInstruction) b.invokestatic(runtime, "gameSeed", sig("(J)J"));
          b.with(e);
        });
        changed[0] = true;
        return;
      }
      CodeTransform choices = new Choices(name, method, key, changed);
      if (name.equals("com/fs/starfarer/api/impl/campaign/FleetEncounterContext")) {
        String desc = owner.methodType().stringValue();
        boolean promotion = method.equals("addPotentialOfficer") && desc.equals("()V");
        if (promotion || HeadlessAgent.hasPilotInput() && loot(method, desc)) {
          verifySalvageSource(body, name, promotion);
          choices = choices.andThen((b, e) -> {
            b.with(e);
            if (e instanceof FieldInstruction f && miscRandom(f)) b.ldc(key + "/direct").invokestatic(runtime, "direct",
                sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
          });
          changed[0] = true;
        }
      }
      mb.transformCode(body, choices);
    }));
    return changed[0] ? out : null;
  }

  // Shared renderers use a narrower contract than the campaign packages.
  private void draws(MethodBuilder method, CodeModel body, String key, int expected) {
    int[] count = {0};
    method.transformCode(body, (b, e) -> {
      if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
          && i.owner().asInternalName().equals("java/lang/Math") && i.name().equalsString("random")
          && i.type().equalsString("()D")) {
        b.ldc(key + "/draw").invokestatic(runtime, "draw", sig("(Ljava/lang/String;)D"));
        count[0]++;
      } else b.with(e);
    });
    if (count[0] != expected) throw new IllegalStateException("Unexpected RC10 draw count in " + key);
  }

  private static boolean loot(String method, String desc) {
    final String ship = "(Lcom/fs/starfarer/api/fleet/FleetMemberAPI;Lcom/fs/starfarer/api/combat/ShipVariantAPI;";
    return switch (method) {
      case "generatePlayerLoot", "handleCargoLooting" -> desc.equals("(Ljava/util/List;Z)V");
      case "lootWeapons" -> desc.equals(ship + "ZFZ)V");
      case "lootHullMods" -> desc.equals(ship + "F)V");
      case "lootWings" -> desc.equals(ship + "ZF)V");
      default -> false;
    };
  }

  // RC10 first takes Misc.random, then may override it with the explicit salvage generator.
  private static void verifySalvageSource(CodeModel body, String owner, boolean promotion) {
    var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    int sources = 0;
    for (int j = 0; j < ops.size(); j++) {
      if (!(ops.get(j) instanceof FieldInstruction f && miscRandom(f))) continue;
      sources++;
      if (j + 7 >= ops.size() || !(ops.get(j + 1) instanceof StoreInstruction slot && slot.opcode() == Opcode.ASTORE)
          || ops.get(j + 2).opcode() != Opcode.ALOAD_0 || !salvage(ops.get(j + 3), owner)
          || ops.get(j + 4).opcode() != Opcode.IFNULL || ops.get(j + 5).opcode() != Opcode.ALOAD_0
          || !salvage(ops.get(j + 6), owner)
          || !(ops.get(j + 7) instanceof StoreInstruction use && use.slot() == slot.slot()))
        throw new IllegalStateException("Unknown salvage RNG source");
      if (!promotion) continue;
      if (j + 13 >= ops.size() || !(ops.get(j + 8) instanceof InvokeInstruction test
              && test.owner().asInternalName()
                  .equals("com/fs/starfarer/api/impl/campaign/tutorial/TutorialMissionIntel")
              && test.name().equalsString("isTutorialInProgress") && test.type().equalsString("()Z"))
          || ops.get(j + 9).opcode() != Opcode.IFEQ || ops.get(j + 10).opcode() != Opcode.FCONST_0
          || ops.get(j + 11).opcode() != Opcode.FSTORE
          || !(ops.get(j + 12) instanceof LoadInstruction load && load.slot() == slot.slot())
          || !(ops.get(j + 13) instanceof InvokeInstruction draw && draw.owner().asInternalName().equals(RANDOM)
              && draw.name().equalsString("nextFloat") && draw.type().equalsString("()F")))
        throw new IllegalStateException("Unknown officer promotion RNG");
    }
    if (sources != 1) throw new IllegalStateException("Expected one implicit salvage RNG");
  }

  private static boolean salvage(Instruction instruction, String owner) {
    return instruction instanceof FieldInstruction f && f.opcode() == Opcode.GETFIELD
        && f.owner().asInternalName().equals(owner) && f.name().equalsString("salvageRandom")
        && f.type().equalsString("Ljava/util/Random;");
  }

  private static boolean longCall(Instruction op, String owner, String name) {
    return op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
        && i.owner().asInternalName().equals(owner) && i.name().equalsString(name) && i.type().equalsString("()J");
  }
}
