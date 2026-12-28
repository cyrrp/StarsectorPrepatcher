package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.*;
import java.io.File;
import java.io.InputStream;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.*;

/** Add an issued PNG only to the final empty lookup, before FR applies its singular filters. */
final class IssuedNormalMaps implements StructuredPatch<IssuedNormalMaps.Plan> {
  private static final String FR = "com/genir/renderer/overrides/loading/";
  static final String TARGET = FR + "FileLoaderFast";
  private static final String RESOURCE = FR + "ResourceHandle", ADAPTER = RESOURCE + "Adapter";
  private static final String CACHE = GraphicsLibPerSpriteNormalCache.HOOK;
  private static final String FIELD = "spp$issuedNormals", TYPE = "L" + CACHE + "$Issued;";
  private static final String LIST = "Ljava/util/List;";
  private static final String HANDLE = "Ljava/lang/invoke/MethodHandle;";
  private static final String ATTACH = "(" + LIST + "Ljava/lang/Object;)" + TYPE;
  private static final String OFFER = "(" + LIST + TYPE + "Ljava/lang/String;" + HANDLE + HANDLE + ")V";
  private static final Handle CREATE = new Handle(H_NEWINVOKESPECIAL, RESOURCE, "<init>",
      "(Ljava/io/File;Lcom/fs/util/C$Oo;Ljava/lang/String;)V", false);
  private static final Handle WRAP = new Handle(H_NEWINVOKESPECIAL, ADAPTER, "<init>", "(L" + RESOURCE + ";)V", false);
  private static final int ACCESS = ACC_PRIVATE | ACC_FINAL | ACC_SYNTHETIC;

  private final ClassLoader runtime;
  IssuedNormalMaps(ClassLoader runtime) {
    this.runtime = runtime;
  }

  static boolean visible(ClassLoader loader) {
    try {
      String cache = CACHE.replace('/', '.');
      return Class.forName(cache, false, loader).getClassLoader() == loader
          && Class.forName(cache + "$Issued", false, loader).getClassLoader() == loader;
    } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
      return false;
    }
  }

  // Check the actual FR remap, not the pre-remap classes in its jar. Never initialize either class.
  static void constructors(ClassLoader loader) {
    try {
      var location = Class.forName("com.fs.util.C$Oo", false, loader);
      var handle = Class.forName(RESOURCE.replace('/', '.'), false, loader);
      var adapter = Class.forName(ADAPTER.replace('/', '.'), false, loader).asSubclass(InputStream.class);
      var path = adapter.getMethod("getFilePath");
      if (path.getReturnType() != java.nio.file.Path.class || java.lang.reflect.Modifier.isStatic(path.getModifiers()))
        throw mismatch("expected FR file path");
      if (handle.getClassLoader() != loader || adapter.getClassLoader() != loader
          || !handle.getConstructor(File.class, location, String.class).canAccess(null)
          || !adapter.getConstructor(handle).canAccess(null))
        throw mismatch("foreign FR constructors");
    } catch (ReflectiveOperationException | ClassCastException | LinkageError | SecurityException unavailable) {
      throw mismatch("unavailable FR resource constructors");
    }
  }

  record Plan(ClassNode owner, MethodNode init, AbstractInsnNode exit, MethodNode read, MethodInsnNode empty) {
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    if (!TARGET.equals(node.name)) throw mismatch("expected FR file catalog");
    var init = requireMethod(node, "<init>", "(" + LIST + ")V");
    var exit = requireSingleReturn(init, "file catalog");
    var read = requireMethod(node, "loadInputStreams", "(Ljava/lang/String;)" + LIST);
    if ((node.access & ACC_PUBLIC) == 0 || (read.access & (ACC_PUBLIC | ACC_STATIC)) != ACC_PUBLIC
        || countStores(read, 1) != 0 || countStores(init, 1) != 0
        || requireField(node, "allLocations", LIST).access != (ACC_PRIVATE | ACC_FINAL))
      throw mismatch("expected original path and fixed locations");
    var roots = onlyField(init, PUTFIELD, TARGET, "allLocations", LIST, "registered locations");
    requireVar(previousMeaningful(roots), ALOAD, 1, "locations");
    requireVar(previousMeaningful(previousMeaningful(roots)), ALOAD, 0, "catalog");
    if (init.instructions.indexOf(roots) >= init.instructions.indexOf(exit)
        || meaningfulInstructions(init).stream().anyMatch(
            i -> i instanceof JumpInsnNode || i instanceof TableSwitchInsnNode || i instanceof LookupSwitchInsnNode)
        || !init.tryCatchBlocks.isEmpty())
      throw mismatch("expected unconditional catalog initialization");
    var cp = only(calls(read, INVOKEVIRTUAL, "java/lang/ClassLoader", "getResourceAsStream",
        "(Ljava/lang/String;)Ljava/io/InputStream;"), "classpath fallback");
    requireVar(previousMeaningful(cp), ALOAD, 1, "classpath path");
    var stream = requireVar(nextMeaningful(cp), ASTORE, "classpath stream");
    requireVar(nextMeaningful(stream), ALOAD, stream.var, "stream");
    var miss = requireJump(nextMeaningful(nextMeaningful(stream)), IFNULL, "missing classpath entry");
    var result = requireVar(nextMeaningful(miss.label), ALOAD, "final providers");
    var pop = previousMeaningful(result);
    var add = previousMeaningful(pop);
    if (pop.getOpcode() != POP || countStores(read, result.var) != 1) throw mismatch("expected single provider list");
    requireCall(asMethod(add, "classpath"), INVOKEINTERFACE, "java/util/List", "add", "(Ljava/lang/Object;)Z",
        "classpath provider");
    var pair = previousMeaningful(add);
    requireCall(asMethod(pair, "classpath"), INVOKESPECIAL, "com/fs/util/container/Pair", "<init>",
        "(Ljava/lang/Object;Ljava/lang/Object;)V", "classpath pair");
    requireVar(previousMeaningful(pair), ALOAD, stream.var, "classpath stream");
    var empty = only(calls(read, INVOKEINTERFACE, "java/util/List", "isEmpty", "()Z").stream()
        .filter(c -> read.instructions.indexOf(c) > read.instructions.indexOf(cp)).toList(), "final empty test");
    var present = requireJump(nextMeaningful(empty), IFEQ, "return providers");
    var providers = nextMeaningful(present.label);
    requireVar(providers, ALOAD, result.var, "returned providers");
    if (previousMeaningful(providers).getOpcode() != ATHROW || nextMeaningful(providers).getOpcode() != ARETURN
        || hasExternalControlFlowEntry(read, result, empty))
      throw mismatch("expected original missing-resource throw and return");

    var locations = calls(read, INVOKEVIRTUAL, RESOURCE, "getLocation", "()Lcom/fs/util/C$Oo;");
    var adapter = only(calls(read, INVOKESPECIAL, ADAPTER, "<init>", "(L" + RESOURCE + ";)V"), "adapter");
    if (locations.isEmpty() || read.instructions.indexOf(adapter) >= read.instructions.indexOf(cp))
      throw mismatch("expected FR handles before classpath");
    if (runtime != null) constructors(runtime);
    var field = findField(node, FIELD);
    boolean patched = field != null;
    requireCount("issued normal hooks", countCalls(node, -1, CACHE, null, null), patched ? 2 : 0);
    requireCount("issued normal field uses",
        node.methods.stream().mapToInt(m -> countFields(m, -1, TARGET, FIELD, null)).sum(), patched ? 2 : 0);
    if (!patched) {
      if (nextMeaningful(result) != empty) throw mismatch("unexpected final lookup");
      return Match.plan(new Plan(node, init, exit, read, empty));
    }
    requirePrivateSyntheticField(field, FIELD, TYPE, ACCESS);
    var store = previousMeaningful(exit);
    requireField(store, PUTFIELD, TARGET, FIELD, TYPE, "catalog");
    var attach = previousMeaningful(store);
    requireCall(asMethod(attach, "catalog"), INVOKESTATIC, CACHE, "attach", ATTACH, "catalog");
    var arg = previousMeaningful(attach);
    requireVar(arg, ALOAD, 0, "catalog owner");
    var sources = previousMeaningful(arg);
    requireField(sources, GETFIELD, TARGET, "allLocations", LIST, "locations");
    var begin = previousMeaningful(previousMeaningful(sources));
    requireVar(begin, ALOAD, 0, "catalog");
    requireVar(nextMeaningful(begin), ALOAD, 0, "locations owner");
    var n = nextMeaningful(result);
    if (n.getOpcode() != DUP) throw mismatch("expected original provider list");
    requireVar(n = nextMeaningful(n), ALOAD, 0, "catalog");
    requireField(n = nextMeaningful(n), GETFIELD, TARGET, FIELD, TYPE, "issued normals");
    requireVar(n = nextMeaningful(n), ALOAD, 1, "requested path");
    requireHandle(n = nextMeaningful(n), CREATE);
    requireHandle(n = nextMeaningful(n), WRAP);
    requireCall(asMethod(n = nextMeaningful(n), "offer"), INVOKESTATIC, CACHE, "offer", OFFER, "offer");
    if (nextMeaningful(n) != empty) throw mismatch("missing final empty check");
    return Match.alreadyApplied("verified loader-local normals after classpath");
  }

  private static void requireHandle(AbstractInsnNode insn, Handle owner) {
    if (!(insn instanceof LdcInsnNode ldc) || !owner.equals(ldc.cst)) throw mismatch("expected " + owner);
  }

  @Override
  public PatchReport mutate(Plan plan) {
    plan.owner.fields.add(new FieldNode(ACCESS, FIELD, TYPE, null, null));
    var bind = new InsnList();
    bind.add(new VarInsnNode(ALOAD, 0));
    bind.add(new VarInsnNode(ALOAD, 0));
    bind.add(new FieldInsnNode(GETFIELD, TARGET, "allLocations", LIST));
    bind.add(new VarInsnNode(ALOAD, 0));
    bind.add(new MethodInsnNode(INVOKESTATIC, CACHE, "attach", ATTACH, false));
    bind.add(new FieldInsnNode(PUTFIELD, TARGET, FIELD, TYPE));
    plan.init.instructions.insertBefore(plan.exit, bind);
    var offer = new InsnList();
    offer.add(new InsnNode(DUP));
    offer.add(new VarInsnNode(ALOAD, 0));
    offer.add(new FieldInsnNode(GETFIELD, TARGET, FIELD, TYPE));
    offer.add(new VarInsnNode(ALOAD, 1));
    offer.add(new LdcInsnNode(CREATE));
    offer.add(new LdcInsnNode(WRAP));
    offer.add(new MethodInsnNode(INVOKESTATIC, CACHE, "offer", OFFER, false));
    plan.read.instructions.insertBefore(plan.empty, offer);
    var report = new PatchReport();
    report.add("loader-local normal catalog", 1);
    report.add("generated normal after classpath", 1);
    return report;
  }
}
