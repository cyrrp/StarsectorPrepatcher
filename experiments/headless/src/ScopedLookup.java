import com.fs.starfarer.api.SettingsAPI;
import com.fs.util.C;
import java.io.IOException;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.*;
import java.security.*;
import java.util.HexFormat;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Two RC10 pack searches catch and discard every failed per-mod read.
 * Leave their loops, settings validation, mod resolution and parsing in place.
 * Avoid constructing a list of all mount paths on each proven miss.
 */
public final class ScopedLookup implements ClassFileTransformer {
  private static final String VFS = "com/fs/util/C";
  private static final String MAGIC = "org/magiclib/util/api/OtherUtils";
  private static final String SCVE = "data/scripts/SCVE_Utils";
  private static final String SETTINGS = "com/fs/starfarer/api/SettingsAPI";
  private static final ClassDesc HERE = ClassDesc.of("ScopedLookup");
  private static final ThreadLocal<String> request = new ThreadLocal<>();
  private static volatile Throwable failure;
  private static volatile boolean installed;
  private static long rejected, passed;

  public static void register(Instrumentation inst) {
    inst.addTransformer(new ScopedLookup());
  }

  public static void report() {
    if (!installed || failure != null) throw new IllegalStateException("Scoped lookup failed", failure);
    System.out.printf("[Probe] scoped lookup misses=%d candidates=%d%n", rejected, passed);
  }

  public static String loadText(SettingsAPI settings, String path, String id) throws IOException, JSONException {
    request.set(path);
    try {
      return settings.loadText(path, id);
    } finally {
      request.remove();
    }
  }

  public static JSONObject loadJSON(SettingsAPI settings, String path, String id) throws IOException, JSONException {
    request.set(path);
    try {
      return settings.loadJSON(path, id);
    } finally {
      request.remove();
    }
  }

  @SuppressWarnings("serial")
  private static final class Absent extends RuntimeException {
    Absent() {
      super(null, null, false, false);
    }
  }

  // Inside synchronized C.Object(String,boolean), after RC10 consumed both one-shot filters.
  // The public mount list and its elements are mutable. Examine the actual suffix matches
  // under the same lock, including duplicates. A possible hit always uses the original loop.
  public static void probe(List<C.Oo> roots, String path, String suffix, boolean includeMods) {
    if (suffix == null || path == null || request.get() != path) return;
    request.remove();
    for (var root : roots) {
      if (!includeMods && root.Ô00000) continue;
      if (root.o00000 != C.o.Ô00000 || !root.Object.endsWith(suffix)) continue;
      if (MountIndex.find(root.Object, path) != null) {
        passed++;
        return;
      }
    }
    rejected++;
    throw new Absent();
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (!VFS.equals(name) && !MAGIC.equals(name) && !SCVE.equals(name)) return null;
    try {
      var cf =
          ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(loader)));
      var model = cf.parse(input);
      boolean vfs = VFS.equals(name);
      boolean text = MAGIC.equals(name);
      if (!vfs) {
        // Both original catches discard the exception. Never generalize to a caller that reports it.
        String expected = text ? "f814677d68573416aeff3427833dd58a9646574ef18d0739109c9f60974ed34f"
            : "1646acff0ef7b0ded3f921d38c9b87d597f7cf5fc1dc2b2d19d0d8a123253c48";
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
        if (!expected.equals(digest)) throw new IllegalArgumentException("Unrecognized " + name + " " + digest);
      }
      String method = vfs ? "Object(Ljava/lang/String;Z)Ljava/io/InputStream;"
          : text ? "doesFileExist(Lcom/fs/starfarer/api/SettingsAPI;Ljava/lang/String;Ljava/lang/String;)Z"
              : "getModToHullListMap(Ljava/util/Set;)Lcom/fs/starfarer/api/util/ListMap;";
      int[] sites = {0};
      byte[] updated = cf.transformClass(model,
          ClassTransform.transformingMethods(
              m -> (m.methodName().stringValue() + m.methodType().stringValue()).equals(method),
              MethodTransform.transformingCode((b, element) -> {
                if (vfs && element instanceof FieldInstruction f && f.opcode() == Opcode.GETFIELD
                    && f.owner().asInternalName().equals(VFS) && f.name().equalsString("Ò00000")
                    && f.type().equalsString("Ljava/util/List;")) {
                  b.with(f).dup().aload(1).aload(3).iload(2).invokestatic(HERE, "probe",
                      MethodTypeDesc.ofDescriptor("(Ljava/util/List;Ljava/lang/String;Ljava/lang/String;Z)V"));
                  sites[0]++;
                } else if (!vfs && element instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKEINTERFACE
                    && call.owner().asInternalName().equals(SETTINGS)
                    && call.name().equalsString(text ? "loadText" : "loadJSON")) {
                      b.invokestatic(HERE, call.name().stringValue(),
                          call.typeSymbol().insertParameterTypes(0, call.owner().asSymbol()));
                      sites[0]++;
                    } else
                  b.with(element);
              })));
      if (sites[0] != 1) throw new IllegalStateException("Unexpected lookup sites in " + name + ": " + sites[0]);
      if (vfs) installed = true;
      System.out.println("[Probe] scoped lookup " + name);
      return updated;
    } catch (Exception | LinkageError error) {
      failure = error;
      error.printStackTrace();
      return null;
    }
  }
}
