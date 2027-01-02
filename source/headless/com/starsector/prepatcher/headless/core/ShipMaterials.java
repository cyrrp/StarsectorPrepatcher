package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Texture;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.CampaignScene;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;

/** On-demand materials on read-only indexed assets. Only the sampler reopens a file. */
public final class ShipMaterials {
  private static final Path MODS = Path.of("../mods").toAbsolutePath().normalize();
  record Source(int id, String key, File file, CpuTextureStore.Image storage, boolean mipmaps, PanelFiles.Pixels pixels) {}
  private static volatile ConcurrentHashMap<Integer, Source> sources;
  private record Replacement(Source base, CpuTextureStore.Image storage, ByteBuffer rgba) {}
  private record Sent(Source base, Replacement content) {}
  private static final HashMap<Integer, Sent> published = new HashMap<>();
  private static final ShipMaterials FILES = new ShipMaterials(Map.of());
  // An owner frame captures this reference. A later glTexImage2D must never change
  // a previous pose still waiting in the sender queue.
  private static volatile ShipMaterials current;
  private final Map<Integer, Replacement> replacements;
  private static final ThreadLocal<File> reading = new ThreadLocal<>();
  private static final WeakHashMap<BufferedImage, File> queued = new WeakHashMap<>();
  private static final File WAITING = new File("");

  private ShipMaterials(Map<Integer, Replacement> replacements) {
    this.replacements = replacements;
  }

  public static ShipMaterials frame() {
    var frame = current;
    return frame == null ? FILES : frame;
  }

  /** A full RGBA upload either replaces a world file or supplies a panel image made in memory. */
  private static synchronized void upload(int format, int width, int height, int border, int channels, int type,
      ByteBuffer pixels) {
    int id = CpuTextureStore.bound();
    var before = CpuTextureStore.image(id);
    CpuTextureStore.define(format, width, height, false);
    if (current == null || (format != 6408 && format != 32856)
        || border != 0 || channels != 6408 || type != 5121 || pixels == null) return;
    var base = sources.get(id);
    if (base == null) {
      PanelImage.upload(id, width, height, pixels, null);
      return;
    }
    if (before != storage(id, base)) return;
    var storage = CpuTextureStore.image(id);
    int w = storage.width(), h = storage.height();
    if (w <= 0 || h <= 0 || w > 16384 || h > 16384 || 16 + 4L * w * h > (64L << 20)
        || pixels.remaining() < 4L * w * h) return;
    // OpenGL uploads start at the bottom. The local atlas stores the top row first.
    int row = w * 4;
    var rgba = ByteBuffer.allocate(row * h);
    for (int y = h - 1; y >= 0; y--) rgba.put((h - y - 1) * row, pixels, pixels.position() + y * row, row);
    var next = new HashMap<>(current.replacements);
    next.put(id, new Replacement(base, storage, rgba.asReadOnlyBuffer()));
    current = new ShipMaterials(Map.copyOf(next));
  }

  static Source resource(int id) {
    var entries = sources;
    return entries == null ? null : entries.get(id);
  }

  /** Call after agent installation and before loadCombat, instead of selecting names. */
  public static void select() { select(false); }

  public static void select(boolean stream) {
    var owner = ShipMaterials.class.describeConstable().orElseThrow();
    InitPaths.observeFiles(owner);
    TextureCapture.automatic(owner, () -> {
      CpuTextureStore.onUpload(null, null);
      PanelImage.clear();
      current = null;
      sources = null;
      published.clear();
    });
    sources = new ConcurrentHashMap<>();
    if (stream) {
      current = FILES;
      CpuTextureStore.onUpload(ShipMaterials::upload, PanelImage::parameter);
    }
  }

  public static void finishStream() throws IOException {
    try {
      nextMission();
    } finally {
      TextureCapture.finishStream();
    }
  }

  /** Keep the loaded source catalog. RC10 may now repurpose a texture ID for a different scene. */
  public static void nextMission() throws IOException {
    if (TextureCapture.stream() == null) throw new IllegalStateException("Mission requires live materials");
    for (var entry : published.entrySet()) verify(entry.getKey(), entry.getValue().base);
    published.clear();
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

  public static void complete(Texture texture, File file, BufferedImage image, boolean mipmaps) {
    var entries = sources;
    if (entries == null || texture.getClass() != Texture.class) return;
    int id = texture.getTextureID();
    var storage = CpuTextureStore.image(id);
    String key = texture.getResourceName();
    if (id <= 0 || key == null || id != CpuTextureStore.bound() || storage == null || storage.compressed()) return;
    boolean mod = file != null && file.toPath().toAbsolutePath().normalize().startsWith(MODS);
    PanelImage.forget(id);
    // A loader filter can produce a mutable subimage. Only sources without a reusable file need a copy.
    var pixels = current != null && file == null && image != null ? PanelFiles.pixels(image, storage) : null;
    // The panel loads mod images through the BufferedImage overload, without mipmaps.
    var previous = entries.put(id, new Source(id, key, file, storage, mipmaps && !mod, pixels));
    if (previous != null && current != null) forget(id, previous);
  }

  /** Before publishing a view, upload only newly visible, unfiltered, file-backed IDs. */
  private static final CombatView.Appearance HULLS = new CombatView.Appearance(
      List.of(), List.of(), List.of(), List.of());

  public static void publish(CombatView view) throws IOException {
    publish(view, HULLS);
  }

  public static void publish(CombatView view, CombatView.Appearance art) throws IOException {
    FILES.combat(view, art, null, 0);
  }

  public void combat(CombatView view, CombatView.Appearance art, CombatView.Background sky, int grid) throws IOException {
    if (sky != null || grid != 0) background(sky, grid);
    var entries = sources;
    if (entries == null) throw new IllegalStateException("Select ship materials before publishing");
    for (var ship : view.ships()) {
      var surface = ship.surface();
      if (surface == null || surface.id() <= 0 || surface.width() == 0 || surface.height() == 0) continue;
      supply(entries, surface.id());
    }
    for (var weapon : art.weapons()) supply(entries, weapon.surface().id());
    for (var shot : art.shots()) supply(entries, shot.surface().id());
    for (var sprite : art.terrain()) supply(entries, sprite.surface().id());
    planets(entries, art.planets());
    overlays(art.overlays());
    for (var jet : art.jets()) {
      supply(entries, jet.strip());
      supply(entries, jet.flame());
      supply(entries, jet.glow());
    }
    for (var shield : art.shields()) {
      supply(entries, shield.inner());
      supply(entries, shield.line());
    }
    TextureCapture.publishPending();
  }

  public void overlays(List<CombatView.OverlaySprite> sprites) throws IOException {
    for (var sprite : sprites) supply(sources, sprite.surface().id());
  }

  private void background(CombatView.Background sky, int nebulaTexture) throws IOException {
    var entries = sources;
    if (entries == null) throw new IllegalStateException("Select materials before publishing");
    if (nebulaTexture != 0) supply(entries, nebulaTexture);
    if (sky != null) {
      supply(entries, sky.id());
      for (var star : sky.stars()) supply(entries, star.id());
    }
    TextureCapture.publishPending();
  }

  private void planets(ConcurrentHashMap<Integer, Source> entries, CombatView.PlanetScene planets)
      throws IOException {
    for (var planet : planets.bodies())
      for (var layer : planet.materials()) if (layer.id() > 0) supply(entries, layer.id());
  }

  public void sector(CampaignScene scene) throws IOException {
    background(scene.sky(), 0);
    var entries = sources;
    planets(entries, scene.planets());
    for (var sprite : scene.objects()) supply(entries, sprite.surface().id());
    for (var detail : scene.details()) {
      if (detail instanceof CampaignScene.Ring ring) supply(entries, ring.band().id());
      else if (detail instanceof CampaignScene.Mesh mesh && mesh.id() != 0) supply(entries, mesh.id());
      else if (detail instanceof CampaignScene.Strip strip) supply(entries, strip.id());
    }
    for (var jump : scene.jumps()) {
      if (jump.mask() != null) {
        supply(entries, jump.mask().surface().id());
        supply(entries, jump.destination().surface().id());
      }
      if (jump.icon() != null)
        for (var layer : jump.icon().materials()) if (layer.id() > 0) supply(entries, layer.id());
      for (var band : jump.bands()) supply(entries, band.id());
    }
    TextureCapture.publishPending();
  }

  private static synchronized void forget(int id, Source previous) {
    var version = current.replacements.get(id);
    if (version == null || version.base != previous) return;
    var next = new HashMap<>(current.replacements);
    next.remove(id);
    current = next.isEmpty() ? FILES : new ShipMaterials(Map.copyOf(next));
  }

  private static CpuTextureStore.Image storage(int id, Source source) {
    var update = frame().replacements.get(id);
    return update != null && update.base == source ? update.storage : source.storage;
  }

  private static synchronized void verify(int id, Source source) throws IOException {
    if (sources.get(id) != source) throw new IOException("Reassigned live texture " + id);
    var actual = CpuTextureStore.image(id);
    if (actual != null && actual != storage(id, source)) throw new IOException("Replaced live storage " + id);
  }

  private void supply(ConcurrentHashMap<Integer, Source> entries, int id) throws IOException {
    var source = entries.get(id);
    var sent = published.get(id);
    var update = replacements.get(id);
    if (update != null && update.base != source) update = null;
    if (sent != null) {
      if (sent.base != source) throw new IOException("Reassigned live texture " + id);
      if (sent.content == update) return;
    }
    if (source == null) return;
    // The SmoothParticle image is bundled in a JAR, outside the mounted game data.
    if (update == null && source.file == null && !"graphics/particlealpha32sq.png".equals(source.key)) return;
    verify(id, source);
    if (update != null) {
      int width = update.storage.width(), height = update.storage.height();
      TextureCapture.stream().send(id, width, height, width, height, update.rgba.duplicate(), true);
    } else TextureCapture.supply(id, source.key, decode(source), source.storage);
    verify(id, source);
    published.put(id, new Sent(source, update));
  }

  static BufferedImage decode(Source source) throws IOException {
    try (var in = source.file != null ? new BufferedInputStream(new FileInputStream(source.file))
        : Texture.class.getClassLoader().getResourceAsStream(source.key)) {
      if (in == null) throw new IOException("Missing texture " + source.key);
      var image = ImageIO.read(in);
      if (image == null) throw new IOException("Undecodable live texture " + source.key);
      return image;
    }
  }
}
