package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Texture;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

/** Bounded TXR1 export for explicit post-filter captures or images supplied by the view reader. */
public final class TextureCapture {
  private static final int LIMIT = 256;
  private static final long BYTES = 64L << 20;
  private static final Map<Integer, Snapshot> images = new LinkedHashMap<>();
  private static Set<String> requested;
  private static Runnable release;
  private static Path published;
  private static volatile int ready;
  private static int startupCount, written;
  private static long decodedBytes, encodedBytes;
  private static Exception failure;

  private static Transfer transfer;

  private TextureCapture() {}

  /** One live sampler. Source dimensions describe the tight RGBA8 rows, pitch and rows are CPU metadata. */
  @FunctionalInterface
  public interface Transfer {
    void send(int id, int width, int height, int pitch, int rows, java.nio.ByteBuffer rgba) throws IOException;
  }

  public static synchronized void stream(Transfer target) throws IOException {
    if (published != null || transfer != null || !images.isEmpty() || release == null)
      throw new IllegalStateException("Select on-demand materials before streaming");
    transfer = Objects.requireNonNull(target);
    write(null, true);
  }

  // The result was displayed, so every material from this mission has passed the sampler.
  static synchronized void nextMission() throws IOException {
    if (transfer == null) throw new IllegalStateException("Mission requires live materials");
    write(null, false);
    images.clear();
    requested.clear();
    ready = written = 0;
    decodedBytes = encodedBytes = 0;
  }

  public static synchronized void finishStream() throws IOException {
    if (transfer == null) throw new IllegalStateException("Not streaming");
    try {
      export(null);
    } finally {
      transfer = null;
    }
  }

  private static final class Snapshot {
    final String resource;
    final BufferedImage pixels;
    CpuTextureStore.Image storage;
    boolean pending;
    boolean written;

    Snapshot(String name, BufferedImage source) {
      resource = name;
      // Streamed PNGs usually arrive as straight ABGR. Keep a tight, independent copy.
      if (transfer != null && source.getType() == BufferedImage.TYPE_4BYTE_ABGR
          && RasterStatistics.packed(source) != null && source.getColorModel().getColorSpace().isCS_sRGB()) {
        pixels = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_4BYTE_ABGR);
        pixels.getRaster().setDataElements(0, 0, source.getRaster());
      } else {
        pixels = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        copyOrCompare(source, true);
      }
    }

    // Copy straight ARGB now. The loader's filter can return a mutable subimage.
    void copyOrCompare(BufferedImage source, boolean copy) {
      int w = pixels.getWidth(), h = pixels.getHeight();
      if (source.getWidth() != w || source.getHeight() != h)
        throw new IllegalStateException("Changed dimensions for " + resource);
      int[] row = new int[w];
      for (int y = 0; y < h; y++) {
        source.getRGB(0, y, w, 1, row, 0, w);
        if (copy) pixels.setRGB(0, y, w, 1, row, 0, w);
        else for (int x = 0; x < w; x++)
          if (row[x] != pixels.getRGB(x, y)) throw new IllegalStateException("Changed pixels for " + resource);
      }
    }
  }

  private static void validateName(String name) {
    if (name.isEmpty() || name.indexOf('\t') >= 0 || name.indexOf('\r') >= 0 || name.indexOf('\n') >= 0
        || name.indexOf(0) >= 0) throw new IllegalArgumentException("Expected one resource name per line");
  }

  /** Configure one process-wide set before loading game resources. Names are exact VFS keys. */
  public static synchronized void select(List<String> resources) {
    var names = new LinkedHashSet<String>();
    int bytes = 0;
    for (var name : resources) {
      validateName(name);
      if (names.add(name)) bytes += name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 1;
      if (names.size() > LIMIT || bytes > 256 * 1024) throw new IllegalArgumentException("Too many texture requests");
    }
    if (names.isEmpty()) throw new IllegalArgumentException("Empty texture selection");
    CpuTextureLoader.select(TextureCapture.class.describeConstable().orElseThrow());
    requested = names;
  }

  // Defer recording failures to export so a mod's load result never depends on observation.
  public static synchronized void pixels(BufferedImage source, Texture texture) {
    if (requested == null || failure != null) return;
    try {
      String name = texture.getResourceName();
      int id = texture.getTextureID();
      var previous = images.get(id);
      if (previous != null) {
        if (previous.pending || !previous.resource.equals(name))
          throw new IllegalStateException("Reassigned texture " + id + " from " + previous.resource + " to " + name);
        previous.copyOrCompare(source, false);
        previous.pending = true;
      } else if (name != null && requested.contains(name)) {
        if (id <= 0 || CpuTextureStore.image(id) != null)
          throw new IllegalStateException("Previously defined or invalid texture " + id + " for " + name);
        capture(id, name, source);
      }
    } catch (RuntimeException error) {
      failure = error;
    }
  }

  static synchronized void automatic(java.lang.constant.ClassDesc owner, Runnable cleanup) {
    CpuTextureLoader.selectFiles(owner);
    requested = new LinkedHashSet<>();
    release = cleanup;
  }

  private static void capture(int id, String name, BufferedImage source) {
    long size = 4L * source.getWidth() * source.getHeight();
    if (images.size() >= LIMIT || size > BYTES - decodedBytes)
      throw new IllegalStateException("Texture capture exceeds 256 IDs or 64 MiB decoded");
    var snapshot = new Snapshot(name, source);
    snapshot.pending = true;
    images.put(id, snapshot);
    decodedBytes += size;
  }

  static synchronized void supply(int id, String name, BufferedImage pixels, CpuTextureStore.Image storage) {
    validateName(name);
    requested.add(name);
    capture(id, name, pixels);
    commit(id, images.get(id), storage);
  }

  public static synchronized void complete(Texture texture) {
    if (requested == null || failure != null) return;
    int id = texture.getTextureID();
    var snapshot = images.get(id);
    if (snapshot == null) return;
    var storage = CpuTextureStore.image(id);
    commit(id, snapshot, CpuTextureStore.bound() == id ? storage : null);
  }

  private static void commit(int id, Snapshot snapshot, CpuTextureStore.Image storage) {
    if (!snapshot.pending || storage == null || storage.compressed()
        || snapshot.pixels.getWidth() > storage.width() || snapshot.pixels.getHeight() > storage.height()
        || snapshot.storage != null && !snapshot.storage.equals(storage)) {
      failure = new IllegalStateException("Incompatible or changed storage for texture " + id);
      return;
    }
    if (snapshot.storage == null) {
      long size = 16L + 4L * storage.width() * storage.height();
      if (size > BYTES - encodedBytes) {
        failure = new IllegalStateException("Texture capture exceeds 64 MiB TXR1");
        return;
      }
      encodedBytes += size;
      ready++;
    }
    snapshot.pending = false;
    snapshot.storage = storage;
  }

  /** Publish the load-time material set before any reader can see a live frame. */
  public static synchronized void publishLive(Path directory) throws IOException {
    if (published != null) throw new IllegalStateException("Materials already published");
    write(directory, true);
    startupCount = written;
    published = directory;
  }

  // Only the sampler writes live updates. Submission and final export are separated by its join.
  public static void publishPending() throws IOException {
    if (ready != written) write(published, true);
  }

  /** The final recording also contains requested assets decoded after boot. */
  public static synchronized void export(Path directory) throws IOException {
    if (requested == null) return;
    try {
      write(directory, false);
    } finally {
      requested = null;
      images.clear();
      if (release != null) release.run();
    }
  }

  private record Upload(int id, Snapshot snapshot, CpuTextureStore.Image storage) {
  }

  private static void write(Path directory, boolean live) throws IOException {
    boolean direct = transfer != null;
    if (direct && directory != null) throw new IllegalStateException("Already streaming");
    boolean update = live && (published != null || direct);
    var uploads = new ArrayList<Upload>();
    var index = new ArrayList<String>();
    Set<String> missing = null;
    synchronized (TextureCapture.class) {
      if (failure != null) throw new IOException("Texture capture failed", failure);
      if (requested == null || !CpuTextureLoader.capturing())
        throw new IOException("Missing texture capture hook. Select textures before defining the RC10 TextureLoader");
      if (!update) missing = new LinkedHashSet<>(requested);
      for (var entry : images.entrySet()) {
        int id = entry.getKey();
        var s = entry.getValue();
        // Another tick may be loading a sprite. It has no immutable storage to publish yet.
        if (update) {
          if (s.storage == null) continue;
        } else {
          var current = CpuTextureStore.image(id);
          if (s.pending || s.storage == null || current != null && current != s.storage)
            throw new IOException("Incomplete or replaced texture " + id + " for " + s.resource);
        }
        if (missing != null) missing.remove(s.resource);
        if (!direct) index.add(id + "\t" + s.pixels.getWidth() + "\t" + s.pixels.getHeight() + "\t" + s.resource);
        if (!s.written) uploads.add(new Upload(id, s, s.storage));
      }
    }
    // The pixel copies are immutable. Never hold the capture lock for encoding or file I/O on the sampler.
    if (direct) {
      if (!live) return; // Validate even after socket shutdown. Only the live sampler sends.
      for (var item : uploads) {
        var pixels = item.snapshot().pixels;
        var storage = item.storage();
        int w = pixels.getWidth(), h = pixels.getHeight();
        var tight = new CpuTextureStore.Image(w, h, storage.format(), false);
        var abgr = pixels.getType() == BufferedImage.TYPE_4BYTE_ABGR
            ? ((DataBufferByte) pixels.getRaster().getDataBuffer()).getData() : null;
        var rgba = TextureExport.rgba8(item.id(), pixels, tight, abgr);
        transfer.send(item.id(), w, h, storage.width(), storage.height(), rgba.position(16));
        item.snapshot().written = true;
        written++;
      }
      return;
    }
    if (published == null) Files.createDirectory(directory);
    else if (!published.equals(directory)) throw new IllegalStateException("Unexpected material directory");
    for (var item : uploads) {
      var data = TextureExport.rgba8(item.id(), item.snapshot().pixels, item.storage());
      try (var file = FileChannel.open(directory.resolve(item.id() + ".txr"), StandardOpenOption.CREATE_NEW,
          StandardOpenOption.WRITE)) {
        while (data.hasRemaining()) file.write(data);
      }
      item.snapshot().written = true;
    }
    if (!live) Files.write(directory.resolve("missing.txt"), missing, StandardOpenOption.CREATE_NEW);
    var partial = directory.resolve("index.part");
    // Keep the exact startup atlas reproducible even after the last live update.
    // All startup snapshots have completed and form the first entries of the linked map.
    String name = update ? "late-index.tsv" : live ? "live-index.tsv" : "index.tsv";
    Files.write(partial, update ? index.subList(startupCount, index.size()) : index, StandardOpenOption.CREATE_NEW);
    Files.move(partial, directory.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    written = index.size();
    if (update) return;
    System.out.printf("[Probe] texture %s requested=%d images=%d missing=%d bytes=%d%n", live ? "startup" : "capture",
        requested.size(), images.size(), missing.size(), encodedBytes);
  }
}
