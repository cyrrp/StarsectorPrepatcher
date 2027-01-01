import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Read the installation as data. Never run its startup script or pass arbitrary JVM options. */
public final class GameSetup {
  private static final String CONFIG = "mods/StarsectorPrepatcher/prepatcher.properties";
  private static final String COMPRESSION = "patch.zstdSaveCompression";
  private static final Path PP = Path.of("../mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar");
  private static final Pattern AGENT = Pattern.compile("-javaagent:\\.\\./mods/([^/:\"=]+)/agent/([^/:\"=]+\\.jar)");

  private GameSetup() {}

  static String text(Path path) throws IOException {
    return new String(Files.readAllBytes(path), StandardCharsets.UTF_8).replaceFirst("^\ufeff", "");
  }

  static void saveFormat(Path game, Path target) throws IOException {
    var installed = game.resolve(CONFIG);
    if (!Files.isRegularFile(installed)) return;
    var settings = new Properties();
    try (var in = Files.newInputStream(installed)) {
      settings.load(in);
    }
    // Only the shared save format belongs to the installation. Keep all other session settings.
    String value = settings.getProperty(COMPRESSION, "true").trim();
    if (value.matches("\\w+"))
      Files.writeString(target, "\n" + COMPRESSION + "=" + value + "\n", StandardOpenOption.APPEND);
  }

  static List<String> agents(Path script, Set<Path> enabled, boolean required) throws IOException {
    // Path equality follows the target filesystem, including case-insensitive Win32 names.
    var ordered = new LinkedHashSet<Path>();
    var missing = new LinkedHashSet<>(enabled);
    boolean linux = script.getFileName().toString().endsWith(".sh");
    for (String line : text(script).lines().toList()) {
      String arg = line.strip();
      if (linux && arg.endsWith("\\")) arg = arg.substring(0, arg.length() - 1).stripTrailing();
      if (arg.length() > 1 && arg.startsWith("\"") && arg.endsWith("\""))
        arg = arg.substring(1, arg.length() - 1);
      var match = AGENT.matcher(linux ? arg : arg.replace('\\', '/'));
      if (!match.matches()) continue;
      var dir = Path.of(match.group(1));
      var agent = Path.of("../mods").resolve(dir).resolve("agent").resolve(match.group(2));
      if (PP.equals(agent)) {
        ordered.add(PP);
      } else if (enabled.contains(dir) && ordered.add(agent)) {
        Path path = script.getParent().resolve("starsector-core").resolve(agent).normalize();
        try (var jar = new JarFile(path.toFile())) {
          if (jar.getManifest() == null || jar.getManifest().getMainAttributes().getValue("Premain-Class") == null)
            throw new IOException("Missing Premain-Class in " + path);
        }
        missing.remove(dir);
      }
    }
    if (required && !missing.isEmpty()) throw new IOException("Missing mod agents in " + script + " for " + missing);
    ordered.add(PP);
    return ordered.stream().map(p -> "-javaagent:" + p.toString().replace('\\', '/')).toList();
  }

  /** Linux prepares the disposable installation before entering the mount namespace. */
  public static void main(String[] args) throws IOException {
    Path game = Path.of(args[0]), work = Path.of(args[1]);
    saveFormat(game, work.resolve(CONFIG));
    if (args.length == 2) return;
    var enabled = new LinkedHashSet<Path>();
    for (int i = 2; i < args.length; i++) enabled.add(Path.of(args[i]).getFileName());
    var options = agents(game.resolve("Starsector-Linux.sh"), enabled, false);
    Files.write(work.getParent().resolve("headless/mod-agents"), options);
  }
}
