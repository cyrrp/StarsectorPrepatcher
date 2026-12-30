package com.starsector.prepatcher.headless.compat;

import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.List;

/** One implicit exchange stream per commodity. Preserve the AoTD 2.0.2-spp2 matching algorithm. */
public class CampaignTrade implements ClassFileTransformer {
  protected static final String TRADE = "data/kaysaar/aotd/tot/scripts/trade/";
  public static final String TARGET = TRADE + "tasks/AoTDExternalTradeSolver";
  private static final String METHOD = "(L" + TRADE + "AoTDSectorExternalIndex;Ljava/lang/String;)V";
  private static final String PICKER = "com/fs/starfarer/api/util/WeightedRandomPicker";
  private static final ClassDesc RNG = ClassDesc.of("com.starsector.prepatcher.headless.compat.ModCampaignRandom");
  private static final MethodTypeDesc SOURCE = MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)Ljava/util/Random;");
  private static final MethodTypeDesc PICK =
      MethodTypeDesc.ofDescriptor("(L" + PICKER + ";Ljava/util/Random;)Ljava/lang/Object;");
  private static volatile Throwable failure;

  public static void check() {
    if (failure != null) throw new IllegalStateException("AoTD commodity stream transformation", failure);
  }

  @Override
  public final byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    try {
      return rewrite(loader, name, input);
    } catch (RuntimeException | LinkageError error) {
      failure = error;
      return null;
    }
  }

  protected void beforePicker(CodeBuilder code) {}

  protected byte[] rewrite(ClassLoader loader, String name, byte[] input) {
    if (!TARGET.equals(name)) return null;
    var cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(loader)));
    var model = cf.parse(input);
    var method = model.methods().stream()
        .filter(m -> m.methodName().equalsString("runForCommodity") && m.methodType().equalsString(METHOD)).findFirst()
        .orElseThrow();
    var body = method.code().orElseThrow();
    var routed = body.elementStream().filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast)
        .filter(i -> i.owner().asSymbol().equals(RNG)
            && (i.name().equalsString("trade") || i.name().equalsString("commodity")))
        .map(i -> i.name().stringValue() + i.type().stringValue()).toList();
    if (!routed.isEmpty()) {
      if (!routed.equals(List.of("commodity" + SOURCE.descriptorString(), "trade" + PICK.descriptorString(),
          "trade" + PICK.descriptorString())))
        throw new IllegalStateException("Incomplete AoTD trade binding");
      return null;
    }
    var plan = new CodeTransform() {
      int bci, slot, constructors, picks;
      int lastReceiver = -1;
      @Override
      public void accept(CodeBuilder b, CodeElement element) {
        if (!(element instanceof Instruction i)) {
          b.with(element);
          return;
        }
        int pc = bci;
        bci += i.sizeInBytes();
        if (pc == 78) {
          if (i.opcode() != Opcode.NEW) throw new IllegalStateException("Missing seller picker");
          slot = b.allocateLocal(TypeKind.REFERENCE);
          beforePicker(b);
          b.aload(2).invokestatic(RNG, "commodity", SOURCE).astore(slot);
        }
        if (i instanceof InvokeInstruction call && call.owner().asInternalName().equals(PICKER)) {
          if (call.opcode() == Opcode.INVOKESPECIAL && call.name().equalsString("<init>")
              && call.type().equalsString("()V") && (pc == 82 || pc == 91))
            constructors++;
          if (call.name().equalsString("pick")) {
            if (constructors != 2 || call.opcode() != Opcode.INVOKEVIRTUAL
                || !call.type().equalsString("()Ljava/lang/Object;")
                || !(pc == 243 && lastReceiver == 6 || pc == 253 && lastReceiver == 5))
              throw new IllegalStateException("Unexpected AoTD trade picker at " + pc);
            b.aload(slot).invokestatic(RNG, "trade", PICK);
            picks++;
            return;
          }
        }
        lastReceiver = i instanceof LoadInstruction load && i.opcode() == Opcode.ALOAD ? load.slot() : -1;
        b.with(i);
      }
    };
    var changed = cf.transformClass(model, ClassTransform.transformingMethodBodies(method::equals, plan));
    if (plan.picks != 2) throw new IllegalStateException("Expected importer and exporter draws");
    return changed;
  }
}
