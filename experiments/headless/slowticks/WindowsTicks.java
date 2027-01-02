import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Exercise the packaged Windows launcher against a fresh sector for each switch combination. */
public final class WindowsTicks {
    private static final List<String> KEYS = List.of("hyperspaceGridSteps", "slipstreamGeometry",
            "tradeReputationMarkets", "aotdTradeDemand");

    private static byte[] run(String game, String scenario, List<String> off) throws Exception {
        var options = new ArrayList<>(List.of(game, "--profile", "core"));
        var mods = switch (scenario) {
            case "core" -> List.<String>of();
            case "nex" -> List.of("lw_lazylib", "MagicLib", "lunalib", "shaderLib", "nexerelin");
            case "aotd" -> List.of("lw_lazylib", "MagicLib", "lunalib", "shaderLib", "nexerelin",
                    "ashlib", "bmo", "aotd_theory_of_toolbox");
            default -> throw new IllegalArgumentException(scenario);
        };
        for (String id : mods) options.addAll(List.of("--with-mod", id));
        var host = new WindowsHost(options.toArray(String[]::new));
        var dir = Files.createTempDirectory("sector-");
        try {
            var launch = host.prepare(dir);
            var file = dir.resolve("mods/StarsectorPrepatcher/prepatcher.properties");
            var config = Files.readString(file);
            for (var key : off) config = config.replace("patch." + key + "=true", "patch." + key + "=false");
            if (!off.isEmpty()) Files.writeString(file, config);

            var command = launch.command();
            var classes = Path.of(WindowsTicks.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            int cp = command.indexOf("-cp") + 1;
            if (cp == 0 || cp != command.size() - 1) throw new IllegalStateException("Missing owner classpath");
            command.set(cp, command.get(cp) + ";" + classes);
            command.add("SlowTicks");
            command.add(scenario);
            for (var key : KEYS) if (!off.contains(key)) command.add(key);
            var process = launch.start();
            try {
                if (!process.waitFor(450, TimeUnit.SECONDS) || process.exitValue() != 0)
                    throw new AssertionError("Sector failed with disabled patches " + off);
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
            return Files.readAllBytes(dir.resolve("output/state.txt"));
        } finally {
            host.remove(dir);
        }
    }

    public static void main(String[] args) throws Exception {
        var baseline = run(args[0], args[1], KEYS);
        var variants = new ArrayList<List<String>>();
        variants.add(List.of());
        if (args[1].equals("aotd")) for (var key : KEYS) variants.add(List.of(key));
        for (var off : variants) {
            int diff = Arrays.mismatch(baseline, run(args[0], args[1], off));
            if (diff >= 0) throw new AssertionError("Sector diverged at byte " + diff + " with disabled patches " + off);
        }
        System.out.println("PASS " + args[1] + " Windows campaign states, " + baseline.length + " bytes");
    }
}
