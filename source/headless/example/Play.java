import static com.starsector.prepatcher.headless.client.MissionProtocol.*;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.client.CombatSignals;
import com.starsector.prepatcher.headless.client.PilotLink;
import com.starsector.prepatcher.headless.core.CampaignCombat;
import com.starsector.prepatcher.headless.core.CampaignInput;
import com.starsector.prepatcher.headless.core.TitleClipboard;
import com.starsector.prepatcher.headless.core.TitleOwner;
import com.starsector.prepatcher.headless.core.CombatBackground;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.CombatSession;
import com.starsector.prepatcher.headless.core.GameResources;
import com.starsector.prepatcher.headless.core.MissionSelection;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.HudCommands;
import com.starsector.prepatcher.headless.core.Instruments;
import com.starsector.prepatcher.headless.core.LiveTerrain;
import com.starsector.prepatcher.headless.core.LoadingScreen;
import com.starsector.prepatcher.headless.core.PanelCommands;
import com.starsector.prepatcher.headless.core.PanelFiles;
import com.starsector.prepatcher.headless.core.ShipMaterials;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import com.starsector.prepatcher.headless.core.StartupDevice;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Real-time host. Timing and transport are deliberately outside CombatSession. */
public final class Play {
  private final CombatSession battle;
  private final LiveTerrain terrain = new LiveTerrain();
  private int player;
  private final CampaignFlight campaign;
  private final CombatSignals signals;
  private final PilotLink link;
  private final float minZoom, maxZoom;
  private CombatView view;
  private CombatView.Ship ship;
  private Instruments deck;
  private boolean retreatAnnounced;

  Play(CombatSession session, CombatSignals signals, PilotLink link, CampaignFlight campaign)
      throws ReflectiveOperationException {
    this.campaign = campaign;
    battle = session;
    this.signals = signals;
    this.link = link;
    var settings = Global.getSettings();
    boolean devZoom = settings.isDevMode() && !settings.getBoolean("playtestingMode");
    minZoom = devZoom ? .5f : settings.getFloat("minCombatZoom");
    maxZoom = devZoom ? 4 : settings.getFloat("maxCombatZoom");
    update(HudCommands.Frame.EMPTY);
  }

  // The stock panel owns the instruments. The window needs only the camera anchors.
  private byte[] camera() {
    var engine = Global.getCombatEngine();
    var at = engine.getPlayerShip().getLocation();
    var b = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(0x324d4143).putInt(player).putInt(deck.target() == null ? 0 : deck.target().id())
        .putFloat(minZoom).putFloat(maxZoom).putInt((deck.largeHull() ? 1 : 0) | (deck.onTarget() ? 2 : 0))
        .putFloat(engine.getMapWidth()).putFloat(engine.getMapHeight()).putFloat(at.x).putFloat(at.y);
    return b.array();
  }

  private void instruments() {
    player = battle.followFlagship();
    deck = battle.flagshipInstruments();
  }

  // The committed pose belongs to the last physics tick. While paused, sample only
  // the changed controls. No signals, interpolation history or material publication.
  private int shipFlags() {
    var ship = Global.getCombatEngine().getPlayerShip();
    return (ship.isPhased() ? 1 : 0) | (ship.getShield() != null && ship.getShield().isOn() ? 2 : 0);
  }

  private void refresh() throws ReflectiveOperationException {
    instruments();
    var panels = campaign.draw(view.elapsed(), HudCommands.Frame.EMPTY);
    if (link == null) return;
    link.instruments(camera(), panels);
  }

  private void update(HudCommands.Frame commands) throws ReflectiveOperationException {
    // CombatState.traverse does this before the next iteration. Checking orders may create
    // an idle order, so it belongs to the owner and replay, even without a display.
    var engine = CombatEngine.getInstance();
    if (!retreatAnnounced && engine.isEnemyInFullRetreat() && !engine.isSimulation()) {
      engine.getCombatUI().addMessage(0, "The enemy fleet is defeated. Press ESCAPE to end the battle at any time.");
      retreatAnnounced = true;
    }
    instruments();
    view = battle.view();
    ship = null;
    for (var s : view.ships()) if (s.id() == player) ship = s;
    // A campaign panel may advance internal UI state even during a replay without a window.
    var panels = campaign.draw(view.elapsed(), commands);
    if (link == null) return;
    battle.events().forEach(signals::add);
    var frame = signals.commit(view, CombatRandom.fingerprint());
    var camera = camera();
    var art = terrain.capture(() -> battle.appearance(commands.sprites()));
    link.publish(frame, camera, art, terrain.keys(), panels);
  }

  String pilotState(CampaignCombat ui) {
    var target = deck.target();
    var state = player + "," + (target == null ? 0 : target.id()) + "," + (deck.autopilot() ? 1 : 0) + "," + deck.selected();
    if (!ui.standalone()) return state;
    return state + "," + view.shots().size() + "," + view.beams().size() + "," + shipState(ui.paused())
        + (target == null ? "" : "," + target.overloaded() + "," + target.venting());
  }

  /** RC10 already processed the campaign war room. Send only remaining events to the same ship. */
  void fly(CampaignCombat ui, List<InputEventAPI> events) throws ReflectiveOperationException {
    if (ui.paused()) {
      ui.fly(battle, events);
      refresh();
    } else {
      var view = CombatEngine.getInstance().getViewport();
      var commands = HudCommands.capture(view.getLLX(), view.getLLY(), view.getViewMult(), () -> ui.fly(battle, events));
      update(commands);
    }
  }

  private String shipState(boolean paused) {
    if (!paused) return ship == null ? "-"
        : ship.x() + "," + ship.y() + "," + ship.facing() + "," + ship.hp() + "," + ship.flux() + ","
            + ship.shieldOn() + "," + ship.phased();
    int auto = 0;
    for (var group : deck.groups()) auto = (auto << 1) | (group.auto() ? 1 : 0);
    return player + "," + shipFlags() + "," + deck.autopilot() + "," + deck.onTarget() + "," + auto;
  }

  static String journal(int tick, String tag, ByteBuffer command) {
    var bytes = java.util.Base64.getEncoder().encode(command.duplicate());
    return tick + "\t" + tag + "\t" + StandardCharsets.US_ASCII.decode(bytes) + "\n";
  }

  static MissionSelection selection(ByteBuffer command) throws IOException {
    if (command.getInt() != SELECT) throw new IOException("Expected a mission");
    return MissionSelection.decode(command);
  }

  private static void recordSelection(BufferedWriter log, MissionSelection plan) throws IOException {
    log.write("0\t" + windowRecord());
    var body = plan.encode();
    log.write(journal(0, "M", packet(SELECT, body.remaining()).put(body).flip()));
  }

  static String windowRecord() {
    var settings = Global.getSettings();
    return "W\t" + (int) settings.getScreenWidth() + "\t" + (int) settings.getScreenHeight()
        + "\t" + PanelCommands.textureUnits() + "\t" + PanelCommands.attributeLimit() + "\n";
  }

  // Sample after loading. Retain any earlier resizes in the same initial input,
  // so neither live play nor replay has to advance a frame to reach the sample.
  static ByteBuffer panelInfo(PilotLink link, ByteBuffer request) throws IOException {
    link.dialog(request);
    var sizes = new java.util.ArrayList<ByteBuffer>();
    for (ByteBuffer display; (display = link.awaitAction()) != null;) {
      if (display.getInt(0) == WINDOW) {
        sizes.add(display.position(4));
        continue;
      }
      if (display.getInt(0) == CAMPAIGN_INPUT || display.getInt(0) == CAMPAIGN_FLIGHT) continue;
      if (display.remaining() != 24 || display.getInt(0) != PANEL_INFO || display.getInt(20) < 0)
        throw new IOException("Expected panel window state");
      PanelCommands.attributeLimit(display.getInt(20));
      display.limit(20); // The window record carries the limit. Keep the battle input and resize pairs unchanged.
      if (sizes.isEmpty()) return display;
      var sample = packet(PANEL_INFO, 16 + 8 * sizes.size()).put(display.position(4));
      for (var size : sizes) sample.put(size);
      return sample.flip();
    }
    return null;
  }

  static void pointer(CampaignInput input, ByteBuffer sample) throws ReflectiveOperationException {
    PanelCommands.textureUnits(sample.getInt(4));
    input.pointer(sample.getInt(12), sample.getInt(16), false, sample.getInt(8) != 0);
    sample.position(20);
  }

  @SuppressWarnings("try")
  private static TitleOwner.Choice title(PilotLink link, long seed, ByteBuffer resume, CreationJournal creation, boolean showRates)
      throws Exception {
    String error = null;
    if (resume != null) {
      int action = resume.getInt();
      if (action != RESTART && action != LOAD_ERROR) throw new IOException("Unexpected transition to title");
      TitleOwner.restore(text(resume), resume.getInt() != 0);
      if (action == LOAD_ERROR) error = StandardCharsets.UTF_8.decode(resume).toString();
    }
    try (var input = new CampaignInput(); var scope = StandaloneBattle.open();
        var signals = new CombatSignals(new CombatSeeds(seed, 1))) {
      input.bind();
      var scene = scope.title(seed);
      var terrain = new LiveTerrain();
      var menu = new TitleOwner(new PanelCommands(), creation == null ? null : creation::begin);
      scene.attach(menu);
      if (error != null) menu.loadError(error);
      link.nebula(CombatBackground.nebula());
      TitleOwner.Choice result = null;
      try {
        var display = panelInfo(link, packet(PANEL_INFO, 4).putInt(showRates ? 1 : 0).flip());
        if (display == null) return null;
        pointer(input, display);
        while (display.hasRemaining()) menu.resize(display.getInt(), display.getInt());
        long deadline = System.nanoTime();
        while (link.inputOpen() && result == null) {
          var command = CampaignPlay.poll(link, CAMPAIGN_INPUT);
          if (creation != null) creation.input(command);
          if (command != null) CreationJournal.controls(input, menu, command);
          // TitleScreenState traverses the screen before processing input and advancing the demo.
          var panel = menu.draw();
          var shot = terrain.capture(scene::snapshot);
          shot.events().forEach(signals::add);
          link.title(signals.commit(shot.view(), shot.fingerprint()), shot.appearance(), terrain.keys(),
              shot.sky(), shot.x(), shot.y(), shot.width(), shot.height(), panel);
          var events = input.poll();
          try (var paste = new TitleClipboard(events, link::paste)) {
            result = scene.step(menu, events, 1f / CombatSession.TICKS_PER_SECOND);
          }
          deadline = CampaignPlay.pace(link, deadline);
        }
      } finally {
        menu.clearMenu(result instanceof TitleOwner.NewGame || result instanceof TitleOwner.Load);
      }
      return result;
    }
  }

  private static PilotLink.Materials materials() {
    return ShipMaterials.frame()::combat;
  }

  private static java.util.function.Function<ByteBuffer, PilotLink.PanelMaterials> panelFiles() {
    var files = new PanelFiles();
    return commands -> {
      var frame = files.capture(commands);
      return sender -> frame.publish(sender::panelImage);
    };
  }

  private static boolean launch(String[] args) throws Exception {
    long seed = Long.parseLong(args[0]);
    var out = Path.of("../output");
    ShipMaterials.select(true);
    boolean restart = false;
    try (var log = Boolean.parseBoolean(args[1]) ? Files.newBufferedWriter(out.resolve("pilot.tsv"),
            java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND) : null;
        var window = PilotLink.accept(out.resolve("play.sock"), Play::materials, panelFiles())) {
      boolean continued = log != null && Files.size(out.resolve("pilot.tsv")) != 0;
      ByteBuffer resume = null;
      var size = window.awaitAction();
      if (size != null && size.getInt(0) == RESUME) {
        resume = size.position(4);
        size = window.awaitAction();
      }
      if (size == null) return false;
      if (size.getInt(0) != WINDOW) throw new IOException("Expected initial client dimensions");
      GameResources.initialWindow(size.getInt(4), size.getInt(8));
      var order = Files.readAllLines(Path.of("../order.txt"));
      var screen = new LoadingScreen(window::image,
          sprites -> window.loading(sprites, ShipMaterials.frame()::overlays));
      ScopedValue.where(StartupDevice.SCREEN, screen).call(() -> {
        HeadlessAgent.loadMenu(order, window.stereo());
        return null;
      });
      // Capture the modded setting before TitleOwner suppresses the engine's own meter.
      boolean showRates = Global.getSettings().getBoolean("renderVersionAndIdle");
      if (showRates) window.rates(new PanelCommands().rates());
      Files.deleteIfExists(out.resolve("play.sock"));
      if (!window.connected()) return false;
      while (window.connected()) {
        var creation = log == null ? null : new CreationJournal(seed);
        var request = title(window, seed, resume, creation, showRates);
        resume = null;
        if (request == null || !window.connected()) break;
        // Finish the last POS3 even when the next scene is application exit.
        window.changeScene();
        if (request == TitleOwner.Exit.INSTANCE) {
          window.finishMenu();
          break;
        }
        ShipMaterials.nextMission();
        if (!(request instanceof TitleOwner.Briefing selected)) {
          restart = CampaignPlay.launch(window, request, creation, log == null ? null : out.resolve("campaign.tsv"));
          break;
        }
        var plan = selected.mission();
        if (continued) {
          log.write("0\tOWNER\n");
          continued = false;
        }
        if (log != null && plan.tutorial() == null) recordSelection(log, plan);
        try (var scope = StandaloneBattle.open()) {
          var mission = scope.mission(seed, plan);
          var engine = CombatEngine.getInstance();
          // The tutorial has no briefing. RC10 rolls the ship names inside its factory.
          if (plan.tutorial() != null) {
            plan = plan.withTutorialRoster(engine);
            if (log != null) recordSelection(log, plan);
          }
          engine.setStateToReturnTo(com.fs.starfarer.title.TitleScreenState.STATE_ID);
          System.out.printf("Mission ready id=%s player=%d enemy=%d deploy=%b%n",
              plan.id(), plan.player().size(), plan.enemy().size(), mission.awaitingDeployment());
          new CampaignFlight(window, new PanelCommands(),
              log, null, null).run(seed, mission);
        } catch (CampaignFlight.Stopped stopped) {
          System.out.println(stopped.getMessage());
          break;
        }
        window.changeScene();
        ShipMaterials.nextMission();
      }
    } finally {
      com.starsector.prepatcher.headless.core.GameAudio.stop();
    }
    HeadlessAgent.check();
    ShipMaterials.finishStream();
    return restart;
  }

  public static void main(String[] args) {
    try {
      // The desktop controller keeps the window, panel and private directory alive.
      System.exit(launch(args) ? 42 : 0);
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
  }
}
