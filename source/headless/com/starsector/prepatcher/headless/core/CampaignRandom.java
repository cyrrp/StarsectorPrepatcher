package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.campaign.CampaignEngine;
import com.starsector.prepatcher.headless.SimulationRandomStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Owner-thread randomness for implicit campaign choices. Each consumer method gets independent
 * streams for direct draws, construction seeds and shuffles. Explicit Random arguments and the
 * seeded StarSystemGenerator stream stay in the game. One campaign per disposable process.
 */
public class CampaignRandom {
  private static volatile CampaignRandom current;
  private final Thread owner = Thread.currentThread();
  private long seed;
  protected final Map<String, SimulationRandomStream> generation = new TreeMap<>();
  protected Map<String, SimulationRandomStream> reload;
  protected final Map<String, SimulationRandomStream> simulation = new TreeMap<>();
  protected Map<String, SimulationRandomStream> active = generation;
  boolean compressed;
  String saveSuffix;
  private Path primaryStreams;
  private boolean inEncounter;
  private String contact;
  protected Random tradePicker;
  private long phaseSeed;

  protected CampaignRandom(long seed) {
    if (seed <= 0) throw new IllegalStateException("Expected a positive campaign seed");
    this.seed = seed;
    phaseSeed = SimulationRandomStream.mix(seed);
  }

  protected static synchronized void activate(CampaignRandom scope) {
    if (current != null) throw new IllegalStateException("Campaign already active");
    current = scope;
  }

  public static void start(long seed) {
    activate(new CampaignRandom(seed));
  }

  public static synchronized void finish() {
    var scope = owner();
    if (scope.inEncounter) throw new IllegalStateException("Encounter still active");
    current = null;
  }

  public static void enterReload() {
    var scope = owner();
    if (scope.active != scope.generation) throw new IllegalStateException("Reload requires generation");
    enterReload(scope);
  }

  public static void enterCheckpointReload() {
    var scope = owner();
    if (scope.active != scope.simulation || scope.inEncounter || scope.reload != null)
      throw new IllegalStateException("Expected a single load between campaign ticks");
    enterReload(scope);
  }

  private static void enterReload(CampaignRandom scope) {
    scope.phaseSeed = SimulationRandomStream.mix(scope.seed ^ 0x72656c6f6164L);
    scope.active = scope.reload = new TreeMap<>();
  }

  static boolean loading() {
    return active() && current.active == current.reload;
  }

  static void reload(long seed, java.util.function.BooleanSupplier load) {
    if (!simulating()) throw new IllegalStateException("Expected an active sector for reload");
    var previous = owner();
    var next = HeadlessAgent.profile().worldRandom(seed);
    current = next;
    try {
      enterReload(next);
      if (load.getAsBoolean()) {
        enterSimulation();
        return;
      }
    } catch (RuntimeException | Error failure) {
      current = previous;
      throw failure;
    }
    current = previous; // RC10 declined the load and retained its original sector.
  }

  // Random's own serialization includes its current seed and the cached nextGaussian value.
  record SavedStreams(Path source, String checksum, long seed, String id, long start, long timestamp,
      Map<String, SimulationRandomStream> streams) {
    Path slot() { return source.getParent(); }

    private static Path file(Path saves, Path selected) {
      var slot = selected.normalize();
      if (!slot.isAbsolute() || !saves.equals(slot.getParent()) || !Files.isDirectory(slot, LinkOption.NOFOLLOW_LINKS))
        throw new IllegalArgumentException("Expected one campaign slot");
      return slot.resolve("campaign.rng");
    }

    // The ordinary launcher rotates the sector without touching our files. Two saves on
    // pause can even have identical clocks. Match the bytes RC10 wrote, compressed or not.
    private static String checksum(Path payload) {
      try (var input = Files.newInputStream(payload, LinkOption.NOFOLLOW_LINKS)) {
        var hash = MessageDigest.getInstance("SHA-256");
        input.transferTo(new DigestOutputStream(OutputStream.nullOutputStream(), hash));
        return HexFormat.of().formatHex(hash.digest());
      } catch (IOException e) {
        throw new UncheckedIOException("Could not read " + payload, e);
      } catch (NoSuchAlgorithmException e) {
        throw new AssertionError(e);
      }
    }

    private static boolean keepBackup(Path payload, Path backup, boolean compressed) {
      var scope = owner();
      var primary = scope.primaryStreams;
      // The selected primary and the last successful save are already verified.
      if (primary != null && primary.getParent().equals(backup.getParent()) && scope.compressed == compressed)
        return backup.equals(primary);
      if (!NewCampaign.externalSaves()) return false;
      // A format switch can rotate a different file. Check its actual backup only on this
      // uncommon path or after an import, recovery or save to a different slot.
      var previous = payload.resolveSibling(payload.getFileName() + ".bak");
      if (!Files.isRegularFile(previous, LinkOption.NOFOLLOW_LINKS)) return backup.equals(primary);
      var saved = read(backup, false);
      return saved != null && saved.checksum.equals(checksum(previous));
    }

    static void save(Path saves, CampaignEngine sector, long start, boolean compressed) {
      var target = file(saves, saves.resolve(sector.getSaveDirName()));
      var payload = target.resolveSibling(compressed ? "campaign.zip" : "campaign.xml");
      try {
        var temp = Files.createTempFile(target.getParent(), "campaign.rng", ".tmp");
        try {
          try (var write = new ObjectOutputStream(Files.newOutputStream(temp))) {
            write.writeUTF(sector.getSaveDirName());
            write.writeUTF(checksum(payload));
            write.writeLong(owner().seed);
            write.writeUTF(sector.getSeedString());
            write.writeLong(start);
            write.writeLong(sector.getClock().getTimestamp());
            write.writeObject(owner().simulation);
          }
          var backup = target.resolveSibling("campaign.rng.bak");
          if (!keepBackup(payload, backup, compressed)) {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
              Files.move(target, backup, StandardCopyOption.REPLACE_EXISTING);
            else Files.deleteIfExists(backup);
          }
          Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
          owner().primaryStreams = target;
          owner().compressed = compressed;
        } finally {
          Files.deleteIfExists(temp);
        }
      } catch (IOException e) {
        throw new UncheckedIOException("Could not save simulation streams at " + target, e);
      }
    }

    static SavedStreams read(Path saves, Path selected) {
      try {
        var target = file(saves, selected);
        boolean external = NewCampaign.externalSaves();
        // Live private reloads require the current streams before RC10 can replace the sector.
        // On the title screen a fresh owner can start from the reserve and verify RC10's choice later.
        var saved = read(target, !external && active());
        if (saved == null) saved = read(target.resolveSibling("campaign.rng.bak"), !external);
        if (saved != null) return saved;
        long seed = derive(0, target.getParent().getFileName().toString());
        return new SavedStreams(target, null, seed, null, 0, 0, null);
      } catch (IllegalArgumentException | IllegalStateException failure) {
        throw new CampaignCheckpoint.LoadFailure("Could not read the campaign streams for "
            + selected.getFileName(), failure);
      }
    }

    @SuppressWarnings("unchecked")
    private static SavedStreams read(Path target, boolean required) {
      var slot = target.getParent();
      try (var read = new ObjectInputStream(Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS))) {
        read.setObjectInputFilter(ObjectInputFilter.Config.createFilter(TreeMap.class.getName() + ";"
            + SimulationRandomStream.class.getName() + ";" + Random.class.getName() + ";!*"));
        if (!read.readUTF().equals(slot.getFileName().toString()))
          throw new IOException("Simulation streams belong to a different slot");
        String checksum = read.readUTF();
        long seed = read.readLong();
        String id = read.readUTF();
        long start = read.readLong();
        long timestamp = read.readLong();
        if (!(read.readObject() instanceof Map<?, ?> streams) || checksum.length() != 64 || seed <= 0
            || streams.entrySet().stream().anyMatch(e ->
                !(e.getKey() instanceof String) || !(e.getValue() instanceof SimulationRandomStream)))
          throw new IOException("Incomplete campaign streams");
        return new SavedStreams(target, checksum, seed, id, start, timestamp,
            (Map<String, SimulationRandomStream>) streams);
      } catch (IOException | ClassNotFoundException | RuntimeException e) {
        // A previous client or a partial save can leave an unusable companion next to a valid RC10 slot.
        if (!required) return null;
        throw new IllegalStateException("Could not restore simulation streams at " + target, e);
      }
    }

    long restore(CampaignEngine sector) {
      var scope = owner();
      boolean external = NewCampaign.externalSaves();
      if (streams != null) {
        String payload = scope.compressed ? "campaign.zip" : "campaign.xml";
        var hash = checksum(slot().resolve(payload + scope.saveSuffix));
        boolean backup = ".bak".equals(scope.saveSuffix);
        var paired = slot().resolve(backup ? "campaign.rng.bak" : "campaign.rng");
        var other = slot().resolve(backup ? "campaign.rng" : "campaign.rng.bak");
        for (var candidate : external ? List.of(paired, other) : List.of(paired)) {
          var saved = source.equals(candidate) ? this : read(candidate, !external);
          if (saved == null || !hash.equals(saved.checksum) || !saved.id.equals(sector.getSeedString())
              || saved.timestamp != sector.getClock().getTimestamp()
              || !slot().getFileName().toString().equals(sector.getSaveDirName())) continue;
          if (!external && saved.seed != scope.seed) throw new IllegalStateException("Unexpected campaign seed");
          // A native import can start a different generation of streams in the same slot.
          if (scope.saveSuffix.isEmpty()) scope.primaryStreams = candidate;
          scope.seed = saved.seed;
          scope.simulation.putAll(saved.streams);
          return saved.start;
        }
      }
      if (!external) throw new IllegalStateException("No matching streams for private campaign");
      // An ordinary RC10 save starts new streams only after the loader has finished.
      long time = sector.getClock().getTimestamp();
      scope.seed = derive(time, sector.getSeedString());
      return time;
    }

    private static long derive(long time, String name) {
      return Math.max(1L, SimulationRandomStream.named(time, name).digest() & Long.MAX_VALUE);
    }
  }

  public static void enterSimulation() {
    var scope = owner();
    if (scope.active == scope.simulation) throw new IllegalStateException("Already simulating");
    scope.phaseSeed = SimulationRandomStream.mix(~scope.seed);
    scope.active = scope.simulation;
  }

  // The fleet in a synthetic encounter must not depend
  // on the number of unrelated officers generated in this sector before the test.
  public static <T> T contact(long seed, java.util.function.Supplier<T> factory) {
    var scope = owner();
    if (scope.active != scope.simulation || scope.inEncounter || scope.contact != null)
      throw new IllegalStateException("Expected a campaign tick before battle");
    scope.contact = "contact/" + seed + "/";
    try {
      return factory.get();
    } finally {
      scope.contact = null;
    }
  }

  // Keep the campaign suspended for the entire encounter, even during observer callbacks
  // that pause the battle's own streams. The same simulation streams resume on return.
  public static void enterEncounter() {
    var scope = owner();
    if (scope.active != scope.simulation || scope.inEncounter)
      throw new IllegalStateException("Expected a running campaign");
    scope.inEncounter = true;
  }

  public static void leaveEncounter() {
    var scope = owner();
    if (!scope.inEncounter) throw new IllegalStateException("No encounter");
    scope.inEncounter = false;
  }

  protected static CampaignRandom owner() {
    var scope = current;
    if (scope == null || scope.owner != Thread.currentThread()) throw new IllegalStateException("No campaign owner");
    return scope;
  }

  protected static SimulationRandomStream stream(String name) {
    var scope = owner();
    if (scope.inEncounter) throw new IllegalStateException("Campaign stream during encounter");
    if (scope.contact != null) name = scope.contact + name;
    var result = scope.active.get(name);
    if (result != null) return result;
    var created = SimulationRandomStream.named(scope.phaseSeed, name);
    scope.active.put(name, created);
    return created;
  }

  public static boolean active() {
    var scope = current;
    return scope != null && scope.owner == Thread.currentThread() && !scope.inEncounter;
  }

  public static boolean simulating() {
    var scope = current;
    return scope != null && scope.owner == Thread.currentThread() && !scope.inEncounter
        && scope.active == scope.simulation;
  }

  public static boolean generating() {
    var scope = current;
    return scope != null && scope.owner == Thread.currentThread() && !scope.inEncounter
        && scope.active == scope.generation;
  }

  public static long generatedIds() {
    if (!active()) return 0;
    var ids = owner().active.get("Misc.genUID");
    // entityId draws two longs, each consuming two next(32) calls.
    return ids == null ? 0 : ids.calls() / 4;
  }

  public static long draws(String site) {
    if (!active()) return 0;
    var source = owner().active.get(site);
    return source == null ? 0 : source.calls();
  }

  public static long draws() {
    if (!active()) return 0;
    long total = 0;
    for (SimulationRandomStream stream : owner().active.values()) total += stream.calls();
    return total;
  }

  public static String phase() {
    var scope = owner();
    return scope.active == scope.generation ? "generation" : scope.active == scope.reload ? "reload" : "simulation";
  }

  // One shared library call can serve hundreds of unrelated scripts. Locate its
  // external consumer without rewriting every caller or resolving descriptor types.
  protected static final StackWalker CALLERS = StackWalker.getInstance();

  protected boolean wrapper(String type) {
    // The JVM normally hides lambda adapters. Never put a hidden class address
    // or a generated forwarding class in a persistent stream key.
    if (type.indexOf('/') >= 0 || type.contains("$$Lambda$")) return true;
    if (type.equals(CampaignRandom.class.getName()) || type.equals(getClass().getName())) return true;
    return switch (type) {
      case "com.fs.starfarer.api.util.IntervalUtil", "com.fs.starfarer.api.util.WeightedRandomPicker",
          "com.fs.starfarer.api.util.Misc" ->
        true;
      default -> type.startsWith("com.fs.starfarer.api.util.WeightedRandomPicker$");
    };
  }

  protected static String consumer(String site) {
    var scope = owner();
    return CALLERS.walk(frames -> frames.dropWhile(frame -> scope.wrapper(frame.getClassName())).findFirst()
        .map(frame -> site + "@" + frame.getClassName() + "." + frame.getMethodName()).orElse(site));
  }

  public static double libraryDraw(String site) {
    if (!active()) return Math.random();
    Random special = current.tradePicker;
    if (special != null && site.equals("com/fs/starfarer/api/util/WeightedRandomPicker.pick()Ljava/lang/Object;/draw"))
      return special.nextDouble();
    return stream(consumer(site)).nextDouble();
  }

  public static double draw(String site) {
    return active() ? stream(site).nextDouble() : Math.random();
  }

  public static long nextSeed(String site) {
    return stream(site).nextLong();
  }

  // Misc still advances seedUniquifier before the call, including on the owner thread.
  public static long gameSeed(long original) {
    return active() ? nextSeed(consumer("Misc.genRandomSeed")) : original;
  }

  public static void shuffle(List<?> list, String site) {
    if (active()) Collections.shuffle(list, stream(site));
    else Collections.shuffle(list);
  }

  public static Random direct(Random source, String site) {
    return source != null && active() ? stream(site) : source;
  }


  public static UUID gameId() {
    if (!active()) return UUID.randomUUID();
    return stream("Misc.genUID").entityId();
  }
}
