import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodBuilder;
import java.lang.classfile.MethodElement;
import java.lang.classfile.Opcode;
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
            "com/fs/starfarer/api/StarsectorPrepatcherSlipstream",
            "data/kaysaar/aotd/tot/events/AoTDTradeDemandEvent");
    private static final Set<String> METHODS = Set.of("clearDistantCells", "advanceStormColumns", "copyStormColumns",
            "advanceColumn", "markets", "spp$possible", "spp$weighted", "normal", "edge", "hull", "bounds");
    private static final ClassDesc PROBE = ClassDesc.of("ExecutionProbe");
    private static final Set<String> seen = ConcurrentHashMap.newKeySet();
    private static volatile Throwable failure;

    private static Instrumentation instrumentation;
    private static Class<?> late;
    static void refresh(Class<?> type) throws Exception {
        late = type;
        instrumentation.retransformClasses(type);
    }
    static void install() throws Exception {
        var field = HeadlessAgent.class.getDeclaredField("instrumentation");
        field.setAccessible(true);
        var inst = (Instrumentation) field.get(null);
        instrumentation = inst;
        inst.addTransformer(new ExecutionProbe(), true);
        // Prepatcher's runtime was defined in premain. AoTD will be transformed when the mod loads.
        for (var type : inst.getAllLoadedClasses())
            if (TARGETS.contains(type.getName().replace('.', '/'))) inst.retransformClasses(type);
    }

    static void reset() { seen.clear(); }

    // The trade and demand scenarios exercise one watched event at a time, synchronously.
    private static Object watched, market, faction;
    private static String scenario;

    static void watch(Object event, String path) {
        watched = event;
        scenario = path;
        market = faction = null;
    }

    static void watchMarket(Object event, Object expected, Object owner) {
        watch(event, "scripted");
        market = expected;
        faction = owner;
    }

    static void report(String[] args) {
        if (failure != null) throw new AssertionError("Execution probe failed", failure);
        var enabled = List.of(args).subList(1, args.length);
        var sites = new java.util.TreeSet<String>();
        var paths = new java.util.TreeSet<String>();
        if (enabled.contains("hyperspaceGridSteps")) {
            for (var name : List.of("HyperspaceTerrainPlugin", "HyperspaceAutomaton"))
                sites.add(name + ".hyperspaceGridSteps");
            paths.addAll(List.of("clearDistantCells", "advanceStormColumns", "copyStormColumns", "advanceColumn"));
        }
        if (enabled.contains("slipstreamGeometry")) {
            for (var name : List.of("SlipstreamTerrainPlugin2", "BoundingBox")) sites.add(name + ".slipstreamGeometry");
            paths.addAll(List.of("slipstream.normal", "slipstream.edge+", "slipstream.edge-", "slipstream.hull",
                    "slipstream.bounds"));
        }
        if (enabled.contains("tradeReputationMarkets")) {
            boolean core = args[0].equals("core");
            sites.add("RepTrackerEvent.tradeReputationMarkets");
            if (!core) sites.add("NexRepTrackerEvent.tradeReputationMarkets");
            paths.add("scripted.group");
            paths.add((core ? "RepTrackerEvent" : "NexRepTrackerEvent") + ".group");
        }
        if (enabled.contains("aotdTradeDemand") && args[0].equals("aotd")) {
            sites.add("AoTDTradeDemandEvent.aotdTradeDemand");
            sites.add("AshlibBaseEventManager.aotdTradeDemand");
            paths.add("collect.available");
            paths.add("collect.adjacent");
            for (var event : List.of("AoTDTradeDemandEvent", "AoTDContrabandDemandEvent"))
                for (var scope : List.of("MARKET", "FACTION", "SECTOR"))
                    for (var branch : List.of("available", "unavailable", "accepted", "rejected", "weighted", "late.rejected", "late.accepted"))
                        paths.add(event + "." + scope + "." + branch);
        }
        var actual = new java.util.TreeSet<String>();
        for (String name : System.getProperties().stringPropertyNames()) {
            if (!name.startsWith("starsector.prepatcher.patchStatus.")) continue;
            int separator = name.lastIndexOf('.');
            if (!Set.of("hyperspaceGridSteps", "slipstreamGeometry", "tradeReputationMarkets", "aotdTradeDemand")
                    .contains(name.substring(separator + 1))) continue;
            if ("APPLIED".equals(System.getProperty(name))) actual.add(name.substring(name.lastIndexOf('.', separator - 1) + 1));
        }
        if (!actual.equals(sites)) throw new AssertionError("Expected patches " + sites + " but got " + actual);
        if (!seen.equals(paths)) throw new AssertionError("Expected paths " + paths + " but got " + seen);
        System.out.println("Verified " + sites.size() + " transformed classes and " + paths.size() + " execution paths");
    }

    public static void range(int next, int first, int end, String name) {
        if (first < end) seen.add(next == end ? name : name + ".incomplete");
    }

    public static void column() { seen.add("advanceColumn"); }

    public static void geometry(String part) {
        if ("slipstream".equals(scenario)) seen.add("slipstream." + part);
    }

    public static void edge(boolean plus) { geometry(plus ? "edge+" : "edge-"); }

    public static void group(Object list, Object event, Object owner) {
        if (!(list instanceof List<?> values) || values.isEmpty()) return;
        if (event != watched) seen.add(event.getClass().getSimpleName() + ".group");
        else if (owner == faction && values.stream().anyMatch(m -> m == market)) seen.add("scripted.group");
    }

    public static void result(Object list, Object event, String phase) {
        if (event == watched && (phase.equals(".weightedFallback") || list instanceof List<?> values && !values.isEmpty()))
            seen.add(scenario + phase);
    }

    public static void adjacent(boolean hit, Object event) {
        if (hit && event == watched) seen.add(scenario + ".adjacent");
    }

    public static void possible(int value, Object event, Object target) {
        if (event == watched) seen.add(scenario + (value < 0 ? ".fallback" : target == null ? (value == 0 ? ".unavailable" : ".available")
                : value == 0 ? ".rejected" : ".accepted"));
    }

    @Override public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain,
                                      byte[] bytes) {
        if (previous != null && previous == late) {
            var cf = ScriptHierarchy.reader(loader);
            return cf.transformClass(cf.parse(bytes), ClassTransform.transformingMethodBodies(
                    m -> m.methodName().equalsString("isParticipatesInEconomy"),
                    (b, e) -> {
                        if (e instanceof Instruction i && i.opcode() == Opcode.ICONST_0) b.iconst_1();
                        else b.with(e);
                    }));
        }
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
                    case "clearDistantCells", "advanceStormColumns", "copyStormColumns" -> {
                        // Derive the exclusive bound from helper parameters, including partial advances.
                        b.dup().iload(0);
                        if (method.equals("advanceStormColumns"))
                            b.aload(4).arraylength().iload(1).invokestatic(ClassDesc.of("java.lang.Math"),
                                    "min", ofDescriptor("(II)I"));
                        else b.aload(method.equals("clearDistantCells") ? 1 : 2).arraylength();
                        b.ldc(method).invokestatic(PROBE, "range", ofDescriptor("(IIILjava/lang/String;)V"));
                    }
                    case "advanceColumn" -> b.invokestatic(PROBE, "column", ofDescriptor("()V"));
                    case "edge" -> b.iload(2).invokestatic(PROBE, "edge", ofDescriptor("(Z)V"));
                    case "normal", "hull", "bounds" -> {
                        // Reject a null hull or a delegated getBoundingBox call as evidence of the fast path.
                        if (method.equals("normal") || method.equals("hull") && last[0] instanceof LoadInstruction
                                || method.equals("bounds") && last[0].opcode() == Opcode.FASTORE)
                            b.ldc(method).invokestatic(PROBE, "geometry", ofDescriptor("(Ljava/lang/String;)V"));
                    }
                    case "spp$possible" -> b.dup().aload(0).aload(2).invokestatic(PROBE, "possible",
                            ofDescriptor("(ILjava/lang/Object;Ljava/lang/Object;)V"));
                    case "spp$weighted" -> {
                        // Only the built list returns from a local. Fallback returns getCandidates() directly.
                        b.dup().aload(0).ldc(last[0] instanceof LoadInstruction ? ".weighted" : ".weightedFallback")
                                .invokestatic(PROBE, "result", list);
                    }
                }
            }
            b.with(e);
            if (method.equals("spp$possible") && e instanceof InvokeInstruction i && i.name().equalsString("clear")
                    && i.owner().asInternalName().equals("com/fs/starfarer/api/StarsectorPrepatcherTradeDemand$Pass"))
                b.dup().aload(0).invokestatic(PROBE, "adjacent", ofDescriptor("(ZLjava/lang/Object;)V"));
            if (method.equals("markets") && e instanceof InvokeInstruction i && i.name().equalsString("getOrDefault")
                    && i.owner().asInternalName().equals("java/util/IdentityHashMap"))
                b.dup().aload(1).aload(2).invokestatic(PROBE, "group",
                        ofDescriptor("(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V"));
            if (e instanceof Instruction i) last[0] = i;
        });
    }
}
