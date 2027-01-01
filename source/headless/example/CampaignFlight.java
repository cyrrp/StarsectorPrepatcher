import static com.starsector.prepatcher.headless.client.MissionProtocol.*;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.client.CombatSignals;
import com.starsector.prepatcher.headless.client.PilotLink;
import com.starsector.prepatcher.headless.core.CampaignCombat;
import com.starsector.prepatcher.headless.core.CampaignInput;
import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.core.CombatBackground;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.CombatSession;
import com.starsector.prepatcher.headless.core.FleetMission;
import com.starsector.prepatcher.headless.core.FleetOrders;
import com.starsector.prepatcher.headless.core.HudCommands;
import com.starsector.prepatcher.headless.core.PanelCommands;
import com.starsector.prepatcher.headless.core.PilotControls;
import com.starsector.prepatcher.headless.core.PilotSounds;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Base64;
import java.util.List;

/** A single engagement inside the active sector. Playback drives the same device, widgets and simulation. */
final class CampaignFlight implements CampaignSession.Flight {
  static final class Stopped extends Exception {
    private static final long serialVersionUID = 1L;
    Stopped(String reason) { super(reason); }
  }

  private final PilotLink link;
  private final PanelCommands panel;
  private final BufferedWriter log;
  private final BufferedReader replay;
  private final String header;
  private final HudSnapshot.Ripples ripples = new HudSnapshot.Ripples();
  private CampaignCombat ui;

  CampaignFlight(PilotLink link, PanelCommands panel, BufferedWriter log, BufferedReader replay, String header) {
    this.link = link;
    this.panel = panel;
    this.log = log;
    this.replay = replay;
    this.header = header;
  }

  private void check(String actual, String expected) throws java.io.IOException {
    if (replay != null && !actual.equals(expected))
      throw new AssertionError("Campaign battle divergence\nrecorded " + expected + "\nreplayed " + actual);
    if (log != null) {
      log.write(actual + "\n");
      log.flush();
    }
  }

  private int flags() {
    return (ui.paused() ? 1 : 0) | (ui.map() ? 2 : 0) | (ui.dialog() ? 4 : 0)
        | (ui.opening() ? 8 : 0) | (ui.finished() ? 16 : 0) | (ui.quitToTitle() ? 32 : 0);
  }

  byte[] draw(float elapsed, List<HudCommands.Ripple> arrivals) throws ReflectiveOperationException {
    var commands = ui.draw(panel);
    if (link == null) return null;
    ripples.advance(elapsed, arrivals);
    var video = ui.video();
    var tutorial = ui.tutorial();
    boolean distort = !ui.dialog() && (!ui.map() || video != null && video.active());
    int length = commands.remaining() + 8 + (distort ? ripples.bytes() : 0)
        + (video == null ? 0 : 12) + (tutorial == null ? 0 : 8);
    var packet = ByteBuffer.allocate(length + 8).order(ByteOrder.LITTLE_ENDIAN);
    int pan = tutorial == null ? 0 : tutorial.shouldTurnOffMousePan() ? 512 : 256;
    packet.putInt(COMBAT_PANEL).putInt(length).putInt(flags() | pan | (video == null ? 0 : video.active() ? 64 : 128));
    if (video != null) packet.putInt(video.source()).putFloat(video.x()).putFloat(video.y());
    // Keep the cursor and the widget's hover decision on the same input frame.
    if (tutorial != null) packet.putFloat(PilotControls.x()).putFloat(PilotControls.y());
    packet.putInt(commands.remaining()).put(commands);
    if (distort) ripples.write(packet);
    return packet.array();
  }

  private String deployment(CombatEngine engine, Play flight) {
    var result = new StringBuilder(flight == null ? "-" : flight.pilotState(ui));
    for (int side = 0; side < 2; side++) {
      result.append('/');
      for (var unit : engine.getFleetManager(side).getDeployed())
        if (!unit.isFighterWing()) result.append(FleetOrders.slot(unit)).append(',');
    }
    return result.toString();
  }

  @Override public void run(long seed, FleetMission mission) throws Exception {
    boolean samplePointer = replay == null || ("B2\t" + seed).equals(header);
    check((samplePointer ? "B2\t" : "B\t") + seed, header);
    System.out.printf("Campaign battle seed=%d deploy=%b%n", seed, mission.awaitingDeployment());
    try (var input = new CampaignInput(samplePointer); var signals = new CombatSignals(new CombatSeeds(seed, 1))) {
      if (link != null) {
        link.nebula(CombatBackground.nebula());
        link.background(CombatBackground.snapshot());
        PilotSounds.listen(link::effect);
        PilotControls.onCenter(() -> link.dialog(signal(CENTER_CURSOR)));
      }
      ui = new CampaignCombat(mission);
      if (link != null && ui.tutorial() != null) link.dialog(signal(CENTER_CURSOR));
      var engine = CombatEngine.getInstance();
      var view = engine.getViewport();
      var position = engine.getPlayerShip().getLocation();
      var settings = Global.getSettings();
      float width = settings.getScreenWidth(), height = settings.getScreenHeight();
      view.set(position.x - width / 2, position.y - height / 2, width, height);
      view.setViewMult(1f);
      long deadline = System.nanoTime();
      CombatSession session = null;
      Play flight = null;
      boolean legacy = false;
      for (int frame = 0; ; ++frame) {
        String row = null, encoded = "-";
        ByteBuffer packet;
        if (replay != null) {
          row = replay.readLine();
          if (row == null) throw new Stopped("Recorded battle stopped at frame " + frame);
          if (frame == 0) {
            legacy = row.split("\t", -1).length == 7;
            if (legacy) System.err.println("Legacy combat journal: controls and deployment cannot be verified");
          }
          encoded = row.substring(row.lastIndexOf('\t') + 1);
          packet = encoded.equals("-") ? null
              : ByteBuffer.wrap(Base64.getDecoder().decode(encoded)).order(ByteOrder.LITTLE_ENDIAN);
        } else {
          if (!link.connected()) throw new Stopped("Window closed during campaign battle");
          if (frame == 0) {
            packet = Play.panelInfo(link);
            if (packet == null) throw new Stopped("Window closed during deployment");
            deadline = System.nanoTime();
          } else packet = CampaignPlay.poll(link, CAMPAIGN_FLIGHT);
          if (log != null && packet != null) {
            var bytes = new byte[packet.remaining()];
            packet.duplicate().get(bytes);
            encoded = Base64.getEncoder().encodeToString(bytes);
          }
        }
        if (packet != null && (packet.getInt(0) == WINDOW || packet.getInt(0) == PANEL_INFO)) {
          if (packet.getInt(0) == WINDOW) packet.position(4);
          else if (frame == 0) Play.pointer(input, packet);
          else throw new IllegalArgumentException("Unexpected window sample after deployment");
          var center = view.getCenter();
          float z = view.getViewMult();
          while (packet.hasRemaining()) ui.resize(packet.getInt(), packet.getInt());
          width = settings.getScreenWidth();
          height = settings.getScreenHeight();
          view.set(center.x - width*z/2, center.y - height*z/2, width*z, height*z);
          view.setViewMult(z);
        } else if (packet != null) {
          CampaignPlay.controls(input, packet, CAMPAIGN_FLIGHT);
          float x = packet.getFloat(16), y = packet.getFloat(20), z = packet.getFloat(24) / height;
          if (!(z >= .01f && z <= 1000 && Math.abs(x) <= 1_000_000 && Math.abs(y) <= 1_000_000))
            throw new IllegalArgumentException("Invalid combat viewport");
          view.set(x - width*z/2, y - height*z/2, width*z, height*z);
          view.setViewMult(z);
        }
        var events = input.poll();
        if (!PilotControls.activeWindow()) engine.setPaused(true);
        ui.advance(events, 1f / CombatSession.TICKS_PER_SECOND);
        if (!ui.finished()) {
          if (ui.opening()) {
            var data = draw(0, List.of());
            if (link != null) link.deployment(data);
          } else if (flight == null) {
            session = mission.start(true);
            if (ui.paused() && events.stream().anyMatch(e -> !e.isConsumed())) ui.fly(session, events);
            flight = new Play(session, mission, signals, link, this);
            System.out.printf("Campaign pilot ready ship=%s map=%b paused=%b%n",
                engine.getPlayerShip().getName(), ui.map(), ui.paused());
          } else flight.fly(ui, events);
        }
        int tick = session == null ? -1 : session.tick();
        if (log != null || replay != null) {
          var ship = engine.getPlayerShip();
          check("C\t" + frame + "\t" + tick + "\t" + flags() + "\t" + Long.toHexString(CombatRandom.fingerprint())
              + "\t" + ship.getLocation().x + "," + ship.getLocation().y + "," + ship.getHitpoints()
              + (legacy ? "" : "\t" + deployment(engine, flight)) + "\t" + encoded, row);
        }
        if (ui.quitToTitle()) throw new Stopped("Campaign exit confirmed in battle");
        if (ui.finished()) {
          if (ui.standalone() && ui.tutorial() == null && (log != null || replay != null)) {
            var report = HudSnapshot.results(engine.getResults());
            check(Play.journal(tick, "R", report).stripTrailing(), replay == null ? null : replay.readLine());
          }
          System.out.printf("Engagement ended tick=%d frame=%d%n", tick, frame);
          return;
        }
        if (link != null) deadline = CampaignPlay.pace(link, deadline);
      }
    } finally {
      PilotControls.onCenter(null);
      PilotSounds.listen(null);
    }
  }
}
