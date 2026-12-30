import com.starsector.prepatcher.headless.core.FacingGuard;
import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.*;
import java.security.ProtectionDomain;
import java.util.Arrays;

public final class NativeAgent implements ClassFileTransformer {
  static Instrumentation inst;
  static Throwable issue;
  static boolean installed;
  static final String CE = "com/fs/starfarer/combat/CombatEngine", CS = "com/fs/starfarer/combat/CombatState";
  static final ClassDesc HERE = ClassDesc.of("NativeTest");
  public static void premain(String args, Instrumentation i) {
    inst = i;
    i.addTransformer(new NativeAgent());
  }
  static void mark(CodeBuilder b, String method) {
    b.invokestatic(HERE, method, MethodTypeDesc.ofDescriptor("()V"));
  }
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain pd, byte[] input) {
    if (name == null || loader == null) return null;
    try {
      var ordered = OrderProbe.apply(name, input);
      if (ordered != null) return ordered;
      if (FacingGuard.SHIP.equals(name)) return FacingGuard.apply(input);
      if (CE.equals(name)) return java.util.Objects.requireNonNull(TickBoundary.apply(name, input));
      if (!CS.equals(name)) return null;
      var cf = ScriptHierarchy.reader(loader);
      var model = cf.parse(input);
      int[] n = new int[7];
      Opcode[] prior = {null};
      byte[] out = cf.transformClass(model,
          ClassTransform.transformingMethodBodies(
              m -> m.methodName().equalsString("traverse") && m.methodType().equalsString("()Ljava/lang/String;"),
              (b, e) -> {
                var last = prior[0];
                if (e instanceof Instruction i) prior[0] = i.opcode();
                if (e instanceof FieldInstruction f && f.opcode() == Opcode.PUTFIELD
                    && f.owner().asInternalName().equals(CS) && f.name().equalsString("warroom")
                    && last == Opcode.INVOKESPECIAL) {
                  n[0]++;
                  b.with(e);
                  mark(b, "spawn");
                  return;
                }
                if (e instanceof StoreInstruction s && s.opcode() == Opcode.FSTORE && s.slot() == 5
                    && last == Opcode.FADD) {
                  n[1]++;
                  b.pop().ldc(1f / 60).with(e);
                  return;
                }
                if (e instanceof InvokeInstruction i) {
                  var owner = i.owner().asInternalName();
                  var method = i.name().stringValue();
                  var desc = i.type().stringValue();
                  if (owner.equals(CE) && method.equals("advance") && desc.startsWith("(FLcom/fs/starfarer/util/")) {
                    if (++n[2] == 1) mark(b, "unexpected");
                    else {
                      b.dup2().pop().invokestatic(HERE, "before", MethodTypeDesc.ofDescriptor("(F)V")).with(e);
                      mark(b, "after");
                      return;
                    }
                  }
                  if (owner.equals("com/fs/starfarer/combat/oOOO/B") && method.equals("new")
                      && desc.startsWith("(FL")) {
                    n[3]++;
                    mark(b, "mapStep");
                  }
                  boolean draw = owner.equals(CE) && method.equals("render") && desc.equals("(Z)V");
                  boolean bg = owner.equals(CE) && method.equals("renderBG") && desc.equals("(FF)V");
                  boolean layer = owner.equals(CE) && method.startsWith("renderAboveWidgetsIn") && desc.equals("()V")
                      || owner.equals("com/fs/starfarer/combat/oOOO/B")
                          && desc.equals("(Lcom/fs/starfarer/combat/CombatViewport;)V")
                          && (method.equals("new") || method.equals("o00000"));
                  if (draw || bg || layer) {
                    if (draw) n[4]++;
                    else n[5]++;
                    b.ldc(method).invokestatic(HERE, "drawStart", MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)V"))
                        .with(e);
                    mark(b, "drawEnd");
                    return;
                  }
                  if ((owner.equals("org/lwjgl/opengl/Display") || owner.equals("com/genir/renderer/overrides/Sync"))
                      && method.equals("update") && desc.equals("(Z)V")) {
                    n[6]++;
                    mark(b, "present");
                    b.with(e);
                    mark(b, "swapped");
                    return;
                  }
                }
                b.with(e);
              }));
      System.out.println("[Reference] sites=" + Arrays.toString(n));
      if (!Arrays.equals(n, new int[]{1, 1, 2, 1, 1, 6, 1}))
        throw new IllegalStateException("Unexpected RC10 traverse");
      installed = true;
      return out;
    } catch (Throwable t) {
      issue = t;
      t.printStackTrace();
      return null;
    }
  }
}
