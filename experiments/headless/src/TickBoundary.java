import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.security.*;
import java.util.*;

/** Keep ship identity on the add path, and remove presentation calls with no consumer. */
public final class TickBoundary {
  static final Map<String, String> UI = Map.of("data/scripts/util/MagicUIInternal$Companion",
      "1bc05445b23033f355bdfbef5d6fe8b8c92a480f887a9d88b1ccbc259be59693", "org/magiclib/util/MagicUIInternal$Companion",
      "7237d8b47e7c2531e08e9f31da8964caef369585cd925f39a285604e6314a91b");
  static Throwable failure;
  public static byte[] apply(String name, byte[] input) {
    if (name == null || !Boolean.getBoolean("noHudChecks")) return null;
    boolean engine = name.equals("com/fs/starfarer/combat/CombatEngine");
    if (!engine && !UI.containsKey(name)) return null;
    try {
      var cf = ClassFile.of();
      var model = cf.parse(input);
      int[] n = {0};
      byte[] out;
      if (engine) {
        // The M-key query whose return value is immediately popped has no consumer.
        // Keep both queries in developer tools, which are guarded by real branches.
        var dropUnusedKey =
            ClassTransform.transformingMethods(m -> m.methodName().equalsString("advance"), (mb, el) -> {
              if (!(el instanceof CodeModel code)) {
                mb.with(el);
                return;
              }
              var list = code.elementList();
              int at = -1;
              for (int i = 1; i + 1 < list.size(); i++) {
                if (list.get(i - 1) instanceof ConstantInstruction k && Integer.valueOf(50).equals(k.constantValue())
                    && list.get(i) instanceof InvokeInstruction v && v.opcode() == Opcode.INVOKESTATIC
                    && v.owner().asInternalName().equals("org/lwjgl/input/Keyboard")
                    && v.name().equalsString("isKeyDown") && v.type().equalsString("(I)Z")
                    && list.get(i + 1) instanceof Instruction op && op.opcode() == Opcode.POP) {
                  at = i;
                  n[0]++;
                }
              }
              if (at == -1) {
                mb.with(el);
                return;
              }
              int pos = at;
              mb.withCode(b -> {
                for (int i = 0; i < list.size(); i++) if (i < pos - 1 || i > pos + 1) b.with(list.get(i));
              });
            });
        // 'new' is the consumer of the engine's pending object queue. The ship is
        // now in the repository. Publish its ID before any hullmod can run.
        int[] additions = {0};
        var registerShip = ClassTransform.transformingMethodBodies(
            m -> m.methodName().equalsString("new") && m.methodType().equalsString("(Ljava/lang/Object;)V"), (b, e) -> {
              if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
                  && i.owner().asInternalName().equals("com/fs/starfarer/combat/entities/Ship")
                  && i.name().equalsString("applyEffectsAfterShipAddedToCombatEngine")
                  && i.type().equalsString("()V")) {
                additions[0]++;
                b.dup().invokestatic(ClassDesc.of("com.starsector.prepatcher.headless.core.CombatRegistry"), "added",
                    MethodTypeDesc.ofDescriptor("(Lcom/fs/starfarer/api/combat/ShipAPI;)V"));
              }
              b.with(e);
            });
        out = cf.transformClass(model, dropUnusedKey.andThen(registerShip));
        if (additions[0] != 1) throw new IllegalStateException("Expected one RC10 ship registration");
      } else {
        if (!UI.get(name).equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input))))
          throw new IllegalStateException("Unknown MagicUI class");
        // These two companion methods contain solely if(OpenGL15) drawStatusBarMap().
        out = cf.transformClass(model,
            ClassTransform.transformingMethods(
                m -> m.methodName().equalsString("callRenderMethods$MagicLib") && m.methodType().equalsString("()V"),
                (mb, e) -> {
                  if (e instanceof CodeModel) {
                    n[0]++;
                    mb.withCode(CodeBuilder::return_);
                  } else mb.with(e);
                }));
      }
      if (n[0] != 1) throw new IllegalStateException("Expected 1 target, found " + n[0]);
      System.out.printf("[Probe] disabled %s in %s%n", engine ? "unused M-key read" : "MagicUI status bar", name);
      return out;
    } catch (Throwable problem) {
      failure = problem;
      problem.printStackTrace();
      return null;
    }
  }
}
