package com.fs.starfarer.api;

import com.fs.starfarer.api.StarsectorPrepatcherTextureSources.Deferred;
import com.fs.starfarer.api.StarsectorPrepatcherTextureSources.Pixels;
import com.starsector.prepatcher.agent.PrepatcherLog;
import com.starsector.prepatcher.agent.Bc7Encoder;
import com.fs.util.C;
import com.fs.util.container.Pair;
import java.lang.ref.WeakReference;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.security.*;
import java.util.*;
import java.awt.image.*;
import java.nio.ByteOrder;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** GraphicsLib owns both images. The startup PNG stream supplies its own digest. */
public final class StarsectorPrepatcherNormalCache {
  private static final String INDEX = "prepatcher-normal-content.bin";
  private static final int RECORD = 64; // A pair of SHA-256 digests, for an output or a deferred DDS decode
  private static Map<String, byte[]> entries;
  private static Set<String> shadows;
  private static final byte[] scratch = new byte[32768];
  // All invocation state travels on the generating stack, including during mod callbacks.
  private static final class Pending {
    final boolean mapping;
    final WeakReference<Issued> catalog = current;
    final Issued issued = catalog != null ? catalog.get() : batchThread == 0 ? lateCatalog() : null;
    String key;
    Path file;
    byte[] recipe, receipt, encoded, pngHash;
    ByteBuffer emitted;
    BasicFileAttributes stamp;
    Object mipmaps;
    Pixels input;
    Deferred dds;
    String source;
    int deferred, position = -1;
    double[] kernel;
    StarsectorPrepatcherLookahead.Result prepared;
    Pending(boolean mapping) {
      this.mapping = mapping;
    }
  }

  public static synchronized Object ticket(boolean mapping) {
    return new Pending(mapping);
  }
  public static int size(Object call) {
    return ((Pending) call).deferred;
  }

  // The digest object, by identity, owns the single comparison buffer. A nested
  // request can reuse the storage but cannot certify its caller's file.
  private static ByteBuffer buffer;
  private static byte[] bufferHash;
  private static java.lang.reflect.Field mipmapField;
  private static Path cache;
  private static String version;
  private static byte[] decoder;
  private static boolean checkedDecoder;
  private static long batchThread;
  private static boolean dirty, warned;

  private StarsectorPrepatcherNormalCache() {}

  // FR builds its catalog before begin(). Only the catalog owns the published names after release().
  private static WeakReference<Issued> current;
  private static boolean traversalStarted, replaced;
  public static final class Issued {
    private List<C.Oo> roots;
    private final Object loader;
    private C.Oo location;
    private final Set<String> names = new HashSet<>();

    private Issued(List<C.Oo> roots, Object loader) {
      this.roots = roots;
      this.loader = loader;
    }

    // Ask this loader after its normal lookup, classpath fallback and issued PNG selection.
    @SuppressWarnings("unchecked")
    private Path path(String name, boolean unique) throws Exception {
      var read = loader.getClass().getMethod("loadInputStreams", String.class);
      var found = (List<Pair<C.Oo, InputStream>>) read.invoke(loader, name);
      if (found.isEmpty() || unique && found.size() != 1) return null;
      var provider = found.get(0);
      // Closing an untouched FR adapter opens the file. Only a classpath result owns a stream.
      if (provider.one == null || "CLASSPATH".equals(provider.one.o00000.toString())) {
        provider.two.close();
        return null;
      }
      return (Path) provider.two.getClass().getMethod("getFilePath").invoke(provider.two);
    }

    private boolean owns(Path file) throws Exception {
      Path actual = path("cache/" + file.getFileName(), true);
      return actual != null && file.equals(actual.toAbsolutePath().normalize());
    }

    private synchronized void revoke(Path file) {
      names.remove(file.getFileName().toString());
    }
    private synchronized C.Oo find(String name) {
      return names.contains(name) ? location : null;
    }

    private synchronized void written(Path file) {
      if (location == null) {
        Path dir = file.getParent().getParent();
        for (var entry : roots) {
          if (entry.Ô00000 && "DIRECTORY".equals(entry.o00000.toString())
              && dir.equals(Path.of(entry.Object).toAbsolutePath().normalize())) {
            location = entry;
            roots = null;
            break;
          }
        }
      }
      if (location != null) names.add(file.getFileName().toString());
    }
  }

  static synchronized Path previewPath(String source) throws Exception {
    var issued = current == null || replaced ? null : current.get();
    return issued == null ? null : issued.path(source, false);
  }

  public static synchronized Issued attach(List<C.Oo> roots, Object loader) {
    var issued = new Issued(roots, loader);
    current = new WeakReference<>(issued);
    replaced = traversalStarted;
    return issued;
  }

  // The original catalog, classpath and subsequent root filters all retain precedence.
  public static void offer(List<Pair<C.Oo, InputStream>> result, Issued issued, String path, MethodHandle create,
      MethodHandle wrap) throws Throwable {
    if (!result.isEmpty() || issued == null || path == null || !path.startsWith("cache/")
        || !path.endsWith("_normal.png") || path.indexOf('/', 6) >= 0 || path.indexOf('\\') >= 0
        || path.indexOf(':') >= 0)
      return;
    var location = issued.find(path.substring(6));
    if (location == null) return;
    try {
      Path file = Path.of(location.Object, path);
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return;
      Object handle = create.invoke(file.toFile(), location, "png");
      result.add(new Pair<>(location, (InputStream) wrap.invoke(handle)));
    } catch (Exception | LinkageError failure) {
      warn(failure);
    }
  }

  // FR keeps its fast loader until the title screen, after the startup scope releases current.
  private static Issued lateCatalog() {
    try {
      var getter = C.class.getMethod("getFastLoader");
      var factories = Arrays.stream(C.class.getMethods()).filter(m -> m.getReturnType() == C.class
          && m.getParameterCount() == 0 && java.lang.reflect.Modifier.isStatic(m.getModifiers())).toList();
      if (factories.size() != 1) return null;
      var loader = getter.invoke(factories.get(0).invoke(null));
      if (loader == null || !loader.getClass().getName().equals("com.genir.renderer.overrides.loading.FileLoaderFast"))
        return null;
      var field = loader.getClass().getDeclaredField("spp$issuedNormals");
      if (!field.isSynthetic() || field.getType() != Issued.class || !field.trySetAccessible()) return null;
      var issued = (Issued) field.get(loader);
      return issued != null && issued.loader == loader ? issued : null;
    } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
      return null;
    }
  }

  private static synchronized void revoke(Pending item) {
    if (item != null && item.issued != null && item.file != null) item.issued.revoke(item.file);
  }

  private static StarsectorPrepatcherLookahead ahead;
  private static Bc7Encoder.Batch compression;

  public static synchronized void scan() {
    stopWorkers();
    if (StarsectorPrepatcherDocuments.sources() == null || current == null || current.get() == null) return;
    try {
      var mod = Global.getSettings().getModManager().getModSpec("shaderLib");
      var index = Path.of(mod.getPath(), "cache", INDEX);
      if (Files.notExists(index)) ahead = new StarsectorPrepatcherLookahead();
    } catch (RuntimeException | LinkageError unavailable) {
      // Only a known cold pass can start workers.
    }
  }

  public static void hint(String path) {
    var pass = ahead;
    if (pass != null) pass.hint(path);
  }

  private static void stopWorkers() {
    var pass = ahead;
    ahead = null;
    if (pass != null) pass.close();
  }

  static synchronized void release() {
    stopWorkers();
    // A replacement catalog can arrive before the previous traversal releases its state.
    if (!replaced) current = null;
    traversalStarted = replaced = false;
    resetCache();
  }

  private static void resetCache() {
    if (compression != null) compression.close();
    compression = null;
    cache = null;
    version = null;
    decoder = null;
    checkedDecoder = false;
    entries = null;
    shadows = null;
    clearComparison();
    batchThread = 0;
    dirty = false;
  }

  public static synchronized void begin() {
    traversalStarted = true;
    if (ahead != null) ahead.seal();
    replaced = false;
    resetCache();
    var session = StarsectorPrepatcherDocuments.sources();
    if (session != null) session.seal();
    batchThread = Thread.currentThread().getId();
    if (session != null) mipmapField = mipmapField();
    var issued = current == null ? null : current.get();
    if (session != null && issued != null && Bc7Encoder.enabled())
      compression = prepareBc7(issued.loader.getClass());
  }

  private static Bc7Encoder.Batch prepareBc7(Class<?> renderer) {
    try {
      var lib = Global.getSettings().getModManager().getModSpec("shaderLib");
      if (lib != null) return Bc7Encoder.begin(renderer, Path.of(lib.getPath(), "cache").toAbsolutePath().normalize());
    } catch (RuntimeException | LinkageError unavailable) {
      warn(unavailable);
    }
    return null;
  }

  // A restored startup bypasses the traversal. Only jobs left from a previous run can be pending.
  public static synchronized void resumeBc7(Class<?> renderer) {
    if (!Bc7Encoder.enabled() || StarsectorPrepatcherDocuments.sources() != null
        || renderer.getClassLoader() != Global.class.getClassLoader()) return;
    var batch = prepareBc7(renderer);
    if (batch != null) batch.finish();
  }

  private static void confirmed(Pending item) {
    if (item.pngHash == null) return;
    if (compression != null && batchThread == Thread.currentThread().getId()) {
      // The encoder can block here while waiting for queue space.
      if (!compression.offer(item.file, item.pngHash, item.input.width(), item.input.height(), reference(item)))
        item.stamp = null;
    } else if (batchThread == 0) Bc7Encoder.late(item.file, item.pngHash);
  }

  private static void open(SettingsAPI settings) throws IOException {
    ModManagerAPI manager = settings.getModManager();
    ModSpecAPI lib = manager.getModSpec("shaderLib");
    version = settings.getGameVersion() + "\0" + lib.getVersion();
    Path directory = Path.of(lib.getPath(), "cache").toAbsolutePath().normalize();
    shadows = new HashSet<>();
    if (current == null || current.get() == null) {
      current = null;
      shadows(directory, Path.of("cache").toAbsolutePath().normalize());
      for (ModSpecAPI mod : manager.getEnabledModsCopy())
        shadows(directory, Path.of(mod.getPath(), "cache").toAbsolutePath().normalize());
    }
    cache = directory;
  }

  private static void loadIndex() throws IOException {
    entries = new HashMap<>();
    Path file = cache.resolve(INDEX);
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return;
    long size = Files.size(file);
    if (size % RECORD != 0 || size > 64L * 1024 * 1024) return;
    try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
      byte[] key = new byte[32];
      for (long offset = 0; offset < size; offset += RECORD) {
        in.readFully(key);
        byte[] value = new byte[32];
        in.readFully(value);
        entries.put(HexFormat.of().formatHex(key), value);
      }
    }
  }

  // Other providers of the generated PNG path disqualify a cache hit.
  private static void shadows(Path cache, Path dir) throws IOException {
    if (cache.equals(dir) || !Files.isDirectory(dir)) return;
    try (var stream = Files.newDirectoryStream(dir)) {
      for (var file : stream) shadows.add(file.getFileName().toString().toLowerCase(Locale.ROOT));
    }
  }

  private static boolean request(Pending item, String output, Enum<?> type, int frame, Class<?> options,
      double[] kernel) throws Exception {
    if (cache == null) open(Global.getSettings());
    Path file = cache.getParent().resolve(output).normalize();
    if (!cache.equals(file.getParent()) || !output.endsWith("_normal.png")
        || !output.equals("cache/" + file.getFileName())
        || shadows.contains(file.getFileName().toString().toLowerCase(Locale.ROOT)))
      return false;
    // A null kernel denotes unrecognized arithmetic. Only expose this write to FR.
    if (kernel == null) {
      item.file = file;
      return false;
    }
    if (entries == null) loadIndex();
    var sha = MessageDigest.getInstance("SHA-256");
    String key = HexFormat.of().formatHex(sha.digest(output.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), sha))) {
      out.writeByte(2); // Entries from unverified algorithms used the old recipe.
      out.writeUTF(version);
      out.writeUTF(type.name());
      out.writeInt(frame);
      out.writeFloat((Float) options.getMethod("normalFlatness").invoke(null));
      out.writeBoolean((Boolean) options.getMethod("optimizeNormals").invoke(null));
      for (double coefficient : kernel) out.writeDouble(coefficient);
    }
    item.recipe = sha.digest();
    item.key = key;
    item.file = file;
    return true;
  }

  private static void clearComparison() {
    buffer = null;
    bufferHash = null;
    mipmapField = null;
  }

  private static ByteBuffer reference(Pending item) {
    if (item.emitted != null) return item.emitted;
    return item.pngHash != null && item.pngHash == bufferHash ? buffer : null;
  }

  private static boolean header(ByteBuffer png, Pixels input) {
    return png.limit() >= 26 && png.getLong(0) == 0x89504e470d0a1a0aL && png.getInt(8) == 13
        && png.getInt(12) == 0x49484452 && png.getInt(16) == input.width() && png.getInt(20) == input.height()
        && png.getShort(24) == 0x0806;
  }

  private static byte[] readHash(Pending item, MessageDigest sha) throws IOException {
    boolean keep = item.mapping && item.receipt == null && batchThread == Thread.currentThread().getId();
    if (keep) {
      bufferHash = null;
      if (buffer == null) buffer = ByteBuffer.allocate(4 * 1024 * 1024);
      buffer.clear();
    }
    try (var file = Files.newInputStream(item.file, LinkOption.NOFOLLOW_LINKS)) {
      int n = file.read(scratch);
      if (n < 0) return null;
      if (n < 26) n += file.readNBytes(scratch, n, 26 - n);
      if (!header(ByteBuffer.wrap(scratch, 0, n), item.input)) return null;
      do {
        sha.update(scratch, 0, n);
        if (keep && buffer.remaining() < n) keep = false;
        if (keep) buffer.put(scratch, 0, n);
      } while ((n = file.read(scratch)) > 0);
    }
    var digest = sha.digest();
    if (keep) {
      buffer.flip();
      bufferHash = digest;
    }
    return digest;
  }

  private static byte[] fingerprint(Pending item, byte[] expected) throws Exception {
    var sha = MessageDigest.getInstance("SHA-256");
    var original = item.receipt == null ? item.emitted : reference(item);
    if (original != null) {
      if (!header(original, item.input) || !Bc7Encoder.matches(item.file, original, scratch)) return null;
      if (expected != null) item.pngHash = expected;
    } else {
      byte[] digest = readHash(item, sha);
      if (digest == null || expected != null && !Arrays.equals(expected, digest)) return null;
      item.pngHash = digest;
    }
    if (item.recipe == null) return item.pngHash;
    sha.update(item.recipe);
    sha.update(item.input.hash());
    return sha.digest(item.pngHash);
  }

  // This optimization assumes no same-stamp, in-place edit between the
  // two checks around the stock mipmap request. No stamp survives the call.
  private static java.lang.reflect.Field mipmapField() {
    java.lang.reflect.Field field = null;
    try {
      for (var candidate : com.fs.graphics.TextureLoader.class.getFields()) {
        if (candidate.getType() != Set.class || !java.lang.reflect.Modifier.isStatic(candidate.getModifiers())) continue;
        if (field != null) return null;
        field = candidate;
      }
    } catch (LinkageError | RuntimeException unavailable) {
      return null;
    }
    return field;
  }

  private static Object standardMipmaps() {
    try {
      if (mipmapField == null) return null;
      var settings = Global.getSettings().getClass();
      if (settings.getClassLoader() != Global.class.getClassLoader()
          || !settings.getName().equals("com.fs.starfarer.settings.StarfarerSettings$1")) return null;
      Object value = mipmapField.get(null);
      if (value != null && value.getClass() == LinkedHashSet.class) return value;
    } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
      // An unknown mipmap handler requires a full content check.
    }
    return null;
  }

  private static boolean hit(Pending item) throws Exception {
    byte[] stored = entries.get(item.key);
    var issued = item.issued;
    if (item.catalog != current || stored == null || item.input == null) return false;
    if (issued == null ? current != null : !issued.owns(item.file)) return false;
    if (item.catalog != current) return false;
    if (item.receipt != null && stored != item.receipt) return false;
    BasicFileAttributes now;
    try {
      now = Files.readAttributes(item.file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    } catch (IOException unavailable) {
      return false;
    }
    if (!now.isRegularFile()) return false;
    if (item.mapping && batchThread == Thread.currentThread().getId()) {
      if (item.receipt == null) {
        item.mipmaps = standardMipmaps();
        item.stamp = item.mipmaps == null ? null : now;
      } else {
        var old = item.stamp;
        if (old != null && item.mipmaps == standardMipmaps() && now.size() == old.size()
            && now.lastModifiedTime().equals(old.lastModifiedTime()) && now.creationTime().equals(old.creationTime())
            && Objects.equals(old.fileKey(), now.fileKey())) return true;
      }
    }
    return Arrays.equals(stored, fingerprint(item, null));
  }

  private static boolean identifyDecoder(Deferred source) throws Exception {
    if (!checkedDecoder) {
      checkedDecoder = true;
      String driver = source.decoder();
      var mod = Global.getSettings().getModManager().getModSpec("VramOptimizer");
      if (driver != null && !driver.isBlank() && mod != null && mod.getVersion() != null) decoder =
          ("DDS2\0" + driver + "\0" + mod.getVersion() + "\0").getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
    return decoder != null;
  }

  // This relation records what GraphicsLib actually read for this DDS and decoder.
  // Its value alone never authorizes reuse of an output.
  private static String ddsKey(byte[] digest) throws Exception {
    var sha = MessageDigest.getInstance("SHA-256");
    sha.update(decoder);
    return HexFormat.of().formatHex(sha.digest(digest));
  }

  public static synchronized boolean invalidate(String source, String output, Enum<?> type, int frame, Class<?> options,
      double[] kernel, Object call) {
    var item = (Pending) call;
    try {
      if (!request(item, output, type, frame, options, kernel)) return true;
      var session = StarsectorPrepatcherDocuments.sources();
      if (item.mapping && ahead != null) item.position = ahead.position(source);
      // A caller can modify pixels in place while the same Texture remains registered.
      if (!item.mapping || batchThread != Thread.currentThread().getId() || session == null) return true;
      var texture = session.find(source);
      item.input = session.snapshot(texture);
      if (item.input == null) {
        var dds = session.deferred(texture);
        if (dds == null || !dds.pending() || !identifyDecoder(dds)) return true;
        item.dds = dds;
        item.source = source;
        if (entries.containsKey(item.key)) {
          var digest = dds.content(scratch);
          var rgba = digest == null ? null : entries.get(ddsKey(digest));
          if (rgba != null) item.input = new Pixels(texture.getImageWidth(), texture.getImageHeight(), rgba);
        }
        if (item.input == null || !hit(item) || session.deferred(session.find(source)) != dds || !dds.pending()) {
          item.input = null;
          dds.observe();
          return true;
        }
      } else if (!hit(item)) return true;
      item.receipt = entries.get(item.key);
      confirmed(item);
      return false;
    } catch (Exception | LinkageError failure) {
      if (item.dds != null) {
        item.dds = null;
        item.input = null;
      }
      warn(failure);
      return true;
    }
  }

  // The actual graphics context and restored binding belong to GraphicsLib. No extra GL commands here.
  public static synchronized boolean readback(ByteBuffer bytes, int w, int h, int tw, int th, Object call) {
    var item = (Pending) call;
    if (item.file == null) return false;
    item.receipt = null;
    item.emitted = null;
    item.stamp = null;
    boolean late = item.input == null;
    item.input = null;
    try {
      var pixels = StarsectorPrepatcherTextureSources.pixels(bytes, w, h, tw, th, 4);
      if (pixels == null) return false;
      item.input = pixels;
      if (item.dds != null) {
        var session = StarsectorPrepatcherDocuments.sources();
        var digest = item.dds.uploaded();
        var texture = item.dds.texture();
        if (digest == null || session == null || session.deferred(session.find(item.source)) != item.dds
            || texture.getImageWidth() != w || texture.getImageHeight() != h || tw != Math.round(w / texture.getWidth())
            || th != Math.round(h / texture.getHeight())) {
          item.dds = null;
        } else {
          var key = ddsKey(digest);
          if (!Arrays.equals(entries.put(key, pixels.hash()), pixels.hash())) dirty = true;
        }
      }
      // A load failure returns here with a non-null input. Never retry a failed load.
      if (!late || item.key == null || !hit(item)) return false;
      if (item.dds != null) item.receipt = entries.get(item.key);
      confirmed(item);
      return true;
    } catch (Exception | LinkageError failure) {
      warn(failure);
      return false;
    }
  }

  private static int geometry(com.fs.graphics.Texture t, Pixels input) {
    int w = input.width(), h = input.height();
    float x = t.getWidth(), y = t.getHeight();
    if (!(x == 1 && y == 1 || x == w / padded(w) && y == h / padded(h))) return 0;
    return (int) Math.round((double) (16 * (Math.round(w / x) * Math.round(h / y))) / 3.0);
  }

  private static float padded(int size) {
    return 2f * Integer.highestOneBit(Math.max(1, size - 1));
  }

  // Hash direct writes as well. A valid PNG at the destination need not be the PNG just emitted.
  public static boolean save(MethodHandle original, RenderedImage image, String format, Object destination, Object call)
      throws Throwable {
    var item = (Pending) call;
    revoke(item);
    if (item.input == null || !(destination instanceof File file) || file.getClass() != File.class
        || !item.file.equals(file.toPath().toAbsolutePath().normalize()) || !pngWriter(original))
      return (boolean) original.invoke(image, format, destination);
    var writers = ImageIO.getImageWriters(ImageTypeSpecifier.createFromRenderedImage(image), format);
    if (!writers.hasNext()) return false;
    var writer = writers.next();
    if (writer == null) return false;
    if (writer.getClass().getModule() != ImageIO.class.getModule()) {
      writer.dispose();
      return (boolean) original.invoke(image, format, destination);
    }
    var digest = MessageDigest.getInstance("SHA-256");
    try {
      file.delete();
      // Like FileImageOutputStream, open in rw mode even if File.delete() failed.
      try (var sink = new RandomAccessFile(file, "rw")) {
        var bytes = new DigestOutputStream(Channels.newOutputStream(sink.getChannel()), digest);
        var pass = ahead;
        if (pass != null && item.prepared != null && item.prepared.image() == image
            && pass.sameWriter(writer, format)) {
          item.prepared.png().publish(bytes);
          item.emitted = item.prepared.png().view();
        } else try (var stream = new MemoryCacheImageOutputStream(bytes)) {
          writer.setOutput(stream);
          writer.write(image);
          if (pass != null && item.kernel != null && "png".equals(format))
            pass.open(writer, item.kernel, item.position);
        }
      }
    } finally {
      writer.dispose();
    }
    item.encoded = digest.digest();
    return true;
  }

  private static boolean pngWriter(MethodHandle writer) {
    try {
      var method = MethodHandles.lookup().revealDirect(writer);
      return method.getDeclaringClass() == ImageIO.class && method.getName().equals("write")
          && method.getMethodType().parameterType(2) == File.class;
    } catch (IllegalArgumentException unavailable) {
      return false;
    }
  }

  /** Accept only complete bytes at the intended path, before GraphicsLib reloads the PNG. */
  public static synchronized void written(boolean success, Object destination, Object call) {
    var item = (Pending) call;
    revoke(item);
    if (item != null) item.stamp = null;
    if (!success || item == null || item.catalog != current || item.input == null || item.encoded == null
        || !(destination instanceof File file))
      return;
    try {
      if (cache == null || !item.file.getParent().equals(cache)
          || !item.file.equals(file.toPath().toAbsolutePath().normalize())
          || !Files.isRegularFile(item.file, LinkOption.NOFOLLOW_LINKS))
        return;
      byte[] value = fingerprint(item, item.encoded);
      if (value == null) return;
      if (item.key != null) {
        entries.put(item.key, value);
        dirty = true;
        confirmed(item);
      }
      if (item.mapping && batchThread == Thread.currentThread().getId() && item.key != null) item.receipt = value;
      if (item.issued != null && (item.catalog != null || lateCatalog() == item.issued)) item.issued.written(item.file);
      if (item.key != null && batchThread == 0) {
        // Direct autoGenNormalMap calls outside the startup traversal have no completion callback.
        try (var out = Files.newOutputStream(cache.resolve(INDEX), StandardOpenOption.CREATE, StandardOpenOption.APPEND,
            LinkOption.NOFOLLOW_LINKS)) {
          write(out, item.key, value);
        }
      }
    } catch (Exception | LinkageError failure) {
      warn(failure);
    }
  }

  // Recheck after the last callback before the stock loadTexture, including the mipmap flag.
  public static synchronized boolean defer(Object call, Object resident, String source, String output,
      Class<?> options) {
    var item = (Pending) call;
    if (!item.mapping || item.receipt == null || resident != null || batchThread != Thread.currentThread().getId()
        || entries == null || entries.get(item.key) != item.receipt)
      return false;
    try {
      var session = StarsectorPrepatcherDocuments.sources();
      if (session == null || (Boolean) options.getMethod("preloadAllMaps").invoke(null) || session.find(output) != null)
        return false;
      var texture = session.find(source);
      var input = item.input;
      if (item.dds != null) {
        if (session.deferred(texture) != item.dds || (!item.dds.pending() && item.dds.uploaded() == null)) return false;
      } else {
        var original = session.snapshot(texture);
        if (original == null || !Arrays.equals(original.hash(), input.hash())) return false;
      }
      int size = geometry(texture, input);
      if (size <= 0 || !hit(item)) return false;
      item.deferred = size;
      return true;
    } catch (Exception | LinkageError failure) {
      warn(failure);
      return false;
    }
  }

  private static void write(OutputStream out, String key, byte[] value) throws IOException {
    out.write(HexFormat.of().parseHex(key));
    out.write(value);
  }

  public static synchronized void finish() {
    stopWorkers();
    if (compression != null) compression.finish();
    compression = null;
    clearComparison();
    batchThread = 0;
    if (!dirty) return;
    try {
      Path temp = Files.createTempFile(cache, INDEX, ".tmp");
      try {
        try (var out = new BufferedOutputStream(Files.newOutputStream(temp))) {
          for (var entry : entries.entrySet()) write(out, entry.getKey(), entry.getValue());
        }
        Files.move(temp, cache.resolve(INDEX), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        dirty = false;
      } finally {
        Files.deleteIfExists(temp);
      }
    } catch (IOException | RuntimeException failure) {
      warn(failure);
    }
  }

  static synchronized void warn(Throwable failure) {
    if (warned) return;
    warned = true;
    PrepatcherLog.warn("graphicsLibPerSpriteNormalCache: cannot validate or record a normal map: " + failure);
  }


  private static final double[] UNIT = new double[256];
  static {
    for (int i = 0; i < UNIT.length; i++) UNIT[i] = i / 255.0;
  }
  private static double cross(int x, int w) {
    return Math.sqrt(1 - 1.75 * Math.abs((double) (w - 1 - x) / (w - 1) - 0.5));
  }
  public static BufferedImage image(int pitch, int rows, int width, int height, ByteBuffer gl, double[] weights,
      Class<?> vector, Object call) {
    var item = (Pending) call;
    var pass = ahead;
    if (pass != null && item.position >= 0 && item.input != null && vector == org.lwjgl.util.vector.Vector3f.class
        && weights != null && weights.length != 0) {
      item.prepared = pass.take(item.position, gl, pitch, rows, width, height, weights);
      if (item.prepared != null) {
        gl.position(gl.position() + pitch * rows * 4);
        return item.prepared.image();
      }
      if (pass.needsWriter()) item.kernel = weights.clone();
    }
    return image(pitch, rows, width, height, gl, weights, vector);
  }

  public static BufferedImage image(int pitch, int rows, int width, int height, ByteBuffer src, double[] weights,
      Class<?> vector) {
    if (width < 1 || height < 1 || width > pitch || height > rows || (long) pitch * rows > src.remaining() / 4)
      return null;
    if (vector != org.lwjgl.util.vector.Vector3f.class || weights == null || weights.length == 0) return null;
    final double[][] data = new double[height][width];
    var image = new BufferedImage(width, height, BufferedImage.TYPE_4BYTE_ABGR);
    byte[] out = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
    var bytes = src.duplicate().order(ByteOrder.BIG_ENDIAN);
    int offset = src.position();
    double sum = 0, weight = 0;
    for (int y = height - 1; y >= 0; y--, offset += pitch * 4) {
      double[] row = data[y];
      for (int x = 0, i = y * width * 4; x < width; x++, i += 4) {
        int pixel = bytes.getInt(offset + 4 * x);
        int opacity = pixel & 255;
        if (opacity == 0) continue;
        out[i] = (byte) opacity;
        double alpha = UNIT[opacity], r = UNIT[pixel >>> 24] * alpha, g = UNIT[(pixel >>> 16) & 255] * alpha,
            b = UNIT[(pixel >>> 8) & 255] * alpha;
        double lum = Math.max(0, Math.min(1, Math.sqrt(0.299 * r * r + 0.587 * g * g + 0.114 * b * b)));
        row[x] = lum;
        sum += lum;
        weight += alpha;
      }
    }
    src.position(src.position() + pitch * rows * 4);
    if (weight > 1e-6) sum /= weight;
    double exponent = sum > 1e-6 ? Math.log(0.5) / Math.log(sum) : 1;
    double avg = 0, previous = -1, result = 0;
    for (int y = height - 1; y >= 0; y--) {
      double[] row = data[y];
      for (int x = 0; x < width; x++) {
        if (row[x] == 0 && exponent > 0) continue;
        if (previous != row[x]) {
          previous = row[x];
          result = Math.pow(previous, exponent);
        }
        double v = result;
        row[x] = v;
        avg += v;
      }
    }
    if (weight > 1e-6) avg /= weight;
    double contrast = 0;
    for (int y = height - 1; y >= 0; y--) {
      double[] row = data[y];
      for (int x = 0, i = y * width * 4; x < width; x++, i += 4) {
        double delta = row[x] - avg;
        contrast += delta * delta * UNIT[out[i] & 255];
      }
    }
    double mult = weight > 1e-6 ? (Math.sqrt(3) / 6) / Math.sqrt(contrast / weight) : 1, bias = 0.5 - avg * mult;
    double[] fade = new double[width];
    for (int x = 0; x < width; x++) fade[x] = cross(x, width);
    horizontal(data, weights, fade, mult, bias);
    vertical(data, weights, out);
    return image;
  }
  private static void horizontal(double[][] data, double[] k, double[] fade, double mult, double bias) {
    int w = fade.length, r = k.length - 1;
    double[] pad = new double[w + 2 * r];
    for (int y = 0; y < data.length; y++) {
      var row = data[y];
      double sy = Math.sqrt(1 - Math.abs((double) (data.length - 1 - y) / (data.length - 1) - 0.5));
      for (int x = 0; x < w; x++) {
        double factor = fade[x] * sy;
        pad[r + x] = ((row[x] * mult + bias) * factor + (factor - 0.25)) / 1.75;
      }
      convolve(row, pad, k);
    }
  }

  private static void convolve(double[] row, double[] pad, double[] k) {
    int w = row.length, r = k.length - 1;
    Arrays.fill(pad, 0, r, pad[r]);
    Arrays.fill(pad, r + w, pad.length, pad[r + w - 1]);
    for (int x = 0; x < w; x++) row[x] = pad[r + x] * k[0];
    for (int d = 1; d <= r; d++) {
      double scale = k[d];
      int l = r - d, h = r + d;
      for (int x = 0; x < w; x++) row[x] = row[x] + pad[l + x] * scale + pad[h + x] * scale;
    }
  }
  private static void row(double[][] data, double[] k, int y, double[] out) {
    var mid = data[y];
    int w = mid.length;
    for (int x = 0; x < w; x++) out[x + 1] = mid[x] * k[0];
    for (int d = 1; d < k.length; d++) {
      double[] low = data[Math.max(0, y - d)], high = data[Math.min(data.length - 1, y + d)];
      double scale = k[d];
      for (int x = 0; x < w; x++) out[x + 1] = out[x + 1] + low[x] * scale + high[x] * scale;
    }
    out[0] = out[1];
    out[w + 1] = out[w];
  }
  private static void vertical(double[][] data, double[] k, byte[] out) {
    int w = data[0].length;
    double[] top = new double[w + 2], mid = new double[w + 2], bot = new double[w + 2];
    row(data, k, data.length - 1, bot);
    row(data, k, data.length - 1, mid);
    var normal = new org.lwjgl.util.vector.Vector3f();
    for (int y = data.length - 1; y >= 0; y--) {
      row(data, k, Math.max(0, y - 1), top);
      for (int x = 1, i = y * w * 4; x <= w; x++, i += 4) {
        float dx = (float) (top[x - 1] + mid[x - 1] * 2 + bot[x - 1] - top[x + 1] - mid[x + 1] * 2 - bot[x + 1]);
        float dy = (float) (top[x - 1] + top[x] * 2 + top[x + 1] - bot[x - 1] - bot[x] * 2 - bot[x + 1]);
        normal.set(dx, dy, 0.133333f);
        normal.normalise();
        out[i + 3] = channel(normal.x);
        out[i + 2] = channel(normal.y);
        out[i + 1] = channel(normal.z);
      }
      double[] tmp = bot;
      bot = mid;
      mid = top;
      top = tmp;
    }
  }
  private static byte channel(float a) {
    return (byte) Math.max(0, Math.min(255, (int) ((0.5f + 0.5f * a) * 255f + 0.5d)));
  }
}
