package com.starsector.prepatcher.agent.startup;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Flow.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import org.objectweb.asm.tree.*;

/** Covers the producer of the loading tasks, including completion of the mod callbacks. */
public final class StartupDocumentScope implements StructuredPatch<StartupDocumentScope.Plan> {
  public static final String TARGET = "com/fs/starfarer/loading/ResourceLoaderState";
  private static final String INIT = "(Ljava/util/Map;)V";
  private static final String HOOK = StartupJsonDocuments.HOOK;

  public static final String ID = "startupScope";
  private static final String FIELD = "smo$" + ID + "Mask";
  private static final int ACCESS = ACC_PRIVATE | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC;
  private final int mask;

  public StartupDocumentScope(int mask) {
    this.mask = mask;
  }

  record Plan(ClassNode node, MethodNode method, AbstractInsnNode first, AbstractInsnNode exit) {
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    MethodNode init = requireMethod(node, "init", INIT);
    MethodNode main = optionalMethod(node, "initMain", INIT);
    MethodNode method = main == null ? init : main;
    var frames = sourceFrames(node.name, method);
    AbstractInsnNode entry;
    if (main == null) {
      var specs = only(calls(init, INVOKESTATIC, "com/fs/starfarer/loading/SpecStore", null, "(L" + TARGET + ";)V"),
          "spec load");
      var plugins = only(calls(init, INVOKEINTERFACE, "com/fs/starfarer/api/ModPlugin", "onApplicationLoad", "()V"),
          "mod callbacks");
      if (!sourceIsLocal(argumentSource(init, specs, frames, 0), ALOAD, 0)
          || init.instructions.indexOf(specs) >= init.instructions.indexOf(plugins))
        throw mismatch("expected spec load with this loader before mod callbacks");
      entry = firstExecutable(init);
    } else {
      // FR also retains a vanilla implementation. Its init(Map) gate may be replaced by AFAP.
      var files = only(calls(main, INVOKEVIRTUAL, TARGET, "initFileLoaders", "()V"), "file loaders");
      var specs = only(calls(main, INVOKEVIRTUAL, TARGET, "initSpecStore", INIT), "spec load");
      var mods = only(calls(main, INVOKEVIRTUAL, TARGET, "initMods", "()V"), "mod callbacks");
      if ((main.access & ACC_PRIVATE) == 0 || !sourceIsLocal(receiverSource(main, files, frames), ALOAD, 0)
          || !sourceIsLocal(receiverSource(main, specs, frames), ALOAD, 0)
          || !sourceIsLocal(receiverSource(main, mods, frames), ALOAD, 0)
          || !sourceIsLocal(argumentSource(main, specs, frames, 0), ALOAD, 1)
          || main.instructions.indexOf(files) >= main.instructions.indexOf(specs)
          || main.instructions.indexOf(specs) >= main.instructions.indexOf(mods))
        throw mismatch("expected FR to initialize files, specs and mods in order");
      entry = nextMeaningful(files);
    }

    var exit = requireSingleReturn(method, "resource initialization");
    if ((method.access & ACC_STATIC) != 0 || entry == null || frameBefore(method, entry, frames).getStackSize() != 0
        || frameBefore(method, exit, frames).getStackSize() != 0)
      throw mismatch("invalid resource initialization boundary");
    int hooks = StartupJsonDocuments.documentCalls(node);
    var field = findField(node, FIELD);
    if (hooks == 0 && field == null) {
      StartupJsonDocuments.requireBodyEdges(method, entry, exit, null, null);
      return Match.plan(new Plan(node, method, entry, exit));
    }
    if (field == null || field.access != ACCESS || !"I".equals(field.desc) || !Integer.valueOf(mask).equals(field.value)
        || !isIntegerLdc(entry, mask))
      throw mismatch("wrong startup components");
    entry = nextMeaningful(entry);

    if (hooks != 3 || method.tryCatchBlocks.isEmpty()) throw mismatch("partial startup scope");
    requireCall(asMethod(entry, "scope entry"), INVOKESTATIC, HOOK, "begin", "(I)V", "scope entry");
    var end = previousMeaningful(exit);
    requireCall(asMethod(end, "scope exit"), INVOKESTATIC, HOOK, "end", "()V", "scope exit");
    var handler = method.tryCatchBlocks.get(method.tryCatchBlocks.size() - 1);
    var cleanup = nextMeaningful(handler.handler);
    StartupJsonDocuments.requireStackValue(handler.handler, "java/lang/Throwable");
    requireCall(asMethod(cleanup, "scope cleanup"), INVOKESTATIC, HOOK, "end", "()V", "scope cleanup");
    if (handler.type != null || previousMeaningful(handler.start) != entry || nextMeaningful(handler.end) != end
        || previousMeaningful(handler.handler) != exit
        || nextMeaningful(cleanup) == null || nextMeaningful(cleanup).getOpcode() != ATHROW
        || nextMeaningful(nextMeaningful(cleanup)) != null)
      throw mismatch("startup scope must detach on both exits and rethrow the original error");
    StartupJsonDocuments.requireBodyEdges(method, nextMeaningful(entry), end, null, handler);
    return Match.alreadyApplied("verified startup document lifetime");
  }

  @Override
  public PatchReport mutate(Plan plan) {
    var code = plan.method.instructions;
    LabelNode start = new LabelNode(), end = new LabelNode(), handler = new LabelNode();
    plan.node.fields.add(new FieldNode(ACCESS, FIELD, "I", null, mask));
    code.insertBefore(plan.first, new LdcInsnNode(mask));
    code.insertBefore(plan.first, new MethodInsnNode(INVOKESTATIC, HOOK, "begin", "(I)V", false));
    code.insertBefore(plan.first, start);
    code.insertBefore(plan.exit, end);
    code.insertBefore(plan.exit, new MethodInsnNode(INVOKESTATIC, HOOK, "end", "()V", false));
    code.add(handler);
    code.add(new FrameNode(F_FULL, 0, null, 1, new Object[]{"java/lang/Throwable"}));
    code.add(new MethodInsnNode(INVOKESTATIC, HOOK, "end", "()V", false));
    code.add(new InsnNode(ATHROW));
    plan.method.tryCatchBlocks.add(new TryCatchBlockNode(start, end, handler, null));
    PatchReport report = new PatchReport();
    report.add("startup scope", 1);
    return report;
  }
}
