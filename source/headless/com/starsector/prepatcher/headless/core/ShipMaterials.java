package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Texture;
import com.starsector.prepatcher.headless.CombatView;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;

/** On-demand materials on read-only indexed assets. Only the sampler reopens a file. */
public final class ShipMaterials {
  private record Source(String key, File file, CpuTextureStore.Image storage) {}
  private static volatile ConcurrentHashMap<Integer, Source> sources;
  private static final Source CHANGED = new Source(null, null, null);
  private static final Source SENT = new Source(null, null, null);
  private static final ThreadLocal<File> reading = new ThreadLocal<>();
  private static final WeakHashMap<BufferedImage, File> queued = new WeakHashMap<>();
  private static final File WAITING = new File("");

  private ShipMaterials() {}

  /** Call after agent installation and before loadCombat, instead of selecting names. */
  public static void select() {
    var owner = ShipMaterials.class.describeConstable().orElseThrow();
    InitPaths.observeFiles(owner);
    TextureCapture.automatic(owner, () -> sources = null);
    sources = new ConcurrentHashMap<>();
  }

  public static void begin() {
    reading.set(WAITING);
  }

  // L.String opens its real input before ImageIO or the queue can issue more previews.
  public static void opened(File file) {
    if (reading.get() == WAITING) reading.set(file);
  }

  // Only L.String in the stock queue calls this. Unclaimed or discarded images must remain collectible.
  public static synchronized void decoded(BufferedImage image) {
    var file = end();
    if (file != null && image != null) queued.put(image, file);
  }

  public static File end(BufferedImage image) {
    var file = end();
    if (file != null) return file;
    synchronized (ShipMaterials.class) {
      return queued.remove(image);
    }
  }

  private static File end() {
    var file = reading.get();
    reading.remove();
    return file == WAITING ? null : file;
  }

  public static void complete(Texture texture, File file) {
    var entries = sources;
    if (entries == null || texture.getClass() != Texture.class) return;
    int id = texture.getTextureID();
    var storage = CpuTextureStore.image(id);
    String key = texture.getResourceName();
    if (id <= 0 || key == null || id != CpuTextureStore.bound() || storage == null || storage.compressed()) return;
    var source = new Source(key, file, storage);
    if (entries.putIfAbsent(id, source) != null) entries.put(id, CHANGED);
  }

  /** Before publishing a view, upload only newly visible, unfiltered, file-backed IDs. */
  public static void publish(CombatView view) throws IOException {
    publish(view, List.of());
  }

  public static void publish(CombatView view, List<CombatView.WeaponSprite> weapons) throws IOException {
    publish(view, weapons, List.of(), List.of(), List.of());
  }

  public static void publish(CombatView view, List<CombatView.WeaponSprite> weapons, List<CombatView.Shield> shields,
      List<CombatView.ShotSprite> shots, List<CombatView.EngineJet> jets) throws IOException {
    var entries = sources;
    if (entries == null) throw new IllegalStateException("Select ship materials before publishing");
    for (var ship : view.ships()) {
      var surface = ship.surface();
      if (surface == null || surface.id() <= 0 || surface.width() == 0 || surface.height() == 0) continue;
      supply(entries, surface.id());
    }
    for (var weapon : weapons) supply(entries, weapon.surface().id());
    for (var shot : shots) supply(entries, shot.surface().id());
    for (var jet : jets) {
      supply(entries, jet.strip());
      supply(entries, jet.flame());
      supply(entries, jet.glow());
    }
    for (var shield : shields) {
      supply(entries, shield.inner());
      supply(entries, shield.line());
    }
    TextureCapture.publishPending();
  }

  public static void publish(CombatView.Background sky) throws IOException {
    var entries = sources;
    if (entries == null) throw new IllegalStateException("Select materials before publishing");
    supply(entries, sky.id());
    for (var star : sky.stars()) supply(entries, star.id());
    TextureCapture.publishPending();
  }

  private static void supply(ConcurrentHashMap<Integer, Source> entries, int id) throws IOException {
    var source = entries.get(id);
    if (source == CHANGED) throw new IOException("Reassigned live texture " + id);
    if (source == null || source == SENT) return;
    // RC10 SmoothParticle uses TextureLoader's bundled resource, outside mounted data.
    boolean particle = "graphics/particlealpha32sq.png".equals(source.key);
    if (source.file == null && !particle) return;
    var current = CpuTextureStore.image(id);
    if (current != null && current != source.storage) throw new IOException("Replaced live storage " + id);
    try (var in = source.file != null ? new BufferedInputStream(new FileInputStream(source.file))
        : Texture.class.getClassLoader().getResourceAsStream(source.key)) {
      if (in == null) throw new IOException("Missing particle texture " + id);
      var image = ImageIO.read(in);
      if (image == null) throw new IOException("Undecodable live texture " + id);
      TextureCapture.supply(id, source.key, image, source.storage);
    }
    if (!entries.replace(id, source, SENT)) throw new IOException("Reassigned live texture " + id);
  }
}
