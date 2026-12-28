package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.StarsectorPrepatcherNormalCache;
import com.starsector.prepatcher.agent.patch.StructuralMismatchException;
import java.util.Arrays;
import java.util.Random;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.*;

final class GraphicsLibNormalBlurTest {
  static void check(byte[] original) {
    var patch = new GraphicsLibPerSpriteNormalCache();
    var node = readClass(original);
    var plan = patch.match(node).plan;
    var method = plan.generate();
    var code = method.instructions;
    record Region(AbstractInsnNode first, AbstractInsnNode after) {
    }
    var start = plan.pixels().raster().first();
    while (!(start instanceof MultiANewArrayInsnNode)) start = nextMeaningful(start);
    start = nextMeaningful(start);
    while (!(start instanceof MultiANewArrayInsnNode)) start = nextMeaningful(start);
    var stop = calls(method, INVOKESTATIC, GraphicsLibPerSpriteNormalCache.TARGET, "heightMapToNormalMap", null).get(0);
    var site = new Region(previousMeaningful(previousMeaningful(start)), previousMeaningful(previousMeaningful(stop)));
    var flow = com.starsector.prepatcher.agent.bytecode.Flow.sourceFrames(node.name, method);
    int rejected = 0;
    for (var n = site.first(); n != site.after(); n = n.getNext()) {
      if (n.getOpcode() < 0) continue;
      AbstractInsnNode other = switch (n.getOpcode()) {
        case ILOAD, ISTORE, ALOAD, ASTORE -> new VarInsnNode(n.getOpcode(), method.maxLocals);
        case IINC -> new IincInsnNode(((IincInsnNode) n).var, -((IincInsnNode) n).incr);
        case DMUL -> new InsnNode(DDIV);
        case DADD -> new InsnNode(DSUB);
        case ISUB -> new InsnNode(IADD);
        case IADD -> new InsnNode(ISUB);
        case GETSTATIC -> new FieldInsnNode(GETSTATIC, GraphicsLibPerSpriteNormalCache.TARGET, "other", "[D");
        case INVOKESTATIC -> new MethodInsnNode(INVOKESTATIC, "java/lang/Math",
            ((MethodInsnNode) n).name.equals("max") ? "min" : "max", "(II)I");
        default -> n instanceof JumpInsnNode ? new JumpInsnNode(n.getOpcode(), new LabelNode()) : new InsnNode(NOP);
      };
      code.set(n, other);
      try {
        new GraphicsLibNormalBlur().raster(node, method, plan.pixels().start(), false, flow, -1);
        throw new AssertionError("accepted changed blur opcode " + n.getOpcode());
      } catch (StructuralMismatchException expected) {
        rejected++;
      } finally {
        code.set(other, n);
      }
    }
    // Move all blur counters and the temporary matrix, keeping the readback and input dimensions intact.
    for (var n = site.first(); n != site.after(); n = n.getNext()) {
      if (n instanceof VarInsnNode v && v.var >= 36) v.var += 51;
      if (n instanceof IincInsnNode i && i.var >= 36) i.var += 51;
    }
    method.localVariables = null;
    var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
    writer.visit(node.version, node.access, node.name, null, node.superName, null);
    method.accept(writer);
    node.methods.set(node.methods.indexOf(method), readClass(writer.toByteArray()).methods.get(0));
    if (patch.match(node).plan.pixels().raster() == null) throw new AssertionError("renumbered blur");
    patch.mutate(patch.match(node).plan);
    verifyClass(writeClass(node));
    if (!patch.match(readClass(writeClass(node))).alreadyApplied) throw new AssertionError("renumbered blur");
    System.out.println("OK renumbered blur, changed operations rejected=" + rejected);
  }

  static void pixels() {
    var random = new Random(91);
    int count = 0;
    for (int w : new int[]{0, 1, 2, 14, 15, 16, 17, 31, 257})
      for (int h : new int[]{0, 1, 2, 7, 15, 16, 17, 133}) for (int radius : new int[]{0, 1, 2, 15, 31}) {
        double[] k = random.doubles(radius + 1, -0.5, 0.5).toArray();
        double[][] grid = new double[w][h], tmp = new double[w][h], expected = new double[w][h];
        for (int x = 0; x < w; x++) for (int y = 0; y < h; y++) grid[x][y] = random.nextDouble() - 0.5;
        for (int x = 0; x < w; x++) for (int y = 0; y < h; y++) {
          double a = grid[x][y] * k[0];
          for (int d = 1; d <= radius; d++)
            a = a + grid[Math.max(0, x - d)][y] * k[d] + grid[Math.min(w - 1, x + d)][y] * k[d];
          tmp[x][y] = a;
        }
        for (int x = 0; x < w; x++) for (int y = 0; y < h; y++) {
          double a = tmp[x][y] * k[0];
          for (int d = 1; d <= radius; d++)
            a = a + tmp[x][Math.max(0, y - d)] * k[d] + tmp[x][Math.min(h - 1, y + d)] * k[d];
          expected[x][y] = a;
        }
        double[][] columns = grid.clone();
        if (w != 0 && h != 0) try {
          var owner = StarsectorPrepatcherNormalCache.class;
          var horizontal = owner.getDeclaredMethod("convolve", double[].class, double[].class, double[].class);
          var vertical = owner.getDeclaredMethod("row", double[][].class, double[].class, int.class, double[].class);
          horizontal.setAccessible(true);
          vertical.setAccessible(true);
          var work = new double[h][w];
          var pad = new double[w + 2 * radius];
          for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) pad[x + radius] = grid[x][y];
            horizontal.invoke(null, work[y], pad, k);
          }
          var out = new double[w + 2];
          for (int y = 0; y < h; y++) {
            vertical.invoke(null, work, k, y, out);
            for (int x = 0; x < w; x++) grid[x][y] = out[x + 1];
          }
        } catch (ReflectiveOperationException e) {
          throw new AssertionError(e);
        }
        if (!Arrays.deepEquals(grid, expected) || !Arrays.equals(grid, columns))
          throw new AssertionError("blur " + w + " x " + h + " radius " + radius);
        count++;
      }
    System.out.println("OK exact blur and column identities=" + count);
  }
}
