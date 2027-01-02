import static com.starsector.prepatcher.headless.client.MissionProtocol.*;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventType;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.state.AppDriver;
import com.starsector.prepatcher.headless.client.PilotLink;
import com.starsector.prepatcher.headless.core.CampaignCapture;
import com.starsector.prepatcher.headless.core.CampaignCheckpoint;
import com.starsector.prepatcher.headless.core.CampaignInput;
import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.PanelCommands;
import com.starsector.prepatcher.headless.core.ShipMaterials;
import com.starsector.prepatcher.headless.core.TitleOwner;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.locks.LockSupport;

/** One interactive sector. The desktop client drives events, RC10 owns the camera and every dialog. */
final class CampaignPlay implements AutoCloseable {
  private static final long PERIOD = 1_000_000_000L / 60;
  private static final InputEventType[] types = InputEventType.values();
  private CampaignSession session;
  private final CampaignState state = (CampaignState) AppDriver.getInstance().getCurrentState();
  private CampaignEngine engine = CampaignEngine.getInstance();
  private CampaignCapture capture;
  private final PanelCommands panel;
  private final CampaignInput input;

  CampaignPlay(CampaignSession session) throws ReflectiveOperationException {
    this.session = session;
    capture = new CampaignCapture(state);
    panel = new PanelCommands();
    input = new CampaignInput();
  }

  // The RC10 title screen can remove a save between two journaled sectors.
  // Delete leaves the stream files in place, reserving the directory name.
  private static String removedSlots() throws IOException {
    var rows = new StringBuilder();
    try (var dirs = Files.list(Path.of("../saves"))) {
      for (var dir : dirs.sorted().toList()) {
        if (Files.isRegularFile(dir.resolve("campaign.rng"))
            && Files.notExists(dir.resolve("descriptor.xml")) && Files.notExists(dir.resolve("descriptor.xml.bak"))
            && Files.notExists(dir.resolve("campaign.xml")) && Files.notExists(dir.resolve("campaign.xml.bak")))
          rows.append("D\t").append(dir.getFileName()).append('\n');
      }
    }
    return rows.toString();
  }

  static Path slot(String name) throws IOException {
    // RC10 Delete compares File names with the original relative path.
    var root = Path.of(com.fs.starfarer.settings.StarfarerSettings.oÓ0000());
    var child = root.resolve(name).normalize();
    if (!root.equals(child.getParent()) || !name.equals(child.getFileName().toString()))
      throw new IOException("Expected one slot name");
    return child;
  }

  static CampaignSession load(String name) throws Exception {
    return HeadlessAgent.loadPlayerCampaign(slot(name).toAbsolutePath().normalize(), Path.of(".."));
  }

  static boolean launch(PilotLink link, TitleOwner.Choice choice, CreationJournal creation, Path journal)
      throws Exception {
    CampaignSession session;
    String removed = journal == null ? "" : removedSlots();
    String header;
    if (choice instanceof TitleOwner.Load slot) {
      String name = slot.slot();
      try {
        session = load(name);
      } catch (CampaignCheckpoint.LoadFailure refused) {
        return backToTitle(link, refused.getMessage());
      }
      header = Play.windowRecord() + removed + "L2\t" + name + "\n";
      System.out.println("Loaded sector " + name);
    } else {
      var game = (TitleOwner.NewGame) choice;
      header = creation == null ? null : creation.accept(removed, game.character());
      System.out.println("Creating sector seed=" + game.character().getSeed());
      session = HeadlessAgent.startPlayerCampaign(game, Path.of(".."));
    }
    try (var log = journal == null ? null : Files.newBufferedWriter(journal);
        var pilot = new CampaignPlay(session)) {
      if (log != null) log.write(header);
      try {
        pilot.run(link, log);
      } catch (CampaignFlight.Stopped stopped) {
        System.out.println(stopped.getMessage());
      }
    } finally {
      HeadlessAgent.finishCampaign();
    }
    return backToTitle(link, null);
  }

  private static boolean backToTitle(PilotLink link, String error) throws IOException {
    if (!link.connected()) return false;
    var prefs = com.fs.starfarer.launcher.C.Ó00000().ÔO0000();
    String current = prefs.get("continue", null);
    String slot = current == null ? "" : Path.of(current).getFileName().toString();
    var detail = error == null ? new byte[0] : error.getBytes(StandardCharsets.UTF_8);
    link.endOwner(text(error == null ? RESTART : LOAD_ERROR, slot, 4 + detail.length)
        .putInt(prefs.getBoolean("canSkipTutorial", false) ? 1 : 0).put(detail).flip());
    return true;
  }

  @Override public void close() {
    input.close();
  }

  CampaignCapture.Camera camera() throws ReflectiveOperationException {
    return capture.camera(state);
  }

  boolean titleReady() {
    return session.titleReady();
  }

  static String frame(CampaignSession.Snapshot snapshot, CampaignCapture.Camera camera) {
    return "F\t" + snapshot.tick() + "\t" + camera.x() + "\t" + camera.y() + "\t" + camera.zoom() + "\t"
        + snapshot.elapsedMs() + "\t" + snapshot.stop() + "\t" + snapshot.dialog() + "\t" + snapshot.plugin()
        + "\t" + snapshot.marketInputs() + "\t" + snapshot.marketDeliveries() + "\t" + snapshot.paused();
  }

  void replayView(CampaignCapture.Camera camera) throws ReflectiveOperationException {
    capture.advance(engine, camera);
    panel.draw(state, engine);
  }

  CampaignSession.Snapshot advance() throws ReflectiveOperationException {
    var current = session.frame(input.poll());
    if (current != session) {
      session = current;
      engine = CampaignEngine.getInstance();
      capture = new CampaignCapture(state);
      System.out.println("Campaign reloaded " + session.snapshot());
    }
    return session.snapshot();
  }

  static void controls(CampaignInput input, ByteBuffer b, int action) throws ReflectiveOperationException, IOException {
    int header = inputHeader(b);
    if (b.remaining() < header || (b.remaining() - header) % 24 != 0 || b.getInt() != action)
      throw new IOException("Expected campaign controls");
    int flags = b.getInt(), px = b.getInt(), py = b.getInt();
    input.pointer(px, py, (flags & 16) != 0, (flags & 128) == 0);
    if (action == CAMPAIGN_INPUT && (flags & SECTOR_VIEW) != 0) {
      float cx = b.getFloat(), cy = b.getFloat(), span = b.getFloat();
      if (!Float.isFinite(cx) || !Float.isFinite(cy) || !Float.isFinite(span) || span <= 0)
        throw new IOException("Invalid sector view");
      input.sectorView(cx, cy, span);
    } else if (action == CAMPAIGN_INPUT) input.clearView();
    b.position(header);
    while (b.hasRemaining()) {
      var type = types[b.get()];
      int mods = b.get();
      char ch = b.getChar();
      int x = b.getInt(), y = b.getInt(), value = b.getInt(), dx = b.getInt(), dy = b.getInt();
      input.add(type, x, y, value, ch, dx, dy, (mods & 1) != 0, (mods & 2) != 0, (mods & 4) != 0, (mods & 8) != 0);
    }
  }

  void controls(ByteBuffer packet) throws ReflectiveOperationException, IOException {
    if (packet.getInt(0) == WINDOW) {
      input.clearView();
      session.resize(packet.getInt(4), packet.getInt(8));
    } else controls(input, packet, CAMPAIGN_INPUT);
  }

  CampaignSession.Snapshot fight(CampaignSession.Flight flight) throws Exception {
    input.reset();
    input.close();
    var result = session.fight(flight);
    var settings = Global.getSettings();
    session.resize((int) settings.getScreenWidth(), (int) settings.getScreenHeight());
    input.reset();
    input.bind();
    return result;
  }

  CampaignSession.Snapshot replayFight(java.io.BufferedReader rows, String header) throws Exception {
    if (!session.battleReady()) throw new AssertionError("Unexpected campaign battle");
    return fight(new CampaignFlight(null, panel, null, rows, header));
  }

  // The display may still be finishing a reply from the previous scene.
  static ByteBuffer poll(PilotLink link, int type) throws IOException {
    for (ByteBuffer command; (command = link.poll()) != null;) {
      if (command.getInt(0) == type || command.getInt(0) == WINDOW) return command;
      if (command.getInt(0) != CAMPAIGN_INPUT && command.getInt(0) != CAMPAIGN_FLIGHT)
        throw new IOException("Unexpected action during campaign");
    }
    return null;
  }

  static long pace(PilotLink link, long deadline) throws IOException {
    deadline = Math.max(deadline + PERIOD, System.nanoTime() - PERIOD);
    while (link.connected() && System.nanoTime() < deadline) LockSupport.parkNanos(deadline - System.nanoTime());
    return deadline;
  }

  private void run(PilotLink link, BufferedWriter log) throws Exception {
    long deadline = System.nanoTime();
    var snapshot = session.snapshot();
    var location = engine.getCurrentLocation();
    var lastStop = snapshot.stop();
    long lastTime = snapshot.elapsedMs();
    int steps = 0;
    System.out.printf("Campaign ready seed=%s location=%s%n", engine.getSeedString(), location.getName());
    for (;;) {
      int frame = snapshot.tick();
      var camera = camera();
      if (log != null) {
        log.write(frame(snapshot, camera) + "\n");
        log.flush();
      }
      if (!link.inputOpen() || session.titleReady()) return;
      if (engine.getCurrentLocation() != location) {
        link.changeScene();
        ShipMaterials.nextMission();
        location = engine.getCurrentLocation();
        System.out.printf("Campaign location frame=%d name=%s%n", frame, location.getName());
      }
      capture.advance(engine, camera);
      var scene = capture.snapshot(engine, frame);
      // Count updates that actually advance the sector, independent of pause and fast-forward.
      if (snapshot.elapsedMs() > lastTime) steps++;
      lastTime = snapshot.elapsedMs();
      link.sector(scene, steps, snapshot.paused(), panel.draw(state, engine), ShipMaterials.frame()::sector);
      if (frame == 0 || lastStop != snapshot.stop()) {
        System.out.printf("Campaign frame=%d time=%d stop=%s dialog=%s plugin=%s sprites=%d details=%d%n", frame,
            snapshot.elapsedMs(), snapshot.stop(), snapshot.dialog(), snapshot.plugin(), scene.objects().size(),
            scene.details().size());
        lastStop = snapshot.stop();
      }
      deadline = pace(link, deadline);
      if (!link.inputOpen()) break;
      // The next batch may start with a focus reset. Finish earlier actions first.
      var command = poll(link, CAMPAIGN_INPUT);
      if (command != null) {
        if (log != null) {
          var bytes = new byte[command.remaining()];
          command.duplicate().get(bytes);
          log.write("I\t" + frame + "\t" + Base64.getEncoder().encodeToString(bytes) + "\n");
        }
        controls(command);
      }
      snapshot = advance();
      if (session.battleReady()) {
        link.changeScene();
        ShipMaterials.nextMission();
        snapshot = fight(new CampaignFlight(link, panel, log, null, null));
        link.changeScene();
        ShipMaterials.nextMission();
        deadline = System.nanoTime();
        System.out.println("Campaign returned " + snapshot);
      }
    }
  }
}
