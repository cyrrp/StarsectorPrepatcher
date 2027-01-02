package com.starsector.prepatcher.agent;

import com.starsector.prepatcher.agent.aotd.TradeDemand;
import com.starsector.prepatcher.agent.economy.TradeReputation;
import com.starsector.prepatcher.internal.asm.ClassReader;
import com.starsector.prepatcher.internal.asm.ClassWriter;
import com.starsector.prepatcher.internal.asm.tree.*;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.internal.asm.Opcodes.*;

/** Alter the installed methods at their decision points and check for rejection of the whole change. */
public final class TradeScope {
    enum Change { RETURN_EARLY, JUMP_OUT, JUMP_IN, SWITCH_OUT }

    private static MethodInsnNode call(InsnList code, String name) {
        for (var n : code) if (n instanceof MethodInsnNode m && m.name.equals(name)) return m;
        throw new AssertionError(name);
    }

    private static byte[] change(byte[] raw, Change change) {
        var node = new ClassNode();
        new ClassReader(raw).accept(node, 0);
        var code = node.methods.stream().filter(m -> m.name.equals("advance")).findFirst().orElseThrow().instructions;
        var check = call(code, "checkForTradeReputationChanges");
        var xp = call(code, "checkForXPGain");
        var done = new LabelNode();
        code.insert(xp, done);
        switch (change) {
            case RETURN_EARLY -> code.insert(check, new InsnNode(RETURN));
            case JUMP_OUT -> code.insert(check, new JumpInsnNode(GOTO, done));
            case JUMP_IN -> {
                var inside = new LabelNode();
                var load = previousMeaningful(xp);
                if (load instanceof MethodInsnNode m && m.name.equals("end")) load = previousMeaningful(load);
                code.insertBefore(load, inside);
                ((JumpInsnNode) nextMeaningful(call(code, "intervalElapsed"))).label = inside;
            }
            case SWITCH_OUT -> {
                code.insert(check, new LookupSwitchInsnNode(done, new int[0], new LabelNode[0]));
                code.insert(check, new InsnNode(ICONST_0));
            }
        }
        var out = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        node.accept(out);
        return out.toByteArray();
    }

    private static void orderFilters(PrepatcherTransformer patch) throws Exception {
        String name = TradeDemand.TARGET;
        String key = "starsector.prepatcher.patchStatus." + name.replace('/', '.') + "." + TradeDemand.KEY;
        var loader = TradeScope.class.getClassLoader();
        try (var file = loader.getResourceAsStream(name + ".class")) {
            if (file == null) {
                System.out.println("SKIP order selection (optional AoTD fork absent)");
                return;
            }
            byte[] raw = file.readAllBytes();
            var patched = patch.transform(loader, name, null, null, raw);
            if (patched == null || !"APPLIED".equals(System.getProperty(key))) throw new AssertionError(name);
            for (byte[] bytes : List.of(raw, patched)) {
                for (String change : List.of("faction", "key", "scope", "predicate", "extra-veto")) {
                    var node = new ClassNode();
                    new ClassReader(bytes).accept(node, 0);
                    var method = node.methods.stream().filter(m -> switch (change) {
                        case "predicate" -> m.name.startsWith("lambda$getCandidates");
                        case "scope", "extra-veto" -> m.name.equals("getCandidates");
                        default -> m.name.equals("canFireAfterConfiguration");
                    }).findFirst().orElseThrow();
                    var code = method.instructions;
                    switch (change) {
                        case "faction" -> ((JumpInsnNode) nextMeaningful(call(code, "contains"))).setOpcode(IFNE);
                        case "key" -> {
                            for (var n : code) if (n instanceof FieldInsnNode f && f.name.equals("marketId"))
                                f.name = "factionId";
                        }
                        case "scope" -> ((JumpInsnNode) nextMeaningful(call(code, "isEmpty"))).setOpcode(IFEQ);
                        case "predicate" -> call(code, "contains").name = "remove";
                        case "extra-veto" -> {
                            var init = nextMeaningful(nextMeaningful(call(code, "keySet")));
                            var set = (VarInsnNode) init;
                            var veto = new InsnList();
                            veto.add(new VarInsnNode(ALOAD, set.var));
                            veto.add(new LdcInsnNode("additional order"));
                            veto.add(new MethodInsnNode(INVOKEINTERFACE, "java/util/Set", "add",
                                    "(Ljava/lang/Object;)Z", true));
                            veto.add(new InsnNode(POP));
                            code.insert(init, veto);
                        }
                    }
                    var writer = new ClassWriter(0);
                    node.accept(writer);
                    System.clearProperty(key);
                    if (patch.transform(loader, name, null, null, writer.toByteArray()) != null
                            || !"SKIPPED_STRUCTURAL".equals(System.getProperty(key)))
                        throw new AssertionError("Changed AoTD filter accepted: " + change);
                }
            }
            System.out.println("PASS AoTD order filters");
        }
    }

    public static void main(String[] args) throws Exception {
        var loader = TradeScope.class.getClassLoader();
        var patch = new PrepatcherTransformer(PrepatcherConfig.load(Path.of(args[0])));
        orderFilters(patch);
        for (String name : List.of(TradeReputation.STOCK, TradeReputation.NEX)) {
            String key = "starsector.prepatcher.patchStatus." + name.replace('/', '.') + "." + TradeReputation.KEY;
            try (var file = loader.getResourceAsStream(name + ".class")) {
                if (file == null && name.equals(TradeReputation.NEX)) {
                    System.out.println("SKIP Nex trade sweep control flow (optional JAR absent)");
                    continue;
                }
                if (file == null) throw new AssertionError("Missing tracker class " + name);
                var raw = file.readAllBytes();
                System.clearProperty(key);
                var result = patch.transform(loader, name, null, null, raw);
                if (result == null || Arrays.equals(result, raw) || !"APPLIED".equals(System.getProperty(key)))
                    throw new AssertionError("Original trade sweep skipped: " + name);
                System.clearProperty(key);
                if (patch.transform(loader, name, null, null, result) != null
                        || !"ALREADY_APPLIED".equals(System.getProperty(key)))
                    throw new AssertionError("Reapplication " + name);
                for (var input : List.of(raw, result)) {
                    for (var mutation : Change.values()) {
                        System.clearProperty(key);
                        var modified = change(input, mutation);
                        var rejected = patch.transform(loader, name, null, null, modified);
                        if (rejected != null || !"SKIPPED_STRUCTURAL".equals(System.getProperty(key)))
                            throw new AssertionError("Modified sweep accepted: " + name + " " + mutation);
                    }
                }
            }
            System.out.println("PASS trade sweep control flow " + name);
        }
    }
}
