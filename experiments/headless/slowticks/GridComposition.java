package com.starsector.prepatcher.agent;

import com.starsector.prepatcher.agent.hyperspace.HyperspacePatches;
import com.starsector.prepatcher.agent.hyperspace.SlipstreamGeometry;
import com.starsector.prepatcher.agent.hyperspace.StormGrid;
import com.starsector.prepatcher.agent.presentation.FastForwardPresentationTransformer;
import com.starsector.prepatcher.internal.asm.ClassReader;
import com.starsector.prepatcher.internal.asm.ClassWriter;
import com.starsector.prepatcher.internal.asm.Opcodes;
import com.starsector.prepatcher.internal.asm.tree.ClassNode;
import com.starsector.prepatcher.internal.asm.tree.InsnList;
import com.starsector.prepatcher.internal.asm.tree.InsnNode;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** Reject altered geometry and grid loops without undoing independent terrain work. */
public final class GridComposition {
    private static byte[] change(byte[] raw, String method, int opcode) {
        var node = new ClassNode();
        new ClassReader(raw).accept(node, 0);
        var body = node.methods.stream().filter(m -> m.name.equals(method)).findFirst().orElseThrow().instructions;
        var site = Arrays.stream(body.toArray()).filter(i -> i.getOpcode() == opcode).findFirst().orElseThrow();
        if (opcode == Opcodes.IINC) {
            var extra = new InsnList();
            extra.add(new InsnNode(Opcodes.ICONST_0));
            extra.add(new InsnNode(Opcodes.POP));
            body.insertBefore(site, extra);
        } else {
            body.set(site, new InsnNode(opcode == Opcodes.FADD ? Opcodes.FSUB : Opcodes.FCMPL));
        }
        var out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(out);
        return out.toByteArray();
    }

    private static OrderedTransformerPipeline pipeline(String file) {
        var config = PrepatcherConfig.load(Path.of(file));
        return new OrderedTransformerPipeline(List.of(
                new OrderedTransformerPipeline.Stage("presentation", new FastForwardPresentationTransformer(config)),
                new OrderedTransformerPipeline.Stage("structural", new PrepatcherTransformer(config))), false);
    }

    public static void main(String[] args) throws Exception {
        var loader = GridComposition.class.getClassLoader();
        var pipeline = pipeline(args[0]);
        var control = pipeline(args[1]);
        for (String name : List.of(HyperspacePatches.AUTOMATON, HyperspacePatches.HYPER_TERRAIN)) {
            boolean grid = name.equals(HyperspacePatches.AUTOMATON);
            String base = "starsector.prepatcher.patchStatus." + name.replace('/', '.') + ".";
            String prior = base + (grid ? "automatonBufferReuse" : "automatonInternalReads");
            try (var file = loader.getResourceAsStream(name + ".class")) {
                var raw = file.readAllBytes();
                for (boolean changed : List.of(false, true)) {
                    var bytes = changed ? change(raw, grid ? "updateCells" : "clearCellsNotNearPlayer", Opcodes.IINC)
                            : raw;
                    var expected = control.transform(loader, name, null, null, bytes);
                    System.clearProperty(prior);
                    System.clearProperty(base + StormGrid.KEY);
                    var patched = pipeline.transform(loader, name, null, null, bytes);
                    String status = changed ? "SKIPPED_STRUCTURAL" : "APPLIED";
                    if (expected == null || patched == null || Arrays.equals(patched, expected) != changed
                            || !"APPLIED".equals(System.getProperty(prior))
                            || !status.equals(System.getProperty(base + StormGrid.KEY)))
                        throw new AssertionError("Unexpected grid composition on " + name + " with changed=" + changed);
                }
            }
        }
        for (String name : List.of(SlipstreamGeometry.BOX, SlipstreamGeometry.STREAM)) {
            var key = "starsector.prepatcher.patchStatus." + name.replace('/', '.') + "." + SlipstreamGeometry.KEY;
            try (var file = loader.getResourceAsStream(name + ".class")) {
                var raw = file.readAllBytes();
                if (pipeline.transform(loader, name, null, null, raw) == null || !"APPLIED".equals(System.getProperty(key)))
                    throw new AssertionError("Missing geometry optimization on " + name);
                // Alter the treatment of NaN in minX or the sign of the first edge offset.
                var changed = name.equals(SlipstreamGeometry.BOX) ? change(raw, "getBoundingBox", Opcodes.FCMPG)
                        : change(raw, "recompute", Opcodes.FADD);
                System.clearProperty(key);
                var prior = control.transform(loader, name, null, null, changed);
                if (name.equals(SlipstreamGeometry.STREAM) && prior == null)
                    throw new AssertionError("Missing slipstream presentation");
                if (!Arrays.equals(prior, pipeline.transform(loader, name, null, null, changed))
                        || !"SKIPPED_STRUCTURAL".equals(System.getProperty(key)))
                    throw new AssertionError("Changed geometry disturbed the presentation plan on " + name);
            }
        }
        System.out.println("PASS grid composition and slipstream geometry on original and modified RC10 classes");
    }
}
