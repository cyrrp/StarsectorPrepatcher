import static com.starsector.prepatcher.headless.client.MissionProtocol.*;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.client.CombatSignals;
import com.starsector.prepatcher.headless.client.PilotLink;
import com.starsector.prepatcher.headless.client.PilotLink.Control;
import com.starsector.prepatcher.headless.core.CampaignCombat;
import com.starsector.prepatcher.headless.core.CampaignInput;
import com.starsector.prepatcher.headless.core.TitleClipboard;
import com.starsector.prepatcher.headless.core.TitleOwner;
import com.starsector.prepatcher.headless.core.CombatBackground;
import com.starsector.prepatcher.headless.core.CombatMission.Placement;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import com.starsector.prepatcher.headless.core.CombatSession;
import com.starsector.prepatcher.headless.core.FleetMission;
import com.starsector.prepatcher.headless.core.FleetOrders;
import com.starsector.prepatcher.headless.core.GameResources;
import com.starsector.prepatcher.headless.core.MissionSelection;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.HudCommands;
import com.starsector.prepatcher.headless.core.Instruments;
import com.starsector.prepatcher.headless.core.PanelCommands;
import com.starsector.prepatcher.headless.core.PilotSounds;
import com.starsector.prepatcher.headless.core.PilotStatuses;
import com.starsector.prepatcher.headless.core.ShipMaterials;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import com.starsector.prepatcher.headless.core.TextureCapture;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

/** Real-time host. Timing and transport are deliberately outside CombatSession. */
public final class Play {
  private static final long PERIOD = 1_000_000_000L / CombatSession.TICKS_PER_SECOND;
  private static final int ARENA = 8000;
  private final CombatSession battle;
  private final FleetMission mission;
  private int player, sequence;
  private final HudSnapshot hud;
  private final CampaignFlight campaign;
  private ShipAPI flagship;
  private final ShipAPI opponent;
  private final CombatSignals signals;
  private final PilotLink link;
  private final float minZoom, maxZoom;
  private final BufferedWriter log;
  private CombatView view;
  private CombatView.Ship ship;
  private Instruments deck;
  private boolean exiting, claim, ended, retreatAnnounced;

  Play(StandaloneBattle.Deployment deployment, CombatSignals signals, PilotLink link, BufferedWriter log)
      throws ReflectiveOperationException {
    this(deployment.session(), deployment.shipIds(), signals, link, log, null, null, null);
  }

  Play(CombatSession session, FleetMission mission, CombatSignals signals, PilotLink link, CampaignFlight campaign)
      throws ReflectiveOperationException {
    this(session, List.of(), signals, link, null, null, mission, campaign);
  }

  private Play(CombatSession session, List<Integer> ids, CombatSignals signals, PilotLink link,
      BufferedWriter log, HudSnapshot hud, FleetMission mission, CampaignFlight campaign) throws ReflectiveOperationException {
    this.campaign = campaign;
    this.mission = mission;
    this.hud = hud;
    battle = session;
    this.signals = signals;
    this.link = link;
    var settings = Global.getSettings();
    boolean devZoom = settings.isDevMode() && !settings.getBoolean("playtestingMode");
    minZoom = devZoom ? .5f : settings.getFloat("minCombatZoom");
    maxZoom = devZoom ? 4 : settings.getFloat("maxCombatZoom");
    this.log = log;
    if (mission == null) {
      player = ids.getFirst();
      battle.pilot(player);
      flagship = hud == null ? null : deployed(player);
    }
    opponent = mission == null && hud != null ? deployed(ids.get(1)) : null;
    update(HudCommands.Frame.EMPTY);
  }

  private static ShipAPI deployed(int id) {
    for (var ship : Global.getCombatEngine().getShips())
      if (CombatRegistry.registeredId(ship) == id) return ship;
    return null;
  }

  private ShipAPI contact() {
    var engine = Global.getCombatEngine();
    if (opponent == null || !opponent.isAlive() || !engine.isEntityInPlay(opponent)) return null;
    var fog = engine.getFogOfWar(flagship.getOriginalOwner());
    return fog == null || fog.isVisible(opponent) ? opponent : null;
  }

  static StandaloneBattle.Deployment deploy(StandaloneBattle scope, long seed, String player, String enemy,
      float distance, boolean textures) throws ReflectiveOperationException {
    return deploy(scope, seed, player, enemy, distance, textures, null);
  }

  static StandaloneBattle.Deployment deploy(StandaloneBattle scope, long seed, String player, String enemy,
      float distance, boolean textures, ByteBuffer variant) throws ReflectiveOperationException {
    var ships = List.of(new Placement(0, player, "A", 0, -distance * .5f, 90),
        new Placement(1, enemy, "B", 0, distance * .5f, 270));
    return scope.start(seed, ARENA, ships, textures, variant);
  }

  private static void label(ByteBuffer b, String text) {
    int pos = b.position();
    byte[] name = text.getBytes(StandardCharsets.UTF_8);
    b.put(name, 0, Math.min(31, name.length)).position(pos + 32);
  }

  private byte[] console() {
    int n = Math.min(10, deck.groups().size());
    var target = deck.target();
    var b = ByteBuffer.allocate(68 + 44 * n + (target == null ? 4 : 52) + (mission == null ? 16 : 32)).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(sequence).putInt(player).putFloat(deck.maxHP()).putFloat(deck.maxFlux()).putFloat(deck.hardFlux())
        .putFloat(deck.speed()).putFloat(Global.getCombatEngine().getMapWidth()).putInt(deck.selected()).putInt(n);
    label(b, deck.hull());
    for (var g : deck.groups().subList(0, n)) {
      b.putInt(g.ammo()).putFloat(g.ready()).putInt((g.auto() ? 1 : 0) | (g.disabled() ? 2 : 0));
      label(b, g.weapon());
    }
    if (target == null) b.putInt(0);
    else {
      b.putInt(target.id()).putFloat(target.maxHP()).putFloat(target.maxFlux()).putFloat(target.radius())
          .putInt((target.overloaded() ? 1 : 0) | (target.venting() ? 2 : 0));
      label(b, target.hull());
    }
    b.putInt(0x314d4143).putFloat(minZoom).putFloat(maxZoom).putInt((deck.largeHull() ? 1 : 0)
        | (deck.onTarget() ? 2 : 0) | (deck.autopilot() ? 4 : 0));
    if (mission != null) b.putInt(0x3150414d).putFloat(Global.getCombatEngine().getMapHeight())
        .putFloat(flagship.getLocation().x).putFloat(flagship.getLocation().y);
    return b.array();
  }

  private static byte[] overlay(List<HudCommands.Line> lines, byte[] panels) {
    if (lines.isEmpty()) return panels;
    int bytes = Math.multiplyExact(32, lines.size());
    var b = ByteBuffer.allocate(8 + bytes + (panels == null ? 0 : panels.length)).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(0x314e494c).putInt(bytes);
    for (var l : lines) b.putFloat(l.x()).putFloat(l.y()).putFloat(l.dx1()).putFloat(l.dy1())
        .putFloat(l.dx2()).putFloat(l.dy2()).putFloat(l.width()).putInt(l.rgba());
    if (panels != null) b.put(panels);
    return b.array();
  }

  private void instruments() {
    if (mission != null) {
      player = battle.followFlagship();
      flagship = Global.getCombatEngine().getPlayerShip();
    }
    deck = mission == null ? battle.instruments(player) : battle.flagshipInstruments();
  }

  private byte[] panel(List<HudCommands.Ripple> ripples) throws ReflectiveOperationException {
    if (campaign != null) return campaign.draw(view.elapsed(), ripples);
    if (hud == null || flagship == null) return null;
    return hud.capture(view.elapsed(), flagship, contact(), deck.target() == null ? 0 : deck.target().id(), ripples);
  }

  // The committed pose belongs to the last physics tick. While paused, sample only
  // the changed controls. No signals, interpolation history or material publication.
  private int shipFlags() {
    var ship = Global.getCombatEngine().getPlayerShip();
    return (ship.isPhased() ? 1 : 0) | (ship.getShield() != null && ship.getShield().isOn() ? 2 : 0);
  }

  private void refresh() throws ReflectiveOperationException {
    instruments();
    var panels = panel(List.of());
    if (link == null) return;
    link.instruments(shipFlags(), console(), panels);
  }

  private void update(HudCommands.Frame commands) throws ReflectiveOperationException {
    if (mission != null) {
      // CombatState.traverse does this before the next iteration. Checking orders may create
      // an idle order, so it belongs to the owner and replay, even without a display.
      var engine = CombatEngine.getInstance();
      if (!retreatAnnounced && engine.isEnemyInFullRetreat() && !engine.isSimulation()) {
        engine.getCombatUI().addMessage(0, "The enemy fleet is defeated. Press ESCAPE to end the battle at any time.");
        retreatAnnounced = true;
      }
    }
    instruments();
    view = battle.view();
    ship = null;
    for (var s : view.ships()) if (s.id() == player) ship = s;
    // A campaign panel may advance internal UI state even during a replay without a window.
    var panels = panel(commands.ripples());
    if (link == null) return;
    battle.events().forEach(signals::add);
    link.publish(signals.commit(view, CombatRandom.fingerprint()), console(), battle.appearance(commands.sprites()),
        overlay(commands.lines(), panels));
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
      if (link != null) PilotSounds.beginStep(view.getCenter().x, view.getCenter().y);
      var commands = HudCommands.capture(view.getLLX(), view.getLLY(), view.getViewMult(), () -> ui.fly(battle, events));
      update(commands);
    }
  }

  void step(Control c) throws ReflectiveOperationException, IOException {
    sequence = c.sequence();
    byte[] edges = c.edges();
    if (c.paused()) {
      battle.pausedInput(c.held(), edges, c.x(), c.y(), c.llx(), c.lly(), c.zoom());
      refresh();
    } else {
      HudCommands.Step advance = () -> battle.fly(c.held(), edges, c.x(), c.y(), c.llx(), c.lly(), c.zoom());
      if (link == null) {
        advance.run();
        update(HudCommands.Frame.EMPTY);
      } else {
        PilotSounds.beginStep(c.llx() + 512 * c.zoom(), c.lly() + 384 * c.zoom());
        update(HudCommands.capture(c.llx(), c.lly(), c.zoom(), advance));
      }
    }
    if (log != null) {
      var t = deck.target();
      log.write(battle.tick() + "\t" + sequence + "\t" + c.held() + "\t" + c.pressed() + "\t"
          + (c.paused() ? "I" : "P") + java.util.HexFormat.of().formatHex(edges) + "\t" + c.x()
          + "\t" + c.y() + "\t" + deck.selected() + "\t" + view.shots().size() + "\t" + view.beams().size() + "\t"
          + shipState(c.paused())
          + "\t" + Long.toHexString(CombatRandom.fingerprint()) + "\t"
          + (t == null ? "-" : t.id() + "," + t.overloaded() + "," + t.venting())
          + (c.zoom() == 0 ? "" : "\t" + c.llx() + "\t" + c.lly() + "\t" + c.zoom()) + "\n");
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

  // Mission commands occur between ticks, including on pause. Keep them in their
  // original order in the same journal as applied physical input.
  private static void record(BufferedWriter log, int tick, ByteBuffer command) throws IOException {
    if (log == null) return;
    log.write(journal(tick, "M", command));
  }

  static String journal(int tick, String tag, ByteBuffer command) {
    var bytes = java.util.Base64.getEncoder().encode(command.duplicate());
    return tick + "\t" + tag + "\t" + StandardCharsets.US_ASCII.decode(bytes) + "\n";
  }

  static MissionSelection selection(ByteBuffer command) throws IOException {
    if (command.getInt() != SELECT) throw new IOException("Expected a mission");
    return MissionSelection.decode(command);
  }

  static Play replay(FleetMission mission, CombatSession session, BufferedWriter log) throws ReflectiveOperationException {
    return new Play(session, List.of(), null, null, log, null, mission, null);
  }

  void action(ByteBuffer command) throws IOException, ReflectiveOperationException {
    var engine = CombatEngine.getInstance();
    int action = command.getInt(command.position());
    if (action == WINDOW) {
      resize(command);
      return;
    }
    if (action == ORDERS) {
      command.getInt();
      FleetOrders.apply(command);
    } else if (action == DEPLOY) {
      deploy(mission, command);
    } else {
      if (command.remaining() != 4) throw new IOException("Unexpected mission data");
      switch (action) {
        case ASK_EXIT -> {
          exiting = true;
          claim = engine.isEnemyInFullRetreat();
        }
        case DISMISS -> exiting = false;
        case END -> {
          if (!exiting) throw new IOException("No open exit dialog");
          if (claim) engine.setSideWithShipsDeployed(0);
          ended = true;
        }
        default -> throw new IOException("Unexpected mission action " + action);
      }
      return;
    }
    // The fleet and its reserve change even when no physics tick may run.
    refresh();
  }

  boolean finished() {
    return mission != null && (ended || CombatEngine.getInstance().isCombatOver());
  }

  private void run() throws ReflectiveOperationException, IOException {
    boolean paused = true;
    long next = System.nanoTime();
    link.acknowledge(0, 0, true);
    for (;;) {
      long wait = next - System.nanoTime();
      if (!paused && wait > 0) {
        LockSupport.parkNanos(wait);
        continue;
      }
      var input = link.poll();
      if (input == null) break;
      if (input instanceof PilotLink.MissionAction a) {
        record(log, battle.tick(), a.command());
        action(a.command());
        continue;
      }
      var c = (Control) input;
      long now = System.nanoTime();
      boolean stop = exiting || c.paused() || now - c.received() > 1_000_000_000L;
      if (stop != paused) {
        paused = stop;
        link.acknowledge(c.sequence(), battle.tick(), paused);
        next = now;
      }
      if (paused) {
        if (!exiting && c.paused() && c.hasEvents()) step(c);
        else LockSupport.parkNanos(100_000_000);
        continue;
      }
      step(c);
      // A stalled machine may catch up by at most two steps. The engine step is always 1/60.
      next = Math.max(next + PERIOD, now - PERIOD);
    }
    System.out.printf("Pilot tick=%d player=%d rng=%016x%n", battle.tick(), player, CombatRandom.fingerprint());
  }

  static void deploy(FleetMission mission, ByteBuffer command) throws ReflectiveOperationException, IOException {
    if (command.getInt() != DEPLOY || command.remaining() % 8 != 0) throw new IOException("Expected deployment");
    var entries = new java.util.ArrayList<FleetMission.Entry>();
    while (command.hasRemaining()) {
      int slot = command.getInt();
      String edge = switch (command.getInt()) {
        case 0 -> "";
        case 1 -> "LEFT";
        case 2 -> "RIGHT";
        default -> throw new IOException("Invalid entry direction");
      };
      entries.add(new FleetMission.Entry(slot, edge));
    }
    if (entries.isEmpty()) mission.closeDeployment();
    else mission.deploy(entries);
    System.out.printf("Deployed %s reserve=%d%n", entries, CombatEngine.getInstance().getPlayerFleetManager().getReserves().size());
  }

  static void resize(ByteBuffer size) throws ReflectiveOperationException {
    var ui = (com.fs.starfarer.combat.CombatState) CombatEngine.getInstance().getCombatUI();
    GameResources.resize(ui, size.getInt(4), size.getInt(8));
  }

  private static void recordSelection(BufferedWriter log, MissionSelection plan) throws IOException {
    log.write("0\t" + windowRecord());
    var body = plan.encode();
    record(log, 0, packet(SELECT, body.remaining()).put(body).flip());
  }

  static String windowRecord() {
    var settings = Global.getSettings();
    int units = PanelCommands.textureUnits();
    return "W\t" + (int) settings.getScreenWidth() + "\t" + (int) settings.getScreenHeight()
        + (units == 0 ? "" : "\t" + units) + "\n";
  }

  // Sample after loading. Retain any earlier resizes in the same initial input,
  // so neither live play nor replay has to advance a frame to reach the sample.
  static ByteBuffer panelInfo(PilotLink link) throws IOException {
    link.dialog(signal(PANEL_INFO));
    var sizes = new java.util.ArrayList<ByteBuffer>();
    for (ByteBuffer display; (display = link.awaitAction()) != null;) {
      if (display.getInt(0) == WINDOW) {
        sizes.add(display.position(4));
        continue;
      }
      if (display.remaining() != 20 || display.getInt(0) != PANEL_INFO)
        throw new IOException("Expected panel window state");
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
  private static TitleOwner.Choice title(PilotLink link, long seed, ByteBuffer resume, CreationJournal creation)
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
      var menu = new TitleOwner(new PanelCommands(), creation == null ? null : creation::begin);
      scene.attach(menu);
      if (error != null) menu.loadError(error);
      link.nebula(CombatBackground.nebula());
      TitleOwner.Choice result = null;
      try {
        var display = panelInfo(link);
        if (display == null) return null;
        pointer(input, display);
        while (display.hasRemaining()) menu.resize(display.getInt(), display.getInt());
        long deadline = System.nanoTime();
        while (link.connected() && result == null) {
          var command = CampaignPlay.poll(link, CAMPAIGN_INPUT);
          if (creation != null) creation.input(command);
          if (command != null) CreationJournal.controls(input, menu, command);
          // TitleScreenState traverses the screen before processing input and advancing the demo.
          var panel = menu.draw();
          var shot = scene.snapshot();
          shot.events().forEach(signals::add);
          link.title(signals.commit(shot.view(), shot.fingerprint()), shot.appearance(), shot.sky(),
              shot.x(), shot.y(), shot.width(), shot.height(), panel);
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

  private static boolean launch(String[] args) throws Exception {
    long seed = Long.parseLong(args[0]);
    float distance = Float.parseFloat(args[3]);
    var out = Path.of("../output");
    var textures = args.length > 5 && args[5].equals("compact") ? null : out.resolve("textures");
    String mode = args.length > 7 ? args[7] : "";
    ShipMaterials.select(textures == null);
    boolean fullGame = mode.equals("--game");
    boolean restart = false;
    try (var log = Boolean.parseBoolean(args[4]) ? Files.newBufferedWriter(out.resolve("pilot.tsv"),
            java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND) : null;
        var window = args.length <= 6 ? null : "--local-ui".equals(args[6])
            ? PilotLink.accept(out.resolve("play.sock"), textures, Play::materials, fullGame)
            : PilotLink.launch(Path.of(args[6]), textures, Play::materials, mode)) {
      ByteBuffer resume = null;
      if (window != null) {
        var size = window.awaitAction();
        if (size != null && size.getInt(0) == RESUME) {
          resume = size.position(4);
          size = window.awaitAction();
        }
        if (size == null) return false;
        if (size.getInt(0) != WINDOW) throw new IOException("Expected initial client dimensions");
        GameResources.initialWindow(size.getInt(4), size.getInt(8));
      }
      var order = Files.readAllLines(Path.of("../order.txt"));
      if (fullGame) {
        HeadlessAgent.loadMenu(order);
        Files.deleteIfExists(out.resolve("play.sock"));
      } else HeadlessAgent.loadPilot(order);
      if (window != null && !window.connected()) return false;
      if (window != null) window.audio((int) com.fs.starfarer.settings.StarfarerSettings.ö00000("maxFXSources"));
      if (textures != null) TextureCapture.publishLive(textures);
      if (fullGame) {
        TextureCapture.stream(window::image);
        while (window.connected()) {
          var creation = log == null ? null : new CreationJournal(seed);
          var request = title(window, seed, resume, creation);
          resume = null;
          if (request == null) break;
          // Finish the last POS2 even when the next scene is application exit.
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
      } else {
        if (window != null && log != null) log.write("0\t" + windowRecord());
        try (var scope = StandaloneBattle.open(); var signals = new CombatSignals(new CombatSeeds(seed, 1))) {
          var hud = mode.equals("--hud") ? new HudSnapshot(false) : null;
          if (hud != null) PilotStatuses.listen(hud::maintain);
          var deployment = deploy(scope, seed, args[1], args[2], distance, true);
          System.out.printf("Pilot ready seed=%d player=%s opponent=%s%n", seed, args[1], args[2]);
          try (var peer = window == null ? PilotLink.accept(out.resolve("play.sock"), textures, Play::materials) : null) {
            var link = window != null ? window : peer;
            if (peer != null) peer.audio((int) com.fs.starfarer.settings.StarfarerSettings.ö00000("maxFXSources"));
            if (textures == null) TextureCapture.stream(link::image);
            link.background(CombatBackground.snapshot());
            PilotSounds.listen(link::effect);
            try {
              new Play(deployment.session(), deployment.shipIds(), signals, link, log, hud, null, null).run();
            } finally {
              PilotSounds.listen(null);
            }
          }
        } finally {
          PilotStatuses.listen(null);
        }
      }
    }
    HeadlessAgent.check();
    if (textures == null) ShipMaterials.finishStream();
    else TextureCapture.export(textures);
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
