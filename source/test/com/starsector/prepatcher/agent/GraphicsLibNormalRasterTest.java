package com.starsector.prepatcher.agent;
import static com.starsector.prepatcher.agent.GraphicsLibPerSpriteNormalCache.*;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;
import com.starsector.prepatcher.agent.patch.StructuralMismatchException;
import org.objectweb.asm.tree.*;
final class GraphicsLibNormalRasterTest {
  private static void require(boolean value, String desc) {
    if (!value) throw new AssertionError(desc);
  }
  static void check(byte[] original) {
    var patch = new GraphicsLibPerSpriteNormalCache();
    var node = readClass(original);
    var plan = patch.match(node).plan;
    var method = plan.generate();
    var pixels = plan.pixels().start();
    var region = plan.pixels().raster();
    require(region != null, "missing raster");
    var sobel = node.methods.stream().filter(m -> m.name.equals("heightMapToNormalMap")).findFirst().orElseThrow();
    var flow = com.starsector.prepatcher.agent.bytecode.Flow.sourceFrames(node.name, method);
    int rejected = 0;
    for (var body : new MethodNode[]{method, sobel}) {
      var n = body == method ? region.first() : firstExecutable(body);
      while (n != null && n != region.end()) {
        AbstractInsnNode other;
        if (n instanceof VarInsnNode v) other = new VarInsnNode(v.getOpcode(), 99);
        else if (n instanceof IincInsnNode i) other = new IincInsnNode(i.var, -i.incr);
        else if (n instanceof JumpInsnNode j) other = new JumpInsnNode(j.getOpcode(), new LabelNode());
        else if (n instanceof MethodInsnNode m)
          other = new MethodInsnNode(m.getOpcode(), m.owner, "changed", m.desc, m.itf);
        else if (n instanceof LdcInsnNode) other = new LdcInsnNode(0.625);
        else if (n instanceof IntInsnNode t) other = new IntInsnNode(t.getOpcode(), t.operand + 1);
        else other = new InsnNode(NOP);
        body.instructions.set(n, other);
        try {
          new GraphicsLibNormalBlur().raster(node, method, pixels, false, flow, -1);
          throw new AssertionError("accepted change at " + rejected + " opcode " + n.getOpcode());
        } catch (StructuralMismatchException expected) {
          rejected++;
        } finally {
          body.instructions.set(other, n);
        }
        n = nextMeaningful(n);
      }
    }
    var scratch = region.first();
    while (scratch.getOpcode() != ISTORE) scratch = nextMeaningful(scratch);
    var use = new VarInsnNode(ILOAD, ((VarInsnNode) scratch).var);
    var pop = new InsnNode(POP);
    method.instructions.insertBefore(region.end(), use);
    method.instructions.insertBefore(region.end(), pop);
    require(patch.match(node).plan.pixels().raster() == null, "normal scratch escaped into writer");
    method.instructions.remove(use);
    method.instructions.remove(pop);
    for (String change : new String[]{"gamma", "sobel", "weight", "scale", "blur"}) {
      var altered = readClass(original);
      var info = patch.match(altered).plan;
      var main = info.generate();
      if (change.equals("gamma")) calls(main, INVOKESTATIC, "java/lang/Math", "pow", null).get(0).name = "max";
      if (change.equals("sobel")) {
        var convert =
            altered.methods.stream().filter(m -> m.name.equals("heightMapToNormalMap")).findFirst().orElseThrow();
        for (var ins : convert.instructions) if (ins instanceof FieldInsnNode f && f.name.equals("x")) f.name = "y";
      }
      for (var ins : main.instructions) if (ins instanceof LdcInsnNode c) {
        if (change.equals("weight") && c.cst.equals(0.299d)) c.cst = 0.3d;
        if (change.equals("scale") && c.cst.equals(1.75d)) c.cst = 1.575d;
      }
      if (change.equals("blur")) {
        var kernel = calls(main, INVOKESTATIC, "java/lang/Math", "max", "(II)I").get(0);
        kernel.name = "min";
      }
      var partial = patch.match(altered).plan;
      require(partial != null && partial.pixels().raster() == null && partial.preload() != null,
          "independent " + change);
      patch.mutate(partial);
      var bytes = writeClass(altered);
      verifyClass(bytes);
      var after = readClass(bytes);
      require(patch.match(after).alreadyApplied && countCalls(after, -1, HOOK, "image", null) == 0
          && countCalls(after, -1, HOOK, "blur", null) == 0
          && countCalls(after, -1, GraphicsLibPreload.INDEX, null, null) == 5, "partial postcondition " + change);
      var mask = after.fields.stream().filter(f -> f.name.equals("smo$" + ID + "Mask")).findFirst().orElseThrow();
      require(mask.value.equals(PUBLISH | PRELOAD), "unknown arithmetic enables cache " + change);
      var generator = after.methods.stream().filter(m -> m.name.equals("spp$generateNormal")).findFirst().orElseThrow();
      var check = calls(generator, INVOKESTATIC, HOOK, "invalidate", null).get(0);
      var kernel = previousMeaningful(previousMeaningful(check));
      require(kernel.getOpcode() == ACONST_NULL, "partial recipe " + change);
      generator.instructions.set(kernel, new FieldInsnNode(GETSTATIC, TARGET, "BLUR_KERNEL", "[D"));
      try {
        patch.match(after);
        throw new AssertionError("partial cache re-enabled " + change);
      } catch (StructuralMismatchException expected) {
        // A mask alone cannot re-enable an unverified recipe.
      }
    }
    for (var body : new MethodNode[]{method, sobel}) {
      int threshold = body == method ? 19 : 2;
      for (var n : body.instructions) {
        if (n instanceof VarInsnNode v && v.var >= threshold && (body != method || v.var != 37)) v.var += 51;
        if (n instanceof IincInsnNode i && i.var >= threshold && (body != method || i.var != 37)) i.var += 51;
      }
      body.localVariables = null;
      var writer = new org.objectweb.asm.ClassWriter(org.objectweb.asm.ClassWriter.COMPUTE_FRAMES);
      writer.visit(node.version, node.access, node.name, null, node.superName, null);
      body.accept(writer);
      node.methods.set(node.methods.indexOf(body), readClass(writer.toByteArray()).methods.get(0));
    }
    var shifted = patch.match(node).plan;
    require(shifted.pixels().raster() != null && shifted.pixels().raster().result() == 37, "renumbered raster");
    patch.mutate(shifted);
    var relocated = writeClass(node);
    verifyClass(relocated);
    require(patch.match(readClass(relocated)).alreadyApplied, "post renumbered raster");
    System.out.println("OK changed arithmetic rejected=" + rejected + " partial plans=5");
  }
}
