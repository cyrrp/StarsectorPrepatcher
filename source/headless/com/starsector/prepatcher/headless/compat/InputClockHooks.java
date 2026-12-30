package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import com.starsector.prepatcher.headless.core.InputClock;
import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.Map;

/** Replace one time read per known double-tap path. Preserve the mod's input, comparison and actions. */
public final class InputClockHooks implements ClassFileTransformer {
  private InputClockHooks() {}

  private static final String SHIP = "Lcom/fs/starfarer/api/combat/ShipAPI;";
  private static final String CRADLE = "data/hullmods/Tr/Tr_Cradle_Controlling";
  private static final String STRAFE = "tecrys/svc/plugins/QuickStrafeWeaponEffect";
  private static final String UTILS = "data/scripts/util/armaa_utils";
  private static final String PURGE = UTILS + "$armaa_purgedata";
  private static final ClassDesc CLOCK = InputClock.class.describeConstable().orElseThrow();
  private static volatile Throwable failure;

  private record Site(String name, String descriptor, String state, String field) {
  }

  private static Site drive(String name, String state) {
    return new Site("isKeyPressed", "(" + SHIP + ")V", name + "$" + state, "lastKeyTime");
  }

  private static final Map<String, Site> SITES = Map.of(CRADLE,
      new Site("handleKeyInput", "(" + SHIP + "L" + CRADLE + "$ModuleJettisonData;)V", CRADLE + "$ModuleJettisonData",
          "lastKeyTime"),
      STRAFE,
      new Site("checkStrafe", "(" + SHIP + "L" + STRAFE + "$StrafeData;Z)V", STRAFE + "$StrafeData", "lastStrafeTime"),
      "data/hullmods/PolariphaseDrive", drive("data/hullmods/PolariphaseDrive", "CRboost_data"),
      "data/hullmods/armaa_himac", drive("data/hullmods/armaa_himac", "armaa_himacdata"),
      "data/hullmods/mistral_himac_big", drive("data/hullmods/mistral_himac_big", "armaa_himacdata"), UTILS,
      new Site("isKeyDoubleTapped", "(" + SHIP + "Lcom/fs/starfarer/api/combat/CombatEngineAPI;)Z", PURGE, "startTime"),
      PURGE, new Site("<init>", "()V", PURGE, "startTime"));

  public static void register(Instrumentation instrumentation) {
    instrumentation.addTransformer(new InputClockHooks());
  }

  public static void report() {
    if (failure != null) throw new IllegalStateException("Failed to instrument double-tap input", failure);
  }

  public static byte[] apply(ClassLoader loader, String owner, byte[] input) {
    var site = SITES.get(owner);
    if (site == null) return null;
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(owner)) throw new IllegalArgumentException("Wrong input class");
    int[] calls = {0}, reads = {0}, writes = {0};
    var output = cf.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString(site.name) && m.methodType().equalsString(site.descriptor), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
              && i.owner().asInternalName().equals("java/lang/System") && i.name().equalsString("currentTimeMillis")
              && i.type().equalsString("()J")) {
            calls[0]++;
            b.invokestatic(CLOCK, "millis", i.typeSymbol());
            return;
          }
          if (e instanceof FieldInstruction f && f.owner().asInternalName().equals(site.state)
              && f.name().equalsString(site.field) && f.type().equalsString("J")) {
            if (calls[0] != 1) throw new IllegalStateException("Unexpected input clock order in " + owner);
            if (f.opcode() == Opcode.GETFIELD) reads[0]++;
            if (f.opcode() == Opcode.PUTFIELD) writes[0]++;
          }
          b.with(e);
        }));
    if (calls[0] != 1 || reads[0] != (owner.equals(PURGE) ? 0 : 1) || writes[0] != 1)
      throw new IllegalStateException("Unexpected double-tap structure in " + owner + "." + site.name);
    return output;
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (name == null || previous != null || !SITES.containsKey(name)) return null;
    try {
      return apply(loader, name, input);
    } catch (RuntimeException | LinkageError error) {
      failure = error;
      error.printStackTrace();
      return null;
    }
  }
}
