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
import java.net.StandardSocketOptions;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Function;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import java.util.zip.Deflater;

/** Local AF_UNIX links for frames and device-clocked stereo. Only immutable frames pass to the sender. */
public final class PilotLink implements AutoCloseable {
  private static final int FRAME = 0x33534f50; // POS3
  private static final int COMPRESSED = 0x315a4554; // TEZ1
  private static final int REPLACEMENT = 0x315a5254; // TRZ1
  private static final int PANEL_IMAGE = 0x31524955; // UIR1
  private static final int MISSION = 0x314e534d, DIALOG = 0x3149554d; // MSN1, MUI1
  private static final int READOUT = 0x31534e49; // INS1

  @FunctionalInterface
  public interface Materials {
    void publish(CombatView view, CombatView.Appearance art, CombatView.Background sky, int grid) throws IOException;
  }

  @FunctionalInterface
  public interface CampaignMaterials {
    void publish(CampaignScene scene) throws IOException;
  }

  @FunctionalInterface
  public interface SpriteMaterials {
    void publish(List<CombatView.OverlaySprite> sprites) throws IOException;
  }

  @FunctionalInterface
  public interface PanelMaterials {
    void publish(PilotLink sender) throws IOException;
  }

  public record CombatPanel(byte[] data, PanelMaterials files) {}

  private sealed interface Publication {}
  private record Loading(List<CombatView.OverlaySprite> sprites, SpriteMaterials images) implements Publication {}
  private record Sector(CampaignScene scene, int steps, boolean paused, ByteBuffer panel,
      CampaignMaterials images, PanelMaterials files) implements Publication {}
  private static final class SceneChange implements Publication {
    final ByteBuffer packet;
    volatile boolean sent;
    SceneChange(ByteBuffer packet) { this.packet = packet; }
  }
  private record Dialog(ByteBuffer packet, PanelMaterials files) implements Publication {}
  private record Sample(CombatFrame frame, long before, float previous, byte[] camera, CombatView.Appearance art,
      IntUnaryOperator terrainKeys, byte[] panels, CombatView.Background stars, Materials images,
      PanelMaterials files) implements Publication {}

  private final SocketChannel socket, stereo;
  private final Thread owner = Thread.currentThread(), reader, sender;
  private final Supplier<Materials> materials;
  private final Function<ByteBuffer, PanelMaterials> panelFiles;
  private final ArrayDeque<ByteBuffer> actions = new ArrayDeque<>();
  private int scene; // protected by actions, echoed in MSN1
  private final AtomicReference<Throwable> fault = new AtomicReference<>();
  // A dialog is ordered with respect to the surrounding poses. Only poses can be dropped.
  private final ArrayDeque<Publication> pending = new ArrayDeque<>();
  private final HashSet<Integer> supplied = new HashSet<>();
  private volatile ByteBuffer clipboard;
  private volatile boolean done;
  private boolean quit; // Published by the reader's final write to done.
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

  public static PilotLink accept(Path endpoint, Supplier<Materials> materials,
      Function<ByteBuffer, PanelMaterials> panelFiles) throws IOException {
    try (var listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
      // The controller observes the path until Play is ready to consume input.
      listener.bind(UnixDomainSocketAddress.of(endpoint));
      // The window connects in this order on every new owner. Large frames
      // must never hold up the speaker clock.
      var socket = listener.accept();
      try {
        // A 512x512 UI texture should not wait for the next presentation on each write.
        // The OS may clamp this hint. The protocol works with any buffer size.
        if (socket.supportedOptions().contains(StandardSocketOptions.SO_SNDBUF)) {
          try {
            socket.setOption(StandardSocketOptions.SO_SNDBUF, 1 << 20);
          } catch (java.net.SocketException unavailable) {
            System.err.println("Using default game socket buffer: " + unavailable.getMessage());
          }
        }
        return new PilotLink(socket, listener.accept(), materials, panelFiles);
      } catch (IOException failure) {
        socket.close();
        throw failure;
      }
    }
  }

  public SocketChannel stereo() { return stereo; }

  private PilotLink(SocketChannel socket, SocketChannel stereo, Supplier<Materials> materials,
      Function<ByteBuffer, PanelMaterials> panelFiles) {
    this.stereo = stereo;
    this.socket = socket;
    this.materials = materials;
    this.panelFiles = panelFiles;
    reader = Thread.ofPlatform().name("Pilot commands").inheritInheritableThreadLocals(false).start(() -> {
      try {
        receive();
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

  /** A complete QUIT ends the transport, but earlier actions still belong to this scene. */
  public boolean inputOpen() throws IOException {
    if (connected()) return true;
    synchronized (actions) {
      return quit && !actions.isEmpty();
    }
  }

  public ByteBuffer poll() throws IOException {
    if (!inputOpen()) return null;
    synchronized (actions) {
      return actions.pollFirst();
    }
  }

  /** Attach the exact UI bindings before another pass can overwrite the owner's command buffer. */
  public CombatPanel combatPanel(byte[] data, ByteBuffer commands) {
    return new CombatPanel(data, panelFiles.apply(commands));
  }

  public void publish(CombatFrame frame, byte[] camera, CombatView.Appearance art, IntUnaryOperator keys,
      CombatPanel panels) {
    publish(frame, camera.clone(), art, keys, panels.data().clone(), null, panels.files());
  }

  /** TTL1 replaces the flight instrumentation. The title sky, fleet and panels share a single pose. */
  public void title(CombatFrame frame, CombatView.Appearance art, IntUnaryOperator keys,
      CombatView.Background stars, float x, float y, float width, float height, ByteBuffer panel) {
    var camera = buffer(24).putInt(0x314c5454).putFloat(x).putFloat(y).putFloat(width).putFloat(height)
        .putInt(panel.remaining());
    var files = panelFiles.apply(panel);
    var bytes = new byte[panel.remaining()];
    panel.get(bytes);
    publish(frame, camera.array(), art, keys, bytes, stars, files);
  }

  private void publish(CombatFrame frame, byte[] camera, CombatView.Appearance art, IntUnaryOperator keys,
      byte[] panels, CombatView.Background stars, PanelMaterials files) {
    if (Thread.currentThread() != owner || frame.view().tick() != nextTick)
      throw new IllegalStateException("Pilot frames must be committed in order");
    var sample = new Sample(frame, signals, elapsed, camera, art, keys, panels, stars, materials.get(), files);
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
  public void sector(CampaignScene scene, int steps, boolean paused, ByteBuffer commands, CampaignMaterials images) {
    if (Thread.currentThread() != owner)
      throw new IllegalStateException("Campaign display requires a live local material stream");
    var snapshot = new Sector(scene, steps, paused, buffer(commands.remaining()).put(commands.duplicate()).flip(),
        images, panelFiles.apply(commands));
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
      actions.removeIf(command -> command.getInt(0) != MissionProtocol.WINDOW);
      next = ++scene;
    }
    barrier(buffer(12).putInt(0x31545352).putInt(4).putInt(next).flip()); // RST1
    resetFlight();
  }

  // Allow the window to finish presenting the last frame and return its final input.
  private static final long FINAL_CONTROL_TIMEOUT_MS = 3000;

  /** Drain the old owner's publications before the controller starts the next JVM. */
  public void endOwner(ByteBuffer message) throws IOException {
    if (message.getInt(0) != MissionProtocol.RESTART && message.getInt(0) != MissionProtocol.LOAD_ERROR)
      throw new IllegalArgumentException("Expected private title transition");
    barrier(dialogFrame(message));
    // The window closes this connection as soon as it consumes the restart message.
    awaitLastControl(FINAL_CONTROL_TIMEOUT_MS);
  }

  /** After the final scene barrier, signal EOF and keep reading through the window's QUIT. */
  public void finishMenu() throws IOException {
    if (connected()) {
      socket.shutdownOutput();
      awaitLastControl(FINAL_CONTROL_TIMEOUT_MS);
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
  private static void sprite(ByteBuffer b, CombatView.OverlaySprite sprite, int key) {
    var s = sprite.surface();
    b.putInt(s.id()).putInt(sprite.argb()).putInt((key << 1) | (sprite.additive() ? 1 : 0))
        .putFloat(sprite.x()).putFloat(sprite.y()).putFloat(sprite.angle()).putFloat(s.width()).putFloat(s.height())
        .putFloat(s.u()).putFloat(s.v()).putFloat(s.du()).putFloat(s.dv());
  }

  private ByteBuffer sprites(int tag, List<CombatView.OverlaySprite> sprites) {
    return sprites(tag, sprites, null, null);
  }

  private ByteBuffer sprites(int tag, List<CombatView.OverlaySprite> sprites, int[] starts,
      IntUnaryOperator keys) {
    if (sprites.isEmpty()) return EMPTY;
    if (sprites.size() > 65536) throw new IllegalArgumentException("Too many overlay sprites");
    var b = buffer(8 + sprites.size() * 48).putInt(tag).putInt(0);
    int index = 0;
    for (var s : sprites) {
      if (available(s.surface().id())) sprite(b, s, keys == null ? 0 : keys.applyAsInt(index));
      ++index;
      if (starts != null) starts[index] = (b.position() - 8) / 48;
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

  private void enqueue(ByteBuffer action) {
    // A replaced camera-only poll can expose an earlier motion sample.
    while (!actions.isEmpty()) {
      var batch = MissionProtocol.appendInput(actions.getLast(), action);
      if (batch == null) break;
      actions.removeLast();
      action = batch;
    }
    actions.addLast(action);
  }

  /** No simulation ticks while the title or the opening deployment owns input. */
  public ByteBuffer awaitAction() throws IOException {
    while (inputOpen()) {
      synchronized (actions) {
        if (!actions.isEmpty()) return actions.removeFirst();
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
  }

  /** Only the most recent loader progress needs to reach the window. */
  public void loading(List<CombatView.OverlaySprite> sprites, SpriteMaterials images) {
    synchronized (pending) {
      if (pending.peekLast() instanceof Loading) pending.removeLast();
      pending.addLast(new Loading(List.copyOf(sprites), images));
    }
    LockSupport.unpark(sender);
  }

  /** Initial campaign deployment can render before the first physics pose exists. */
  public void deployment(CombatPanel panel) {
    if (Thread.currentThread() != owner) throw new IllegalStateException("Pilot thread required");
    sendUpdate(ByteBuffer.wrap(panel.data()).order(ByteOrder.LITTLE_ENDIAN), panel.files());
  }

  public void dialog(ByteBuffer payload) {
    sendUpdate(dialogFrame(payload), null);
  }

  /** RAT1 supplies two labels and ten digits once per owner, independent of the current scene. */
  public void rates(List<ByteBuffer> blocks) {
    if (Thread.currentThread() != owner || blocks.size() != 12) throw new IllegalArgumentException("Invalid counter");
    int bytes = blocks.stream().mapToInt(ByteBuffer::remaining).sum();
    var packet = buffer(8 + bytes).putInt(0x31544152).putInt(bytes);
    var files = new ArrayList<PanelMaterials>();
    for (var block : blocks) {
      files.add(panelFiles.apply(block.slice(8, block.getInt(4))));
      packet.put(block);
    }
    sendUpdate(packet.flip(), sender -> {
      for (var label : files) label.publish(sender);
    });
  }

  private ByteBuffer dialogFrame(ByteBuffer payload) {
    if (Thread.currentThread() != owner || payload.remaining() < 4 || payload.remaining() > 64000)
      throw new IllegalArgumentException("Invalid mission dialog");
    return buffer(8 + payload.remaining()).putInt(DIALOG).putInt(payload.remaining()).put(payload.duplicate()).flip();
  }

  /** A paused control or camera change updates the stock panel at the current physics tick. */
  public void instruments(byte[] camera, CombatPanel panel) {
    if (Thread.currentThread() != owner) throw new IllegalStateException("Pilot thread required");
    int bytes = camera.length + panel.data().length;
    var packet = buffer(8 + bytes).putInt(READOUT).putInt(bytes).put(camera).put(panel.data());
    sendUpdate(packet.flip(), panel.files());
  }

  private void sendUpdate(ByteBuffer packet, PanelMaterials files) {
    synchronized (pending) {
      // Only a complete recording of the owner's widgets supersedes the preceding one.
      if (files != null && pending.peekLast() instanceof Dialog last && last.packet().getInt(0) == packet.getInt(0))
        pending.removeLast();
      if (pending.size() >= 64) throw new IllegalStateException("Mission display backlog");
      pending.addLast(new Dialog(packet, files));
    }
    LockSupport.unpark(sender);
  }

  private void receive() throws IOException {
    var header = buffer(12);
    while (!done) {
      header.clear();
      while (header.hasRemaining()) {
        if (socket.read(header) >= 0) continue;
        if (header.position() != 0) throw new EOFException("Incomplete control");
        return;
      }
      int length = header.getInt(4);
      if (header.getInt(0) != MISSION || length < 4 || length > 65536) throw new IOException("Invalid MSN1 packet");
      var data = buffer(length);
      while (data.hasRemaining()) if (socket.read(data) < 0) throw new EOFException("Incomplete window action");
      data.flip();
      int action = data.getInt(0);
      if (action == MissionProtocol.QUIT) {
        quit = true;
        return;
      }
      boolean window = action == MissionProtocol.WINDOW;
      if (window && (length != 12 || data.getInt(4) < 1024 || data.getInt(8) < 768))
        throw new IOException("Invalid window dimensions");
      synchronized (actions) {
        if (!window && header.getInt(8) != scene) continue;
        if (action == MissionProtocol.PASTE) clipboard = data.position(4);
        else enqueue(data);
      }
      LockSupport.unpark(owner);
    }
  }

  private void write(ByteBuffer... parts) throws IOException {
    try {
      while (parts[parts.length - 1].hasRemaining()) socket.write(parts);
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
    if (Thread.currentThread() != sender || id <= 0 || !supplied.add(id) && !replacement)
      throw new IOException("Unexpected pilot texture " + id);
    int n = rgba.remaining();
    if (width <= 0 || height <= 0 || width > pitch || height > rows || pitch > 16384 || rows > 16384
        || (replacement ? width != pitch || height != rows : Integer.bitCount(pitch) != 1 || Integer.bitCount(rows) != 1)
        || 4L * pitch * rows + 16 > (64L << 20)
        || 4L * width * height != n) throw new IOException("Invalid pilot image " + id);
    var packet = buffer(32 + n + n / 16 + 64);
    packet.putInt(replacement ? REPLACEMENT : COMPRESSED).putInt(0).putInt(width).putInt(height).putInt(0x31525854).putInt(id)
        .putInt(pitch).putInt(rows);
    compressed(packet, id, rgba);
  }

  /** UIR1 carries the entire padded level zero, in GL row order, including its initial sampler. */
  public void panelImage(int id, int width, int height, int pitch, int rows, int min, int mag, int wrapS, int wrapT,
      ByteBuffer rgba) throws IOException {
    int n = rgba.remaining();
    if (Thread.currentThread() != sender || id <= 0 || width <= 0 || height <= 0 || width > pitch || height > rows
        || pitch > 16384 || rows > 16384 || 4L * pitch * rows != n)
      throw new IOException("Invalid panel texture " + id);
    var packet = buffer(44).putInt(PANEL_IMAGE).putInt(n + 36).putInt(id).putInt(width).putInt(height)
        .putInt(pitch).putInt(rows).putInt(min).putInt(mag).putInt(wrapS).putInt(wrapT);
    write(packet.flip(), rgba);
  }

  private void compressed(ByteBuffer packet, int id, ByteBuffer rgba) throws IOException {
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
    return id > 0 && supplied.contains(id);
  }

  private ByteBuffer backgroundPacket() throws IOException {
    var sky = background;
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
        sprite(b, jump.mask(), 0);
        sprite(b, jump.destination(), 0);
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

  private static void anchor(ByteBuffer b, CampaignScene.Anchor point) {
    if (point != null) b.putInt(point.key()).putFloat(point.x()).putFloat(point.y());
  }

  // DEC1 inserts campaign artwork in world order, including indicators above the glow.
  private ByteBuffer details(List<CampaignScene.Detail> details, int[] starts) {
    if (details.isEmpty()) return EMPTY;
    int bytes = 8;
    for (var detail : details) {
      if (detail instanceof CampaignScene.Mesh m) bytes += 36 + 20 * m.vertices().size();
      else if (detail instanceof CampaignScene.Strip s) bytes += 32 + 20 * s.sections().size();
      else if (detail instanceof CampaignScene.Stroke s) bytes += 32 + 24 * s.lines().size();
      else bytes += 56;
    }
    var b = buffer(bytes).putInt(0x31434544).putInt(0);
    for (var detail : details) {
      int i = detail.after();
      if (detail instanceof CampaignScene.Ring ring) {
        if (!available(ring.band().id()) || (ring.band().argb() >>> 24) == 0) continue;
        b.putInt(starts[i]).putInt(3).putFloat(ring.x()).putFloat(ring.y());
        strip(b, ring.band());
      } else if (detail instanceof CampaignScene.Stroke s) {
        b.putInt(starts[i]).putInt(s.anchor() == null ? 6 : 9);
        anchor(b, s.anchor());
        b.putFloat(s.width()).putInt(blend(s.blend())).putInt(s.lines().size());
        for (var line : s.lines())
          b.putFloat(line.x1()).putFloat(line.y1()).putFloat(line.x2()).putFloat(line.y2())
              .putInt(line.argb()).putInt(line.endArgb());
      } else if (detail instanceof CampaignScene.IndicatorLayer) {
        b.putInt(starts[i]).putInt(8);
      } else if (detail instanceof CampaignScene.PlanetLayer) {
        b.putInt(starts[i]).putInt(4);
      } else if (detail instanceof CampaignScene.Mesh m) {
        if (m.id() != 0 && !available(m.id())) continue;
        b.putInt(starts[i]).putInt(m.anchor() == null ? 7 : 10);
        anchor(b, m.anchor());
        b.putInt(m.id()).putInt(blend(m.blend()))
            .putInt(m.topology().ordinal()).putInt(m.vertices().size());
        for (var v : m.vertices())
          b.putFloat(v.x()).putFloat(v.y()).putFloat(v.u()).putFloat(v.v()).putInt(v.argb());
      } else if (detail instanceof CampaignScene.Strip s) {
        if (!available(s.id())) continue;
        b.putInt(starts[i]).putInt(5).putInt(s.id()).putInt(s.sections().size())
            .putFloat(s.u0()).putFloat(s.u1()).putFloat(s.v()).putFloat(s.dv());
        for (var point : s.sections())
          b.putFloat(point.innerX()).putFloat(point.innerY()).putFloat(point.outerX()).putFloat(point.outerY()).putInt(point.argb());
      }
    }
    return b.position() == 8 ? EMPTY : b.putInt(4, b.position() - 8).flip();
  }

  private void sendSector(Sector sector) throws IOException {
    var scene = sector.scene();
    sector.images().publish(scene);
    sector.files().publish(this);
    var sky = scene.sky();
    if (sky != null && !available(sky.id())) throw new IOException("Missing campaign background " + sky.id());
    var world = buffer(68 + (sky == null ? 0 : sky.stars().size() * 24) + scene.warp().size() * 8);
    world.putInt(0x31434553).putInt(0).putInt(scene.frame())
        .putInt(sector.steps() | (sector.paused() ? Integer.MIN_VALUE : 0))
        .putFloat(scene.x()).putFloat(scene.y()).putFloat(scene.span());
    if (sky == null) world.putInt(0);
    else putSky(world, sky);
    world.putInt(scene.warp().size());
    for (var v : scene.warp()) world.putFloat(v.dx()).putFloat(v.dy());
    var starts = scene.jumps().isEmpty() && scene.details().isEmpty() ? null : new int[scene.objects().size() + 1];
    var objects = sprites(0x31524554, scene.objects(), starts, null);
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
    sample.files.publish(this);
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
      if (message instanceof Loading loading) {
        loading.images().publish(loading.sprites());
        write(sprites(0x31525053, loading.sprites()));
        continue;
      }
      if (message instanceof Sector sector) {
        sendSector(sector);
        continue;
      }
      if (message instanceof SceneChange change) {
        tick = -1;
        sent = 0;
        codec = new ViewPublisher(null, true, java.util.Set.of(), true);
        supplied.clear();
        write(change.packet);
        change.sent = true;
        LockSupport.unpark(owner);
        continue;
      }
      if (message instanceof Dialog dialog) {
        if (dialog.files() != null) dialog.files().publish(this);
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
        var terrain = sprites(0x32524554, last.art.terrain(), null, last.terrainKeys); // TER2
        var planets = planets(last.art.planets());
        var foreground = sprites(0x31525053, last.art.overlays()); // SPR1
        var shields = shields(last.art.shields());
        var packet = codec.packet(batch, first.before, sent);
        var header = buffer(8).putInt(FRAME).putInt(last.camera.length + stars.remaining() + parts.remaining()
            + jets.remaining() + shields.remaining() + ordnance.remaining() + terrain.remaining() + planets.remaining()
            + foreground.remaining() + last.panels.length + packet.remaining());
        write(header.flip(), packet, ByteBuffer.wrap(last.camera), stars, parts, jets, shields, ordnance, terrain, planets, foreground,
            ByteBuffer.wrap(last.panels));
      }
      if (frames.isEmpty()) LockSupport.park();
    }
  }

  @Override
  public void close() throws IOException {
    done = true;
    LockSupport.unpark(sender);
    try {
      stereo.close();
      socket.close();
      reader.join();
      sender.join();
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      throw new IOException(stopped);
    }
    if (fault.get() != null) throw new IOException("Pilot stream", fault.get());
  }
}
