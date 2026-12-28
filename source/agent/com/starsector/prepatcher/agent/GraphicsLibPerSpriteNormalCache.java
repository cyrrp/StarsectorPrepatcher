package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Flow.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import com.starsector.prepatcher.agent.uieconomy.ReadOnlyUiEconomyStepTransformer;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceValue;

/** One plan for the normal traversal, disk-hit branch and successful PNG writer. */
final class GraphicsLibPerSpriteNormalCache implements StructuredPatch<GraphicsLibPerSpriteNormalCache.Plan> {
  static final String ID = "graphicsLibPerSpriteNormalCache";
  private static final String MASK = "smo$" + ID + "Mask";
  private static final int ACCESS = ACC_PRIVATE | ACC_SYNTHETIC | ACC_STATIC | ACC_FINAL;
  static final int CACHE = 1, PRELOAD = 2, IMAGE = 4, PUBLISH = 8;
  private static int selected(Pixels pixels, GraphicsLibPreload preload) {
    return PUBLISH | (preload == null ? 0 : PRELOAD) | (pixels.raster == null ? 0 : IMAGE | CACHE);
  }
  static final String TARGET = "org/dark/shaders/util/TextureData";
  private static final String API = "com/fs/starfarer/api/";
  static final String HOOK = API + "StarsectorPrepatcherNormalCache";
  private static final String SETTINGS = API + "SettingsAPI";
  private static final String OPTIONS = "org/dark/shaders/util/GraphicsLibSettings";
  private static final String SPRITE_CLASS = API + "graphics/SpriteAPI";
  private static final String SPRITE = "L" + SPRITE_CLASS + ";";
  private static final String OBJECT = "L" + TARGET + "$ObjectType;";
  private static final String STRING = "Ljava/lang/String;";
  private static final String HANDLE = "java/lang/invoke/MethodHandle";
  private static final String WRITE = "(Ljava/awt/image/RenderedImage;Ljava/lang/String;Ljava/lang/Object;)";
  private static final String INPUTS = "(" + STRING + STRING + "Ljava/lang/Enum;ILjava/lang/Class;[D)";
  private static final String CALL = "Ljava/lang/Object;";
  private static final String CHECK = INPUTS.replace(")", CALL + ")Z");
  private static final String WRITTEN = "(Z" + CALL + CALL + ")V";
  private static final String SAVE = "(L" + HANDLE + ";" + WRITE.substring(1, WRITE.length() - 1) + CALL + ")Z";
  private static final String BODY = "spp$generateNormal";
  private static final String INTERNAL = "(" + STRING + STRING + OBJECT + "I" + CALL + ")" + SPRITE;
  private static final String FACTORY = "(Z)" + CALL;
  private static final String DEFER = "(" + CALL + CALL + STRING + STRING + "Ljava/lang/Class;)Z";

  private static final String ENTRY = "org/dark/shaders/util/TextureEntry";
  private static final String PATH = "(" + STRING + OBJECT + "I)" + STRING;


  record Plan(MethodNode outer, MethodInsnNode scan, MethodInsnNode traversal, MethodNode generate, AbstractInsnNode flag, int path,
      MethodInsnNode write, int file, Mapping mapping, AbstractInsnNode hit, Pixels pixels, ClassNode owner,
      Reload reloads, GraphicsLibPreload preload) {
  }
  record Pixels(AbstractInsnNode start, GraphicsLibNormalBlur.Raster raster) {
  }
  record Reload(AbstractInsnNode warm, AbstractInsnNode cold, LabelNode done, int state, JumpInsnNode empty) {
  }
  record Mapping(MethodNode method, AbstractInsnNode guard, AbstractInsnNode start, VarInsnNode sprite, MethodInsnNode preload,
      AbstractInsnNode clear, AbstractInsnNode debit, LabelNode publish) {
  }

  // JDK-only hook descriptors. Reject a child that hides or shadows a runtime binding.
  static boolean visible(ClassLoader loader, ClassLoader runtime) {
    try {
      return ReadOnlyUiEconomyStepTransformer.isSameOrChildLoader(loader, runtime)
          && Class.forName(HOOK.replace('/', '.'), false, loader).getClassLoader() == runtime
          && Class.forName(GraphicsLibPreload.INDEX.replace('/', '.'), false, loader).getClassLoader() == runtime
          && Class.forName(SPRITE_CLASS.replace('/', '.'), false, loader).getClassLoader() == runtime
          && Class.forName("com.fs.starfarer.api.Global", false, loader).getClassLoader() == runtime;
    } catch (ClassNotFoundException | LinkageError | SecurityException failure) {
      return false;
    }
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    if (!TARGET.equals(node.name)) return Match.incompatible("unexpected TextureData owner");
    var outer = requireMethod(node, "autoGenMissingNormalMaps", "()V");
    var inner = requireMethod(node, "autoGenMissingNormalMapsInner", "(Z)V");
    var api = requireMethod(node, "autoGenNormalMap", "(" + STRING + STRING + OBJECT + "I)" + SPRITE);
    var generate = optionalMethod(node, BODY, INTERNAL);
    boolean patched = generate != null;
    if (api.access != (ACC_PUBLIC | ACC_STATIC)) throw mismatch("changed generator access");
    int state;
    if (patched) {
      wrapper(api, generate, node);
      var entry = load(firstExecutable(generate), ALOAD, 4);
      state = requireVar(entry, ASTORE, "normal invocation state").var;
      if (state < 43 || countStores(generate, state) != 1) throw mismatch("reused normal state");
    } else {
      generate = api;
      state = generate.maxLocals;
    }
    var pathMethod = requireMethod(node, "filePathForCache", PATH);
    var flag = uniqueField(node, "invalidateCache");
    var kernel = uniqueField(node, "BLUR_KERNEL");
    if ((outer.access & inner.access & generate.access & pathMethod.access & ACC_STATIC) == 0
        || flag == null || !flag.desc.equals("Z") || flag.access != (ACC_PRIVATE | ACC_STATIC)
        || kernel == null || !kernel.desc.equals("[D") || kernel.access != (ACC_PRIVATE | ACC_STATIC | ACC_FINAL))
      return Match.incompatible("unexpected normal cache members");

    int hooks = countCalls(node, -1, HOOK, null, null);
    if (!patched && hooks != 0) return Match.incompatible("partial generator");
    var writes = fields(outer, PUTSTATIC, TARGET, flag.name, flag.desc);
    if (writes.size() != 3 || !opcode(previousMeaningful(writes.get(0)), ICONST_1)
        || !opcode(previousMeaningful(writes.get(1)), ICONST_0)
        || !opcode(previousMeaningful(writes.get(2)), ICONST_0)
        || countCalls(generate, INVOKESTATIC, OPTIONS, "autoGenNormals", "()Z") != 1
        || countCalls(generate, INVOKESTATIC, TARGET, "heightMapToNormalMap", "([[D[B)V") != 1)
      return Match.incompatible("changed invalidation or normal generation");
    int images = countCalls(generate, INVOKESTATIC, HOOK, "image", null);
    var passes = calls(outer, INVOKESTATIC, TARGET, inner.name, inner.desc);
    if ((patched && hooks != 11 + 3 * images) || passes.size() != 2
        || !opcode(previousMeaningful(passes.get(0)), ICONST_0)
        || countCalls(outer, INVOKEINTERFACE, API + "ModManagerAPI", "getEnabledModsCopy", "()Ljava/util/List;") != 1
        || countCalls(outer, INVOKEINTERFACE, SETTINGS, "readTextFileFromCommon", "(" + STRING + ")" + STRING) != 1)
      return Match.incompatible("unexpected GraphicsLib traversal");
    if (patched && images == 1)
      expectCall(previousMeaningful(previousMeaningful(passes.get(0))), INVOKESTATIC, HOOK, "scan", "()V");
    var traversal = passes.get(1);
    var before = previousMeaningful(traversal);
    var after = nextMeaningful(traversal);
    if (patched) {
      expectCall(before, INVOKESTATIC, HOOK, "begin", "()V");
      expectCall(after, INVOKESTATIC, HOOK, "finish", "()V");
      before = previousMeaningful(before);
      after = nextMeaningful(after);
    }
    var publish = only(calls(outer, INVOKEINTERFACE, SETTINGS, "writeTextFileToCommon",
        "(" + STRING + STRING + ")V"), "publish mod hash");
    if (!opcode(before, ICONST_1) || hasExternalControlFlowEntry(outer, before, publish))
      return Match.incompatible("unexpected generation pass or hash publication");
    if (!opcode(settings(after), LDC) || outer.instructions.indexOf(publish) >= outer.instructions.indexOf(writes.get(2))
        || outer.instructions.indexOf(writes.get(1)) >= outer.instructions.indexOf(passes.get(0)))
      return Match.incompatible("unexpected mod hash order");
    var frames = sourceFrames(TARGET, outer);
    if (!sourceIsOpcode(argumentSource(outer, traversal, frames, 0), ICONST_1))
      return Match.incompatible("ambiguous traversal mode");

    var path = only(calls(generate, INVOKESTATIC, TARGET, pathMethod.name, PATH), "normal path");
    var flow = sourceFrames(TARGET, generate);
    for (int i = 0; i < 3; i++)
      if (!sourceIsLocal(argumentSource(generate, path, flow, i), i == 2 ? ILOAD : ALOAD, i + 1))
        return Match.incompatible("unexpected cache path argument");
    var store = requireVar(nextMeaningful(path), ASTORE, "cache path");
    var start = nextMeaningful(store);
    var branch = start;
    if (patched) {
      branch = load(branch, ALOAD, 0);
      branch = load(branch, ALOAD, store.var);
      branch = expectCall(load(options(branch, images == 1), ALOAD, state), INVOKESTATIC, HOOK, "invalidate", CHECK);
    } else {
      if (start != onlyField(generate, GETSTATIC, TARGET, flag.name, "Z", "normal cache flag"))
        return Match.incompatible("displaced cache flag");
      branch = nextMeaningful(start);
    }
    var miss = requireJump(branch, IFNE, "normal cache miss");
    var sprites = calls(generate, INVOKEINTERFACE, SETTINGS, "getSprite", "(" + STRING + ")" + SPRITE);
    var loads = calls(generate, INVOKEINTERFACE, SETTINGS, "loadTexture", "(" + STRING + ")V");
    if (sprites.size() != 5 || loads.size() != 2 || countStores(generate, store.var) != 1
        || (!patched && hasExternalControlFlowEntry(generate, path, sprites.get(0)))
        || hasExternalControlFlowEntry(generate, path, miss)
        || hasExternalControlFlowEntry(generate, nextMeaningful(miss), sprites.get(0))
        || load(settings(nextMeaningful(miss)), ALOAD, store.var) != sprites.get(0)
        || load(settings(nextMeaningful(miss.label)), ALOAD, 0) != sprites.get(2)
        || !opcode(previousMeaningful(nextMeaningful(miss.label)), ARETURN))
      return Match.incompatible("changed hit or source branch");
    for (var call : sprites)
      if (!sourceIsLocal(argumentSource(generate, call, flow, 0), ALOAD, call == sprites.get(2) ? 0 : store.var))
        return Match.incompatible("unexpected sprite lookup");
    for (var call : loads)
      if (!sourceIsLocal(argumentSource(generate, call, flow, 0), ALOAD, store.var))
        return Match.incompatible("unexpected texture load");
    for (var insn : generate.instructions) {
      if (insn instanceof VarInsnNode var && var.var <= 3 && var.getOpcode() >= ISTORE && var.getOpcode() <= ASTORE)
        return Match.incompatible("reassigned generation input");
      if (insn instanceof FieldInsnNode f && TARGET.equals(f.owner) && f.name.equals(flag.name) && f != start)
        return Match.incompatible("extra normal cache decision");
    }

    var write = only(patched ? calls(generate, INVOKESTATIC, HOOK, "save", SAVE)
        : calls(generate, INVOKEVIRTUAL, HANDLE, "invoke", WRITE + "V"), "PNG writer");
    int first = patched ? 1 : 0;
    var lookup = only(
        calls(generate, INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findStatic",
        "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;"),
        "ImageIO writer lookup");
    var writer = requireVar(nextMeaningful(lookup), ASTORE, "writer");
    if (!sourceIsLocal(patched ? argumentSource(generate, write, flow, 0) : receiverSource(generate, write, flow),
        ALOAD, writer.var)
        || !frameBefore(generate, write, flow).getLocal(writer.var).insns.equals(java.util.Set.of(writer))
        || !sourceIsOpcode(argumentSource(generate, lookup, flow, 1), LDC)
        || !sourceIsMethod(argumentSource(generate, lookup, flow, 2), INVOKESTATIC, "java/lang/invoke/MethodType",
            "methodType", "(Ljava/lang/Class;Ljava/lang/Class;[Ljava/lang/Class;)Ljava/lang/invoke/MethodType;"))
      return Match.incompatible("ambiguous ImageIO writer");
    var signature = asMethod(argumentSource(generate, lookup, flow, 2).insns.iterator().next(), "PNG signature");
    var resultType = optionalSourceField(argumentSource(generate, signature, flow, 0), GETSTATIC,
        "java/lang/Boolean", "Ljava/lang/Class;");
    if (resultType == null || !resultType.name.equals("TYPE"))
      return Match.incompatible("PNG writer does not return boolean");
    var constructors = calls(generate, INVOKEVIRTUAL, HANDLE, "invoke", "(" + STRING + STRING + ")Ljava/lang/Object;");
    var root = only(calls(generate, INVOKEINTERFACE, API + "ModSpecAPI", "getPath", "()" + STRING), "GraphicsLib root");
    if (!sourceIsMethod(receiverSource(generate, root, flow), INVOKEINTERFACE, API + "ModManagerAPI", "getModSpec",
        "(Ljava/lang/String;)Lcom/fs/starfarer/api/ModSpecAPI;"))
      return Match.incompatible("unknown cache root");
    int directory = requireVar(nextMeaningful(root), ASTORE, "GraphicsLib root").var;
    if (constructors.size() != 2 || !sourceIsLocal(argumentSource(generate, constructors.get(1), flow, 0), ALOAD, directory)
        || !sourceIsLocal(argumentSource(generate, constructors.get(1), flow, 1), ALOAD, store.var)
        || !sourceIsOpcode(argumentSource(generate, write, flow, first + 1), LDC)
        || generate.instructions.indexOf(loads.get(0)) >= generate.instructions.indexOf(sprites.get(2))
        || generate.instructions.indexOf(sprites.get(2)) >= generate.instructions.indexOf(root)
        || generate.instructions.indexOf(write) >= generate.instructions.indexOf(loads.get(1)))
      return Match.incompatible("unexpected normal writer path or order");
    var destination = requireVar(nextMeaningful(constructors.get(1)), ASTORE, "normal file");
    var exit = nextMeaningful(write);
    if (patched)
      exit = expectCall(load(load(exit, ALOAD, destination.var), ALOAD, state), INVOKESTATIC, HOOK, "written", WRITTEN);
    if (!opcode(exit, GOTO) || hasExternalControlFlowEntry(generate, destination, exit)
        || !sourceIsLocal(argumentSource(generate, write, flow, first + 2), ALOAD, destination.var)
        || !frameBefore(generate, write, flow).getLocal(destination.var).insns.equals(java.util.Set.of(destination)))
      return Match.incompatible("unexpected PNG destination or completion");
    var reload = reloads(generate, write, sprites.get(0), loads.get(0), sprites.get(3), loads.get(1), sprites.get(4),
        state, patched);
    var pixels = readback(node, generate, miss, patched, state, images, flow);
    var extended =
        optionalMethod(node, GraphicsLibPreload.MAP, GraphicsLibPreload.indexed(GraphicsLibPreload.MAP_DESC));
    if (!patched && extended != null) throw mismatch("preload map collision");
    var mapping = mapping(node, inner, generate, patched, extended, images == 1);
    GraphicsLibPreload preload = null;
    try {
      preload = GraphicsLibPreload.plan(node, inner, mapping.method, extended != null);
      if (patched && extended == null) throw mismatch("missing preload index");
    } catch (com.starsector.prepatcher.agent.patch.StructuralMismatchException ex) {
      if (extended != null || countCalls(node, -1, GraphicsLibPreload.INDEX, null, null) != 0 || preload != null)
        throw ex;
      if (!patched) PrepatcherLog.warn("GraphicsLib preload index omitted: " + ex.getMessage());
    }
    var mask = uniqueField(node, MASK);
    if (patched ? mask == null || mask.access != ACCESS || !"I".equals(mask.desc) || mask.signature != null
        || !Integer.valueOf(selected(pixels, preload)).equals(mask.value) : mask != null)
      throw mismatch("changed normal components");
    return patched ? Match.alreadyApplied("selected normal cache components verified")
        : Match.plan(new Plan(outer, passes.get(0), traversal, generate, start, store.var, write, destination.var, mapping,
            nextMeaningful(miss), pixels, node, reload, preload));
  }

  private static void wrapper(MethodNode api, MethodNode body, ClassNode owner) {
    var first = load(load(load(load(firstExecutable(api), ALOAD, 0), ALOAD, 1), ALOAD, 2), ILOAD, 3);
    if (!opcode(first, ICONST_0) || !api.tryCatchBlocks.isEmpty()
        || body.access != (ACC_STATIC | ACC_PRIVATE | ACC_SYNTHETIC)
        || countCalls(owner, INVOKESTATIC, TARGET, BODY, INTERNAL) != 2)
      throw mismatch("direct normal call");
    var call = expectCall(nextMeaningful(first), INVOKESTATIC, HOOK, "ticket", FACTORY);
    var ret = expectCall(call, INVOKESTATIC, TARGET, BODY, INTERNAL);
    if (!opcode(ret, ARETURN) || nextMeaningful(ret) != null) throw mismatch("normal wrapper return");
  }

  private static Reload reloads(MethodNode generate, MethodInsnNode write, MethodInsnNode cached, MethodInsnNode reload,
      MethodInsnNode resident, MethodInsnNode load, MethodInsnNode loaded, int state, boolean patched) {
    AbstractInsnNode end = patched ? previousMeaningful(write) : write;
    if (patched) requireVar(end, ALOAD, state, "normal writer state");
    var image = requireVar(previousMeaningful(previousMeaningful(previousMeaningful(end))), ALOAD, "PNG image");
    if (image.var != 37 || !(nextMeaningful(image) instanceof LdcInsnNode format) || !"png".equals(format.cst))
      throw mismatch("unexpected PNG format");
    requireVar(nextMeaningful(resident), ASTORE, 6, "resident normal");
    var absent = requireJump(load(nextMeaningful(nextMeaningful(resident)), ALOAD, 6), IFNULL, "missing normal");
    var one = expectCall(load(nextMeaningful(absent), ALOAD, 6), INVOKEINTERFACE, SPRITE_CLASS, "getHeight", "()F");
    if (!opcode(one, FCONST_1) || !opcode(nextMeaningful(one), FCMPL)) throw mismatch("resident height");
    var empty = requireJump(nextMeaningful(nextMeaningful(one)), IFLT, "empty normal");
    var emptyStart = nextMeaningful(empty.label);
    var delete = previousMeaningful(emptyStart);
    if (patched) {
      var skip = requireJump(delete, GOTO, "resident preserved");
      if (skip.label != absent.label || !opcode(emptyStart, ACONST_NULL)
          || load(nextMeaningful(emptyStart), ASTORE, 6) != nextMeaningful(absent.label))
        throw mismatch("empty normal retained");
      delete = previousMeaningful(skip);
    } else if (empty.label != absent.label) throw mismatch("missing and empty normals diverge");
    var gl = asMethod(delete, "old normal cleanup");
    requireCall(gl, INVOKESTATIC, gl.owner, "glDeleteTextures", "(I)V", "old normal cleanup");
    if (!(gl.owner.equals("org/lwjgl/opengl/GL11") || gl.owner.equals("com/genir/renderer/bridge/opengl/GL11"))
        || hasExternalControlFlowEntry(generate, resident, nextMeaningful(absent.label)))
      throw mismatch("unknown old normal cleanup");
    requireVar(nextMeaningful(loaded), ASTORE, 6, "loaded normal");
    var mipmaps = calls(generate, INVOKEINTERFACE, SETTINGS, "forceMipmapsFor", "(" + STRING + "Z)V");
    if (mipmaps.size() != 2 || !opcode(previousMeaningful(mipmaps.get(1)), ICONST_1)
        || load(settings(nextMeaningful(absent.label)), ALOAD, 5) != previousMeaningful(mipmaps.get(1))
        || generate.instructions.indexOf(write) > generate.instructions.indexOf(resident)
        || generate.instructions.indexOf(resident) > generate.instructions.indexOf(mipmaps.get(1))
        || generate.instructions.indexOf(load) > generate.instructions.indexOf(loaded))
      throw mismatch("normal reload order");
    requireVar(previousMeaningful(previousMeaningful(mipmaps.get(1))), ALOAD, 5, "normal mipmaps");
    var publish = requireJump(load(nextMeaningful(nextMeaningful(loaded)), ALOAD, 6), IFNULL, "missing normal").label;
    var info = nextMeaningful(publish);
    var last = meaningfulInstructions(generate);
    var ret = last.get(last.size() - 2);
    if (!(info instanceof LdcInsnNode literal) || !Type.getObjectType(TARGET).equals(literal.cst)
        || !opcode(last.get(last.size() - 1), ARETURN) || !opcode(previousMeaningful(info), PUTSTATIC))
      throw mismatch("normal completion");
    requireVar(ret, ALOAD, 6, "normal result");
    var restore = nextMeaningful(cached);
    restore = load(restore, ASTORE, 6);
    if (!opcode(restore, ICONST_0)) throw mismatch("warm loaded flag");
    restore = load(nextMeaningful(restore), ISTORE, 7);
    var absentCached = requireJump(load(restore, ALOAD, 6), IFNULL, "missing cached normal");
    var height =
        expectCall(load(nextMeaningful(absentCached), ALOAD, 6), INVOKEINTERFACE, SPRITE_CLASS, "getHeight", "()F");
    if (!opcode(height, FCONST_1) || !opcode(nextMeaningful(height), FCMPG)) throw mismatch("warm normal height");
    var present = requireJump(nextMeaningful(nextMeaningful(height)), IFGE, "resident cached normal");
    var force = nextMeaningful(present);
    if (force != nextMeaningful(absentCached.label)
        || load(settings(force), ALOAD, 5) != previousMeaningful(mipmaps.get(0))
        || !opcode(previousMeaningful(mipmaps.get(0)), ICONST_1)
        || generate.instructions.indexOf(nextMeaningful(present.label)) <= generate.instructions.indexOf(reload)
        || hasExternalControlFlowEntry(generate, cached, reload))
      throw mismatch("warm normal load");
    for (int i = 0; i < 2; i++) {
      var cursor = nextMeaningful(mipmaps.get(i));
      if (patched) {
        cursor = load(cursor, ALOAD, state);
        if (i == 0) {
          if (!opcode(cursor, ACONST_NULL)) throw mismatch("warm normal guard");
          cursor = nextMeaningful(cursor);
        } else cursor = load(cursor, ALOAD, 6);
        cursor = load(load(cursor, ALOAD, 0), ALOAD, 5);
        if (!(cursor instanceof LdcInsnNode ldc) || !Type.getObjectType(OPTIONS).equals(ldc.cst))
          throw mismatch("normal preload options");
        cursor = expectCall(nextMeaningful(cursor), INVOKESTATIC, HOOK, "defer", DEFER);
        if (i == 0) {
          var skip = requireJump(cursor, IFEQ, "cached normal");
          var value = nextMeaningful(skip);
          if (!opcode(value, ACONST_NULL) || !opcode(nextMeaningful(value), ARETURN)
              || nextMeaningful(nextMeaningful(value)) != nextMeaningful(skip.label))
            throw mismatch("wrong cached normal return");
          cursor = nextMeaningful(skip.label);
        } else {
          var skip = requireJump(cursor, IFNE, "cold normal");
          if (skip.label != publish) throw mismatch("wrong normal completion");
          cursor = nextMeaningful(skip);
        }
      }
      var expected = i == 0 ? reload : load;
      if (load(settings(cursor), ALOAD, 5) != expected
          || hasExternalControlFlowEntry(generate, mipmaps.get(i), expected))
        throw mismatch("normal load");
    }
    return new Reload(nextMeaningful(mipmaps.get(0)), nextMeaningful(mipmaps.get(1)), publish, state, empty);
  }

  private static void wrap(Plan plan) {
    var body = plan.generate;
    var api = new MethodNode(body.access, body.name, body.desc, null, null);
    for (int i = 0; i < 4; i++) api.instructions.add(new VarInsnNode(i == 3 ? ILOAD : ALOAD, i));
    api.instructions.add(new InsnNode(ICONST_0));
    api.instructions.add(new MethodInsnNode(INVOKESTATIC, HOOK, "ticket", FACTORY));
    api.instructions.add(new MethodInsnNode(INVOKESTATIC, TARGET, BODY, INTERNAL));
    api.instructions.add(new InsnNode(ARETURN));
    plan.owner.methods.add(api);
    body.name = BODY;
    body.access = ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC;
    body.desc = INTERNAL;
    var entry = new InsnList();
    entry.add(new VarInsnNode(ALOAD, 4));
    entry.add(new VarInsnNode(ASTORE, plan.reloads.state));
    body.instructions.insert(entry);
    // Preserve the original height test. Only its empty-wrapper edge needs a null sprite.
    var original = plan.reloads.empty.label;
    plan.reloads.empty.label = new LabelNode();
    var clear = new InsnList();
    clear.add(new JumpInsnNode(GOTO, original));
    clear.add(plan.reloads.empty.label);
    clear.add(new InsnNode(ACONST_NULL));
    clear.add(new VarInsnNode(ASTORE, 6));
    body.instructions.insertBefore(original, clear);
    // Both branches keep the original mipmap request, its catch and the ordinary upload.
    for (var site : java.util.List.of(plan.reloads.warm, plan.reloads.cold)) {
      var check = new InsnList();
      check.add(new VarInsnNode(ALOAD, plan.reloads.state));
      check.add(site == plan.reloads.warm ? new InsnNode(ACONST_NULL) : new VarInsnNode(ALOAD, 6));
      check.add(new VarInsnNode(ALOAD, 0));
      check.add(new VarInsnNode(ALOAD, 5));
      check.add(new LdcInsnNode(Type.getObjectType(OPTIONS)));
      check.add(new MethodInsnNode(INVOKESTATIC, HOOK, "defer", DEFER));
      if (site == plan.reloads.warm) {
        var ordinary = new LabelNode();
        check.add(new JumpInsnNode(IFEQ, ordinary));
        check.add(new InsnNode(ACONST_NULL));
        check.add(new InsnNode(ARETURN));
        check.add(ordinary);
      } else {
        check.add(new JumpInsnNode(IFNE, plan.reloads.done));
      }
      body.instructions.insertBefore(site, check);
    }

    var output = new org.objectweb.asm.ClassWriter(org.objectweb.asm.ClassWriter.COMPUTE_FRAMES);
    output.visit(plan.owner.version, plan.owner.access, TARGET, null, plan.owner.superName, null);
    body.accept(output);
    var current = com.starsector.prepatcher.agent.bytecode.ClassIO.readClass(output.toByteArray()).methods.get(0);
    plan.owner.methods.set(plan.owner.methods.indexOf(body), current);
  }

  private static final String READBACK = "(Ljava/nio/ByteBuffer;IIII" + CALL + ")Z";

  private static Pixels readback(ClassNode owner, MethodNode method, JumpInsnNode miss, boolean patched, int state,
      int images, Frame<SourceValue>[] flow) {
    var call =
        only(calls(method, INVOKESTATIC, null, "glGetTexImage", "(IIIILjava/nio/ByteBuffer;)V"), "pixel readback");
    if (call.itf
        || (!call.owner.equals("org/lwjgl/opengl/GL11") && !call.owner.equals("com/genir/renderer/bridge/opengl/GL11")))
      throw mismatch("unknown readback owner");
    var bind = only(calls(method, INVOKEINTERFACE, SPRITE_CLASS, "bindTexture", "()V"), "pixel source");
    requireVar(previousMeaningful(bind), ALOAD, 7, "pixel source");
    var cursor = nextMeaningful(bind);
    for (int i = 0; i < 2; i++) {
      for (int n : new int[]{3553, 0, 4096 + i}) {
        if (!isIntegerLdc(cursor, n)) throw mismatch("changed GL dimensions");
        cursor = nextMeaningful(cursor);
      }
      cursor = expectCall(cursor, INVOKESTATIC, call.owner, "glGetTexLevelParameteri", "(III)I");
      cursor = load(cursor, ISTORE, 13 + i);
    }
    cursor = load(load(cursor, ILOAD, 13), ILOAD, 14);
    if (!opcode(cursor, IMUL) || !isIntegerLdc(nextMeaningful(cursor), 4)
        || !opcode(cursor = nextMeaningful(nextMeaningful(cursor)), IMUL))
      throw mismatch("changed readback size");
    cursor = load(load(nextMeaningful(cursor), ISTORE, 15), ILOAD, 15);
    cursor = expectCall(cursor, INVOKESTATIC, "java/nio/ByteBuffer", "allocateDirect", "(I)Ljava/nio/ByteBuffer;");
    var bytes = load(cursor, ASTORE, 16);
    var start = previousMeaningful(call);
    requireVar(start, ALOAD, 16, "RGBA pixels");
    for (int n : new int[]{5121, 6408, 0, 3553})
      if (!isIntegerLdc(start = previousMeaningful(start), n)) throw mismatch("not RGBA/UNSIGNED_BYTE");
    if (bytes != start) throw mismatch("changed readback buffer");
    cursor = nextMeaningful(call);
    if (!isIntegerLdc(cursor, 3553)) throw mismatch("changed GL target");
    cursor = expectCall(load(nextMeaningful(cursor), ILOAD, 12), INVOKESTATIC, call.owner, "glBindTexture", "(II)V");
    for (int i = 0; i < 2; i++) {
      cursor = load(cursor, ILOAD, 13 + i);
      if (!opcode(cursor, I2F)) throw mismatch("changed pixel size");
      cursor = expectCall(load(nextMeaningful(cursor), ALOAD, 7), INVOKEINTERFACE, SPRITE_CLASS,
          i == 0 ? "getTextureWidth" : "getTextureHeight", "()F");
      if (!opcode(cursor, FMUL)) throw mismatch("changed pixel geometry");
      cursor = expectCall(nextMeaningful(cursor), INVOKESTATIC, "java/lang/Math", "round", "(F)I");
      cursor = load(cursor, ISTORE, 17 + i);
    }
    var site = cursor;
    if (patched) {
      cursor = load(cursor, ALOAD, 16);
      for (int index : new int[]{17, 18, 13, 14}) cursor = load(cursor, ILOAD, index);
      cursor = expectCall(load(cursor, ALOAD, state), INVOKESTATIC, HOOK, "readback", READBACK);
      var hit = requireJump(cursor, IFNE, "validated PNG");
      if (nextMeaningful(hit.label) != nextMeaningful(miss)) throw mismatch("wrong readback hit target");
      cursor = nextMeaningful(hit);
    }
    if (!opcode(load(load(cursor, ILOAD, 17), ILOAD, 18), IMUL)
        || hasExternalControlFlowEntry(method, previousMeaningful(bind), cursor))
      throw mismatch("changed readback");
    GraphicsLibNormalBlur.Raster raster;
    try {
      raster = new GraphicsLibNormalBlur().raster(owner, method, cursor, images == 1, flow, state);
    } catch (com.starsector.prepatcher.agent.patch.StructuralMismatchException ex) {
      if (images != 0) throw ex;
      if (!patched) PrepatcherLog.warn("GraphicsLib normal arithmetic and cache omitted: " + ex.getMessage());
      return new Pixels(site, null);
    }
    if (images != (patched ? 1 : 0)) throw mismatch("missing normal arithmetic");
    return new Pixels(site, raster);
  }

  private static FrameNode appendAfter(AbstractInsnNode site, Object... locals) {
    for (var n = site; n != null; n = n.getNext()) {
      if (!(n instanceof FrameNode frame)) continue;
      if (frame.type != F_APPEND || !frame.local.equals(java.util.List.of(locals)))
        throw mismatch("unexpected normal locals");
      return frame;
    }
    throw mismatch("missing normal frame");
  }

  private static void hookReadback(Plan plan) {
    var code = plan.generate.instructions;
    var hit = new LabelNode();
    code.insertBefore(plan.hit, hit);
    var check = new InsnList();
    check.add(new VarInsnNode(ALOAD, 16));
    for (int index : new int[]{17, 18, 13, 14}) check.add(new VarInsnNode(ILOAD, index));
    check.add(new VarInsnNode(ALOAD, plan.reloads.state));
    check.add(new MethodInsnNode(INVOKESTATIC, HOOK, "readback", READBACK));
    check.add(new JumpInsnNode(IFNE, hit));
    code.insertBefore(plan.pixels.start, check);
  }

  private static Mapping mapping(ClassNode node, MethodNode inner, MethodNode generate, boolean patched,
      MethodNode extended, boolean ahead) {
    var map = extended != null ? extended : requireMethod(node, GraphicsLibPreload.MAP, GraphicsLibPreload.MAP_DESC);
    var generator = only(calls(map, INVOKESTATIC, TARGET, generate.name, generate.desc), "generated sprite");
    var sprite = requireVar(nextMeaningful(generator), ASTORE, "generated sprite");
    var init = only(calls(map, INVOKESPECIAL, ENTRY, "<init>", "(" + SPRITE + STRING + "FZZZZ)V"), "generated entry");
    var entry = requireVar(nextMeaningful(init), ASTORE, "generated entry");
    var preload = only(calls(map, INVOKESTATIC, OPTIONS, "preloadAllMaps", "()Z"), "normal preload");
    var publish = requireJump(nextMeaningful(preload), IFNE, "normal publication").label;
    var keys = fields(map, GETSTATIC, TARGET, "normalKeyToEntry", "Ljava/util/Map;");
    var names = fields(map, GETSTATIC, TARGET, "normalSpriteNameToEntry", "Ljava/util/Map;");
    var path = calls(map, INVOKESTATIC, TARGET, "filePathForCache", PATH);
    if ((map.access & ACC_STATIC) == 0 || countCalls(inner, INVOKESTATIC, TARGET, map.name, map.desc) == 0
        || keys.size() != 2 || names.size() != 3 || sprite.var != 7 || entry.var != 6
        || nextMeaningful(publish) != keys.get(0) || path.size() != 1
        || hasExternalControlFlowEntry(map, names.get(0), names.get(1)))
      throw mismatch("changed normal map branch or publication");
    var manual = requireJump(previousMeaningful(names.get(0)), IFNONNULL, "manual normal");
    if (load(previousMeaningful(manual), ALOAD, entry.var) != manual || nextMeaningful(manual.label) != names.get(2))
      throw mismatch("changed manual normal branch");
    var alias = expectCall(load(nextMeaningful(names.get(0)), ALOAD, 1), INVOKEINTERFACE, "java/util/Map", "get",
        "(Ljava/lang/Object;)Ljava/lang/Object;");
    var guard = requireJump(load(load(nextMeaningful(alias), ASTORE, 6), ALOAD, 6), IFNONNULL, "sprite alias");
    var test = nextMeaningful(guard);
    if (ahead) {
      test = expectCall(load(test, ALOAD, 1), INVOKESTATIC, HOOK, "hint", "(Ljava/lang/String;)V");
    }
    var enabled = requireJump(load(test, ILOAD, 4), IFEQ, "autogen enabled");
    if (!(alias instanceof TypeInsnNode cast) || !opcode(alias, CHECKCAST) || !ENTRY.equals(cast.desc)
        || nextMeaningful(guard.label) != keys.get(1)
        || !callMatches(asMethod(nextMeaningful(enabled.label), "surface"), INVOKESTATIC, TARGET, "isLoadSurface",
            "()Z"))
      throw mismatch("unexpected normal alias or autogen guard");
    int flagUses = 0;
    for (var n : map.instructions)
      if (n instanceof VarInsnNode v && v.var == 4 || n instanceof IincInsnNode i && i.var == 4) flagUses++;
    if (flagUses != (patched ? 6 : 1)) throw mismatch("autoGen live after normal guard");

    var first = nextMeaningful(enabled);
    var tail = nextMeaningful(sprite);
    var release = nextMeaningful(entry);
    JumpInsnNode deferred = null;
    if (patched) {
      tail = expectCall(load(tail, ALOAD, 9), INVOKESTATIC, HOOK, "size", "(" + CALL + ")I");
      var made = requireJump(load(load(tail, ISTORE, 4), ILOAD, 4), IFNE, "deferred normal");
      tail = nextMeaningful(made);
      if (nextMeaningful(made.label) != nextMeaningful(nextMeaningful(tail))) throw mismatch("force load switch");
      var normal = requireJump(load(release, ILOAD, 4), IFEQ, "normal release");
      var bytes = load(load(nextMeaningful(normal), ALOAD, 6), ILOAD, 4);
      if (nextMeaningful(normal.label) != preload || !opcode(bytes, I2L)) throw mismatch("deferred size");
      deferred = requireJump(field(nextMeaningful(bytes), PUTFIELD, ENTRY, "vramSize", "J"), GOTO, "deferred release");
      release = nextMeaningful(deferred);
    }
    var empty = requireJump(load(tail, ALOAD, sprite.var), IFNULL, "missing normal");
    var flow = sourceFrames(TARGET, map);
    var magnitude = nextMeaningful(path.get(path.size() - 1));
    var override = requireJump(load(nextMeaningful(magnitude), ILOAD, 5), IFNE, "autoGenOverride");
    var auto = requireJump(nextMeaningful(nextMeaningful(override)), GOTO, "automatic normal");
    if (!opcode(magnitude, FCONST_1) || !opcode(nextMeaningful(override), ICONST_1)
        || !opcode(nextMeaningful(auto), ICONST_0) || nextMeaningful(override.label) != nextMeaningful(auto)
        || nextMeaningful(auto.label) != nextMeaningful(nextMeaningful(auto)))
      throw mismatch("changed autoGenOverride");
    var args = pathArgs(load(first, ALOAD, 1));
    if (patched) {
      if (!opcode(args, ICONST_1)) throw mismatch("missing mapping ticket");
      args = expectCall(nextMeaningful(args), INVOKESTATIC, HOOK, "ticket", FACTORY);
      if (!opcode(args, DUP)) throw mismatch("missing normal ticket");
      args = load(nextMeaningful(args), ASTORE, 9);
    }
    if (args != generator || release != preload || nextMeaningful(empty.label) != previousMeaningful(keys.get(1))
        || !sourceIsLocal(argumentSource(map, init, flow, 0), ALOAD, sprite.var)
        || !frameBefore(map, init, flow).getLocal(sprite.var).insns.equals(java.util.Set.of(sprite))
        || !argumentSource(map, init, flow, 1).insns.equals(java.util.Set.of(path.get(path.size() - 1)))
        || !sourceIsOpcode(argumentSource(map, init, flow, 2), FCONST_1)
        || !sourceIsOpcode(argumentSource(map, init, flow, 4), ICONST_1)
        || !sourceIsOpcode(argumentSource(map, init, flow, 5), ICONST_1)
        || !sourceIsLocal(argumentSource(map, init, flow, 6), ILOAD, 8)
        || countCalls(map, INVOKESTATIC, TARGET, "isAlwaysPreload",
            extended == null ? GraphicsLibPreload.FLAG_DESC
                : GraphicsLibPreload.indexed(GraphicsLibPreload.FLAG_DESC)) != 8)
      throw mismatch("changed generated entry");
    for (var call : path) if (!sourceIsLocal(argumentSource(map, call, flow, 0), ALOAD, 0)
        || !sourceIsLocal(argumentSource(map, call, flow, 1), ALOAD, 2)
        || !sourceIsLocal(argumentSource(map, call, flow, 2), ILOAD, 3))
      throw mismatch("wrong entry path");

    var cursor =
        field(load(nextMeaningful(nextMeaningful(preload)), ALOAD, entry.var), GETFIELD, ENTRY, "sprite", SPRITE);
    var id = requireVar(expectCall(cursor, INVOKEINTERFACE, SPRITE_CLASS, "getTextureId", "()I"), ISTORE, "texture id");
    cursor = field(load(settings(nextMeaningful(id)), ALOAD, entry.var), GETFIELD, ENTRY, "spriteName", STRING);
    cursor = expectCall(cursor, INVOKEINTERFACE, SETTINGS, "unloadTexture", "(" + STRING + ")V");
    var delete = asMethod(load(cursor, ILOAD, id.var), "normal texture deletion");
    // FR redirects LWJGL calls in the mod loader to its OpenGL bridge.
    if (delete.itf || (!delete.owner.equals("org/lwjgl/opengl/GL11")
        && !delete.owner.equals("com/genir/renderer/bridge/opengl/GL11")))
      throw mismatch("unknown normal texture deletion owner");
    cursor = expectCall(delete, INVOKESTATIC, delete.owner, "glDeleteTextures", "(I)V");
    var clear = cursor;
    var debit = afterClear(clear);
    if (patched) {
      var skip = requireJump(load(debit, ILOAD, 4), IFNE, "deferred VRAM accounting");
      if (skip.label != publish || nextMeaningful(deferred.label) != clear) throw mismatch("wrong deferred target");
      debit = nextMeaningful(skip);
    }
    cursor = field(debit, GETSTATIC, TARGET, "vramUsageBytes", "J");
    cursor = field(load(cursor, ALOAD, entry.var), GETFIELD, ENTRY, "vramSize", "J");
    if (!opcode(cursor, LSUB) || field(nextMeaningful(cursor), PUTSTATIC, TARGET, "vramUsageBytes", "J") != keys.get(0))
      throw mismatch("changed normal VRAM accounting");
    return new Mapping(map, guard, first, sprite, preload, clear, debit, publish);
  }

  private static AbstractInsnNode afterClear(AbstractInsnNode cursor) {
    cursor = load(cursor, ALOAD, 6);
    if (!opcode(cursor, ACONST_NULL)) throw mismatch("normal sprite not cleared");
    cursor = field(nextMeaningful(cursor), PUTFIELD, ENTRY, "sprite", SPRITE);
    cursor = load(cursor, ALOAD, 6);
    if (!opcode(cursor, ICONST_0)) throw mismatch("normal still loaded");
    return field(nextMeaningful(cursor), PUTFIELD, ENTRY, "loaded", "Z");
  }

  private static AbstractInsnNode field(AbstractInsnNode n, int opcode, String owner, String name, String desc) {
    if (!(n instanceof FieldInsnNode f) || !opcode(f, opcode) || !f.owner.equals(owner) || !f.name.equals(name)
        || !f.desc.equals(desc))
      throw mismatch("wrong normal field " + name);
    return nextMeaningful(n);
  }

  private static AbstractInsnNode pathArgs(AbstractInsnNode cursor) {
    return load(load(load(cursor, ALOAD, 0), ALOAD, 2), ILOAD, 3);
  }

  private static AbstractInsnNode options(AbstractInsnNode cursor, boolean verified) {
    cursor = load(load(cursor, ALOAD, 2), ILOAD, 3);
    if (!(cursor instanceof LdcInsnNode ldc) || !Type.getObjectType(OPTIONS).equals(ldc.cst))
      throw mismatch("wrong normal generation settings");
    if (verified) return field(nextMeaningful(cursor), GETSTATIC, TARGET, "BLUR_KERNEL", "[D");
    if (!opcode(nextMeaningful(cursor), ACONST_NULL)) throw mismatch("unknown arithmetic permits cache");
    return nextMeaningful(nextMeaningful(cursor));
  }

  private static boolean opcode(AbstractInsnNode insn, int opcode) {
    return insn != null && insn.getOpcode() == opcode;
  }

  private static AbstractInsnNode settings(AbstractInsnNode insn) {
    return expectCall(insn, INVOKESTATIC, API + "Global", "getSettings", "()L" + SETTINGS + ";");
  }

  private static AbstractInsnNode expectCall(AbstractInsnNode insn, int opcode, String owner, String name, String desc) {
    requireCall(asMethod(insn, name), opcode, owner, name, desc, name);
    return nextMeaningful(insn);
  }

  private static AbstractInsnNode load(AbstractInsnNode insn, int opcode, int local) {
    if (requireVar(insn, opcode, "normal cache input").var != local) throw mismatch("wrong normal cache input");
    return nextMeaningful(insn);
  }

  @Override
  public PatchReport mutate(Plan plan) {
    plan.owner.fields.add(new FieldNode(ACCESS, MASK, "I", null, selected(plan.pixels, plan.preload)));
    plan.outer.instructions.insertBefore(plan.traversal, new MethodInsnNode(INVOKESTATIC, HOOK, "begin", "()V"));
    plan.outer.instructions.insert(plan.traversal, new MethodInsnNode(INVOKESTATIC, HOOK, "finish", "()V"));
    var check = new InsnList();
    check.add(new VarInsnNode(ALOAD, 0));
    check.add(new VarInsnNode(ALOAD, plan.path));
    check.add(new VarInsnNode(ALOAD, 2));
    check.add(new VarInsnNode(ILOAD, 3));
    check.add(new LdcInsnNode(Type.getObjectType(OPTIONS)));
    check.add(plan.pixels.raster == null ? new InsnNode(ACONST_NULL)
        : new FieldInsnNode(GETSTATIC, TARGET, "BLUR_KERNEL", "[D"));
    check.add(new VarInsnNode(ALOAD, plan.reloads.state));
    check.add(new MethodInsnNode(INVOKESTATIC, HOOK, "invalidate", CHECK));
    plan.generate.instructions.insertBefore(plan.flag, check);
    plan.generate.instructions.remove(plan.flag);
    plan.generate.instructions.insertBefore(plan.write, new VarInsnNode(ALOAD, plan.reloads.state));
    plan.write.setOpcode(INVOKESTATIC);
    plan.write.owner = HOOK;
    plan.write.name = "save";
    plan.write.desc = SAVE;
    var result = new InsnList();
    result.add(new VarInsnNode(ALOAD, plan.file));
    result.add(new VarInsnNode(ALOAD, plan.reloads.state));
    result.add(new MethodInsnNode(INVOKESTATIC, HOOK, "written", WRITTEN));
    plan.generate.instructions.insert(plan.write, result);
    hookReadback(plan);
    if (plan.pixels.raster != null) {
      plan.outer.instructions.insertBefore(previousMeaningful(plan.scan),
          new MethodInsnNode(INVOKESTATIC, HOOK, "scan", "()V"));
      var note = new InsnList();
      note.add(new VarInsnNode(ALOAD, 1));
      note.add(new MethodInsnNode(INVOKESTATIC, HOOK, "hint", "(Ljava/lang/String;)V"));
      plan.mapping.method.instructions.insert(plan.mapping.guard, note);
      plan.pixels.raster.install(plan.generate, plan.reloads.state);
    }
    defer(plan.mapping);
    wrap(plan);
    var report = new PatchReport();
    if (plan.preload != null) {
      plan.preload.install(plan.owner);
      report.add("preload lookups", 3);
    }
    report.add("normal generation hooks", 11);
    if (plan.pixels.raster != null) report.add("normal image", 3);
    return report;
  }

  private static void defer(Mapping plan) {
    // The autoGen argument is dead after the guard. Reuse its slot for VRAM size, zero on miss.
    var map = plan.method;
    var ordinary = new LabelNode();
    var ready = new LabelNode();
    var dispatch = nextMeaningful(nextMeaningful(nextMeaningful(plan.sprite)));
    var generator = asMethod(previousMeaningful(plan.sprite), "generator");
    generator.name = BODY;
    generator.desc = INTERNAL;
    var mapping = new InsnList();
    mapping.add(new InsnNode(ICONST_1));
    mapping.add(new MethodInsnNode(INVOKESTATIC, HOOK, "ticket", FACTORY));
    mapping.add(new InsnNode(DUP));
    mapping.add(new VarInsnNode(ASTORE, 9));
    map.instructions.insertBefore(generator, mapping);
    var cold = new InsnList();
    cold.add(new VarInsnNode(ALOAD, 9));
    cold.add(new MethodInsnNode(INVOKESTATIC, HOOK, "size", "(" + CALL + ")I"));
    cold.add(new VarInsnNode(ISTORE, 4));
    cold.add(new VarInsnNode(ILOAD, 4));
    cold.add(new JumpInsnNode(IFNE, ready));
    map.instructions.insert(plan.sprite, cold);
    var firstFrame = appendAfter(dispatch, ENTRY, SPRITE_CLASS);
    map.instructions.set(firstFrame, new FrameNode(F_SAME, 0, null, 0, null));
    map.instructions.insertBefore(dispatch, ready);
    map.instructions.insertBefore(dispatch, new FrameNode(F_APPEND, 2, new Object[]{ENTRY, SPRITE_CLASS}, 0, null));

    var clear = new LabelNode();
    map.instructions.insertBefore(plan.preload, new VarInsnNode(ILOAD, 4));
    map.instructions.insertBefore(plan.preload, new JumpInsnNode(IFEQ, ordinary));
    map.instructions.insertBefore(plan.preload, new VarInsnNode(ALOAD, 6));
    map.instructions.insertBefore(plan.preload, new VarInsnNode(ILOAD, 4));
    map.instructions.insertBefore(plan.preload, new InsnNode(I2L));
    map.instructions.insertBefore(plan.preload, new FieldInsnNode(PUTFIELD, ENTRY, "vramSize", "J"));
    map.instructions.insertBefore(plan.preload, new JumpInsnNode(GOTO, clear));
    map.instructions.insertBefore(plan.preload, ordinary);
    map.instructions.insertBefore(plan.preload, new FrameNode(F_SAME, 0, null, 0, null));
    map.instructions.insertBefore(plan.clear, clear);
    map.instructions.insertBefore(plan.clear, new FrameNode(F_SAME, 0, null, 0, null));
    map.instructions.insertBefore(plan.debit, new VarInsnNode(ILOAD, 4));
    map.instructions.insertBefore(plan.debit, new JumpInsnNode(IFNE, plan.publish));
  }
}
