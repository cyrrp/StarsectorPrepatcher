package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Texture;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.CampaignScene;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;

/** On-demand materials on read-only indexed assets. Only the sampler reopens a file. */
public final class ShipMaterials {
  private static final Path MODS = Path.of("../mods").toAbsolutePath().normalize();
  private record Source(String key, File file, CpuTextureStore.Image storage, String panelKey) {}
  private static volatile ConcurrentHashMap<Integer, Source> sources;
  // RC10 reuses the background's GL name while choosing the mission scene. Only a
  // published material is immutable. The sampler owns this set for the whole stream.
  private static final HashMap<Integer, Source> published = new HashMap<>();
  private static final ThreadLocal<File> reading = new ThreadLocal<>();
  private static final WeakHashMap<BufferedImage, File> queued = new WeakHashMap<>();
  private static final File WAITING = new File("");

  private ShipMaterials() {}

  static String resource(int id) {
    var s = sources.get(id);
    if (s == null) throw new IllegalStateException("Missing RC10 texture " + id);
    return s.panelKey;
  }

  /** Call after agent installation and before loadCombat, instead of selecting names. */
  public static void select() {
    var owner = ShipMaterials.class.describeConstable().orElseThrow();
    InitPaths.observeFiles(owner);
    TextureCapture.automatic(owner, () -> {
      sources = null;
      published.clear();
    });
    sources = new ConcurrentHashMap<>();
  }

  /** Keep the loaded source catalog. RC10 may now repurpose a texture ID for a different scene. */
  public static void nextMission() throws IOException {
    TextureCapture.nextMission();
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

  public static void complete(Texture texture, File file) {
    var entries = sources;
    if (entries == null || texture.getClass() != Texture.class) return;
    int id = texture.getTextureID();
    var storage = CpuTextureStore.image(id);
    String key = texture.getResourceName();
    if (id <= 0 || key == null || id != CpuTextureStore.bound() || storage == null || storage.compressed()) return;
    String panelKey = key;
    if (file != null) {
      // The display doesn't run campaign mods. Identify the owner's exact winning image.
      var path = file.toPath().toAbsolutePath().normalize();
      if (path.startsWith(MODS)) panelKey = "mods/" + MODS.relativize(path).toString().replace(File.separatorChar, '/');
    }
    entries.put(id, new Source(key, file, storage, panelKey));
  }

  /** Before publishing a view, upload only newly visible, unfiltered, file-backed IDs. */
  private static final CombatView.Appearance HULLS = new CombatView.Appearance(
      List.of(), List.of(), List.of(), List.of());

  public static void publish(CombatView view) throws IOException {
    publish(view, HULLS);
  }

  public static void publish(CombatView view, CombatView.Appearance art) throws IOException {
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
    for (var sprite : art.overlays()) supply(entries, sprite.surface().id());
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

  public static void publish(CombatView.Background sky, int nebulaTexture) throws IOException {
    var entries = sources;
    if (entries == null) throw new IllegalStateException("Select materials before publishing");
    if (nebulaTexture != 0) supply(entries, nebulaTexture);
    if (sky != null) {
      supply(entries, sky.id());
      for (var star : sky.stars()) supply(entries, star.id());
    }
    TextureCapture.publishPending();
  }

  private static void planets(ConcurrentHashMap<Integer, Source> entries, CombatView.PlanetScene planets)
      throws IOException {
    for (var planet : planets.bodies())
      for (var layer : planet.materials()) if (layer.id() > 0) supply(entries, layer.id());
  }

  public static void publish(CampaignScene scene) throws IOException {
    publish(scene.sky(), 0);
    var entries = sources;
    planets(entries, scene.planets());
    for (var sprite : scene.objects()) supply(entries, sprite.surface().id());
    for (var detail : scene.details()) {
      if (detail instanceof CampaignScene.Shadow shade) supply(entries, shade.mask().surface().id());
      else if (detail instanceof CampaignScene.Ring ring) supply(entries, ring.band().id());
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
    for (var sprite : scene.indicators()) supply(entries, sprite.surface().id());
    TextureCapture.publishPending();
  }

  private static void supply(ConcurrentHashMap<Integer, Source> entries, int id) throws IOException {
    var source = entries.get(id);
    var sent = published.get(id);
    if (source == sent) return;
    if (sent != null) throw new IOException("Reassigned live texture " + id);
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
    if (entries.get(id) != source) throw new IOException("Reassigned live texture " + id);
    published.put(id, source);
  }
}
