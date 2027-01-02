import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodBuilder;
import java.lang.classfile.MethodElement;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static java.lang.constant.MethodTypeDesc.ofDescriptor;

/** Record each successful shortcut once during the scenario. An entry followed by fallback is not a hit. */
public final class ExecutionProbe implements ClassFileTransformer {
    private static final Set<String> TARGETS = Set.of("com/fs/starfarer/api/StarsectorPrepatcherHyperspaceHooks",
            "com/fs/starfarer/api/StarsectorPrepatcherTradeReputation",
            "data/kaysaar/aotd/tot/events/AoTDTradeDemandEvent");
    private static final Set<String> METHODS = Set.of("clearDistantCells", "advanceStormColumns", "copyStormColumns",
            "advanceColumn", "markets", "spp$possible", "spp$weighted");
    private static final ClassDesc PROBE = ClassDesc.of("ExecutionProbe");
    private static final Set<String> seen = ConcurrentHashMap.newKeySet();
    private static volatile Throwable failure;

    static void install() throws Exception {
        var field = HeadlessAgent.class.getDeclaredField("instrumentation");
        field.setAccessible(true);
        var inst = (Instrumentation) field.get(null);
        inst.addTransformer(new ExecutionProbe(), true);
        // Prepatcher's runtime was defined in premain. AoTD will be transformed when the mod loads.
        for (var type : inst.getAllLoadedClasses())
            if (TARGETS.contains(type.getName().replace('.', '/'))) inst.retransformClasses(type);
    }

    static void reset() { seen.clear(); }

    static void report() {
        if (failure != null) throw new AssertionError("Execution probe failed", failure);
        for (var method : seen) System.out.println("EXECUTED " + method);
    }

    public static void range(int next, int first, String name) {
        if (next > first) seen.add(name);
    }

    public static void column() { seen.add("advanceColumn"); }

    public static void result(Object list, Object event, String phase) {
        if (list instanceof List<?> values && !values.isEmpty()) seen.add(event.getClass().getSimpleName() + phase);
    }

    public static void possible(int value, Object event, Object target) {
        if (value >= 0) seen.add(event.getClass().getSimpleName()
                + (target == null ? ".available" : value == 0 ? ".rejected" : ".accepted"));
    }

    @Override public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain,
                                      byte[] bytes) {
        if (name == null || !TARGETS.contains(name)) return null;
        try {
            var cf = ScriptHierarchy.reader(loader);
            return cf.transformClass(cf.parse(bytes), ClassTransform.transformingMethods(
                    m -> METHODS.contains(m.methodName().stringValue()), ExecutionProbe::observe));
        } catch (RuntimeException | LinkageError | AssertionError error) {
            failure = error;
            return null;
        }
    }

    private static void observe(MethodBuilder mb, MethodElement element) {
        if (!(element instanceof CodeModel body)) {
            mb.with(element);
            return;
        }
        String method = body.parent().orElseThrow().methodName().stringValue();
        var list = ofDescriptor("(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;)V");
        Instruction[] last = {null};
        mb.transformCode(body, (b, e) -> {
            if (e instanceof ReturnInstruction) {
                switch (method) {
                    case "clearDistantCells", "advanceStormColumns", "copyStormColumns" ->
                        b.dup().iload(0).ldc(method).invokestatic(PROBE, "range", ofDescriptor("(IILjava/lang/String;)V"));
                    case "advanceColumn" -> b.invokestatic(PROBE, "column", ofDescriptor("()V"));
                    case "spp$possible" -> b.dup().aload(0).aload(2).invokestatic(PROBE, "possible",
                            ofDescriptor("(ILjava/lang/Object;Ljava/lang/Object;)V"));
                    case "spp$weighted" -> {
                        // Only the built list returns from a local. Fallback returns getCandidates() directly.
                        if (last[0] instanceof LoadInstruction)
                            b.dup().aload(0).ldc(".weighted").invokestatic(PROBE, "result", list);
                    }
                }
            }
            b.with(e);
            if (method.equals("markets") && e instanceof InvokeInstruction i && i.name().equalsString("getOrDefault")
                    && i.owner().asInternalName().equals("java/util/IdentityHashMap"))
                b.dup().aload(1).ldc(".group").invokestatic(PROBE, "result", list);
            if (e instanceof Instruction i) last[0] = i;
        });
    }
}
