import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.client.CombatSignals;
import com.starsector.prepatcher.headless.client.PilotLink;
import com.starsector.prepatcher.headless.client.PilotLink.Control;
import com.starsector.prepatcher.headless.core.CombatBackground;
import com.starsector.prepatcher.headless.core.CombatMission.Placement;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import com.starsector.prepatcher.headless.core.CombatSession;
import com.starsector.prepatcher.headless.core.GameResources;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.HudCommands;
import com.starsector.prepatcher.headless.core.Instruments;
import com.starsector.prepatcher.headless.core.PilotSounds;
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
  private final int player;
  private final HudSnapshot hud;
  private final ShipAPI flagship, opponent;
  private final CombatSignals signals;
  private final PilotLink link;
  private final float minZoom, maxZoom;
  private final BufferedWriter log;
  private CombatView view;
  private CombatView.Ship ship;
  private Instruments deck;

  Play(StandaloneBattle.Deployment deployment, CombatSignals signals, PilotLink link, BufferedWriter log) {
    this(deployment, signals, link, log, null);
  }

  private Play(StandaloneBattle.Deployment deployment, CombatSignals signals, PilotLink link, BufferedWriter log,
      HudSnapshot hud) {
    this.hud = hud;
    battle = deployment.session();
    player = deployment.shipIds().getFirst();
    this.signals = signals;
    this.link = link;
    var settings = Global.getSettings();
    boolean devZoom = settings.isDevMode() && !settings.getBoolean("playtestingMode");
    minZoom = devZoom ? .5f : settings.getFloat("minCombatZoom");
    maxZoom = devZoom ? 4 : settings.getFloat("maxCombatZoom");
    this.log = log;
    battle.pilot(player);
    // Both instrument panels belong to the hulls selected at deployment.
    flagship = hud == null ? null : deployed(player);
    opponent = hud == null ? null : deployed(deployment.shipIds().get(1));
    observe(0, HudCommands.Frame.EMPTY);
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

  private byte[] console(int sequence) {
    int n = Math.min(10, deck.groups().size());
    var target = deck.target();
    var b = ByteBuffer.allocate(68 + 44 * n + (target == null ? 4 : 52) + 16).order(ByteOrder.LITTLE_ENDIAN);
    b.putInt(sequence).putInt(player).putFloat(deck.maxHP()).putFloat(deck.maxFlux()).putFloat(deck.hardFlux())
        .putFloat(deck.speed()).putFloat(ARENA).putInt(deck.selected()).putInt(n);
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

  private void observe(int sequence, HudCommands.Frame commands) {
    deck = battle.instruments(player);
    view = battle.view();
    ship = null;
    for (var s : view.ships()) if (s.id() == player) ship = s;
    if (link == null) return;
    battle.events().forEach(signals::add);
    byte[] panels = null;
    if (hud != null && flagship != null) panels = hud.capture(view.elapsed(), flagship, contact(),
        deck.target() == null ? 0 : deck.target().id(), commands.ripples());
    link.publish(signals.commit(view, CombatRandom.fingerprint()), console(sequence), battle.appearance(commands.sprites()),
        overlay(commands.lines(), panels));
  }

  void step(Control c) throws ReflectiveOperationException, IOException {
    int tick = battle.tick() + 1;
    byte[] edges = c.edges();
    HudCommands.Step advance = () -> battle.fly(c.held(), edges, c.x(), c.y(), c.llx(), c.lly(), c.zoom());
    if (link == null) {
      advance.run();
      observe(c.sequence(), HudCommands.Frame.EMPTY);
    } else {
      PilotSounds.beginStep(c.llx() + 512 * c.zoom(), c.lly() + 384 * c.zoom());
      observe(c.sequence(), HudCommands.capture(c.llx(), c.lly(), c.zoom(), advance));
    }
    if (log != null) {
      var t = deck.target();
      log.write(tick + "\t" + c.sequence() + "\t" + c.held() + "\t" + c.pressed() + "\t" + "P" + java.util.HexFormat.of().formatHex(edges) + "\t" + c.x()
          + "\t" + c.y() + "\t" + deck.selected() + "\t" + view.shots().size() + "\t" + view.beams().size() + "\t"
          + (ship == null ? "-"
              : ship.x() + "," + ship.y() + "," + ship.facing() + "," + ship.hp() + "," + ship.flux() + ","
                  + ship.shieldOn() + "," + ship.phased())
          + "\t" + Long.toHexString(CombatRandom.fingerprint()) + "\t"
          + (t == null ? "-" : t.id() + "," + t.overloaded() + "," + t.venting())
          + (c.zoom() == 0 ? "" : "\t" + c.llx() + "\t" + c.lly() + "\t" + c.zoom()) + "\n");
    }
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
      var c = link.poll();
      if (c == null) break;
      long now = System.nanoTime();
      boolean stop = c.paused() || now - c.received() > 1_000_000_000L;
      if (stop != paused) {
        paused = stop;
        link.acknowledge(c.sequence(), battle.tick(), paused);
        next = now;
      }
      if (paused) {
        LockSupport.parkNanos(100_000_000);
        continue;
      }
      step(c);
      // A stalled machine may catch up by at most two steps. The engine step is always 1/60.
      next = Math.max(next + PERIOD, now - PERIOD);
    }
    System.out.printf("Pilot tick=%d player=%d rng=%016x%n", battle.tick(), player, CombatRandom.fingerprint());
  }

  private static void launch(String[] args) throws Exception {
    long seed = Long.parseLong(args[0]);
    float distance = Float.parseFloat(args[3]);
    var out = Path.of("../output");
    var textures = args.length > 5 && args[5].equals("compact") ? null : out.resolve("textures");
    String mode = args.length > 7 ? args[7] : "";
    ShipMaterials.select();
    boolean refit = mode.equals("--refit");
    try (var window = args.length <= 6 ? null : "--local-ui".equals(args[6])
            ? PilotLink.accept(out.resolve("play.sock"), textures, ShipMaterials::publish, refit)
            : PilotLink.launch(Path.of(args[6]), textures, ShipMaterials::publish, mode);
        var log = Boolean.parseBoolean(args[4]) ? Files.newBufferedWriter(out.resolve("pilot.tsv")) : null) {
      HeadlessAgent.loadPilot(Files.readAllLines(Path.of("../order.txt")));
      if (window != null && window.poll() == null) return;
      String player = args[1], enemy = args[2];
      ByteBuffer variant = null;
      if (refit) {
        var selection = window.awaitSelection();
        if (selection == null) return;
        player = selection.player();
        enemy = selection.opponent();
        var settings = Global.getSettings();
        var ids = settings.getAllVariantIds();
        for (String id : List.of(player, enemy)) {
          var stock = ids.contains(id) ? settings.getVariant(id) : null;
          if (!GameResources.stockCombatShip(stock) || !id.equals(stock.getHullVariantId()))
            throw new IllegalArgumentException("Expected a stock combat variant: " + id);
        }
        variant = selection.variant();
        if (log != null) {
          byte[] bytes = new byte[variant.remaining()];
          variant.duplicate().get(bytes);
          Files.write(out.resolve("launch.variant"), bytes);
          Files.writeString(out.resolve("battle.tsv"), player + "\t" + enemy + "\t" + distance + "\t" + seed + "\n");
        }
      }
      if (textures != null) TextureCapture.publishLive(textures);
      try (var scope = StandaloneBattle.open(); var signals = new CombatSignals(new CombatSeeds(seed, 1))) {
        var deployment = deploy(scope, seed, player, enemy, distance, true, variant);
        System.out.printf("Pilot ready seed=%d player=%s opponent=%s%n", seed, player, enemy);
        try (var peer = window == null ? PilotLink.accept(out.resolve("play.sock"), textures, ShipMaterials::publish) : null) {
          var link = window != null ? window : peer;
          if (textures == null) TextureCapture.stream(link::image);
          link.background(CombatBackground.snapshot(), ShipMaterials::publish);
          PilotSounds.listen(link::effect);
          try {
            var hud = refit || mode.equals("--hud") ? new HudSnapshot() : null;
            new Play(deployment, signals, link, log, hud).run();
          } finally {
            PilotSounds.listen(null);
          }
        }
      }
    }
    HeadlessAgent.check();
    if (textures == null) TextureCapture.finishStream();
    else TextureCapture.export(textures);
  }

  public static void main(String[] args) {
    try {
      launch(args);
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
