import com.fs.graphics.Texture;
import com.starsector.prepatcher.headless.core.CpuTextureStore;
import com.starsector.prepatcher.headless.core.TextureExport;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

/** Explicit recording of selected post-filter images. No VFS replay or deferred loads. */
public final class TextureCapture {
  private static final int LIMIT = 256;
  private static final long BYTES = 64L << 20;
  private static final Map<Integer, Snapshot> images = new LinkedHashMap<>();
  private static Set<String> requested;
  private static Path published;
  private static volatile int ready;
  private static int startupCount, written;
  private static long decodedBytes, encodedBytes;
  private static Exception failure;

  private TextureCapture() {}

  private static final class Snapshot {
    final String resource;
    final BufferedImage pixels;
    CpuTextureStore.Image storage;
    boolean pending;
    boolean written;

    Snapshot(String name, BufferedImage source) {
      resource = name;
      pixels = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
      copyOrCompare(source, true);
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

  private static Set<String> requests() throws IOException {
    if (requested != null) return requested;
    Path list = Path.of("../textures.txt");
    if (Files.size(list) > 256 * 1024) throw new IOException("Texture request file exceeds 256 KiB");
    var names = new LinkedHashSet<String>();
    for (String line : Files.readAllLines(list)) {
      if (line.isEmpty() || line.contains("\t")) throw new IOException("Expected one resource name per line");
      names.add(line);
      if (names.size() > LIMIT) throw new IOException("Too many texture requests");
    }
    return requested = names;
  }

  // Only installed when captureTextures is enabled. Record failures for export so
  // a recording error cannot change whether a mod succeeds at loading its texture.
  public static synchronized void pixels(BufferedImage source, Texture texture) {
    if (failure != null) return;
    try {
      String name = texture.getResourceName();
      int id = texture.getTextureID();
      var previous = images.get(id);
      if (previous != null) {
        if (previous.pending || !previous.resource.equals(name))
          throw new IllegalStateException("Reassigned texture " + id + " from " + previous.resource + " to " + name);
        previous.copyOrCompare(source, false);
        previous.pending = true;
      } else if (name != null && requests().contains(name)) {
        if (id <= 0 || CpuTextureStore.image(id) != null)
          throw new IllegalStateException("Previously defined or invalid texture " + id + " for " + name);
        long size = 4L * source.getWidth() * source.getHeight();
        if (images.size() >= LIMIT || size > BYTES - decodedBytes)
          throw new IllegalStateException("Texture capture exceeds 256 IDs or 64 MiB decoded");
        var snapshot = new Snapshot(name, source);
        snapshot.pending = true;
        images.put(id, snapshot);
        decodedBytes += size;
      }
    } catch (IOException | RuntimeException error) {
      failure = error;
    }
  }

  public static synchronized void complete(Texture texture) {
    if (failure != null) return;
    int id = texture.getTextureID();
    var snapshot = images.get(id);
    if (snapshot == null) return;
    var storage = CpuTextureStore.image(id);
    if (!snapshot.pending || storage == null || CpuTextureStore.bound() != id || storage.compressed()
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
    if (Boolean.getBoolean("liveView") && Boolean.getBoolean("captureTextures")) {
      if (published != null) throw new IllegalStateException("Materials already published");
      write(directory, true);
      startupCount = written;
      published = directory;
    }
  }

  // Only the sampler writes live updates. Submission and final export are separated by its join.
  public static void publishPending() throws IOException {
    if (ready != written) write(published, true);
  }

  /** The final recording also contains requested assets decoded after boot. */
  public static synchronized void export(Path directory) throws IOException {
    if (!Boolean.getBoolean("captureTextures")) return;
    write(directory, false);
    images.clear();
  }

  private record Upload(int id, Snapshot snapshot, CpuTextureStore.Image storage) {
  }

  private static void write(Path directory, boolean live) throws IOException {
    boolean update = live && published != null;
    var uploads = new ArrayList<Upload>();
    var index = new ArrayList<String>();
    Set<String> missing = null;
    synchronized (TextureCapture.class) {
      if (failure != null) throw new IOException("Texture capture failed", failure);
      if (!update) missing = new LinkedHashSet<>(requests());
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
        index.add(id + "\t" + s.pixels.getWidth() + "\t" + s.pixels.getHeight() + "\t" + s.resource);
        if (!s.written) uploads.add(new Upload(id, s, s.storage));
      }
    }
    // The pixel copies are immutable. Never hold the capture lock for encoding or file I/O on the sampler.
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
