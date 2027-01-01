import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/** Local RC10 client. Only trusted, already installed mods should be run. */
public final class WindowsHost {
  private static final String PP = "starsector_prepatcher";
  private static final Set<String> MINI = Set.of(PP, "lw_lazylib", "MagicLib", "lunalib", "shaderLib", "vayramerged");
  // LoadingUtils drops CR and treats # outside double quotes as a comment through LF.
  private static final Pattern COMMENTS = Pattern.compile("(\"[^\"\\n]*\"?)|#[^\\n]*");
  private static JSONObject descriptor(Path path) throws Exception {
    return new JSONObject(COMMENTS.matcher(text(path).replace("\r", "")).replaceAll("$1"));
  }
  private static final String OPTIONS = "indexed-assets,workers=3,queries,fr-plugin-order,events,defer-trails,defer-arcs";
  private static final int RESTART = 42;
  private static final String LIBRARY = "StarsectorPrepatcherHeadless.jar";

  private final Path game, bin;
  private final boolean desktop;
  private final List<Path> junctions = new ArrayList<>();
  private final Set<String> extra = new LinkedHashSet<>();
  private final Set<String> bridges = new LinkedHashSet<>();
  private String profile = "core";
  private long seed = 42;
  private boolean record, ripples;
  private Path out, saves;

  WindowsHost(String[] args) throws Exception {
    bin = Path.of(WindowsHost.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
    int i = 0;
    game = (args.length > 0 && !args[0].startsWith("--") ? Path.of(args[i++]) : bin.getParent()).toRealPath();
    desktop = i == args.length;
    while (i < args.length) {
      String key = args[i++];
      if (key.equals("--record")) { record = true; continue; }
      if (key.equals("--game")) continue;
      if (key.equals("--ripples")) { ripples = true; continue; }
      if (i == args.length) throw new IllegalArgumentException("Expected a value for " + key);
      String value = args[i++];
      switch (key) {
        case "--profile" -> profile = value;
        case "--seed" -> seed = Long.parseLong(value);
        case "--with-mod" -> extra.add(value);
        case "--mod-agent" -> bridges.add(value);
        case "--saves-dir" -> saves = Path.of(value).toRealPath();
        case "--out" -> out = Path.of(value).toAbsolutePath().normalize();
        default -> throw new IllegalArgumentException("Unknown option " + key);
      }
    }
    if (!Set.of("core", "mini", "installed", "pack").contains(profile)
        || fullSet() && !extra.isEmpty())
      throw new IllegalArgumentException("Use core, mini, installed or pack. Extra mods require core or mini.");
    if (seed <= 0) throw new IllegalArgumentException("Expected a positive seed");
    if (record && out == null) throw new IllegalArgumentException("Use --record with a fresh --out directory");
    if (saves != null) checkSaves();
  }

  private void checkSaves() {
    if (record) throw new IllegalArgumentException("--record needs private saves. Omit --saves-dir to record a reproducible session.");
    if (game.startsWith(saves)) throw new IllegalArgumentException("--saves-dir must not contain the game installation");
    if (!Files.isDirectory(saves) || !Files.isReadable(saves) || !Files.isWritable(saves))
      throw new IllegalArgumentException("--saves-dir requires a readable, writable directory");
  }

  private static String text(Path path) throws IOException {
    return new String(Files.readAllBytes(path), StandardCharsets.UTF_8).replaceFirst("^\ufeff", "");
  }

  private boolean fullSet() { return profile.equals("installed") || profile.equals("pack"); }

  private Path prepatcher() {
    var pp = bin.resolve("StarsectorPrepatcher");
    return Files.exists(pp) ? pp : game.resolve("mods/StarsectorPrepatcher");
  }

  private Map<String, Path> choose(Path work) throws Exception {
    var core = game.resolve("starsector-core");
    var file = work.resolve("selection.json");
    var cp = new ArrayList<>(List.of(bin.resolve("launcher.jar").toString()));
    cp.addAll(libraries());
    var command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
        "-XX:+UnlockDiagnosticVMOptions", "-XX:-BytecodeVerificationLocal", "-XX:-BytecodeVerificationRemote",
        "--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.base/java.nio=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED", "-Djava.library.path=../mikohime/windows",
        "-Djava.util.prefs.PreferencesFactory=SessionPreferences", "-Djava.awt.headless=false",
        "-Duser.home=" + work, "-Djava.io.tmpdir=" + work,
        "-Dlog4j.configuration=" + WindowsHost.class.getResource("/quiet.properties"),
        "-Dcom.fs.starfarer.settings.paths.mods=../mods", "-Dcom.fs.starfarer.settings.paths.logs=" + work,
        "-cp", String.join(";", cp), "GameLauncher", file.toString()).directory(core.toFile()).inheritIO();
    if (command.start().waitFor() != 0) throw new IOException("Unable to start the RC10 launcher");
    if (!Files.exists(file)) return null;
    var selected = new LinkedHashMap<String, Path>();
    var pairs = new JSONArray(Files.readString(file));
    var folder = game.resolve("mods");
    for (int i = 0; i < pairs.length(); i++) {
      var pair = pairs.getJSONArray(i);
      String id = pair.getString(0);
      var dir = folder.resolve(pair.getString(1)).normalize();
      if (!folder.equals(dir.getParent()) || selected.containsKey(id))
        throw new IOException("Invalid RC10 mod directory for " + id);
      selected.put(id, PP.equals(id) ? prepatcher() : dir);
    }
    return selected;
  }

  Map<String, Path> mods() throws Exception {
    var folder = game.resolve("mods");
    var pp = prepatcher();
    if (profile.equals("core") && extra.isEmpty()) return Map.of(PP, pp);
    var enabled = new JSONObject(text(folder.resolve("enabled_mods.json"))).getJSONArray("enabledMods");
    var order = new LinkedHashMap<String, Path>();
    for (int i = 0; i < enabled.length(); i++) {
      if (!(enabled.get(i) instanceof String id) || id.isEmpty() || order.containsKey(id))
        throw new IOException("Invalid enabledMods entry " + i);
      order.put(id, null);
    }
    if (!fullSet()) {
      var wanted = new HashSet<>(profile.equals("mini") ? MINI : Set.of(PP));
      wanted.addAll(extra);
      if (!order.keySet().containsAll(wanted)) {
        wanted.removeAll(order.keySet());
        throw new IOException("Missing enabled mods " + wanted);
      }
      order.keySet().retainAll(wanted);
    }
    if (!order.containsKey(PP)) throw new IOException("Prepatcher must be enabled");
    order.put(PP, pp);
    try (var dirs = Files.newDirectoryStream(folder)) {
      for (Path dir : dirs) {
        var info = dir.resolve("mod_info.json");
        if (!Files.isRegularFile(info, LinkOption.NOFOLLOW_LINKS)) continue;
        JSONObject mod;
        try { mod = descriptor(info); }
        catch (org.json.JSONException invalid) { continue; }
        if (!(mod.opt("id") instanceof String id)) continue;
        if (!id.equals(PP) && order.containsKey(id) && order.put(id, dir) != null)
          throw new IOException("Duplicate mod " + id);
      }
    }
    for (var entry : order.entrySet())
      if (entry.getValue() == null) throw new IOException("Mod directory missing for " + entry.getKey());
    return order;
  }

  // enabled_mods.json can list the requested IDs in any order. The independent RC10
  // check in GameResources compares the resulting load order, including leading spaces.
  static List<String> loadOrder(Map<String, Path> mods) throws Exception {
    var keys = new HashMap<String, String>();
    for (var mod : mods.entrySet()) {
      var info = descriptor(mod.getValue().resolve("mod_info.json"));
      var value = info.opt("sortString");
      if (!(value instanceof String s) || s.isEmpty()) value = info.opt("name");
      if (!(value instanceof String key) || key.isEmpty()) throw new IOException("Missing name for " + mod.getKey());
      keys.put(mod.getKey(), key);
    }
    return mods.keySet().stream().sorted(Comparator.comparing(keys::get)).toList();
  }

  // cmd gets the two paths via quoted environment variables, never as command text.
  private void link(Path source, Path target) throws IOException, InterruptedException {
    if (!Files.isDirectory(source)) throw new NoSuchFileException(source.toString());
    var cmd = new ProcessBuilder(System.getenv("ComSpec"), "/d", "/v:off", "/c",
        "mklink", "/J", "\"%SS_LINK%\"", "\"%SS_SOURCE%\"").redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.INHERIT);
    cmd.environment().put("SS_SOURCE", source.toString());
    cmd.environment().put("SS_LINK", target.toString());
    junctions.add(target);
    if (cmd.start().waitFor() != 0 || !Files.isSameFile(source, target))
      throw new IOException("Cannot create directory junction " + target + " -> " + source);
  }

  private void remove(Path root) throws IOException {
    // All junctions are leaves. An unlink failure stops cleanup before any traversal.
    for (Path link : junctions) Files.deleteIfExists(link);
    Files.walkFileTree(root, new SimpleFileVisitor<>() {
      @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
        Files.delete(file);
        return FileVisitResult.CONTINUE;
      }
      @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
        if (error != null) throw error;
        Files.delete(dir);
        return FileVisitResult.CONTINUE;
      }
    });
  }

  private static void configure(Path file, String pattern, String replacement) throws IOException {
    // Change only the selected ASCII key, retaining the original encoding and line endings.
    String raw = Files.readString(file, StandardCharsets.ISO_8859_1);
    var m = Pattern.compile(pattern, Pattern.MULTILINE).matcher(raw);
    if (!m.find() || m.find()) throw new IOException("Expected one configuration key in " + file);
    Files.writeString(file, m.replaceFirst(replacement), StandardCharsets.ISO_8859_1);
  }

  // Private ancestors of the two GraphicsLib options and the particle settings.
  private void settings(Path src, Path dest, boolean shaders) throws Exception {
    Files.createDirectory(dest);
    try (var children = Files.newDirectoryStream(src)) {
      for (Path path : children) {
        var name = path.getFileName().toString();
        var copy = dest.resolve(name);
        if (!Files.isDirectory(path)) Files.copy(path, copy);
        else if (shaders && name.equalsIgnoreCase("cache")) Files.createDirectory(copy);
        else if (shaders && (name.equalsIgnoreCase("data") || name.equalsIgnoreCase("config")))
          settings(path, copy, true);
        else link(path, copy);
      }
    }
  }

  private void stageMod(String id, Path src, Path dest, boolean panel) throws Exception {
    if (id.equals(PP)) {
      Files.createDirectory(dest);
      Files.createDirectory(dest.resolve("logs"));
      for (String part : List.of("agent/StarsectorPrepatcherAgent.jar", "jars/StarsectorPrepatcherBootstrap.jar",
          "mod_info.json", "prepatcher.properties")) {
        Files.createDirectories(dest.resolve(part).getParent());
        var source = !panel && part.startsWith("agent/") ? bin.resolve("CampaignAgent.jar") : src.resolve(part);
        Files.copy(source, dest.resolve(part));
      }
      if (Files.isDirectory(src.resolve("lib"))) link(src.resolve("lib"), dest.resolve("lib"));
      var installed = game.resolve("mods/StarsectorPrepatcher/prepatcher.properties");
      if (!panel && saves != null && Files.isRegularFile(installed) && !Files.isSameFile(installed, src.resolve("prepatcher.properties"))) {
        // The application may bundle a newer runtime. Shared slots keep the installation's write format.
        var config = new Properties();
        try (var in = Files.newInputStream(installed)) {
          config.load(in);
        }
        String key = "patch.zstdSaveCompression";
        String value = config.getProperty(key, "true").strip();
        if (value.matches("\\w+"))
          Files.writeString(dest.resolve("prepatcher.properties"), "\n" + key + "=" + value + "\n", StandardOpenOption.APPEND);
      }
      for (String key : List.of("followDefaultAudioDevice", "graphicsLibPerSpriteNormalCache"))
        configure(dest.resolve("prepatcher.properties"), "^patch\\." + key + "=(true|false)$", "patch." + key + "=false");
      if (!panel)
        configure(dest.resolve("prepatcher.properties"), "^patch\\.strategicJumpDestinationIndex=(true|false)$",
            "patch.strategicJumpDestinationIndex=false");
    } else if (id.equals("shaderLib")) {
      settings(src, dest, true);
      configure(dest.resolve("GRAPHICS_OPTIONS.ini"), "(\"enableShaders\"\\s*:\\s*)(true|false)", "$1false");
      configure(dest.resolve("data/config/LunaSettings.csv"), "^(shaderLib,enableShaders,[^,]*,Boolean,)(TRUE|FALSE),", "$1FALSE,");
    } else if (id.equals("particleengine")) {
      settings(src, dest, false);
      configure(dest.resolve("particleengine_settings.json"), "(\"enabled\"\\s*:\\s*)(true|false)", "$1false");
    } else link(src, dest);
  }

  // Read only the class path. Never execute an installed launcher or inherit its Java agents.
  List<String> libraries() throws IOException {
    var line = Pattern.compile("(?m)^-classpath[ \\t]+([^\\r\\n]+)").matcher(text(game.resolve("Miko_Simple.txt")));
    if (!line.find()) throw new IOException("Expected RC10 -classpath in Miko_Simple.txt");
    var jars = new ArrayList<String>();
    for (String name : line.group(1).strip().split(";")) {
      String jar = name.replace('\\', '/');
      if (Set.of("fr.jar", "fr-linux.jar", "fr-resource-cache-agent.jar").contains(Path.of(jar).getFileName().toString())) continue;
      if (!jar.matches("(?:\\.\\./mikohime/(?:[A-Za-z0-9._-]+/)*)?[A-Za-z0-9._-]+\\.jar") || jar.contains("/../"))
        throw new IOException("Unsupported classpath entry " + jar);
      jars.add(jar);
    }
    if (line.find() || !jars.containsAll(List.of("starfarer.api.jar", "starfarer_obf.jar", "fs.common_obf.jar")))
      throw new IOException("Unsupported RC10 classpath");
    return jars;
  }

  // Some enabled plugins need a bridge installed by their own premain. Only accept
  // literal, argument-free agent JARs inside a selected mod. Keep the installation's
  // order relative to Prepatcher. Other launcher arguments never enter the VM.
  private List<String> agents(Map<String, Path> mods) throws IOException {
    var dirs = new HashSet<String>();
    if (desktop) {
      for (var mod : mods.entrySet()) if (!mod.getKey().equals(PP))
        dirs.add(mod.getValue().getFileName().toString());
    }
    for (String id : bridges) {
      if (id.equals(PP) || !mods.containsKey(id)) throw new IOException("Expected an enabled agent owner: " + id);
      dirs.add(mods.get(id).getFileName().toString());
    }
    String pp = "-javaagent:../mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar";
    var line = Pattern.compile("-javaagent:\\.\\./mods/([^/:\"]+)/agent/([^/:\"]+\\.jar)");
    var result = new LinkedHashSet<String>();
    for (String raw : text(game.resolve("Miko_Simple.txt")).lines().toList()) {
      String arg = raw.strip().replace('\\', '/');
      if (arg.startsWith("\"") && arg.endsWith("\"") && arg.length() > 1)
        arg = arg.substring(1, arg.length() - 1);
      var m = line.matcher(arg);
      if (arg.equals(pp)) result.add(pp);
      else if (m.matches() && dirs.contains(m.group(1))) {
        var path = game.resolve("mods").resolve(m.group(1)).resolve("agent").resolve(m.group(2));
        try (var jar = new JarFile(path.toFile())) {
          if (jar.getManifest() == null || jar.getManifest().getMainAttributes().getValue("Premain-Class") == null)
            throw new IOException("Missing Premain-Class in " + path);
        }
        result.add(arg);
        dirs.remove(m.group(1));
      }
    }
    if (!desktop && !dirs.isEmpty()) throw new IOException("Missing mod agents in Miko_Simple.txt for " + dirs);
    result.add(pp);
    return List.copyOf(result);
  }

  private String gameHeap() throws IOException {
    var heap = Pattern.compile("(?im)^\\h*-Xmx([0-9]+[mg])\\h*$").matcher(text(game.resolve("Miko_Simple.txt")));
    return heap.find() ? heap.group(1) : "26g";
  }

  ProcessBuilder prepare(Path work) throws Exception {
    return prepare(work, mods(), false);
  }

  private ProcessBuilder prepare(Path work, Map<String, Path> mods, boolean panel) throws Exception {
    var graphics = ripples ? mods.get("shaderLib") : null;
    if (ripples && graphics == null) throw new IllegalArgumentException("--ripples needs GraphicsLib in the battle profile");
    if (panel) mods = Map.of(PP, mods.get(PP));
    boolean coreOnly = mods.size() == 1 && mods.containsKey(PP);
    var core = work.resolve("starsector-core");
    for (String name : List.of("starsector-core", "tmp", "home", "mods", "logs", "screenshots", "saves", "output"))
      Files.createDirectory(work.resolve(name));
    Files.copy(bin.resolve(coreOnly ? "core.jar" : "all.jar"), core.resolve(LIBRARY));
    try (var jar = new JarFile(core.resolve(LIBRARY).toFile())) {
      String agent = "com.starsector.prepatcher.headless." + (coreOnly ? "core.HeadlessAgent" : "compat.ModAgent");
      if (!agent.equals(jar.getManifest().getMainAttributes().getValue("Premain-Class")))
        throw new IOException("Wrong agent for " + profile);
    }
    var cp = new ArrayList<>(List.of(panel ? "display.jar" : "host.jar", LIBRARY));
    if (coreOnly && !panel) cp.add("client.jar");
    for (String jar : cp) if (!jar.equals(LIBRARY)) Files.copy(bin.resolve(jar), core.resolve(jar));
    if (panel && ripples) {
      var file = graphics.resolve("jars/Graphics.jar");
      if (!Files.isRegularFile(file)) throw new NoSuchFileException(file.toString());
      cp.add(file.toString());
    }
    try (var quiet = WindowsHost.class.getResourceAsStream("/quiet.properties")) {
      Files.copy(Objects.requireNonNull(quiet), core.resolve("quiet.properties"));
    }
    var original = game.resolve("starsector-core");
    for (String jar : libraries()) {
      var path = original.resolve(jar).normalize();
      if (!Files.isRegularFile(path)) throw new NoSuchFileException(path.toString());
      cp.add(path.toString());
    }
    for (String name : List.of("data", "graphics", "sounds")) link(original.resolve(name), core.resolve(name));
    for (var mod : mods.entrySet())
      stageMod(mod.getKey(), mod.getValue(), work.resolve("mods").resolve(mod.getValue().getFileName()), panel);
    // DDSCache is not an enabled mod. Both GraphicsLib cache generation and VOpt DDS upload are off.
    Files.writeString(work.resolve("mods/enabled_mods.json"), "{\"enabledMods\":" + new JSONArray(mods.keySet()) + "}\n");
    Files.write(work.resolve("order.txt"), desktop ? mods.keySet() : loadOrder(mods));

    var home = work.resolve("home").toString();
    var tmp = work.resolve("tmp").toString();
    var cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
        "-XX:+UnlockDiagnosticVMOptions", "-XX:-BytecodeVerificationLocal", "-XX:-BytecodeVerificationRemote",
        "-XX:ActiveProcessorCount=4", "-XX:+ExitOnOutOfMemoryError", "-Xss4m", panel ? "-Xmx3g" : "-Xmx" + switch (profile) {
          case "core" -> coreOnly ? "2g" : "3g"; case "mini" -> "3g"; default -> gameHeap();
        }));
    for (String pkg : List.of("java.nio", "sun.nio.ch", "sun.nio", "jdk.internal.ref", "java.util", "java.lang",
        "java.lang.reflect", "java.util.concurrent", "java.util.concurrent.atomic", "java.util.concurrent.locks",
        "java.lang.ref", "java.text")) cmd.add("--add-opens=java.base/" + pkg + "=ALL-UNNAMED");
    cmd.addAll(List.of("--add-opens=java.desktop/java.awt.font=ALL-UNNAMED", "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
        "--enable-native-access=ALL-UNNAMED", "--enable-final-field-mutation=ALL-UNNAMED", "-Djava.awt.headless=" + !panel,
        "-Duser.home=" + home, "-Djava.util.prefs.userRoot=" + home, "-Djava.io.tmpdir=" + tmp,
        "-Dlog4j.configuration=" + core.resolve("quiet.properties").toUri(),
        "-Djava.library.path=" + game.resolve("mikohime/windows")));
    cmd.add("-Djava.util.prefs.PreferencesFactory=SessionPreferences");
    for (String name : List.of("mods", "logs", "saves", "screenshots")) {
      boolean external = !panel && saves != null && name.equals("saves");
      if (external) cmd.add("-Dheadless.savesDir=" + saves);
      cmd.add("-Dcom.fs.starfarer.settings.paths." + name + "=" + (external ? saves : "../" + name));
    }
    if (fullSet()) cmd.add("-Djava.util.Arrays.useLegacyMergeSort=true");
    if (panel) {
      if (ripples) cmd.add("-Dheadless.graphics=" + graphics);
      cmd.add("-javaagent:../mods/StarsectorPrepatcher/agent/StarsectorPrepatcherAgent.jar");
    } else {
      cmd.add("-Djdk.xml.maxElementDepth=0");
      if (fullSet()) cmd.addAll(List.of("-XX:+UseShenandoahGC", "-XX:ShenandoahGCMode=generational",
          "-XX:+UseCompactObjectHeaders", "-XX:+UseStringDeduplication"));
      cmd.add("-DworldStreams=true");
      cmd.add("-Dheadless.openal=" + mods.get(PP).resolve("lib/windows/StarsectorPrepatcherOpenAL.dll").toAbsolutePath());
      cmd.add("-javaagent:" + LIBRARY + "=" + OPTIONS + ",campaign,encounters,checkpoints"
          + (ripples ? ",ripples" : ""));
      cmd.addAll(agents(mods));
    }
    cmd.addAll(List.of("-cp", String.join(";", cp)));
    var child = new ProcessBuilder(cmd).directory(core.toFile()).inheritIO();
    var env = child.environment();
    for (String key : List.of("_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH")) env.remove(key);
    for (String key : List.of("USERPROFILE", "APPDATA", "LOCALAPPDATA", "HOME")) env.put(key, home);
    env.put("TMP", tmp); env.put("TEMP", tmp); env.put("ALSOFT_DRIVERS", "null");
    return child;
  }

  private Process startWindow(Path exe, ProcessBuilder owner) throws IOException {
    // Match Play's cwd and use a short UTF-8 address even with a deeply nested user TEMP.
    var window = new ProcessBuilder(exe.toString(), "--play", Path.of("..", "output", "play.sock").toString(), "../output/panel.bin")
        .directory(owner.directory()).inheritIO();
    window.environment().clear();
    window.environment().putAll(owner.environment());
    if (out != null) window.redirectErrorStream(true).redirectOutput(owner.redirectOutput());
    return window.start();
  }

  private int play(Path work, Path exe, Map<String, Path> mods) throws Exception {
    var child = prepare(work, mods, false);
    child.command().addAll(List.of("Play", Long.toString(seed), Boolean.toString(record)));
    if (out != null) {
      System.out.println("Host log: " + out.resolve("host.log"));
      child.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(out.resolve("host.log").toFile()));
    }

    Process window = null;
    var file = work.resolve("output/panel.bin");
    try (var data = java.nio.channels.FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
      data.write(java.nio.ByteBuffer.allocate(1), 64 + (4 << 20) - 1);
      if (ripples) data.write(java.nio.ByteBuffer.wrap(new byte[]{1}), 60);
    }
    var panel = prepare(Files.createDirectory(work.resolve("ui")), mods, true);
    panel.command().addAll(List.of("Panel", file.toString()));
    if (out != null) panel.redirectErrorStream(true).redirectOutput(out.resolve("panel.log").toFile());
    Process display = panel.start();
    var endpoint = work.resolve("output/play.sock");
    try {
      // Stage the game, mapping and saves once. Only the owner JVM changes between sectors.
      for (int sector = 1; ; sector++) {
        var process = child.start();
        try {
          if (window == null) {
            while (!Files.exists(endpoint, LinkOption.NOFOLLOW_LINKS))
              if (process.waitFor(50, TimeUnit.MILLISECONDS))
                throw new IOException("Play ended before the client connected");
            window = startWindow(exe, child);
          }
          long closed = 0;
          while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
            if (!window.isAlive()) {
              // A menu owner keeps the endpoint while loading, before it can consume inputs.
              if (Files.exists(endpoint, LinkOption.NOFOLLOW_LINKS)) return window.exitValue();
              if (closed == 0) closed = System.nanoTime();
              else if (System.nanoTime() - closed > TimeUnit.SECONDS.toNanos(12))
                throw new IOException("Play did not close its journals");
            }
            // Also notify Vulkan of failures before Panel.main (for example a missing native library).
            if (display != null && !display.isAlive()) {
              if (display.exitValue() != 0) {
                System.err.println("WGL adapter exited " + display.exitValue());
                try (var data = java.nio.channels.FileChannel.open(file, StandardOpenOption.WRITE)) {
                  data.write(java.nio.ByteBuffer.allocate(4).putInt(-1).flip(), 8);
                }
              }
              display = null;
            }
          }
          int result = process.exitValue();
          if (result != RESTART) {
            if (result != 0) return result;
            if (!window.waitFor(8, TimeUnit.SECONDS)) throw new IOException("Window did not close");
            return window.exitValue();
          }
          var log = work.resolve("output/campaign.tsv");
          if (record && Files.isRegularFile(log, LinkOption.NOFOLLOW_LINKS)) {
            var target = Files.createDirectory(out.resolve("run/sector-" + sector));
            Files.move(log, target.resolve("campaign.tsv"));
          }
          if (!window.isAlive()) return window.exitValue();
        } finally {
          if (process.isAlive()) process.destroyForcibly().waitFor();
        }
      }
    } finally {
      if (window != null && window.isAlive()) window.destroyForcibly().waitFor();
      if (display != null && !display.waitFor(2, TimeUnit.SECONDS))
        display.destroyForcibly().waitFor();
    }
  }

  void run() throws Exception {
    Path temp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
    if (temp.startsWith(game)) throw new IOException("TEMP must be outside the game");
    if (saves != null && temp.startsWith(saves)) throw new IOException("Keep TEMP outside --saves-dir");
    if (out != null) {
      if (out.getParent() == null || out.getParent().toRealPath().startsWith(game))
        throw new IOException("Choose a fresh --out directory outside the game");
      if (saves != null && out.getParent().toRealPath().startsWith(saves))
        throw new IOException("Keep session files outside --saves-dir");
      Files.createDirectory(out);
    }
    var exe = bin.resolve("scene-vk.exe");
    if (!Files.isRegularFile(exe)) throw new IOException("Missing " + exe);
    Path work = Files.createTempDirectory(temp, "ss-");
    try {
      var mods = desktop ? choose(work) : mods();
      if (mods == null) return;
      if (desktop) {
        profile = mods.size() == 1 ? "core" : "installed";
        saves = Files.createDirectories(game.resolve("saves")).toRealPath();
        checkSaves();
        if (temp.startsWith(saves)) throw new IOException("Keep TEMP outside the saves directory");
      }
      System.out.println("Preparing " + profile + " session");
      System.out.println(saves == null ? "Private saves are removed when the client closes."
          : "Using writable RC10 saves in " + saves);
      var target = record ? Files.createDirectory(out.resolve("run")) : null;
      int result = -1;
      try {
        result = play(work, exe, mods);
      } finally {
        // Keep completed input rows even when the owner fails to stop within the timeout.
        if (record) for (String name : List.of("pilot.tsv", "campaign.tsv")) {
          var log = work.resolve("output").resolve(name);
          if (Files.isRegularFile(log, LinkOption.NOFOLLOW_LINKS)) Files.copy(log, target.resolve(name));
          else if (result == 0 && name.equals("pilot.tsv")) throw new IOException("Missing pilot log");
        }
      }
      if (result != 0) throw new IOException("Battle process exited " + result);
    } finally {
      remove(work);
    }
  }

  public static void main(String[] args) throws Exception {
    new WindowsHost(args).run();
  }
}
