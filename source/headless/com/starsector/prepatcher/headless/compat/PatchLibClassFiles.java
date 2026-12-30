package com.starsector.prepatcher.headless.compat;

import java.lang.classfile.*;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;

/** Keep PatchLib's ASM_FIRST reader and writer on the same backend for each class. */
public final class PatchLibClassFiles {
  private static final String BB = "patchlib/bytebuddy/";
  private static final String VERSION = BB + "ClassFileVersion";
  private static final String READER = BB + "utility/AsmClassReader", WRITER = BB + "utility/AsmClassWriter";
  private static final String READ = READER + "$Factory$Default$2", WRITE = WRITER + "$Factory$Default$2";
  private static volatile boolean reader, writer;

  private PatchLibClassFiles() {}

  // An ASM reader paired with the JDK writer can produce invalid stack maps.
  public static boolean paired(byte[] bytes) {
    return writer && bytes != null && bytes.length >= 8;
  }

  static void check() {
    if (reader != writer) throw new IllegalStateException("Incomplete PatchLib class file pair");
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    boolean read = READ.equals(name);
    if (!read && !WRITE.equals(name)) return null;
    if (loader != PatchLibClassFiles.class.getClassLoader()) return null;
    var cf = ClassFile.of();
    var type = read ? "([BZ)L" + READER + ";" : "(IL" + READER + ";L" + BB + "pool/TypePool;)L" + WRITER + ";";
    int[] matches = {0};
    var output = cf.transformClass(cf.parse(input), ClassTransform.transformingMethods((mb, element) -> {
      if (!(element instanceof CodeAttribute code) || !code.parent().orElseThrow().methodName().equalsString("make")
          || !code.parent().orElseThrow().methodType().equalsString(type)) {
        mb.with(element);
        return;
      }
      var ops = code.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
      // Both defaults dispatch to ASM_ONLY on the null loader and <= latest() branches.
      int entry = read ? 12 : 13;
      if (ops.size() <= entry || !(ops.get(2) instanceof BranchInstruction boot && boot.opcode() == Opcode.IFNULL)
          || !version(ops.get(3), "ofThisVm") || !version(ops.get(4), "latest")
          || !(ops.get(5) instanceof InvokeInstruction compare && compare.name().equalsString("isGreaterThan")
              && compare.owner().asInternalName().equals(VERSION)
              && compare.type().equalsString("(L" + VERSION + ";)Z"))
          || !(ops.get(6) instanceof BranchInstruction asm && asm.opcode() == Opcode.IFEQ
              && code.labelToBci(asm.target()) == code.labelToBci(boot.target())
              && code.labelToBci(asm.target()) == ops.stream().limit(entry).mapToInt(Instruction::sizeInBytes).sum())
          || !(ops.get(7) instanceof FieldInstruction jdk && jdk.opcode() == Opcode.GETSTATIC
              && jdk.name().equalsString("CLASS_FILE_API_ONLY"))
          || !(ops.get(entry) instanceof FieldInstruction field && field.opcode() == Opcode.GETSTATIC
              && field.name().equalsString("ASM_ONLY") && field.owner().equals(jdk.owner())))
        throw new IllegalStateException("Unexpected PatchLib factory " + name);
      mb.transformCode(code, (b, e) -> {
        if (!(e instanceof InvokeInstruction i) || !version(i, "ofThisVm")) {
          b.with(e);
          return;
        }
        matches[0]++;
        if (read) {
          var vm = b.newLabel();
          var compareVersion = b.newLabel();
          b.aload(1)
              .invokestatic(PatchLibClassFiles.class.describeConstable().orElseThrow(), "paired",
                  MethodTypeDesc.ofDescriptor("([B)Z"))
              .ifeq(vm).aload(1)
              .invokestatic(ClassDesc.ofInternalName(VERSION), "ofClassFile",
                  MethodTypeDesc.ofDescriptor("([B)L" + VERSION + ";"))
              .goto_(compareVersion).labelBinding(vm).with(e).labelBinding(compareVersion);
        } else {
          b.aload(2).instanceOf(ClassDesc.ofInternalName(READER + "$ForAsm")).ifne(asm.target()).with(e);
        }
      });
    }));
    if (matches[0] != 1) throw new IllegalStateException("Missing PatchLib factory " + name);
    if (read) reader = true;
    else writer = true;
    if (reader && writer) System.out.println("[Headless] PatchLib class file pair installed");
    return output;
  }

  private static boolean version(Instruction op, String name) {
    return op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
        && i.owner().asInternalName().equals(VERSION) && i.name().equalsString(name)
        && i.type().equalsString("()L" + VERSION + ";");
  }
}
