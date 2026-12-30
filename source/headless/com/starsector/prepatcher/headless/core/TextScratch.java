package com.starsector.prepatcher.headless.core;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/** Reuse the RC10 text reader's 1 MiB scratch only for ordinary VFS streams.
 * Optionally replace its post-decode regex for a literal carriage return.
 * The decoder, read sizes, loop, exception handling and close remain in RC10. */
public final class TextScratch implements ClassFileTransformer {
  private static final ThreadLocal<byte[]> idle = new ThreadLocal<>();
  private static final ClassDesc HERE = TextScratch.class.describeConstable().orElseThrow();
  private final boolean control, literalCR, diagnostics;
  private volatile boolean installed;
  private volatile Throwable failure;

  TextScratch(boolean control, boolean literalCR, boolean diagnostics) {
    this.control = control;
    this.literalCR = literalCR;
    this.diagnostics = diagnostics;
  }

  boolean enabled() {
    return !control || literalCR;
  }

  void requireInstalled() {
    if ((enabled() && !installed) || failure != null)
      throw new IllegalStateException("Missing RC10 scratch adapter", failure);
    if (diagnostics)
      System.out.println("[Probe] text scratch control=" + control + " installed=" + installed + " literalCR=" + literalCR);
  }

  public static byte[] borrow(int size, InputStream input) {
    if (input != null && input.getClass() == BufferedInputStream.class) {
      byte[] buffer = idle.get();
      if (buffer != null && buffer.length == size) {
        // A nested read on the same thread must have its own array.
        idle.set(null);
        return buffer;
      }
    }
    return new byte[size];
  }

  public static void release(byte[] buffer, InputStream input) {
    if (input != null && input.getClass() == BufferedInputStream.class) idle.set(buffer);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (!enabled() || !Spreadsheet.TARGET.equals(name)) return null;
    try {
      var cf = ClassFile.of();
      var model = cf.parse(input);
      Spreadsheet.requirePreserved(model);
      int[] counts = new int[3];
      byte[] updated = cf.transformClass(model,
          ClassTransform.transformingMethods(
              m -> m.methodName().equalsString("super")
                  && m.methodType().equalsString("(Ljava/io/InputStream;)Ljava/lang/String;"),
              MethodTransform.transformingCode(new CodeTransform() {
                boolean oneMiB;
                int cr;
                int slot = -1;
                @Override
                public void accept(CodeBuilder b, CodeElement e) {
                  if (e instanceof Instruction i) {
                    if (oneMiB && i instanceof NewPrimitiveArrayInstruction array
                        && array.typeKind() == TypeKind.BYTE) {
                      b.aload(0).invokestatic(HERE, "borrow",
                          MethodTypeDesc.ofDescriptor("(ILjava/io/InputStream;)[B"));
                      counts[0]++;
                      oneMiB = false;
                      return;
                    }
                    if (counts[0] == 1 && slot == -1) {
                      if (i instanceof StoreInstruction s && s.opcode() == Opcode.ASTORE_1) slot = s.slot();
                      else throw new IllegalStateException("Unexpected RC10 scratch local");
                    }
                    // Only the literal CR removal after chunk decoding. Leave the leading BOM test intact.
                    if (literalCR) {
                      if (cr == 2 && i instanceof InvokeInstruction call && i.opcode() == Opcode.INVOKEVIRTUAL
                          && call.owner().asInternalName().equals("java/lang/String")
                          && call.name().equalsString("replaceAll")
                          && call.type().equalsString("(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;")) {
                        b.pop2().ldc("\r").ldc("").invokevirtual(ConstantDescs.CD_String, "replace", MethodTypeDesc
                            .ofDescriptor("(Ljava/lang/CharSequence;Ljava/lang/CharSequence;)Ljava/lang/String;"));
                        cr = 0;
                        counts[2]++;
                        return;
                      }
                      if (i instanceof ConstantInstruction k && "\\r".equals(k.constantValue())) cr = 1;
                      else if (cr == 1 && i instanceof ConstantInstruction k && "".equals(k.constantValue())) cr = 2;
                      else cr = 0;
                    }
                    if (!control && i.opcode() == Opcode.ARETURN) {
                      b.aload(slot).aload(0).invokestatic(HERE, "release",
                          MethodTypeDesc.ofDescriptor("([BLjava/io/InputStream;)V"));
                      counts[1]++;
                    }
                    oneMiB = !control && i instanceof ConstantInstruction k
                        && Integer.valueOf(1 << 20).equals(k.constantValue());
                  }
                  b.with(e);
                }
              })));
      int scratch = control ? 0 : 1;
      if (counts[0] != scratch || counts[1] != scratch || counts[2] != (literalCR ? 1 : 0))
        throw new IllegalStateException("Unexpected RC10 text reader");
      Spreadsheet.requirePreserved(cf.parse(updated));
      installed = true;
      return updated;
    } catch (Exception | LinkageError error) {
      failure = error;
      if (diagnostics) error.printStackTrace();
      return null;
    }
  }
}
