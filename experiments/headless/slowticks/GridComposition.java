package com.starsector.prepatcher.agent;

import com.starsector.prepatcher.agent.hyperspace.HyperspacePatches;
import com.starsector.prepatcher.agent.hyperspace.StormGrid;
import com.starsector.prepatcher.internal.asm.ClassReader;
import com.starsector.prepatcher.internal.asm.ClassWriter;
import com.starsector.prepatcher.internal.asm.Opcodes;
import com.starsector.prepatcher.internal.asm.tree.ClassNode;
import com.starsector.prepatcher.internal.asm.tree.IincInsnNode;
import com.starsector.prepatcher.internal.asm.tree.InsnList;
import com.starsector.prepatcher.internal.asm.tree.InsnNode;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** A foreign change inside the grid loop must not undo the independent terrain work. */
public final class GridComposition {
    private static byte[] change(byte[] raw, String method) {
        var node = new ClassNode();
        new ClassReader(raw).accept(node, 0);
        var body = node.methods.stream().filter(m -> m.name.equals(method)).findFirst().orElseThrow().instructions;
        var counter = Arrays.stream(body.toArray()).filter(IincInsnNode.class::isInstance).findFirst().orElseThrow();
        var extra = new InsnList();
        extra.add(new InsnNode(Opcodes.ICONST_0));
        extra.add(new InsnNode(Opcodes.POP));
        body.insertBefore(counter, extra);
        var out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(out);
        return out.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        var loader = GridComposition.class.getClassLoader();
        var transformer = new PrepatcherTransformer(PrepatcherConfig.load(Path.of(args[0])));
        var pipeline = new OrderedTransformerPipeline(List.of(
                new OrderedTransformerPipeline.Stage("structural", transformer)), false);
        for (String name : List.of(HyperspacePatches.AUTOMATON, HyperspacePatches.HYPER_TERRAIN)) {
            boolean grid = name.equals(HyperspacePatches.AUTOMATON);
            String base = "starsector.prepatcher.patchStatus." + name.replace('/', '.') + ".";
            String prior = base + (grid ? "automatonBufferReuse" : "automatonInternalReads");
            try (var file = loader.getResourceAsStream(name + ".class")) {
                var raw = file.readAllBytes();
                for (boolean changed : List.of(false, true)) {
                    var bytes = changed ? change(raw, grid ? "updateCells" : "clearCellsNotNearPlayer") : raw;
                    System.clearProperty(prior);
                    System.clearProperty(base + StormGrid.KEY);
                    var patched = pipeline.transform(loader, name, null, null, bytes);
                    String status = changed ? "SKIPPED_STRUCTURAL" : "APPLIED";
                    if (patched == null || Arrays.equals(patched, bytes) || !"APPLIED".equals(System.getProperty(prior))
                            || !status.equals(System.getProperty(base + StormGrid.KEY)))
                        throw new AssertionError("Unexpected grid composition on " + name + " with changed=" + changed);
                }
            }
        }
        System.out.println("PASS grid composition on original and modified RC10 classes");
    }
}
