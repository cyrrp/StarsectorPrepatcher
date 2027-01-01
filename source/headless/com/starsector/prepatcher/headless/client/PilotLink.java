package com.starsector.prepatcher.headless.client;

import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CampaignScene;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.CombatView.WeaponSprite;
import com.starsector.prepatcher.headless.CombatView.EngineJet;
import com.starsector.prepatcher.headless.CombatView.Shield;
import com.starsector.prepatcher.headless.CombatView.ShotSprite;
import java.io.EOFException;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;
import java.util.zip.Deflater;

/** One local or forwarded full-duplex stream. Only immutable frames pass to the sender. */
public final class PilotLink implements AutoCloseable {
  private static final int INPUT = 0x324e4950, FRAME = 0x32534f50, TEXTURE = 0x31584554, STATE = 0x314b4341;
  private static final int VIEW_INPUT = 0x334e4950; // PIN3
  private static final int COMPRESSED = 0x315a4554; // TEZ1
  private static final int REPLACEMENT = 0x315a5254; // TRZ1
  private static final int MISSION = 0x314e534d, DIALOG = 0x3149554d; // MSN1, MUI1
  private static final int READOUT = 0x31534e49; // INS1
  private static final int PAUSE = 1, QUIT = 2;

  public sealed interface Input permits Control, MissionAction {}
  public record MissionAction(ByteBuffer command) implements Input {}

  public record Control(int sequence, int held, int pressed, byte[] edges, float x, float y, boolean paused,
      long received, float llx, float lly, float zoom) implements Input {
    public Control(int sequence, int held, int pressed, byte[] edges, float x, float y, boolean paused, long received) {
      this(sequence, held, pressed, edges, x, y, paused, received, 0, 0, 0);
    }

    public Control {
      if (edges.length > 1024) throw new IllegalArgumentException("Pilot input backlog");
      for (byte edge : edges) if ((edge & 127) > 33) throw new IllegalArgumentException("Invalid input edge");
      if (edges.length != 0) edges = edges.clone();
    }

    @Override public byte[] edges() { return edges.length == 0 ? edges : edges.clone(); }

    public boolean hasEvents() { return edges.length != 0; }

    private Control clear() {
      if (pressed == 0 && edges.length == 0) return this;
      return new Control(sequence, held, 0, new byte[0], x, y, paused, received, llx, lly, zoom);
    }

    private Control merge(Control old) {
      if (old.pressed == 0 && old.edges.length == 0) return this;
      byte[] merged = java.util.Arrays.copyOf(old.edges, old.edges.length + edges.length);
      System.arraycopy(edges, 0, merged, old.edges.length, edges.length);
      return new Control(sequence, held, old.pressed | pressed, merged, x, y, paused, received, llx, lly, zoom);
    }
  }

  @FunctionalInterface
  public interface Materials {
    void publish(CombatView view, CombatView.Appearance art, CombatView.Background sky, int grid) throws IOException;
  }

  @FunctionalInterface
  public interface CampaignMaterials {
    void publish(CampaignScene scene) throws IOException;
  }

  private sealed interface Publication {}
  private record Sector(CampaignScene scene, ByteBuffer panel, CampaignMaterials images) implements Publication {}
  private static final class SceneChange implements Publication {
    final ByteBuffer packet;
    volatile boolean sent;
    SceneChange(ByteBuffer packet) { this.packet = packet; }
  }
  private record Dialog(ByteBuffer packet) implements Publication {}
  private record Sample(CombatFrame frame, long before, float previous, byte[] console, CombatView.Appearance art,
      byte[] panels, CombatView.Background stars, Materials images,
      List<Effect> sounds, List<Effect> loops) implements Publication {
  }

  private record Effect(int channel, String key, float pitch, float gain, float x, float y, Supplier<ByteBuffer> pcm) {
    ByteBuffer parameters(ByteBuffer b, int id) {
      return b.putInt(id).putFloat(pitch).putFloat(gain).putFloat(x).putFloat(y);
    }
  }
  private record Clip(int id, byte[] name, ByteBuffer data) {
    int bytes() { return name.length + data.remaining(); }
  }
  private record Heard(Effect sound, float time) {}
  private final ArrayDeque<Heard> recent = new ArrayDeque<>();
  private final ArrayList<Effect> sounds = new ArrayList<>();
  private final ArrayList<Effect> loops = new ArrayList<>();
  private boolean sentLoops;
  private final HashMap<String, Integer> clips = new HashMap<>();
  private static final byte[] KNOWN = new byte[0];

  public void audio(int sources) {
    sendUpdate(buffer(12).putInt(0x31584641).putInt(4).putInt(Math.max(0, sources)).flip(), false); // AFX1
  }

  public void effect(int channel, String key, float pitch, float gain, float x, float y, Supplier<ByteBuffer> pcm) {
    if (Thread.currentThread() != owner) throw new IllegalStateException("Pilot thread required");
    if (channel < 0 || channel > 10) throw new IllegalArgumentException("Invalid engine channel");
    var pending = channel == 0 ? sounds : loops;
    // Paused script frames can renew a loop before the next physical publication.
    if (channel != 0) pending.removeIf(effect -> effect.channel == channel);
    if (pending.size() < (channel == 0 ? 32 : 10))
      pending.add(new Effect(channel, key, pitch, gain, x, y, pcm));
  }

  // SFX2 / LOP2 IDs belong to one owner. The first use names the file and supplies rate + mono PCM16 LE.
  private void play(Effect s, float time) throws IOException {
    // RC10 coalesces nearby repeats. Use game time even when several frames travel together.
    while (!recent.isEmpty() && time - recent.getFirst().time > .05f) recent.removeFirst();
    for (var hit : recent) {
      var last = hit.sound;
      float dx = last.x - s.x, dy = last.y - s.y;
      if (s.key.equals(last.key) && Math.abs(last.pitch - s.pitch) < .2f
          && Math.abs(last.gain - s.gain) < .2f && dx * dx + dy * dy <= 300 * 300) return;
    }
    var clip = clip(s);
    if (clip == null) return;
    if (recent.size() == 128) recent.removeFirst();
    recent.addLast(new Heard(s, time));
    var header = buffer(28 + clip.name.length).putInt(0x32584653).putInt(20 + clip.bytes());
    write(s.parameters(header, clip.id).put(clip.name).flip(), clip.data);
  }

  // LOP2 is a complete set for the last transmitted tick. An empty set releases all loops.
  private void playLoops(List<Effect> active) throws IOException {
    if (active.isEmpty() && !sentLoops) return;
    var parts = new ArrayList<ByteBuffer>(1 + active.size() * 2);
    var header = buffer(12).putInt(0x32504f4c);
    parts.add(header);
    int bytes = 4;
    for (var s : active) {
      var clip = clip(s);
      if (clip == null) continue;
      var part = s.parameters(buffer(28 + clip.name.length).putInt(s.channel), clip.id).putInt(clip.bytes());
      parts.add(part.put(clip.name).flip());
      parts.add(clip.data);
      bytes += part.remaining() + clip.data.remaining();
    }
    int count = parts.size() / 2;
    if (count == 0 && !sentLoops) return;
    sentLoops = count != 0;
    header.putInt(bytes).putInt(count).flip();
    write(parts.toArray(ByteBuffer[]::new));
  }

  private Clip clip(Effect s) {
    var id = clips.get(s.key);
    byte[] name = KNOWN;
    ByteBuffer data;
    if (id == null) {
      data = s.pcm.get();
      if (data == null || data.remaining() <= 4 || data.remaining() > (1 << 20) + 4) {
        clips.put(s.key, 0);
        return null;
      }
      var key = s.key.getBytes(java.nio.charset.StandardCharsets.UTF_8);
      name = buffer(4 + key.length).putInt(key.length).put(key).array();
      id = clips.size() + 1;
      clips.put(s.key, id);
    } else {
      if (id == 0) return null;
      data = buffer(4); // Zero name length is the only field for a known ID.
    }
    return new Clip(id, name, data);
  }
  private record Ack(int sequence, int tick, boolean paused) {
  }

  private final ReadableByteChannel commands;
  private final WritableByteChannel display;
  private final Process child;
  private final Thread owner = Thread.currentThread(), reader, sender;
  private final Supplier<Materials> materials;
  private final Path directory;
  // Only live controls coalesce. Paused events keep their own aim point, viewport and
  // order relative to mission commands, even when Space arrives before the next poll.
  private final ArrayDeque<Input> actions = new ArrayDeque<>();
  private int scene; // protected by actions, echoed in MSN1
  private Control input = new Control(0, 0, 0, new byte[0], 0, 0, true, 0);
  private final AtomicReference<Ack> ack = new AtomicReference<>();
  private final AtomicReference<Throwable> fault = new AtomicReference<>();
  // A dialog is ordered with respect to the surrounding poses. Only poses can be dropped.
  private final ArrayDeque<Publication> pending = new ArrayDeque<>();
  private final HashSet<Integer> supplied = new HashSet<>();
  private volatile ByteBuffer clipboard;
  private volatile boolean done;
  private volatile boolean quit;
  private float elapsed;
  private long signals;
  private int nextTick;
  private CombatView.Background background;
  private int nebulaTexture;

  /** Send all map cells before deployment. The flight atlas follows with the first pose. */
  public void nebula(CombatView.Nebula grid) {
    if (grid == null) return;
    var clouds = grid.clouds();
    int perPage = (64000 - 24) / 8;
    nebulaTexture = grid.texture();
    for (int first = 0; first < clouds.size(); first += perPage) {
      int end = Math.min(first + perPage, clouds.size());
      var b = MissionProtocol.packet(MissionProtocol.NEBULA, 20 + 8 * (end - first));
      b.putInt(nebulaTexture).putInt(grid.left()).putInt(grid.below()).putInt(grid.rows()).putFloat(grid.tileSize());
      for (int i = first; i < end; ++i) {
        var cell = clouds.get(i);
        b.putInt(cell.index() << 4 | cell.v() << 2 | cell.u()).putFloat(cell.thickness());
      }
      dialog(b.flip());
    }
  }

  /** Publish through the first queued sample, even if the sampler coalesces tick zero. */
  public void background(CombatView.Background sky) {
    if (Thread.currentThread() != owner || nextTick != 0 || background != null)
      throw new IllegalStateException("Set background once before flight");
    background = sky;
  }

  public static PilotLink accept(Path endpoint, Path directory, Supplier<Materials> materials)
      throws IOException {
    return accept(endpoint, directory, materials, false);
  }

  public static PilotLink accept(Path endpoint, Path directory, Supplier<Materials> materials, boolean fullGame)
      throws IOException {
    try (var listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
      listener.bind(UnixDomainSocketAddress.of(endpoint));
      try {
        var client = listener.accept();
        return new PilotLink(client, client, null, directory, materials, fullGame);
      } finally {
        // The menu keeps the path until Play is ready to consume input.
        if (!fullGame) Files.deleteIfExists(endpoint);
      }
    }
  }

  /** Local client with two private pipes. Only the child's stderr is a log. */
  public static PilotLink launch(Path executable, Path directory, Supplier<Materials> materials)
      throws IOException {
    return launch(executable, directory, materials, "");
  }

  public static PilotLink launch(Path executable, Path directory, Supplier<Materials> materials, String mode)
      throws IOException {
    var window = new ProcessBuilder(executable.toAbsolutePath().toString(), "--play", "-");
    if (!mode.isEmpty()) {
      if (!List.of("--panel", "--game", "--hud").contains(mode)) throw new IllegalArgumentException("Invalid panel mode");
      window.command().addAll(java.util.List.of(mode, "../output/panel.bin"));
    }
    var child = window.redirectError(ProcessBuilder.Redirect.INHERIT).start();
    return new PilotLink(Channels.newChannel(child.getInputStream()),
        Channels.newChannel(child.getOutputStream()), child, directory, materials, mode.equals("--game"));
  }

  private PilotLink(ReadableByteChannel commands, WritableByteChannel display, Process child, Path directory,
      Supplier<Materials> materials, boolean fullGame) {
    this.commands = commands;
    this.display = display;
    this.child = child;
    this.materials = materials;
    this.directory = directory;
    reader = Thread.ofPlatform().name("Pilot commands").inheritInheritableThreadLocals(false).start(() -> {
      try {
        receive(fullGame);
      } catch (Throwable failure) {
        if (!done) fault.compareAndSet(null, failure);
      } finally {
        done = true;
        LockSupport.unpark(owner);
      }
    });
    sender = Thread.ofPlatform().name("Pilot frames").inheritInheritableThreadLocals(false).start(() -> {
      try {
        send();
      } catch (Throwable failure) {
        if (!done) fault.compareAndSet(null, failure);
        done = true;
        LockSupport.unpark(owner);
      }
    });
  }

  public boolean connected() throws IOException {
    if (Thread.currentThread() != owner) throw new IllegalStateException("Pilot thread required");
    if (done && fault.get() != null) throw new IOException("Pilot stream", fault.get());
    return !done;
  }

  public Input poll() throws IOException {
    if (!connected()) return null;
    synchronized (actions) {
      if (!actions.isEmpty()) return actions.removeFirst();
      var c = input;
      input = c.clear();
      return c;
    }
  }

  public void acknowledge(int sequence, int tick, boolean paused) {
    ack.set(new Ack(sequence, tick, paused));
    LockSupport.unpark(sender);
  }

  private static final byte[] NO_PANELS = {};

  public void publish(CombatFrame frame, byte[] console, CombatView.Appearance art, byte[] panels) {
    publish(frame, console.clone(), art, panels == null ? NO_PANELS : panels.clone(), null);
  }

  /** TTL1 replaces the flight instrumentation. The title sky, fleet and panels share a single pose. */
  public void title(CombatFrame frame, CombatView.Appearance art, CombatView.Background stars, float x, float y,
      float width, float height, ByteBuffer panel) {
    var camera = buffer(24).putInt(0x314c5454).putFloat(x).putFloat(y).putFloat(width).putFloat(height)
        .putInt(panel.remaining());
    var bytes = new byte[panel.remaining()];
    panel.get(bytes);
    publish(frame, camera.array(), art, bytes, stars);
  }

  private void publish(CombatFrame frame, byte[] console, CombatView.Appearance art, byte[] panels,
      CombatView.Background stars) {
    if (Thread.currentThread() != owner || frame.view().tick() != nextTick)
      throw new IllegalStateException("Pilot frames must be committed in order");
    var sample = new Sample(frame, signals, elapsed, console, art, panels, stars, materials.get(),
        List.copyOf(sounds), List.copyOf(loops));
    sounds.clear();
    loops.clear();
    signals += frame.events().size();
    elapsed = frame.view().elapsed();
    nextTick++;
    synchronized (pending) {
      if (pending.size() >= 8) {
        var queued = pending.iterator();
        // Preserve the initial pose through sender backpressure.
        while (queued.hasNext()) if (queued.next() instanceof Sample s && s.frame.view().tick() != 0) {
          queued.remove();
          break;
        }
      }
      pending.addLast(sample);
    }
    LockSupport.unpark(sender);
  }

  /** A complete world and its matching UI replace any older unsent view of this location. */
  public void sector(CampaignScene scene, ByteBuffer commands, CampaignMaterials images) {
    if (Thread.currentThread() != owner || directory != null)
      throw new IllegalStateException("Campaign display requires a live local material stream");
    var snapshot = new Sector(scene, buffer(commands.remaining()).put(commands.duplicate()).flip(), images);
    synchronized (pending) {
      if (pending.peekLast() instanceof Sector) pending.removeLast();
      pending.addLast(snapshot);
    }
    LockSupport.unpark(sender);
  }

  /** RC10 reuses the same texture name when replacing the sky. Finish reads of the old source first. */
  public void changeScene() throws IOException {
    int next;
    synchronized (actions) {
      // The window survives a jump or F9. A resize queued while RC10 was loading
      // belongs to the window, even when the keys on either side belonged to the old scene.
      actions.removeIf(input -> !(input instanceof MissionAction action
          && action.command().getInt(0) == MissionProtocol.WINDOW));
      next = ++scene;
    }
    barrier(buffer(12).putInt(0x31545352).putInt(4).putInt(next).flip()); // RST1
    resetFlight();
  }

  // The window can still be waiting for a valid menu or sector reply in MappedLayer.exchange.
  private static final long PANEL_TIMEOUT_MS = 3000;

  /** Drain the old owner's publications before the controller starts the next JVM. */
  public void endOwner(ByteBuffer message) throws IOException {
    if (message.getInt(0) != MissionProtocol.RESTART && message.getInt(0) != MissionProtocol.LOAD_ERROR)
      throw new IllegalArgumentException("Expected private title transition");
    barrier(dialogFrame(message));
    // The window closes this connection as soon as it consumes the restart message.
    awaitLastControl(PANEL_TIMEOUT_MS);
  }

  /** After the final scene barrier, signal EOF and keep reading through the window's QUIT. */
  public void finishMenu() throws IOException {
    if (connected() && display instanceof SocketChannel socket) {
      socket.shutdownOutput();
      awaitLastControl(PANEL_TIMEOUT_MS);
    }
  }

  private void awaitLastControl(long timeoutMillis) {
    if (!done) {
      try {
        reader.join(timeoutMillis);
      } catch (InterruptedException stopped) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private void barrier(ByteBuffer packet) throws IOException {
    if (Thread.currentThread() != owner) throw new IllegalStateException("Pilot thread required");
    var change = new SceneChange(packet);
    synchronized (pending) {
      if (pending.peekLast() instanceof Sector) pending.removeLast();
      pending.addLast(change);
    }
    LockSupport.unpark(sender);
    while (!change.sent && connected()) LockSupport.park();
  }

  private static ByteBuffer buffer(int bytes) {
    return ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
  }

  /** Pilot-only section before the unchanged HLV packet. */
  private ByteBuffer weapons(List<WeaponSprite> parts) {
    if (parts.size() > 65536) throw new IllegalArgumentException("Too many weapon sprites");
    int count = 0;
    var b = buffer(8 + parts.size() * 64).putInt(0x314e5057).putInt(parts.size());
    for (var part : parts) {
      var s = part.surface();
      if (!available(s.id())) continue;
      count++;
      b.putInt(part.ship()).putInt(part.mount()).putInt(s.id()).putInt(part.flags()).putInt(part.argb())
          .putFloat(part.x()).putFloat(part.y()).putFloat(part.angle()).putFloat(s.width()).putFloat(s.height())
          .putFloat(s.cx()).putFloat(s.cy()).putFloat(s.u()).putFloat(s.v()).putFloat(s.du()).putFloat(s.dv());
    }
    return b.putInt(4, count).flip();
  }

  // SHD1 is independent of HLV5. Even an empty list retires all prior pilot shields.
  private ByteBuffer shields(List<Shield> shields) {
    long points = 0;
    for (var s : shields) points += s.points();
    if (points > 65536 || shields.size() > 65536) throw new IllegalArgumentException("Too many shield points");
    int count = 0;
    var b = buffer(8 + shields.size() * 68 + (int) points * 4).putInt(0x31444853).putInt(shields.size());
    for (var s : shields) {
      if (!available(s.inner()) || !available(s.line())) continue;
      count++;
      b.putInt(s.ship()).putInt(s.inner()).putInt(s.line()).putInt(s.innerArgb()).putInt(s.ringArgb())
          .putInt(s.additive() ? 1 : 0).putInt(s.points()).putFloat(s.x()).putFloat(s.y()).putFloat(s.facing())
          .putFloat(s.arc()).putFloat(s.radius()).putFloat(s.alpha()).putFloat(s.spin()).putFloat(s.wave())
          .putFloat(s.width()).putFloat(s.amplitude());
      for (int i = 0; i < s.points(); i++) b.putFloat(s.opacity(i));
    }
    return b.putInt(4, count).flip();
  }

  private ByteBuffer shots(List<ShotSprite> shots) {
    if (shots.size() > 65536) throw new IllegalArgumentException("Too many ordnance sprites");
    int count = 0;
    var b = buffer(8 + shots.size() * 64).putInt(0x544f4853).putInt(shots.size());
    for (var shot : shots) {
      var s = shot.surface();
      if (!available(s.id())) continue;
      count++;
      b.putLong(shot.id()).putInt(shot.kind()).putInt(shot.argb()).putFloat(shot.x()).putFloat(shot.y())
          .putFloat(shot.angle()).putFloat(shot.cycles()).putFloat(shot.offset()).putInt(s.id())
          .putFloat(s.width()).putFloat(s.height()).putFloat(s.u()).putFloat(s.v()).putFloat(s.du()).putFloat(s.dv());
    }
    return b.putInt(4, count).flip();
  }

  private static final ByteBuffer EMPTY = ByteBuffer.allocate(0).asReadOnlyBuffer();

  /** Optional, length-delimited layer. Skip sprites whose texture could not be exported. */
  private static void sprite(ByteBuffer b, CombatView.OverlaySprite sprite) {
    var s = sprite.surface();
    b.putInt(s.id()).putInt(sprite.argb()).putInt(sprite.additive() ? 1 : 0)
        .putFloat(sprite.x()).putFloat(sprite.y()).putFloat(sprite.angle()).putFloat(s.width()).putFloat(s.height())
        .putFloat(s.u()).putFloat(s.v()).putFloat(s.du()).putFloat(s.dv());
  }

  private ByteBuffer sprites(int tag, List<CombatView.OverlaySprite> sprites) {
    return sprites(tag, sprites, null);
  }

  private ByteBuffer sprites(int tag, List<CombatView.OverlaySprite> sprites, int[] starts) {
    if (sprites.isEmpty()) return EMPTY;
    if (sprites.size() > 65536) throw new IllegalArgumentException("Too many overlay sprites");
    var b = buffer(8 + sprites.size() * 48).putInt(tag).putInt(0);
    int index = 0;
    for (var s : sprites) {
      if (available(s.surface().id())) sprite(b, s);
      if (starts != null) starts[++index] = (b.position() - 8) / 48;
    }
    return b.position() == 8 ? EMPTY : b.putInt(4, b.position() - 8).flip();
  }

  private static void light(ByteBuffer b, CombatView.PlanetLight light) {
    b.putFloat(light.x()).putFloat(light.y()).putFloat(light.z()).putInt(light.argb());
  }

  private void planetLayer(ByteBuffer b, CombatView.PlanetMaterial layer) {
    if (available(layer.id())) b.putInt(layer.id()).putInt(layer.argb());
    else b.putLong(0);
  }

  private void planetShield(ByteBuffer b, CombatView.PlanetShield shield) {
    planetLayer(b, shield.material());
    b.putFloat(available(shield.material().id()) ? shield.thickness() : 0);
  }

  private void planet(ByteBuffer b, CombatView.PlanetBody p) {
    b.putInt(p.flags()).putInt(p.detail()).putFloat(p.x()).putFloat(p.y()).putFloat(p.radius())
        .putFloat(p.tilt()).putFloat(p.pitch()).putFloat(p.angle()).putFloat(p.cloudAngle());
    light(b, p.primary());
    light(b, p.secondary());
    planetLayer(b, p.ground());
    planetLayer(b, p.clouds());
    planetLayer(b, p.glow());
    planetLayer(b, p.atmosphere());
    planetLayer(b, p.halo());
    b.putFloat(available(p.atmosphere().id()) ? p.atmosphereWidth() : 0)
        .putFloat(available(p.halo().id()) ? p.haloRadius() : 0);
    planetShield(b, p.shield());
    planetShield(b, p.shield2());
  }

  /** PLN1 carries a complete scene so dropped frames never separate a rotation from its material. */
  private ByteBuffer planets(CombatView.PlanetScene scene) {
    if (scene.bodies().isEmpty()) return EMPTY;
    var b = buffer(24 + scene.bodies().size() * 140).putInt(0x314e4c50).putInt(0)
        .putFloat(scene.mapWidth()).putFloat(scene.mapHeight()).putFloat(scene.bgWidth()).putFloat(scene.bgHeight());
    for (var p : scene.bodies()) {
      if (!available(p.ground().id())) continue;
      planet(b, p);
    }
    return b.position() == 24 ? EMPTY : b.putInt(4, b.position() - 8).flip();
  }

  private ByteBuffer engines(List<EngineJet> jets) {
    if (jets.size() > 65536) throw new IllegalArgumentException("Too many engine jets");
    var b = buffer(8 + jets.size() * 88).putInt(0x3254454a).putInt(jets.size());
    for (var jet : jets) {
      b.putInt(jet.ship()).putInt(jet.slot()).putInt(jet.flags()).putInt(jet.argb())
          .putFloat(jet.x()).putFloat(jet.y()).putFloat(jet.angle()).putFloat(jet.width())
          .putFloat(jet.length()).putFloat(jet.power()).putFloat(jet.spread()).putFloat(jet.peak())
          .putFloat(jet.phase()).putFloat(jet.bend()).putFloat(jet.sway())
          .putFloat(jet.halo()).putFloat(jet.core()).putFloat(jet.light())
          .putInt(jet.tint()).putInt(available(jet.strip()) ? jet.strip() : 0)
          .putInt(available(jet.flame()) ? jet.flame() : 0).putInt(available(jet.glow()) ? jet.glow() : 0);
    }
    return b.flip();
  }

  private void enqueue(Input action) throws IOException {
    if (action instanceof MissionAction next && actions.peekLast() instanceof MissionAction last) {
      var batch = MissionProtocol.appendInput(last.command(), next.command());
      if (batch != null) {
        actions.removeLast();
        action = new MissionAction(batch);
      }
    }
    if (actions.size() >= 64) throw new IOException("Pilot action backlog");
    actions.addLast(action);
  }

  /** No simulation ticks while the title or the opening deployment owns input. */
  public ByteBuffer awaitAction() throws IOException {
    while (connected()) {
      synchronized (actions) {
        while (!actions.isEmpty())
          if (actions.removeFirst() instanceof MissionAction action) return action.command();
      }
      LockSupport.park();
    }
    return null;
  }

  /** The owner requests text only while RC10 is handling the explicit title-screen paste gesture. */
  public String paste() {
    clipboard = null;
    dialog(MissionProtocol.signal(MissionProtocol.PASTE));
    while (clipboard == null && !done) LockSupport.park();
    var data = clipboard;
    clipboard = null;
    return data == null || !data.hasRemaining() ? null : java.nio.charset.StandardCharsets.UTF_8.decode(data).toString();
  }

  private void resetFlight() {
    nextTick = 0;
    elapsed = 0;
    signals = 0;
    background = null;
    nebulaTexture = 0;
    sounds.clear();
    loops.clear();
    ack.set(null);
    synchronized (actions) {
      input = new Control(input.sequence, 0, 0, new byte[0], 0, 0, true, 0);
    }
  }

  /** Initial campaign deployment can render before the first physics pose exists. */
  public void deployment(byte[] packet) {
    if (Thread.currentThread() != owner) throw new IllegalStateException("Pilot thread required");
    sendUpdate(ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN), true);
  }

  public void dialog(ByteBuffer payload) {
    sendUpdate(dialogFrame(payload), false);
  }

  private ByteBuffer dialogFrame(ByteBuffer payload) {
    if (Thread.currentThread() != owner || payload.remaining() < 4 || payload.remaining() > 64000)
      throw new IllegalArgumentException("Invalid mission dialog");
    return buffer(8 + payload.remaining()).putInt(DIALOG).putInt(payload.remaining()).put(payload.duplicate()).flip();
  }

  /** Refresh the pilot's controls, camera and optional stock HUD without publishing a physics tick. */
  public void instruments(int shipFlags, byte[] console, byte[] hud) {
    if (Thread.currentThread() != owner) throw new IllegalStateException("Pilot thread required");
    int bytes = 4 + console.length + (hud == null ? 0 : hud.length);
    var packet = buffer(8 + bytes).putInt(READOUT).putInt(bytes).putInt(shipFlags).put(console);
    int start = packet.position();
    if (hud != null) packet.put(hud);
    packet.flip();
    sendUpdate(packet, hud != null && hud.length >= 4 && packet.getInt(start) == MissionProtocol.COMBAT_PANEL);
  }

  private void sendUpdate(ByteBuffer packet, boolean replacePanel) {
    synchronized (pending) {
      // Only a complete recording of the owner's widgets supersedes the preceding one.
      if (replacePanel && pending.peekLast() instanceof Dialog last && last.packet().getInt(0) == packet.getInt(0))
        pending.removeLast();
      if (pending.size() >= 64) throw new IllegalStateException("Mission display backlog");
      pending.addLast(new Dialog(packet));
    }
    LockSupport.unpark(sender);
  }

  private void receive(boolean fullGame) throws IOException {
    var b = buffer(32);
    int last = 0;
    while (!done) {
      b.clear();
      while (b.hasRemaining()) {
        if (commands.read(b) >= 0) continue;
        if (b.position() != 0) throw new EOFException("Incomplete control");
        return;
      }
      b.flip();
      if (b.getInt(0) == MISSION) {
        int length = b.getInt(4);
        if (length < 4 || length > 65536) throw new IOException("Invalid mission packet");
        var data = buffer(length);
        while (data.hasRemaining()) if (commands.read(data) < 0) throw new EOFException("Incomplete mission action");
        boolean window = data.getInt(0) == MissionProtocol.WINDOW;
        if (window) {
          if (length != 12 || data.getInt(4) < 1024 || data.getInt(8) < 768)
            throw new IOException("Invalid window dimensions");
        } else if (!fullGame) throw new IOException("Mission action outside the menu");
        synchronized (actions) {
          if (!window && b.getInt(8) != scene) continue;
          if (data.getInt(0) == MissionProtocol.PASTE) {
            clipboard = data.flip().position(4);
          } else {
            if (window && input.hasEvents()) {
              enqueue(input);
              input = input.clear();
            }
            enqueue(new MissionAction(data.flip()));
          }
        }
        LockSupport.unpark(owner);
        continue;
      }
      int magic = b.getInt(), seq = b.getInt(), held = b.getInt(), pressed = b.getInt(), count = b.getInt();
      float x = b.getFloat(), y = b.getFloat();
      int flags = b.getInt();
      if ((magic != INPUT && magic != VIEW_INPUT) || seq <= last || count < 0 || count > 32
          || !(Math.abs(x) <= 1_000_000 && Math.abs(y) <= 1_000_000) || (flags & ~(PAUSE | QUIT)) != 0)
        throw new IOException("Invalid pilot control");
      b.clear();
      while (b.hasRemaining()) if (commands.read(b) < 0) throw new EOFException("Incomplete pilot events");
      byte[] edges = new byte[count];
      b.flip().get(edges);
      float llx = 0, lly = 0, zoom = 0;
      if (magic == VIEW_INPUT) {
        b.clear().limit(12);
        while (b.hasRemaining()) if (commands.read(b) < 0) throw new EOFException("Incomplete pilot viewport");
        llx = b.flip().getFloat();
        lly = b.getFloat();
        zoom = b.getFloat();
        if (!(zoom >= .01f && zoom <= 1000 && Math.abs(llx) <= 1_000_000 && Math.abs(lly) <= 1_000_000))
          throw new IOException("Invalid pilot viewport");
      }
      if ((flags & QUIT) != 0) {
        quit = true;
        return;
      }
      last = seq;
      var cmd = new Control(seq, held, pressed, edges, x, y, (flags & PAUSE) != 0, System.nanoTime(), llx, lly, zoom);
      synchronized (actions) {
        // Space may arrive after a key transition that the next physics tick hasn't read yet.
        input = cmd.merge(input);
        if (input.paused && input.hasEvents()) {
          enqueue(input);
          input = input.clear();
        }
      }
      LockSupport.unpark(owner);
    }
  }

  private void write(ByteBuffer... parts) throws IOException {
    try {
      if (display instanceof SocketChannel socket) {
        while (parts[parts.length - 1].hasRemaining()) socket.write(parts);
      } else {
        for (var b : parts) while (b.hasRemaining()) display.write(b);
        child.getOutputStream().flush();
      }
    } catch (IOException failure) {
      // Closing after QUIT can wake the blocked writer before the control reader.
      // Let the reader consume its final packet. Do not mask an encoding error or
      // keep a pilot who stopped reading connected beyond the input timeout.
      awaitLastControl(1000);
      throw failure;
    }
  }

  /** Called on the sampler during visible material publication. Only the active rectangle goes on the wire. */
  public void image(int id, int width, int height, int pitch, int rows, ByteBuffer rgba, boolean replacement)
      throws IOException {
    if (Thread.currentThread() != sender || directory != null || id <= 0 || !supplied.add(id) && !replacement)
      throw new IOException("Unexpected pilot texture " + id);
    int n = rgba.remaining();
    if (width <= 0 || height <= 0 || width > pitch || height > rows || pitch > 16384 || rows > 16384
        || (replacement ? width != pitch || height != rows : Integer.bitCount(pitch) != 1 || Integer.bitCount(rows) != 1)
        || 4L * pitch * rows + 16 > (64L << 20)
        || 4L * width * height != n) throw new IOException("Invalid pilot image " + id);
    var packet = buffer(32 + n + n / 16 + 64);
    packet.putInt(replacement ? REPLACEMENT : COMPRESSED).putInt(0).putInt(width).putInt(height).putInt(0x31525854).putInt(id)
        .putInt(pitch).putInt(rows);
    try (var zip = new Deflater(Deflater.BEST_SPEED)) {
      zip.setInput(rgba);
      zip.finish();
      while (!zip.finished()) {
        if (zip.deflate(packet) == 0) throw new IOException("Cannot compress pilot texture " + id);
      }
    }
    packet.putInt(4, packet.position() - 8);
    write(packet.flip());
  }

  private boolean available(int id) {
    return id > 0 && supplied.contains(directory == null ? id : -id);
  }

  private ByteBuffer backgroundPacket() throws IOException {
    var sky = background;
    if (sky == null && nebulaTexture == 0) return null;
    if (directory != null) {
      if (nebulaTexture != 0) supplied.add(nebulaTexture);
      if (sky != null) {
        supplied.add(sky.id());
        for (var star : sky.stars()) supplied.add(star.id());
      }
      files();
    }
    if (sky == null) return null;
    // A material without a backing file cannot be referenced. Keep a clean HUD in that case.
    if (!available(sky.id())) {
      System.err.println("Pilot background unavailable for texture " + sky.id());
      return null;
    }
    var b = buffer(44 + sky.stars().size() * 24);
    b.putInt(0x31474b42).putInt(0);
    putSky(b, sky);
    return b.putInt(4, b.position() - 8).flip();
  }

  private void putSky(ByteBuffer b, CombatView.Background sky) {
    b.putInt(sky.id()).putInt(sky.argb()).putFloat(sky.screenWidth()).putFloat(sky.screenHeight())
        .putFloat(sky.width()).putFloat(sky.height()).putFloat(sky.offsetX()).putFloat(sky.offsetY());
    int count = b.position();
    b.putInt(0);
    for (var star : sky.stars()) {
      if (available(star.id()))
        b.putInt(star.id()).putInt(star.argb()).putFloat(star.x()).putFloat(star.y())
            .putFloat(star.size()).putFloat(star.parallax());
    }
    b.putInt(count, (b.position() - count - 4) / 24);
  }

  private static void strip(ByteBuffer b, CampaignScene.Band band) {
    b.putInt(band.id()).putInt(band.argb()).putInt(band.additive() ? 1 : 0).putInt(band.count())
        .putFloat(band.radius()).putFloat(band.width()).putFloat(band.angle())
        .putFloat(band.u0()).putFloat(band.u1()).putFloat(band.dv());
  }

  // JMP1 inserts artwork at two TER1 boundaries: the portal centre and the animated bands.
  private ByteBuffer jumps(List<CampaignScene.Jump> jumps, int[] starts) {
    if (jumps.isEmpty()) return EMPTY;
    int bytes = 8;
    for (var jump : jumps) {
      bytes += 32 + (jump.mask() == null ? 0 : 96) + (jump.icon() == null ? 0 : 140);
      for (var band : jump.bands()) bytes += 40 + 4 * band.count();
    }
    var b = buffer(bytes).putInt(0x31504d4a).putInt(0);
    for (var jump : jumps) {
      boolean mask = jump.mask() != null && (jump.mask().argb() >>> 24) != 0 && available(jump.mask().surface().id())
          && available(jump.destination().surface().id());
      boolean icon = jump.icon() != null && available(jump.icon().ground().id());
      b.putInt(starts[jump.first()]).putInt(starts[jump.bandsAt()]).putInt((mask ? 1 : 0) | (icon ? 2 : 0));
      b.putFloat(jump.x()).putFloat(jump.y()).putFloat(jump.scale()).putFloat(jump.iconAlpha());
      int count = b.position();
      b.putInt(0);
      if (mask) {
        sprite(b, jump.mask());
        sprite(b, jump.destination());
      }
      if (icon) planet(b, jump.icon());
      int n = 0;
      for (var band : jump.bands()) {
        if (!available(band.id()) || (band.argb() >>> 24) == 0) continue;
        strip(b, band);
        for (int i = 0; i < band.count(); i++) b.putFloat(band.offset(i));
        n++;
      }
      b.putInt(count, n);
    }
    return b.putInt(4, b.position() - 8).flip();
  }

  private static int blend(CampaignScene.Blend mode) {
    return mode.channels() | mode.src().ordinal() << 4 | mode.dst().ordinal() << 8
        | mode.srcAlpha().ordinal() << 12 | mode.dstAlpha().ordinal() << 16
        | mode.color().ordinal() << 20 | mode.alpha().ordinal() << 24;
  }

  // DEC1 inserts campaign artwork in world order, including indicators above the glow.
  private ByteBuffer details(List<CampaignScene.Detail> details, int[] starts) {
    if (details.isEmpty()) return EMPTY;
    int bytes = 8;
    for (var detail : details) {
      if (detail instanceof CampaignScene.Mesh m) bytes += 24 + 20 * m.vertices().size();
      else if (detail instanceof CampaignScene.Strip s) bytes += 32 + 20 * s.sections().size();
      else if (detail instanceof CampaignScene.Stroke s) bytes += 20 + 24 * s.lines().size();
      else bytes += 56;
    }
    var b = buffer(bytes).putInt(0x31434544).putInt(0);
    for (var detail : details) {
      int i = detail.after();
      if (detail instanceof CampaignScene.Shadow s) {
        if (starts[i] == starts[i-1] || !available(s.mask().surface().id())) continue;
        b.putInt(starts[i]).putInt(1);
        sprite(b, s.mask());
      } else if (detail instanceof CampaignScene.Ring ring) {
        if (!available(ring.band().id()) || (ring.band().argb() >>> 24) == 0) continue;
        b.putInt(starts[i]).putInt(3).putFloat(ring.x()).putFloat(ring.y());
        strip(b, ring.band());
      } else if (detail instanceof CampaignScene.Stroke s) {
        b.putInt(starts[i]).putInt(6).putFloat(s.width())
            .putInt(blend(s.blend())).putInt(s.lines().size());
        for (var line : s.lines())
          b.putFloat(line.x1()).putFloat(line.y1()).putFloat(line.x2()).putFloat(line.y2())
              .putInt(line.argb()).putInt(line.endArgb());
      } else if (detail instanceof CampaignScene.IndicatorLayer) {
        b.putInt(starts[i]).putInt(8);
      } else if (detail instanceof CampaignScene.PlanetLayer) {
        b.putInt(starts[i]).putInt(4);
      } else if (detail instanceof CampaignScene.Mesh m) {
        if (m.id() != 0 && !available(m.id())) continue;
        b.putInt(starts[i]).putInt(7).putInt(m.id()).putInt(blend(m.blend()))
            .putInt(m.topology().ordinal()).putInt(m.vertices().size());
        for (var v : m.vertices())
          b.putFloat(v.x()).putFloat(v.y()).putFloat(v.u()).putFloat(v.v()).putInt(v.argb());
      } else if (detail instanceof CampaignScene.Strip s) {
        if (!available(s.id())) continue;
        b.putInt(starts[i]).putInt(5).putInt(s.id()).putInt(s.sections().size())
            .putFloat(s.u0()).putFloat(s.u1()).putFloat(s.v()).putFloat(s.dv());
        for (var point : s.sections())
          b.putFloat(point.innerX()).putFloat(point.innerY()).putFloat(point.outerX()).putFloat(point.outerY()).putInt(point.argb());
      } else if (detail instanceof CampaignScene.Brackets m) {
        b.putInt(starts[i]).putInt(2).putFloat(m.x()).putFloat(m.y()).putFloat(m.size()).putInt(m.argb()).putInt(m.glow());
      }
    }
    return b.position() == 8 ? EMPTY : b.putInt(4, b.position() - 8).flip();
  }

  private void sendSector(Sector sector) throws IOException {
    var scene = sector.scene();
    sector.images().publish(scene);
    var sky = scene.sky();
    if (sky != null && !available(sky.id())) throw new IOException("Missing campaign background " + sky.id());
    var world = buffer(64 + (sky == null ? 0 : sky.stars().size() * 24) + scene.warp().size() * 8);
    world.putInt(0x31434553).putInt(0).putInt(scene.frame()).putFloat(scene.x()).putFloat(scene.y()).putFloat(scene.span());
    if (sky == null) world.putInt(0);
    else putSky(world, sky);
    world.putInt(scene.warp().size());
    for (var v : scene.warp()) world.putFloat(v.dx()).putFloat(v.dy());
    var starts = scene.jumps().isEmpty() && scene.details().isEmpty() ? null : new int[scene.objects().size() + 1];
    var objects = sprites(0x31524554, scene.objects(), starts);
    var jumps = jumps(scene.jumps(), starts);
    var details = details(scene.details(), starts);
    var bodies = planets(scene.planets());
    var panel = sector.panel();
    world.putInt(4, world.position() - 8 + objects.remaining() + jumps.remaining() + details.remaining() + bodies.remaining()
        + panel.remaining());
    write(world.flip(), objects, jumps, details, bodies, panel);
  }

  private void textures(Sample sample) throws IOException {
    var view = sample.frame.view();
    sample.images.publish(view, sample.art, sample.stars == null ? background : sample.stars, nebulaTexture);
    if (directory == null) return;
    boolean fresh = false;
    for (var ship : view.ships()) {
      var surface = ship.surface();
      if (surface != null && surface.id() > 0 && surface.width() != 0 && surface.height() != 0)
        fresh |= supplied.add(surface.id());
    }
    for (var part : sample.art.weapons()) fresh |= supplied.add(part.surface().id());
    for (var shot : sample.art.shots()) fresh |= supplied.add(shot.surface().id());
    for (var sprite : sample.art.terrain()) fresh |= supplied.add(sprite.surface().id());
    if (!sample.art.planets().bodies().isEmpty()) {
      for (var planet : sample.art.planets().bodies())
        for (var layer : planet.materials()) if (layer.id() > 0) fresh |= supplied.add(layer.id());
    }
    for (var sprite : sample.art.overlays()) fresh |= supplied.add(sprite.surface().id());
    for (var jet : sample.art.jets()) {
      fresh |= supplied.add(jet.strip());
      fresh |= supplied.add(jet.flame());
      fresh |= supplied.add(jet.glow());
    }
    for (var shield : sample.art.shields()) {
      fresh |= supplied.add(shield.inner());
      fresh |= supplied.add(shield.line());
    }
    if (fresh) files();
  }

  private void files() throws IOException {
    for (var name : new String[]{"live-index.tsv", "late-index.tsv"}) {
      var index = directory.resolve(name);
      if (!Files.exists(index)) continue;
      for (String line : Files.readAllLines(index)) {
        var row = line.split("\t", 4);
        int id = Integer.parseInt(row[0]);
        if (!supplied.contains(id) || !supplied.add(-id)) continue;
        byte[] image = Files.readAllBytes(directory.resolve(id + ".txr"));
        var info = buffer(16).putInt(TEXTURE).putInt(8 + image.length).putInt(Integer.parseInt(row[1]))
            .putInt(Integer.parseInt(row[2]));
        write(info.flip(), ByteBuffer.wrap(image));
      }
    }
  }

  private void send() throws IOException {
    var codec = new ViewPublisher(null, true, java.util.Set.of(), true);
    var frames = new ArrayList<Sample>(8);
    int tick = -1;
    long sent = 0;
    while (!done) {
      frames.clear();
      Publication message;
      synchronized (pending) {
        // Tick zero stays queued even if the sampler evicts the next pose.
        // HLV5 describes a gap before a batch, never in the middle of one.
        while (pending.peekFirst() instanceof Sample next) {
          if (!frames.isEmpty() && next.frame.view().tick() != frames.getLast().frame.view().tick() + 1) break;
          frames.add((Sample) pending.removeFirst());
        }
        message = frames.isEmpty() ? pending.pollFirst() : null;
      }
      if (message instanceof Sector sector) {
        sendSector(sector);
        continue;
      }
      if (message instanceof SceneChange change) {
        tick = -1;
        sent = 0;
        codec = new ViewPublisher(null, true, java.util.Set.of(), true);
        recent.clear();
        supplied.clear();
        playLoops(List.of());
        write(change.packet);
        change.sent = true;
        LockSupport.unpark(owner);
        continue;
      }
      if (message instanceof Dialog dialog) {
        write(dialog.packet());
        continue;
      }
      if (!frames.isEmpty()) {
        var first = frames.getFirst();
        var last = frames.getLast();
        var batch = new LatestFrames.Batch(frames.stream().map(Sample::frame).toList(),
            first.frame.view().tick() - tick - 1L, first.before - sent, first.previous);
        textures(last);
        var sky = tick < 0 ? backgroundPacket() : null;
        tick = last.frame.view().tick();
        sent = last.before + last.frame.events().size();
        if (sky != null) write(sky);
        var stars = EMPTY;
        if (last.stars != null) {
          stars = buffer(36 + 24 * last.stars.stars().size());
          putSky(stars, last.stars);
          stars.flip();
        }
        var parts = weapons(last.art.weapons());
        var jets = engines(last.art.jets());
        var ordnance = shots(last.art.shots());
        var terrain = sprites(0x31524554, last.art.terrain()); // TER1
        var planets = planets(last.art.planets());
        var foreground = sprites(0x31525053, last.art.overlays()); // SPR1
        var shields = shields(last.art.shields());
        var packet = codec.packet(batch, first.before, sent);
        var header = buffer(8).putInt(FRAME).putInt(last.console.length + stars.remaining() + parts.remaining()
            + jets.remaining() + shields.remaining() + ordnance.remaining() + terrain.remaining() + planets.remaining()
            + foreground.remaining() + last.panels.length + packet.remaining());
        write(header.flip(), ByteBuffer.wrap(last.console), stars, parts, jets, shields, ordnance, terrain, planets, foreground,
            ByteBuffer.wrap(last.panels), packet);
        for (var sample : frames) for (var effect : sample.sounds) play(effect, sample.frame.view().elapsed());
        playLoops(last.loops);
      }
      var status = ack.getAndSet(null);
      if (status != null) {
        write(buffer(20).putInt(STATE).putInt(12).putInt(status.sequence).putInt(status.tick)
            .putInt(status.paused ? 1 : 0).flip());
      }
      if (frames.isEmpty() && status == null) LockSupport.park();
    }
  }

  @Override
  public void close() throws IOException {
    done = true;
    LockSupport.unpark(sender);
    try {
      if (child != null) {
        // QUIT precedes window destruction. Give the client time to release the GPU.
        // On host failure the reader or sender may still be blocked in a native pipe.
        if (!child.waitFor(3, TimeUnit.SECONDS)) child.destroyForcibly().waitFor();
      }
      try {
        display.close();
      } catch (IOException failure) {
        // A buffered pipe can retry a discarded frame during close after a clean QUIT.
        if (child == null || !quit || child.exitValue() != 0) throw failure;
      }
      commands.close();
      reader.join();
      sender.join();
      if (child != null && child.exitValue() != 0)
        throw new IOException("Vulkan client exited with status " + child.exitValue());
    } catch (InterruptedException stopped) {
      if (child != null) child.destroyForcibly();
      Thread.currentThread().interrupt();
      throw new IOException(stopped);
    }
    if (fault.get() != null) throw new IOException("Pilot stream", fault.get());
  }
}
