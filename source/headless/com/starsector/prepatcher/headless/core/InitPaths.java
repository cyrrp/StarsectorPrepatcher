package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.*;
import java.lang.instrument.*;
import java.security.*;
import java.util.Arrays;
import java.util.HexFormat;

/** One RC10 VFS transformation. Match single and merged reads once, keeping the filters,
 * diagnostics, per-mount checks and stream origin in the loader's own traversal. */
public final class InitPaths implements ClassFileTransformer {
  private static final String TARGET = "com/fs/util/C";
  // Local fs.common_obf.jar before any transformations.
  private static final String EXPECTED = "687c72164621c1dd3fb9cc981b695d0174bace9623c68b9f1b0b096e8094867f";
  private static final ClassDesc BUILDER = ClassDesc.of("java.lang.StringBuilder");
  private static final ClassDesc MOUNTS = ClassDesc.of("com.starsector.prepatcher.headless.core.MountIndex");
  private static final ClassDesc PATHS = SearchPaths.class.describeConstable().orElseThrow();

  private static ClassDesc origin;

  static synchronized void observeFiles(ClassDesc observer) {
    if (adapter == null || installed || origin != null)
      throw new IllegalStateException("Select ship materials before loading indexed assets");
    origin = observer;
  }

  private static volatile boolean installed;
  private static volatile Throwable failure;
  private static volatile InitPaths adapter;
  private final ClassDesc scope, log;
  final boolean control, prune, diagnostics;

  private InitPaths(ClassDesc scope, boolean control, boolean owners, boolean diagnostics) {
    this.scope = scope;
    this.control = control;
    prune = !control && owners;
    log = control ? BUILDER : PATHS;
    this.diagnostics = diagnostics;
  }

  /** Only for a read-only resource tree. The optional lookup owner is supplied by the compatibility layer. */
  public static synchronized void register(Instrumentation inst, ClassDesc scope, boolean control, boolean owners,
      boolean diagnostics) {
    if (adapter != null) throw new IllegalStateException("File mount adapter already registered");
    adapter = new InitPaths(scope, control, owners, diagnostics);
    inst.addTransformer(adapter);
  }

  static InitPaths adapter() {
    return adapter;
  }

  public static void requireInstalled() {
    if (!installed || failure != null) throw new IllegalStateException("File mount adapter did not install", failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (!TARGET.equals(name) || cls != null) return null;
    try {
      String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!EXPECTED.equals(digest)) throw new IllegalArgumentException("Unexpected RC10 FileLoader " + digest);
      byte[] out = rewrite(input);
      installed = true;
      if (diagnostics)
        System.err.println("[InitPaths] APPLIED FileLoader control=" + control + " scoped=" + (scope != null)
            + " mountOwners=" + prune);
      return out;
    } catch (Exception | LinkageError e) {
      failure = e;
      if (diagnostics) System.err.println("[InitPaths] failed " + e);
      return null;
    }
  }

  private byte[] rewrite(byte[] input) {
    var cf = ClassFile.of(ClassFile.StackMapsOption.GENERATE_STACK_MAPS, ClassFile.ClassHierarchyResolverOption
        .of(ClassHierarchyResolver.ofResourceParsing(ClassLoader.getSystemClassLoader())));
    var model = cf.parse(input);
    int[] changed = {0}, count = {0, 0}, streams = {0};
    var bytes = cf.transformClass(model, (cb, element) -> {
      if (element instanceof MethodModel m) {
        boolean single = m.methodName().equalsString("Object")
            && m.methodType().equalsString("(Ljava/lang/String;Z)Ljava/io/InputStream;");
        boolean merged = m.methodName().equalsString("Ò00000")
            && m.methodType().equalsString("(Ljava/lang/String;)Ljava/util/List;");
        if (single || merged) {
          cb.transformMethod(m, MethodTransform
              .transformingCode(CodeTransform.ofStateful(() -> new Accumulator(single ? 4 : 3, scope != null && single))));
          changed[0]++;
          return;
        }
        var sig = m.methodType().stringValue();
        boolean listing = switch (m.methodName().stringValue() + sig) {
          case "o00000(Ljava/lang/String;Ljava/lang/String;)Ljava/util/List;",
              "o00000(Ljava/lang/String;Ljava/lang/String;Z)Ljava/util/List;",
              "Object(Ljava/lang/String;)Ljava/util/List;" ->
            true;
          default -> false;
        };
        if (listing) {
          cb.transformMethod(m, MethodTransform.transformingCode((b, item) -> {
            if (item instanceof InvokeInstruction call && call.owner().asInternalName().equals("java/io/File")
                && call.name().equalsString("<init>") && call.type().equalsString("(Ljava/lang/String;)V")) {
              b.invokestatic(MOUNTS, "directory",
                  MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)Ljava/lang/String;"));
              count[1]++;
            }
            b.with(item);
          }));
          return;
        }
        if (sig.equals("(Ljava/lang/String;Lcom/fs/util/C$Oo;)Ljava/io/InputStream;")
            || sig.equals("(Ljava/lang/String;Lcom/fs/util/C$Oo;)Ljava/io/File;")
            || sig.equals("(Ljava/lang/String;Lcom/fs/util/C$Oo;)J")) {
          boolean time = sig.endsWith(")J");
          cb.transformMethod(m, MethodTransform.transformingCode(new CodeTransform() {
            public void atStart(CodeBuilder b) {
              var present = b.newLabel();
              b.aload(2).getfield(ClassDesc.of("com.fs.util.C$Oo"), "Object", ConstantDescs.CD_String).aload(1).aload(2)
                  .getfield(ClassDesc.of("com.fs.util.C$Oo"), "o00000", ClassDesc.of("com.fs.util.C$o"))
                  .invokestatic(MOUNTS, "lookup",
                      MethodTypeDesc
                          .ofDescriptor("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Enum;)Ljava/lang/String;"))
                  .astore(1).aload(1).ifnonnull(present);
              if (time) b.lconst_0().lreturn();
              else b.aconst_null().areturn();
              b.labelBinding(present);
            }
            private int pc;
            public void accept(CodeBuilder b, CodeElement s) {
              // Pinned C.Ô00000(name, mount) returns the opened stream with the final File
              // in local 4. A classpath result has no replayable file.
              if (s instanceof Instruction i) {
                if (origin != null && sig.endsWith(")Ljava/io/InputStream;") && (pc == 74 || pc == 97 || pc == 157)) {
                  if (i.opcode() != Opcode.ARETURN) throw new IllegalStateException("Unexpected RC10 stream");
                  if (pc == 97) b.aconst_null();
                  else b.aload(4);
                  b.invokestatic(origin, "opened", MethodTypeDesc.ofDescriptor("(Ljava/io/File;)V"));
                  streams[0]++;
                }
                pc += i.sizeInBytes();
              }
              b.with(s);
            }
          }));
          count[0]++;
          return;
        }
      }
      cb.with(element);
    });
    if (origin != null && streams[0] != 3) throw new IllegalStateException("Missing RC10 stream origin");
    if (changed[0] != 2) throw new IllegalStateException("FileLoader method count " + changed[0]);
    if (count[1] != 7) throw new IllegalStateException("File listing sites=" + count[1]);
    if (count[0] != 3) throw new IllegalStateException("File lookup methods=" + count[0]);
    var errors = cf.verify(bytes);
    if (!errors.isEmpty()) throw new IllegalStateException(errors.getFirst());
    return bytes;
  }

  // The actual lookup still visits each mount. Reuse only the error text for the same
  // sequence of immutable strings. A nested lookup can replace last, never our snapshot.
  public static final class SearchPaths {
    private record Snapshot(String[] parts, String message) {}
    private static volatile Snapshot last = new Snapshot(new String[0], null);
    private final Snapshot prior = last;
    private String[] parts = prior.parts;
    private int size;

    public SearchPaths add(String value) {
      if (parts == prior.parts) {
        if (size < parts.length && parts[size] == value) {
          size++;
          return this;
        }
        parts = Arrays.copyOf(parts, size + 8);
      } else if (size == parts.length) parts = Arrays.copyOf(parts, size * 2);
      parts[size++] = value;
      return this;
    }

    public String finish() {
      if (parts == prior.parts && size == parts.length && prior.message != null) return prior.message;
      var exact = Arrays.copyOf(parts, size);
      var text = String.join("", exact);
      // Preserve RC10's exception for an empty search list.
      String result = text.substring(0, text.length() - 1);
      if (size <= 4096 && result.length() <= 262144) last = new Snapshot(exact, result);
      return result;
    }
  }

  // The two pinned methods build their diagnostics with the same append and trim sequences.
  private final class Accumulator implements CodeTransform {
    private final int slot;
    private final boolean scoped;
    private int stores, loads, skip, probes, opens;
    Accumulator(int slot, boolean scoped) {
      this.scoped = scoped;
      this.slot = slot;
    }

    @Override
    public void accept(CodeBuilder b, CodeElement e) {
      if (!(e instanceof Instruction)) {
        b.with(e);
        return;
      }
      if (skip > 0) {
        skip--;
        return;
      }
      if (scoped && e instanceof FieldInstruction f && f.opcode() == Opcode.GETFIELD
          && f.owner().asInternalName().equals(TARGET) && f.name().equalsString("Ò00000")
          && f.type().equalsString("Ljava/util/List;")) {
        // Both one-shot filters have already been consumed. Keep the actual list on the stack.
        b.with(f).dup().aload(1).aload(3).iload(2).invokestatic(scope, "probe",
            MethodTypeDesc.ofDescriptor("(Ljava/util/List;Ljava/lang/String;Ljava/lang/String;Z)V"));
        probes++;
        return;
      }
      if (e instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKEVIRTUAL
          && call.owner().asInternalName().equals(TARGET) && call.name().equalsString("Ô00000")
          && call.type().equalsString("(Ljava/lang/String;Lcom/fs/util/C$Oo;)Ljava/io/InputStream;")) {
        opens++;
        if (prune) {
          b.invokestatic(MOUNTS, "open",
              call.typeSymbol().insertParameterTypes(0, call.owner().asSymbol()));
          return;
        }
      }
      if (stores == 0 && e instanceof ConstantInstruction k && "".equals(k.constantValue())) {
        b.new_(log).dup().invokespecial(log, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void));
        return;
      }
      if (stores >= 1 && stores <= 2) {
        if (e instanceof NewObjectInstruction n && n.className().asSymbol().equals(BUILDER)) {
          // NEW, DUP, ALOAD slot, String.valueOf, StringBuilder.<init>
          b.aload(slot);
          skip = 4;
          return;
        }
        if (e instanceof InvokeInstruction i && i.name().equalsString("toString")) return;
        if (!control && e instanceof InvokeInstruction i && i.name().equalsString("append")) {
          b.invokevirtual(log, "add", MethodTypeDesc.of(log, ConstantDescs.CD_String));
          return;
        }
      }
      if (e instanceof StoreInstruction s && s.slot() == slot) stores++;
      if (e instanceof LoadInstruction l && l.slot() == slot && ++loads == 1) {
        if (!control) {
          // Replace s.substring(0, s.length() - 1). The next ASTORE still stores a String.
          b.aload(slot).invokevirtual(log, "finish", MethodTypeDesc.of(ConstantDescs.CD_String));
          skip = 6;
          return;
        }
        b.aload(slot).invokevirtual(log, "toString", MethodTypeDesc.of(ConstantDescs.CD_String)).astore(slot);
      }
      b.with(e);
    }

    @Override
    public void atEnd(CodeBuilder b) {
      if (probes != (scoped ? 1 : 0) || opens != 1) throw new IllegalStateException("unexpected RC10 root search");
      if (stores != 4 || loads != (control ? 3 : 2) || skip != 0) throw new IllegalStateException("unexpected accumulator");
    }
  }
}
