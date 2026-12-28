import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Stream;
import static java.nio.file.StandardOpenOption.*;

// Run from the checkout with java tools/Verify.java.
class Verify {
    static final Path root = Path.of("").toAbsolutePath().normalize(), build = root.resolve(".build");
    static final Path reports = build.resolve("reports"), agent = root.resolve("agent/StarsectorPrepatcherAgent.jar");
    static final Path aggressive = root.resolve("profiles/aggressive.properties");
    static final String A = "com.starsector.prepatcher.agent.", R = "com.starsector.prepatcher.runtime.";
    static final String API = "com.fs.starfarer.api.", ALL = "-Xverify:all", NONE = "-Xverify:none";
    static final String ROLLBACK = "Atomic transformer pipeline rolled back";
    static final boolean windows = File.separatorChar == '\\';
    static final List<String> coreJars = List.of("starfarer_obf.jar", "fs.common_obf.jar", "fs.sound_obf.jar", "starfarer.api.jar");
    static final Path jdk = Path.of(System.getProperty("java.home"), "bin");
    static final String help = """
        Usage: java tools/Verify.java [core.jar ...]
        Run from the source checkout with a JDK and built agent/bootstrap JARs.
        Optional positional JARs replace the Windows structural scan inputs.
        STARSECTOR_ROOT      Game directory (otherwise discovered above the checkout)
        REFERENCE_JAVA       Java 17 executable for reference tests (default: current Java 17 or game JRE)
        COMPATIBILITY_JAVA   Java 27+ executable (otherwise game jdk-* or current Java 27+)
        FR_JAR               Merged Faster Rendering agent (default: fr.jar in core)
        AOTD_TOOLBOX_JAR     Optional maintained AoTD toolbox fork
        ASHLIB_JAR           Optional AshLib mod jar
        GRAPHICSLIB_JAR      GraphicsLib Graphics.jar (defaults to the installed mod)
        GRAPHICSLIB_ALT_JAR  Optional second Graphics.jar for cross-version checks
        NEX_JAR              Optional Nexerelin core (also accepts NEXERELIN_JAR)
        PREPATCHER_ARGS      Installed Linux Mikohime/FR argument file (default: core/Miko_Simple.txt)
        Reports: .build/reports
        """;

    public static void main(String[] args) throws Exception {
        if (List.of(args).equals(List.of("--help"))) { System.out.print(help); return; }
        Files.createDirectories(build);
        require(build.toRealPath().equals(root.toRealPath().resolve(".build")), "Refusing a linked .build directory");
        Files.createDirectories(reports);
        try (var channel = FileChannel.open(build.resolve("verify.lock"), CREATE, WRITE);
             var lock = channel.lock()) {
            Path work = Files.createTempDirectory(build, "verify-");
            try { new Verify(work).verify(List.of(args)); }
            finally {
                try (var tree = Files.walk(work)) {
                    for (Path path : tree.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
                }
            }
        }
    }

    final Path work, game, nativeCore, reference, modern, fr, nex, aotd;
    final Path config = build.resolve("structural-all-enabled.properties");
    final Path tests, raw, probe;
    Path core, obf, api;
    String runtimeCp, nativeJars;
    final Path bindings;
    Jvm structural, runtime, nativeTests;
    final Set<String> started = new HashSet<>();

    Verify(Path work) throws Exception {
        this.work = work;
        bindings = work.resolve("game-bindings.tsv");
        tests = work.resolve("tests"); raw = work.resolve("agent"); probe = work.resolve("probe.jar");
        Path selected = env("STARSECTOR_ROOT");
        Path dir = selected == null ? root : selected;
        while (dir != null && !Files.isRegularFile(dir.resolve("starsector-core/starfarer_obf.jar"))
                && !Files.isRegularFile(dir.resolve("starfarer_obf.jar"))) dir = selected == null ? dir.getParent() : null;
        require(dir != null, "Game JARs missing. Set STARSECTOR_ROOT.");
        game = dir.endsWith("starsector-core") ? dir.getParent() : dir;
        nativeCore = Files.isRegularFile(game.resolve("starsector-core/starfarer_obf.jar")) ? game.resolve("starsector-core") : game;
        Path java = jdk.resolve(executable("java"));
        Path ref = env("REFERENCE_JAVA");
        reference = ref != null ? ref : Runtime.version().feature() == 17 ? java
                : nativeCore.resolve(windows ? "../jre/bin/java.exe" : "jre_linux/bin/java").normalize();
        require(feature(reference) == 17, "REFERENCE_JAVA must select Java 17: " + reference);
        Path candidate = env("COMPATIBILITY_JAVA");
        if (candidate == null) {
            for (Path home : children(game)) {
                if (!home.getFileName().toString().startsWith("jdk-")) continue;
                Path binary = home.resolve("bin").resolve(executable("java"));
                if (Files.isExecutable(binary) && feature(binary) >= 27) { candidate = binary; break; }
            }
            if (candidate == null && Runtime.version().feature() >= 27) candidate = java;
        }
        modern = candidate;
        require(modern == null || feature(modern) >= 27, "COMPATIBILITY_JAVA must select Java 27+");
        fr = optional(nativeCore.resolve("fr.jar"), "FR_JAR");
        nex = optional(game.resolve("mods/Nexerelin/jars/ExerelinCore.jar"), "NEX_JAR", "NEXERELIN_JAR");
        aotd = optional(game.resolve("mods/AoTD-Theory-Of-Toolbox-Scheduler-Fork/jars/AoTDToolboxTheory.jar"), "AOTD_TOOLBOX_JAR");
    }

    static Path env(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : Path.of(value).toAbsolutePath().normalize();
    }
    static Path optional(Path installed, String... names) {
        for (String name : names) {
            Path path = env(name);
            if (path != null) { require(Files.isRegularFile(path), name + " missing: " + path); return path; }
        }
        return Files.isRegularFile(installed) ? installed : null;
    }
    static String executable(String name) { return windows ? name + ".exe" : name; }
    static void require(boolean ok, String message) { if (!ok) throw new IllegalStateException(message); }
    static List<Path> children(Path dir) throws IOException {
        try (var stream = Files.list(dir)) { return stream.sorted().toList(); }
    }

    // Flatten argument lists, leaving each individual path (including spaces) as one argv element.
    static List<String> args(Object... values) {
        var result = new ArrayList<String>();
        for (Object value : values) {
            if (value instanceof Collection<?> items) result.addAll(args(items.toArray()));
            else if (value != null) result.add(value.toString());
        }
        return result;
    }
    static String cp(Object... paths) { return String.join(File.pathSeparator, args(paths)); }
    record Result(int status, String output) {
        String success(String label) { require(status == 0, label + " exited " + status); return output; }
    }
    static Result process(Path cwd, List<String> command) throws Exception {
        System.out.println("> " + command.stream().map(s -> s.contains(" ") ? "\"" + s + "\"" : s)
                .collect(java.util.stream.Collectors.joining(" ")));
        Process p = new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        System.out.print(output);
        return new Result(p.waitFor(), output);
    }
    static String stdout(Path cwd, List<String> command, String label) throws Exception {
        Process p = new ProcessBuilder(command).directory(cwd.toFile()).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = p.waitFor();
        if (!err.isEmpty()) System.err.print(err);
        require(code == 0, label + " exited " + code);
        return out;
    }
    static int feature(Path java) throws Exception {
        String settings = process(root, args(java, "-XshowSettings:properties", "-version")).success(java.toString());
        Matcher m = Pattern.compile("java\\.specification\\.version = (\\d+)").matcher(settings);
        require(m.find(), "Cannot determine Java version: " + java);
        return Integer.parseInt(m.group(1));
    }
    record Jvm(Path java, String cp, List<String> flags) {
        Jvm(Path java, String cp, String... flags) { this(java, cp, List.of(flags)); }
        Jvm with(Object... extra) { return new Jvm(java, cp, args(flags, args(extra))); }
        List<String> command(String main, Object... params) { return args(java, flags, "-cp", cp, main, args(params)); }
    }
    void report(String name, String output) throws IOException {
        if (name != null) Files.writeString(reports.resolve(name), output, CREATE, started.add(name) ? TRUNCATE_EXISTING : APPEND);
    }
    String run(Path cwd, String name, List<String> command) throws Exception {
        Result r = process(cwd, command);
        report(name, r.output);
        return r.success(name == null ? command.toString() : name);
    }
    String test(Jvm vm, String name, String main, Object... params) throws Exception {
        return run(root, name, vm.command(main, params));
    }
    final List<String> skipped = new ArrayList<>();
    void skip(String name, String reason) throws IOException {
        skipped.add(name);
        String line = "SKIPPED " + name + " (" + reason + ")\n";
        System.out.print(line); report(name, line);
    }
    static void contains(String text, String... marks) {
        for (String mark : marks) require(text.contains(mark), "Expected output missing: " + mark);
    }
    static String attach(Path cfg) { return "-javaagent:" + agent + (cfg == null ? "" : "=config=" + cfg); }
    static String origin(String name) { return "-Dstarsector.prepatcher.sessionOrigin=" + name; }

    void compile(Path out, String classPath, String... sources) throws Exception {
        Files.createDirectories(out);
        List<String> files = new ArrayList<>();
        for (String source : sources) try (var walk = Files.walk(root.resolve(source))) {
            walk.filter(p -> p.toString().endsWith(".java")).sorted().map(Verify::quotedPath).forEach(files::add);
        }
        Path list = work.resolve("sources.args");
        Files.write(list, files);
        run(root, null, args(jdk.resolve(executable("javac")), "-J-Dfile.encoding=UTF-8", "-encoding", "UTF-8", "--release", "17",
                "-cp", classPath, "-d", out, "@" + list));
    }
    static String quotedPath(Path path) { return "\"" + path.toString().replace('\\', '/').replace("\"", "\\\"") + "\""; }

    void prepare() throws Exception {
        require(Files.isRegularFile(agent) && Files.isRegularFile(root.resolve("jars/StarsectorPrepatcherBootstrap.jar")),
                "Run build-agent.ps1 or build-agent.sh first.");
        String libs = cp(children(root.resolve("lib")).stream().filter(p -> p.toString().endsWith(".jar")).toList());
        Path tools = work.resolve("build-tools");
        compile(tools, libs, "source/build");
        String resolver = A + "RoleBindings";
        run(root, null, args(jdk.resolve(executable("javac")), "-encoding", "UTF-8", "--release", "17",
                "-cp", libs, "-sourcepath", root.resolve("source/agent"), "-d", tools,
                root.resolve("source/agent/" + resolver.replace('.', '/') + ".java")));
        var mapper = new Jvm(reference, cp(tools, libs));
        test(mapper, "binding-discovery.txt", resolver, nativeCore, bindings);
        core = Files.createDirectory(work.resolve("compile-core"));
        for (String jar : coreJars) {
            test(mapper, null, "com.starsector.prepatcher.build.NamespaceJarTool", bindings, nativeCore.resolve(jar), core.resolve(jar));
        }
        obf = core.resolve(coreJars.get(0)); api = core.resolve(coreJars.get(3));
        List<Path> deps = Stream.of("lwjgl.jar", "lwjgl_util.jar", "xstream-1.4.10.jar", "jaxb-api-2.4.0-b180830.0359.jar", "json.jar")
                .map(nativeCore::resolve).toList();
        String gameCp = cp(coreJars.stream().map(core::resolve).toList(), deps);
        compile(raw, cp(libs, gameCp), "source/agent");
        String rawCp = cp(raw, libs, gameCp);
        compile(tests, rawCp, "source/test");
        Path mutations = work.resolve("probe-classes");
        compile(mutations, rawCp, "source/test-agent");
        Path mf = work.resolve("probe.mf");
        Files.writeString(mf, "Manifest-Version: 1.0\nPremain-Class: com.genir.renderer.agent.Agent\n\n");
        run(root, null, args(jdk.resolve(executable("jar")), "--create", "--file", probe, "--manifest", mf, "-C", mutations, "."));
        structural = new Jvm(reference, cp(tests, rawCp));
        runtimeCp = cp(tests, agent, libs, gameCp);
        runtime = new Jvm(reference, runtimeCp);
        // A vanilla launch must not pick up an installed merged FR agent through a core/* wildcard.
        nativeJars = cp(children(nativeCore).stream().filter(p -> p.toString().endsWith(".jar"))
                .filter(p -> !p.getFileName().toString().equalsIgnoreCase("fr.jar") && !p.equals(fr)).toList());
        nativeTests = new Jvm(reference, cp(tests, raw, libs, nativeJars));
        String settings = Files.readString(aggressive);
        for (String key : List.of("patch.loadingTextReader", "patch.startupLogAggregation")) {
            Matcher m = Pattern.compile("(?m)^" + Pattern.quote(key) + "[ \\t]*=[ \\t]*false[ \\t]*$").matcher(settings);
            require(m.results().count() == 1, "Expected exactly one disabled " + key);
            settings = m.replaceAll(key + "=true");
        }
        Files.writeString(config, settings + "\npatch.directMarketObservation=true\nlogging.statsIntervalSeconds=1\n");
    }
    boolean linux() { return !windows && Files.isRegularFile(game.resolve("starsector.sh")); }

    void verify(List<String> overrides) throws Exception {
        syntax();
        run(root, "bundled-asm.txt", args(jdk.resolve(executable("java")), "-cp", agent, "tools/VerifyAsm.java"));
        prepare();
        System.out.printf("native=%s compile=%s Java17=%s Java27+=%s FR=%s AoTD=%s Nex=%s%n",
                nativeCore, core, reference, modern, fr, aotd, nex);
        String prefix = linux() ? "linux-" : "";
        Jvm platformVm = linux() && modern != null ? new Jvm(modern, nativeTests.cp) : nativeTests;
        String docs = test(new Jvm(platformVm.java, tests.toString()), "documentation-consistency.txt",
                "com.starsector.prepatcher.docs.DocumentationConsistencyTest", root);
        if (linux()) report("linux-documentation-consistency.txt", docs);
        test(new Jvm(reference, cp(tests, agent)), "save-streams.txt", R + "SaveStreamsTest");
        test(platformVm, prefix + "control-plane-isolation.txt", A + "ControlPlaneIsolationTest");
        test(platformVm, prefix + "platform-isolation.txt", A + "PlatformNamespaceIsolationTest");
        Path ashlib = optional(game.resolve("mods/Ashlib/jars/ashlib.jar"), "ASHLIB_JAR");
        if (ashlib == null) skip("ashlib-ship-variants.txt", "AshLib absent");
        else test(nativeTests.with(ALL), "ashlib-ship-variants.txt", A + "AshLibShipVariantsTest", ashlib);
        Path graphics = optional(game.resolve("mods/GraphicsLib/jars/Graphics.jar"), "GRAPHICSLIB_JAR");
        Path alternate = env("GRAPHICSLIB_ALT_JAR");
        if (graphics != null || alternate != null)
            test(nativeTests.with(ALL), "graphicslib-normal-cache.txt", A + "GraphicsLibPerSpriteNormalCacheTest",
                    isolated("graphicslib-off"), graphics, alternate);
        else skip("graphicslib-normal-cache.txt", "GraphicsLib absent");
        Path mikoLwjgl = game.resolve("mikohime/lwjgl.jar");
        test(nativeTests, prefix + "default-audio-device.txt", A + "FollowDefaultAudioDeviceTest", nativeCore.resolve("lwjgl.jar"));
        if (Files.isRegularFile(mikoLwjgl))
            test(nativeTests, prefix + "miko-audio-device.txt", A + "FollowDefaultAudioDeviceTest", mikoLwjgl);
        test(platformVm, prefix + "namespace-selection.txt", A + "GameNamespaceSelectionTest", agent, bindings);
        Path nativeGameJar = nativeCore.resolve(coreJars.get(0));
        test(nativeTests, "map-survey-bindings.txt", A + "OtherBindingsTest");
        Jvm campaign = nativeTests.with(ALL,
                "-Djava.library.path=" + nativeCore.resolve(windows ? "native/windows" : "native/linux"));
        test(campaign, "fleet-sensor-selection.txt", A + "FleetSensorSelectionTest", nativeGameJar);
        test(campaign, "fracture-jump-availability.txt", A + "FractureJumpAvailabilityTest");
        test(campaign, "orbit-projection-cache.txt", A + "OrbitProjectionCacheTest", nativeGameJar);
        test(campaign, "static-sensor-contacts.txt", A + "StaticSensorContactsTest", nativeGameJar);
        test(campaign, "distant-orbit-cadence.txt", A + "DistantOrbitCadenceTest", nativeGameJar);
        test(campaign, "distant-point-updates.txt", A + "DistantPointUpdatesTest", nativeGameJar);
        test(campaign, "abyss-layer-depth.txt", A + "AbyssLayerDepthTest", nativeGameJar);
        test(campaign, "market-iteration.txt", A + "MarketIterationTest", nativeGameJar);
        test(campaign, "system-anchor-motion.txt", A + "SystemAnchorMotionTest", nativeGameJar);
        test(campaign, "distant-point-sleep.txt", A + "VerifiedGameLoader", A + "DistantPointSleepTest");
        test(campaign, "contrail-vector-reuse.txt", A + "VerifiedGameLoader", A + "ContrailVectorReuseTest");
        test(campaign, "map-render-entity-list.txt", A + "MapRenderEntityListTest", nativeGameJar);
        test(campaign, "distant-idle-contacts.txt", A + "VerifiedGameLoader", A + "DistantIdleContactsTest");
        test(campaign, "comm-relay-system-index.txt", A + "CommRelaySystemIndexTest", nativeGameJar);
        test(campaign, "tooltip-distance-cull.txt", A + "TooltipDistanceCullTest", nativeGameJar);
        test(campaign, "market-share-adjustment.txt", A + "MarketShareAdjustmentTest", nativeGameJar, aotd);
        test(campaign, "tactical-jump-candidates.txt", A + "VerifiedGameLoader", A + "TacticalJumpCandidatesTest");
        test(campaign, "fleet-encounter-geometry.txt", A + "VerifiedGameLoader", A + "FleetEncounterGeometryTest");
        test(nativeTests, "binding-cache.txt", A + "BindingCacheTest", nativeGameJar, agent, aggressive);
        test(nativeTests, "starfield-binding.txt", A + "StarfieldBindingTest", nativeGameJar);
        test(nativeTests, "native-loading-text-reader.txt", A + "LoadingTextReaderTest", nativeGameJar);
        test(nativeTests.with(ALL), "blueprint-package-filtering.txt", A + "BlueprintPackageFilteringTest",
                nativeCore.resolve("starfarer.api.jar"), nativeGameJar);
        test(nativeTests.with(ALL), "startup-json-documents.txt", A + "StartupJsonDocumentsTest", nativeGameJar);
        test(nativeTests.with(ALL), "csv-row-diagnostic.txt", A + "CsvRowDiagnosticTest", nativeGameJar);
        test(nativeTests.with(ALL), "startup-indexes.txt", A + "StartupIndexesTest", nativeGameJar);
        test(nativeTests.with(ALL), "normal-inputs.txt", A + "NormalTextureCaptureTest");
        // The native settings class contains obfuscated identifiers rejected by the stock verifier.
        test(nativeTests.with(NONE, "-Dcom.fs.starfarer.settings.paths.logs=" + work),
                prefix + "normal-png-recheck.txt", API + "NormalPngRecheckTest", work);
        test(nativeTests.with(ALL), "issued-normal-selection.txt", A + "IssuedNormalSelectionTest");
        test(nativeTests.with(ALL, "-Xcheck:jni"), "graphicslib-bc7.txt", A + "Bc7EncoderTest", work, root);
        test(nativeTests, "native-trade-mutation.txt", A + "TradeMarketMutationTransformerTest", "--trade-only", nativeGameJar);
        test(nativeTests, "ui-role-bindings.txt", A + "UiRoleBindingsTest", config, nex);
        Jvm canonical = linux() ? structural.with(NONE) : structural;
        test(canonical, prefix + "optional-mod-probes.txt", API + "OptionalModProbeLinkageTest");
        test(structural, "faster-rendering-configuration.txt", A + "FasterRenderingConfigurationTest", fr);
        require(!linux() || overrides.isEmpty(), "Select Linux game JARs with STARSECTOR_ROOT");
        test(canonical, "structural-verification.txt", A + "StructuralCompatibilityTest", config,
                overrides.isEmpty() ? coreJars.stream().map(core::resolve).toList() : overrides);
        test(canonical, "core-worlds-structural-matcher.txt", A + "CoreWorldsStructuralMatcherTest", config, api, obf);
        test(canonical, "fast-forward-presentation-compatibility.txt", A + "FastForwardPresentationCompatibilityTest", obf, api);
        test(canonical, "ui-mutation-repaired-name-pipeline.txt", A + "UiMutationRepairedNamePipelineTest", obf);
        optionalFork(canonical);
        if (linux()) {
            test(canonical, "linux-market-scheduler-runtime.txt", R + "MarketSchedulerRuntimeTest");
        }
        contracts();
        runtimeTests();
        actualAgent();
        fasterRenderingStartup();
        test(nativeTests.with(NONE), "native-namespace-pipeline.txt", A + "NativeNamespaceCompatibilityTest",
                config, coreJars.stream().map(nativeCore::resolve).toList());
        if (linux()) test(platformVm, "linux-native-pipeline.txt", A + "NativeNamespaceCompatibilityTest",
                config, coreJars.stream().map(nativeCore::resolve).toList());
        Path targets = build.resolve("native-targets.txt");
        var nativeVm = new Jvm(modern == null ? reference : modern, cp(tests, nativeJars),
                modern == null ? NONE : ALL, attach(null));
        noRollback(test(nativeVm, "native-runtime-linkage.txt", R + "NativeRuntimeLinkageSmokeTest", agent, targets, bindings));
        if (fr != null) test(canonical, "particle-array-cleanup-fr.txt", A + "ParticleArrayCleanupCompatibilityTest", fr);
        if (linux()) linuxLauncher(targets);
        String suffix = skipped.isEmpty() ? "" : " (skipped " + skipped.size() + ": " + String.join(", ", skipped) + ")";
        System.out.println("Verification passed: " + nativeCore + suffix + ". Reports: " + reports);
    }

    void fasterRenderingStartup() throws Exception {
        String report = "java27-fr-agent-startup.txt";
        if (modern == null || fr == null) {
            skip(report, modern == null ? "Java 27+ absent" : "merged FR jar absent");
            return;
        }
        String smoke = R + "FasterRenderingStartupTest";
        Path capture = work.resolve("fr-inputs.jar"), mf = work.resolve("fr-inputs.mf");
        Path inputs = Files.createDirectory(work.resolve("fr-inputs"));
        Files.writeString(mf, "Manifest-Version: 1.0\nPremain-Class: " + smoke + "\n\n");
        run(root, null, args(jdk.resolve(executable("jar")), "--create", "--file", capture, "--manifest", mf,
                "-C", tests, smoke.replace('.', '/') + ".class"));
        var chain = new Jvm(modern, cp(fr, nativeCore.resolve("log4j-1.2.9.jar"), runtimeCp), ALL,
                "-javaagent:" + fr, "-javaagent:" + capture + "=" + inputs, attach(aggressive));
        contains(run(nativeCore, report, chain.command(smoke)), "Java compatibility route: FR_AGENT_CHAIN",
                "OK Faster Rendering startup composition");
        var mutations = new Jvm(modern, cp(inputs, nativeTests.cp), ALL);
        test(mutations, report, A + "IssuedNormalMapsTest", isolated("issued-off"), inputs.resolve("catalog.class"));
        test(mutations, report, A + "NormalTextureCaptureTest", inputs.resolve("texture.class"));
        test(new Jvm(modern, cp(fr, nativeTests.cp), ALL), report, A + "CsvRowDiagnosticTest",
                nativeCore.resolve(coreJars.get(0)), inputs.resolve("csv.class"));
    }

    void optionalFork(Jvm vm) throws Exception {
        for (String[] row : rows("""
                market-share-aotd-fork.txt MarketShareAoTDForkCompatibilityTest
                economy-hotpath-aotd-fork.txt EconomyHotpathAoTDForkCompatibilityTest
                aotd-fork-owned-transformer.txt AoTDForkCompatibilityTransformerTest
                aotd-scheduler-bridge.txt AoTDSchedulerBridgeTransformerTest
                aotd-ui-economy-behavior.txt AoTDUIEconomyBehaviorCompatibilityTest
                aotd-production-variants.txt AoTDProductionVariantsTest
                aotd-marker-scanner.txt AoTDForkMarkerScannerTest
                """)) {
            if (aotd == null) skip(row[0], "AoTD fork absent");
            else test(vm, row[0], A + row[1], row[1].equals("AoTDForkMarkerScannerTest") ? aotd.getParent().getParent() : aotd);
        }
    }
    static List<String[]> rows(String table) { return table.strip().lines().map(s -> s.strip().split("\\s+")).toList(); }

    void contracts() throws Exception {
        for (String[] row : rows("""
                illegal-obfuscated-member-name-repair.txt FasterRenderingIllegalNameRepairTest
                vanilla-detached-cargo-economy-contract.txt VanillaDetachedCargoEconomyContractTransformerTest
                vanilla-market-open-localization-contract.txt VanillaMarketOpenLocalizationContractTransformerTest
                commodity-market-data-contract.txt CommodityMarketDataContractTransformerTest
                market-overview-mutation-transformer.txt MarketOverviewMutationTransformerTest
                trade-market-mutation-transformer.txt TradeMarketMutationTransformerTest
                industry-market-mutation-transformer.txt IndustryMarketMutationTransformerTest
                aotd-detached-cargo-context.txt AoTDDetachedCargoContextTransformerTest
                """)) test(structural, row[0], A + row[1], obf);
        for (String[] row : rows("""
                market-mutation-context-runtime.txt UiMarketMutationContextRuntimeTest
                market-mutation-fail-open-runtime.txt UiMarketMutationFailOpenRuntimeTest
                trade-mutation-preparation-runtime.txt TradeMutationPreparationRuntimeTest
                industry-mutation-runtime.txt IndustryMutationRuntimeTest
                """)) test(structural, row[0], API + row[1]);
        if (nex != null) test(structural, "market-share-optional-nex.txt", A + "MarketShareOptionalCompatibilityTest", nex);
        else skip("market-share-optional-nex.txt", "Nexerelin absent");
        test(structural.with(ALL), "market-share-class-load.txt", A + "MarketShareClassLoadSmokeTest", obf, api, nex);
        test(new Jvm(reference, tests.toString()), "market-share-algorithm-differential.txt", A + "MarketShareAlgorithmDifferentialTest");
        test(structural, "aotd-market-open-context.txt", A + "AoTDMarketOpenContextTransformerTest", obf, config);
        test(structural, "ui-economy-scenario-contract.txt", A + "UiEconomyScenarioContractTest", obf, api);
        test(structural, "read-only-ui-economy-step.txt", A + "ReadOnlyUiEconomyStepTransformerTest", obf, api, nex);
        test(structural, "aotd-economy-restore-completion.txt", A + "AoTDEconomyRestoreCompletionTransformerTest", api);
        test(structural, "strategic-jump-destination-plan.txt", A + "StrategicJumpDestinationPlanTransformerTest", config, obf);
        test(structural, "strategic-jump-destination-index.txt", A + "StrategicJumpDestinationIndexTransformerTest", config, obf, api);
        test(structural, "fast-forward-presentation-structural-plan.txt", A + "FastForwardPresentationStructuralPlanTest");
        test(structural, "direct-market-transformer.txt", A + "DirectMarketObserveTransformerTest");
        test(structural.with(origin("structural-hyperspace")), null, A + "HyperspaceCompatibilityTest",
                config, obf, api, reports.resolve("hyperspace-verification.txt"));
    }

    void runtimeTests() throws Exception {
        test(runtime, "aotd-economy-restore-runtime.txt", R + "AoTDEconomyRestoreRuntimeTest");
        String regression = "runtime-regression.txt";
        for (String name : """
                LifecycleGcRegressionTest CacheMaintenanceRuntimeTest CoreWorldsRuntimeRegressionTest
                Exp6RuntimeRegressionTest Exp8RuntimeRegressionTest MarketSchedulerRuntimeTest DirectMarketObservationRuntimeTest
                PersistentEconomyRuntimeRegressionTest MarketNoOpRuntimeRegressionTest TempModExpiryRuntimeRegressionTest
                LoadingSaveRuntimeRegressionTest AoTDDomainRevisionRuntimeTest AoTDDeliveryListenerFailStopTest
                AoTDCurrentContractNegotiationTest AoTDExplicitUiEconomyDispatchRuntimeTest AoTDScriptLoaderUiDispatchRuntimeTest
                AoTDDetachedCargoContextRuntimeTest ConditionOnlyMarketOpenRuntimeTest
                """.strip().split("\\s+")) test(runtime, regression, R + name);
        for (String name : List.of("VanillaMarketOpenCoalescingRuntimeTest", "EconomyHotpathRuntimeTest", "StrategicJumpDestinationIndexRuntimeTest")) {
            String output = test(runtime, regression, API + name);
            if (name.equals("VanillaMarketOpenCoalescingRuntimeTest")) report("vanilla-market-open-coalescing-runtime.txt", output);
        }
        for (String main : List.of(API + "FastForwardPresentationRuntimeTest", A + "FastForwardPresentationLoadedTargetPolicyTest"))
            test(runtime.with(NONE), "fast-forward-presentation-runtime.txt", main);
        test(runtime, "startup-audit-coverage.txt", A + "StartupAuditCoverageTest");
    }

    Path isolated(String name, String... settings) throws IOException {
        Properties p = new Properties();
        try (var in = Files.newBufferedReader(root.resolve("prepatcher.properties"))) { p.load(in); }
        p.replaceAll((key, value) -> key.toString().startsWith("patch.") ? "false" : value);
        p.setProperty("logging.statsIntervalSeconds", "0");
        for (String setting : settings) {
            String[] pair = setting.split("=", 2);
            String key = pair.length == 1 ? "patch." + setting : pair[0];
            require(p.containsKey(key), "Missing smoke config key " + key);
            p.setProperty(key, pair.length == 1 ? "true" : pair[1]);
        }
        Path path = work.resolve(name + ".properties");
        try (var out = Files.newBufferedWriter(path)) { p.store(out, name); }
        return path;
    }
    static List<String> xstream() {
        return Stream.of("java.base/java.util", "java.base/java.lang.reflect", "java.base/java.text",
                "java.desktop/java.awt.font", "java.desktop/java.awt").map(s -> "--add-opens=" + s + "=ALL-UNNAMED").toList();
    }
    void actualAgent() throws Exception {
        var vm = runtime.with(attach(aggressive));
        var forkVm = new Jvm(reference, cp(runtimeCp, aotd), attach(aggressive));
        for (String order : List.of("core-first", "fork-first")) {
            String name = "aotd-economy-restore-actual-agent-" + order + ".txt";
            if (aotd == null) skip(name, "AoTD fork absent");
            else test(forkVm, name, R + "AoTDEconomyRestoreActualAgentSmokeTest", order);
        }
        String migration = "aotd-supply-demand-xstream-migration.txt";
        if (aotd == null) skip(migration, "AoTD fork absent");
        else test(forkVm.with(xstream(), origin("aotd-supply-demand-xstream")), migration, R + "AoTDSupplyDemandXStreamMigrationTest");
        var locality = new Jvm(reference, cp(runtimeCp, nativeCore.resolve("log4j-1.2.9.jar")), NONE,
                "-Djava.library.path=" + nativeCore.resolve(windows ? "native/windows" : "native/linux"), attach(aggressive));
        test(locality, "hyperspace-locality-actual-agent.txt", R + "HyperspaceLocalityActualAgentSmokeTest");
        test(vm, "core-worlds-actual-agent.txt", R + "CoreWorldsActualAgentSmokeTest");
        test(vm, "vanilla-detached-cargo-actual-agent.txt", R + "VanillaDetachedCargoContractActualAgentSmokeTest");
        test(vm, "ui-economy-actual-agent.txt", R + "UiEconomyActualAgentSmokeTest", nex);
        test(vm.with(NONE), "fast-forward-presentation-actual-agent.txt", R + "FastForwardPresentationActualAgentSmokeTest");
        var defaults = runtime.with(attach(null));
        test(defaults.with(origin("temp-mod-smoke")), "temp-mod-actual-agent-smoke.txt", R + "TempModActualAgentSmokeTest");
        test(defaults.with(origin("market-step-replay-smoke")), "market-step-replay-actual-agent-smoke.txt", R + "MarketStepReplayActualAgentSmokeTest");
        Path share = isolated("market-share", "marketShareLinearAggregation", "marketShareDataPutElision",
                "punitivePlayerShareLocalCache", "nexPunitivePlayerShareLocalCache");
        var shareVm = new Jvm(reference, cp(runtimeCp, nex, aotd), ALL, attach(share), origin("market-share-smoke"));
        test(shareVm, "market-share-actual-agent-smoke.txt", R + "MarketShareActualAgentSmokeTest",
                nex == null ? null : "nex", aotd == null ? null : "aotd");
        Path hot = isolated("economy-hotpath", "localResourcesNoColdMarketData", "localResourcesTooltipSnapshot",
                "economyGroupIndex", "economy.structureAuditMs=0");
        var hotVm = new Jvm(reference, cp(runtimeCp, aotd), ALL, attach(hot), origin("economy-hotpath-smoke"));
        test(hotVm, "economy-hotpath-actual-agent-smoke.txt", R + "EconomyHotpathActualAgentSmokeTest", aotd == null ? null : "aotd");
        test(runtime.with(attach(isolated("commodity-temporal", "commodityTemporalFastPath", "commodity.temporalAuditFrames=7"))),
                "commodity-temporal-agent-smoke.txt", R + "CommodityTemporalAgentSmokeTest");
        Path commodityFixture = work.resolve("commodity-fixture");
        compile(commodityFixture, runtimeCp, "source/test-commodity");
        var commodityVm = new Jvm(reference, cp(commodityFixture, runtimeCp), attach(isolated("aotd-commodity",
                "commodityTemporalFastPath", "aotdEconomyRestoreCoordination", "commodity.temporalAuditFrames=7")));
        test(commodityVm, "aotd-commodity-temporal-smoke.txt", R + "AoTDCommodityTemporalSmokeTest");
        test(runtime.with(attach(isolated("market-noop", "marketNoOpCallbacks", "market.noOpIndustryAuditFrames=2"))),
                "market-noop-actual-agent-smoke.txt", R + "MarketNoOpActualAgentSmokeTest");
        test(defaults.with(xstream(), origin("temp-mod-xstream")), "temp-mod-xstream-save-smoke.txt", R + "TempModXStreamSaveSmokeTest");
        run(root, "startup-smoke.txt", args(reference, origin("startup-smoke"), attach(null), "-version"));
        modernRoutes(hot);
    }

    void modernRoutes(Path hot) throws Exception {
        String route = "java27-standard-route.txt", presentation = "java27-standard-presentation-actual-agent.txt";
        String ui = "java27-standard-ui-economy-actual-agent.txt", chain = "java27-fr-agent-ui-economy.txt";
        String negative = "java27-route-negative-probes.txt", resources = "java27-standard-local-resources-actual-agent.txt";
        if (modern == null) {
            for (String name : List.of(route, presentation, ui, chain, negative, resources)) skip(name, "Java 27+ absent");
            return;
        }
        var vm = new Jvm(modern, runtimeCp, ALL);
        String standard = "Java compatibility route: JAVA27_STANDARD", okUi = "OK actual-agent UI economy contracts";
        String smoke = A + "JavaCompatibilityRouteSmokeMain";
        contains(test(vm.with(attach(null)), route, smoke), "profile=JAVA27_STANDARD", "status=transformer-installed");
        contains(test(vm.with(attach(aggressive)), presentation, R + "FastForwardPresentationActualAgentSmokeTest"), standard, "classes=24");
        contains(test(vm.with(attach(aggressive)), ui, R + "UiEconomyActualAgentSmokeTest", nex), standard, okUi);
        if (fr == null) skip(chain, "merged FR jar absent");
        else {
            var frVm = new Jvm(modern, cp(fr, nativeCore.resolve("log4j-1.2.9.jar"), runtimeCp), ALL, "-javaagent:" + fr, attach(aggressive));
            contains(run(nativeCore, chain, frVm.command(R + "UiEconomyActualAgentSmokeTest", nex)), "Java compatibility route: FR_AGENT_CHAIN", okUi);
        }
        for (String[] row : new String[][] {
                { "configured-no-op", "no-op", "cannot prove a safe configured bytecode route" },
                { "fr-after-prepatcher", "valid", "cannot prove a safe configured bytecode route" },
                { "declaration-only", "declaration-only", "changed the Faster Rendering probe" },
                { "corrupt-body", "corrupt-body", "changed: opcodes=" }
        }) {
            String mutation = "-javaagent:" + probe + "=" + row[1];
            List<String> agents = row[1].equals("valid") ? args(attach(null), mutation) : args(mutation, attach(null));
            Result r = process(work, new Jvm(modern, runtimeCp, agents).command(smoke));
            report("java27-" + row[0] + ".txt", r.output);
            require(r.status != 0 && r.output.lines().noneMatch(s -> s.startsWith("profile=")), row[0] + " reached main or exited zero");
            contains(r.output, "cannot prove a safe configured bytecode route", row[2]);
            report(negative, "OK " + row[0] + " fatal-before-main\n");
        }
        var hotVm = new Jvm(modern, cp(runtimeCp, aotd), ALL, attach(hot), origin("java27-standard-local-resources"));
        contains(test(hotVm, resources, R + "EconomyHotpathActualAgentSmokeTest", aotd == null ? null : "aotd"),
                standard, "APPLIED localResourcesTooltipSnapshot", "OK economy-hotpath-actual-agent");
    }

    static void noRollback(String text) { require(!text.contains(ROLLBACK), "Unexpected pipeline rollback"); }

    void linuxLauncher(Path targets) throws Exception {
        run(root, "linux-shell.txt", args("bash", "scripts/test-shell.sh"));
        if (available("shellcheck")) run(root, "linux-shellcheck.txt", args("shellcheck", "-x", shellScripts()));
        else skip("linux-shellcheck.txt", "ShellCheck absent");
        require(modern != null, "Linux Mikohime/FR smoke requires COMPATIBILITY_JAVA or an installed Java 27+");
        Path source = env("PREPATCHER_ARGS");
        List<String> launcher = Files.readAllLines(source == null ? nativeCore.resolve("Miko_Simple.txt") : source);
        List<String> mains = new ArrayList<>(List.of(A + "JavaCompatibilityRouteSmokeMain", R + "CoreWorldsActualAgentSmokeTest",
                R + "NativeRuntimeLinkageSmokeTest", R + "PlatformXmlActualAgentSmokeTest"));
        Path isolated = work.resolve("linux-aotd-smoke");
        String integration = R + "LinuxAoTDIntegrationSmokeTest";
        if (aotd != null) {
            compile(isolated, isolated.toString(), "source/test/" + integration.replace('.', '/') + ".java");
            mains.add(integration);
        } else skip("linux-LinuxAoTDIntegrationSmokeTest.txt", "AoTD fork absent");
        for (String main : mains) {
            boolean fork = main.equals(integration);
            List<String> lines = new ArrayList<>();
            int classpaths = 0, launchers = 0;
            for (String original : launcher) {
                String s = original.strip();
                if (s.startsWith("-Xms")) lines.add("-Xms128m");
                else if (s.startsWith("-Xmx")) lines.add("-Xmx1024m");
                else if (s.matches("\"?-javaagent:.*StarsectorPrepatcherAgent\\.jar(?:=.*)?\"?")) continue;
                else if (s.startsWith("-classpath ")) {
                    String gameCp = s.substring(11).strip().replaceAll("^\"|\"$", "");
                    lines.add("\"-javaagent:" + agent.toString().replace('\\', '/') + "\"");
                    lines.add("-classpath \"" + (fork ? isolated : tests).toString().replace('\\', '/') + File.pathSeparator + gameCp + "\"");
                    classpaths++;
                } else if (s.equals("com.fs.starfarer.StarfarerLauncher")) { lines.add(main); launchers++; }
                else lines.add(original);
            }
            require(classpaths == 1 && launchers == 1, "Expected one Mikohime classpath and launcher main");
            String name = "linux-" + main.substring(main.lastIndexOf('.') + 1);
            Path file = work.resolve(name + ".args");
            Files.write(file, lines);
            String output = run(nativeCore, name + ".txt", args(modern, "@" + file, fork ? args(aotd) : args(agent, targets, bindings)));
            noRollback(output);
            if (main.equals(A + "JavaCompatibilityRouteSmokeMain")) contains(output, "profile=FR_AGENT_CHAIN", "status=transformer-installed");
        }
    }

    static List<String> shellScripts() throws IOException {
        var scripts = new ArrayList<>(List.of("build-agent.sh", "release.sh", "StarsectorPrepatcher.sh",
                "source/native/bc7/build.sh"));
        for (Path path : children(root.resolve("scripts")))
            if (path.toString().endsWith(".sh")) scripts.add("scripts/" + path.getFileName());
        return scripts;
    }
    static boolean available(String name) {
        return Arrays.stream(System.getenv("PATH").split(Pattern.quote(File.pathSeparator)))
                .map(p -> Path.of(p.replace("\"", ""), executable(name))).anyMatch(Files::isExecutable);
    }
    void syntax() throws Exception {
        if (available("bash")) for (String script : shellScripts()) run(root, "bash-syntax.txt", args("bash", "-n", script));
        else skip("bash-syntax.txt", "bash absent");
        if (windows && available("powershell")) {
            for (String script : List.of("build-agent.ps1", "install-agent.ps1", "uninstall-agent.ps1", "scripts/test-installers.ps1")) {
                String parse = "$errors=$null; [void][Management.Automation.Language.Parser]::ParseFile((Resolve-Path '"
                        + script + "'),[ref]$null,[ref]$errors); if($errors){$errors;exit 1}";
                run(root, "powershell-syntax.txt", args("powershell.exe", "-NoProfile", "-Command", parse));
            }
        }
    }
}
