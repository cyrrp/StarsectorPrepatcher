import static com.starsector.prepatcher.headless.client.MissionProtocol.*;

import com.fs.starfarer.api.input.InputEventType;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.state.AppDriver;
import com.starsector.prepatcher.headless.client.PilotLink;
import com.starsector.prepatcher.headless.core.CampaignCapture;
import com.starsector.prepatcher.headless.core.CampaignInput;
import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.PanelCommands;
import com.starsector.prepatcher.headless.core.ShipMaterials;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.locks.LockSupport;

/** One interactive sector. The desktop client drives events, RC10 owns the camera and every dialog. */
final class CampaignPlay implements AutoCloseable {
  private static final long PERIOD = 1_000_000_000L / 60;
  private static final InputEventType[] types = InputEventType.values();
  private final CampaignSession session;
  private final CampaignState state = (CampaignState) AppDriver.getInstance().getCurrentState();
  private final CampaignEngine engine = CampaignEngine.getInstance();
  private final CampaignCapture capture;
  private final PanelCommands panel;
  private final CampaignInput input;

  CampaignPlay(CampaignSession session) throws ReflectiveOperationException {
    this.session = session;
    capture = new CampaignCapture(state);
    panel = new PanelCommands();
    input = new CampaignInput();
  }

  static void launch(PilotLink link, ByteBuffer choice, Path journal) throws Exception {
    choice.getInt();
    long seed = choice.getLong();
    var character = new byte[choice.remaining()];
    choice.get(character);
    try (var log = journal == null ? null : Files.newBufferedWriter(journal)) {
      if (log != null) {
        log.write("N\t" + seed + "\t" + Base64.getEncoder().encodeToString(character) + "\n");
        log.flush();
      }
      System.out.println("Creating private sector seed=" + seed);
      var session = HeadlessAgent.startPlayerCampaign(seed, character, Path.of(".."));
      try (var pilot = new CampaignPlay(session)) {
        pilot.run(link, log);
      } finally {
        HeadlessAgent.finishCampaign();
      }
    }
  }

  @Override public void close() {
    input.close();
  }

  CampaignCapture.Camera camera() throws ReflectiveOperationException {
    return capture.camera(state);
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
    return session.frame(input.poll());
  }

  void controls(ByteBuffer b) throws ReflectiveOperationException, IOException {
    if (b.remaining() < 16 || b.getInt() != CAMPAIGN_INPUT || b.remaining() % 24 != 12)
      throw new IOException("Expected campaign controls");
    int flags = b.getInt(), px = b.getInt(), py = b.getInt();
    input.pointer(px, py, (flags & 16) != 0, (flags & 128) == 0);
    while (b.hasRemaining()) {
      var type = types[b.get()];
      int mods = b.get();
      char ch = b.getChar();
      int x = b.getInt(), y = b.getInt(), value = b.getInt(), dx = b.getInt(), dy = b.getInt();
      input.add(type, x, y, value, ch, dx, dy, (mods & 1) != 0, (mods & 2) != 0, (mods & 4) != 0, (mods & 8) != 0);
    }
  }

  private void run(PilotLink link, BufferedWriter log) throws Exception {
    long deadline = System.nanoTime();
    var snapshot = session.snapshot();
    var location = engine.getCurrentLocation();
    var lastStop = snapshot.stop();
    System.out.printf("Campaign ready seed=%s location=%s%n", engine.getSeedString(), location.getName());
    while (link.connected()) {
      int frame = snapshot.tick();
      if (engine.getCurrentLocation() != location) {
        link.changeScene();
        ShipMaterials.nextMission();
        location = engine.getCurrentLocation();
        System.out.printf("Campaign location frame=%d name=%s%n", frame, location.getName());
      }
      var camera = camera();
      if (log != null) log.write(frame(snapshot, camera) + "\n");
      capture.advance(engine, camera);
      var scene = capture.snapshot(engine, frame);
      link.sector(scene, panel.draw(state, engine), ShipMaterials::publish);
      if (frame == 0 || lastStop != snapshot.stop()) {
        System.out.printf("Campaign frame=%d time=%d stop=%s dialog=%s plugin=%s ships=%d%n", frame,
            snapshot.elapsedMs(), snapshot.stop(), snapshot.dialog(), snapshot.plugin(), scene.objects().size());
        lastStop = snapshot.stop();
      }
      deadline = Math.max(deadline + PERIOD, System.nanoTime() - PERIOD);
      while (link.connected() && System.nanoTime() < deadline) LockSupport.parkNanos(deadline - System.nanoTime());
      if (!link.connected()) break;
      // The next batch may start with a focus reset. Finish earlier actions first.
      if (link.poll() instanceof PilotLink.MissionAction action) {
        var command = action.command();
        if (log != null) {
          var bytes = new byte[command.remaining()];
          command.duplicate().get(bytes);
          log.write("I\t" + frame + "\t" + Base64.getEncoder().encodeToString(bytes) + "\n");
        }
        controls(command);
      }
      snapshot = advance();
    }
  }
}
