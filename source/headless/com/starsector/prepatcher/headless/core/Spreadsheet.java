package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.*;
import java.util.*;
import org.json.JSONException;
import org.json.JSONObject;

/** RC10 getMergedSpreadsheetDataForMod. Index the first matching row within one merge. */
public final class Spreadsheet implements ClassFileTransformer {
  static final String TARGET = "com/fs/starfarer/loading/LoadingUtils";
  private static final String MERGE = "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Lorg/json/JSONArray;";
  private static volatile Spreadsheet adapter;
  private static volatile byte[] indexedMerge;
  private final TextScratch text;
  private final boolean diagnostics;
  private volatile boolean installed;
  private volatile Throwable failure;

  private Spreadsheet(boolean controlScratch, boolean literalCR, boolean diagnostics) {
    this.diagnostics = diagnostics;
    text = new TextScratch(controlScratch, literalCR, diagnostics);
  }

  /** Register both RC10 LoadingUtils edits in order, before Prepatcher. Control disables only buffer reuse. */
  public static synchronized void register(Instrumentation inst, boolean controlScratch, boolean literalCR,
      boolean diagnostics) {
    if (adapter != null) throw new IllegalStateException("LoadingUtils adapters already registered");
    adapter = new Spreadsheet(controlScratch, literalCR, diagnostics);
    inst.addTransformer(adapter);
    if (adapter.text.enabled()) inst.addTransformer(adapter.text);
  }

  public static void requireInstalled() {
    var current = adapter;
    if (current == null || !current.installed || current.failure != null)
      throw new IllegalStateException("Missing RC10 CSV index", current == null ? null : current.failure);
    current.text.requireInstalled();
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (!TARGET.equals(name)) return null;
    try {
      byte[] updated = apply(input);
      installed = true;
      if (diagnostics) System.out.println("[Probe] Indexed RC10 getMergedSpreadsheetDataForMod");
      return updated;
    } catch (RuntimeException | LinkageError e) {
      failure = e;
      if (diagnostics) e.printStackTrace();
      return null;
    }
  }

  private static byte[] body(ClassModel model) {
    return model.methods().stream()
        .filter(m -> m.methodName().equalsString("Ò00000") && m.methodType().equalsString(MERGE)).findFirst()
        .orElseThrow().findAttribute(Attributes.code()).orElseThrow().codeArray();
  }

  // Both edits use a shared constant pool. Text loading must leave the entire CSV merge untouched.
  static void requirePreserved(ClassModel model) {
    if (!Arrays.equals(indexedMerge, body(model))) throw new IllegalStateException("Lost the RC10 CSV index");
  }

  static byte[] apply(byte[] input) {
    // Offsets and local slots below belong to the unmodified RC10 class, before PP.
    try {
      var actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!actual.equals("bedd18a724644592fd6d240962b08d0a4cf63953dfc7fad9781db1461a03da0f"))
        throw new IllegalStateException("Unexpected RC10 LoadingUtils " + actual);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    var cf = ClassFile.of(ClassFile.StackMapsOption.GENERATE_STACK_MAPS);
    var index = Index.class.describeConstable().orElseThrow();
    var model = cf.parse(input);
    var method = model.methods().stream()
        .filter(m -> m.methodName().equalsString("Ò00000") && m.methodType().equalsString(MERGE)).findFirst()
        .orElseThrow();
    byte[] result = cf.transformClass(model,
        ClassTransform.transformingMethods(m -> m == method, MethodTransform.transformingCode(new CodeTransform() {
          int slot, offset;

          @Override
          public void atStart(CodeBuilder b) {
            slot = b.allocateLocal(TypeKind.REFERENCE);
            b.new_(index).dup().invokespecial(index, "<init>", MethodTypeDesc.ofDescriptor("()V")).astore(slot);
          }

          @Override
          public void accept(CodeBuilder b, CodeElement e) {
            if (e instanceof Instruction i) {
              int pc = offset;
              offset += i.sizeInBytes();
              // Preserve path.contains(modId), both CSV parsers, fs_rowSource and both appends.
              // Rows are local 4. Local 13 holds the incoming key from JSONObject.getString.
              if (pc == 436) b.aload(slot).aload(4).aload(0).aload(13).invokevirtual(index, "removeFirst",
                  MethodTypeDesc.ofDescriptor("(Ljava/util/List;Ljava/lang/String;Ljava/lang/String;)V"));
              if (pc >= 436 && pc < 501) return;
              if (pc == 534)
                b.aload(4).invokestatic(index, "compact", MethodTypeDesc.ofDescriptor("(Ljava/util/List;)V"));
            }
            b.with(e);
          }
        })));
    indexedMerge = body(cf.parse(result));
    return result;
  }

  public static final class Index {
    private final Map<String, ArrayDeque<Integer>> positions = new HashMap<>();
    private int scanned;

    public void removeFirst(List<JSONObject> rows, String column, String key) throws JSONException {
      // The preferred file can contain duplicates. Match them in order, and read
      // no further than the original loop would, even if a later row lacks a key.
      var known = positions.get(key);
      if (known != null && !known.isEmpty()) {
        rows.set(known.removeFirst(), null);
        return;
      }
      while (scanned < rows.size()) {
        int i = scanned++;
        String value = rows.get(i).getString(column);
        if (key.equals(value)) {
          rows.set(i, null);
          return;
        }
        positions.computeIfAbsent(value, ignored -> new ArrayDeque<>(1)).addLast(i);
      }
    }

    public static void compact(List<JSONObject> rows) {
      rows.removeIf(Objects::isNull);
    }
  }
}
