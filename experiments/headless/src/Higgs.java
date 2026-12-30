import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.MessageDigest;
import java.security.ProtectionDomain;
import java.util.HexFormat;

import static java.lang.constant.ConstantDescs.*;

/** Appro-Light 1.3.3. Each mirror consumes the previous tick's anchor angle. */
final class Higgs implements ClassFileTransformer {
  static final String PLUGIN = "originem/al/scripts/plugins/AL_CombatPlugins";
  static final String MANAGER = PLUGIN + "$HiggsManager";
  private static final ClassDesc OWNER = ClassDesc.ofInternalName(MANAGER);
  private static final ClassDesc MIRROR = ClassDesc.ofInternalName(PLUGIN + "$HiggsMirror");
  private static final ClassDesc MAP = ClassDesc.of("java.util.Map");
  private static final ClassDesc LIST = ClassDesc.of("java.util.List");
  private static final ClassDesc COLLECTION = ClassDesc.of("java.util.Collection");
  private static final ClassDesc ITERATOR = ClassDesc.of("java.util.Iterator");
  private static final MethodTypeDesc UPDATE = MethodTypeDesc.of(CD_void, MAP);
  private static volatile Throwable failure;

  static void register(Instrumentation inst) {
    inst.addTransformer(new Higgs());
  }

  static void check() {
    if (failure != null) throw new IllegalStateException("Appro-Light Higgs adapter failed", failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (!PLUGIN.equals(name) && !MANAGER.equals(name)) return null;
    try {
      boolean plugin = PLUGIN.equals(name);
      String expected = plugin ? "0698e63a01e4d353ca1b045e7fad8bba9ad0ab44f4446e5c7a4dc2e763c630af"
          : "b558e28a08acba4adabd02febe6b9da8b06798316dd785d5550199a57e7c77c1";
      if (!expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input))))
        throw new IllegalStateException("Unexpected Appro-Light bytecode for " + name);
      var cf = ClassFile.of(ClassFile.DebugElementsOption.DROP_DEBUG);
      byte[] updated = cf.transformClass(cf.parse(input), (builder, e) -> {
        if (e instanceof MethodModel m
            && (plugin ? m.methodName().equalsString("advance") && m.methodType().equalsString("(FLjava/util/List;)V")
                : m.methodName().equalsString("render") && m.methodType().equalsString("()V"))) {
          if (!plugin) builder.withMethodBody("advanceAnchors", UPDATE, ClassFile.ACC_STATIC | ClassFile.ACC_SYNTHETIC,
              Higgs::anchors);
          builder.transformMethod(m, MethodTransform.transformingCode(new CodeTransform() {
            int offset;
            @Override
            public void accept(CodeBuilder b, CodeElement element) {
              if (element instanceof Instruction i) {
                int pc = offset;
                offset += i.sizeInBytes();
                if (plugin) {
                  // Local 6 is the same LocalData.higgsMaps for the entire active step.
                  // Skip both early returns (no engine, paused). Removed managers are gone.
                  if (pc == 1216) b.aload(6).invokestatic(OWNER, "advanceAnchors", UPDATE);
                } else {
                  // Leave only the visual per-mirror calls in the optional world draw.
                  if (pc >= 20 && pc < 34 || pc >= 63 && pc < 85) return;
                }
              }
              b.with(element);
            }
          }));
        } else builder.with(e);
      });
      System.out.println("[Probe] Higgs anchor update installed " + name);
      return updated;
    } catch (Exception | LinkageError error) {
      failure = error;
      error.printStackTrace();
      return null;
    }
  }

  private static void anchors(CodeBuilder b) {
    var manager = b.newLabel();
    var mirror = b.newLabel();
    var done = b.newLabel();
    b.aload(0).invokeinterface(MAP, "isEmpty", MethodTypeDesc.of(CD_boolean)).ifThen(CodeBuilder::return_);
    b.aload(0).invokeinterface(MAP, "values", MethodTypeDesc.of(COLLECTION))
        .invokeinterface(COLLECTION, "iterator", MethodTypeDesc.of(ITERATOR)).astore(1);
    b.labelBinding(manager).aload(1).invokeinterface(ITERATOR, "hasNext", MethodTypeDesc.of(CD_boolean)).ifeq(done);
    b.aload(1).invokeinterface(ITERATOR, "next", MethodTypeDesc.of(CD_Object)).checkcast(OWNER).astore(2);
    b.aload(2).getfield(OWNER, "mirrors", LIST).astore(3);
    b.aload(3).ifnull(manager);
    b.aload(3).invokeinterface(LIST, "isEmpty", MethodTypeDesc.of(CD_boolean)).ifne(manager);
    // Keep float operation order and indexOf semantics even for repeated entries.
    b.ldc(360f).aload(3).invokeinterface(LIST, "size", MethodTypeDesc.of(CD_int)).i2f().fdiv().fstore(4);
    b.aload(3).invokeinterface(LIST, "iterator", MethodTypeDesc.of(ITERATOR)).astore(5);
    b.labelBinding(mirror).aload(5).invokeinterface(ITERATOR, "hasNext", MethodTypeDesc.of(CD_boolean)).ifeq(manager);
    b.aload(5).invokeinterface(ITERATOR, "next", MethodTypeDesc.of(CD_Object)).checkcast(MIRROR).astore(6);
    b.aload(6).fload(4).aload(3).aload(6).invokeinterface(LIST, "indexOf", MethodTypeDesc.of(CD_int, CD_Object)).i2f()
        .fmul().aload(2).getfield(OWNER, "midlineAngle", CD_float).fadd()
        .invokevirtual(MIRROR, "setAnchorAngleOffSet", MethodTypeDesc.of(CD_void, CD_float)).goto_(mirror);
    b.labelBinding(done).return_();
  }
}
