package com.starsector.prepatcher.headless.core;

import com.fs.graphics.anim.AnimationManager;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipCommand;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatView;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import org.lwjgl.util.vector.Vector2f;

/** Drives a prepared RC10 battle on its owning thread. Commands use simulation IDs, never fleet sides. */
public final class CombatSession {
  public static final int TICKS_PER_SECOND = 60;
  private static final float DT = 1f / TICKS_PER_SECOND;
  private final CombatEngine engine;
  private final Method advance;
  private final Method before;
  private final Constructor<?> inputs;
  private final CombatRegistry registry;
  private final boolean textureBindings;
  private final BattleEvents recording;
  private List<CombatEvent> events = List.of();
  private final BitSet controlled = new BitSet();
  private CombatCapture capture;
  private PilotControls pilot;
  private ShipAPI flagship;
  private int tick;
  private boolean stepping;

  public CombatSession(CombatEngine engine, CombatRegistry registry) throws ReflectiveOperationException {
    this(engine, registry, false);
  }

  public CombatSession(CombatEngine engine, CombatRegistry registry, boolean textureBindings)
      throws ReflectiveOperationException {
    this(engine, registry, textureBindings, null);
  }

  CombatSession(CombatEngine engine, CombatRegistry registry, boolean textureBindings, BattleEvents recording)
      throws ReflectiveOperationException {
    this.engine = Objects.requireNonNull(engine);
    this.recording = recording;
    this.registry = registry;
    this.textureBindings = textureBindings;
    checkBoundary();
    registry.claim(engine);
    // The RC10 map pre-step is named "new", and cannot be called directly from Java source.
    advance = Arrays.stream(CombatEngine.class.getMethods())
        .filter(
            m -> m.getName().equals("advance") && m.getParameterCount() == 2 && m.getParameterTypes()[0] == float.class)
        .findFirst().orElseThrow();
    inputs = advance.getParameterTypes()[1].getConstructor();
    before = engine.getCombatMap().getClass().getMethod("new", advance.getParameterTypes());
    // RC10 ObjectRepository.getList installs absent lists on the first read. Do this at
    // session setup so a subscriber cannot change which lists exist or when they appear.
    registry.register(engine.getShips());
    engine.getProjectiles();
    engine.getMissiles();
    engine.getBeams();
    engine.getAsteroids();
    engine.getObjectives();
    if (recording != null) events = recording.finishTick();
  }

  public record Order(int tick, int ship, ShipCommand command, float x, float y, int group) {
    public Order {
      Objects.requireNonNull(command);
      if (tick < 1 || ship < 1 || group < 0 || !Float.isFinite(x) || !Float.isFinite(y))
        throw new IllegalArgumentException("Invalid combat order");
    }
  }

  /** World-space cursor for a controlled ship, including ticks without a fire order. */
  public record Aim(int tick, int ship, float x, float y, boolean toggleTarget) {
    public Aim(int tick, int ship, float x, float y) {
      this(tick, ship, x, y, false);
    }

    public Aim {
      if (tick < 1 || ship < 1 || !Float.isFinite(x) || !Float.isFinite(y))
        throw new IllegalArgumentException("Invalid cursor");
    }
  }

  private void checkBoundary() {
    registry.requireActive();
    if (stepping) throw new IllegalStateException("Combat tick already started");
    if (Global.getCombatEngine() != engine) throw new IllegalStateException("Different combat engine");
  }

  /** The last committed step. A partially advanced world can never be stepped or published again. */
  public int tick() {
    checkBoundary();
    return tick;
  }

  /** Immutable effects at the current tick, including deployment at zero. Empty without a subscription. */
  public List<CombatEvent> events() {
    checkBoundary();
    return events;
  }

  /** Capture once per requested tick. Consumers share only the returned values. */
  public CombatView view() {
    checkBoundary();
    if (capture == null) capture = new CombatCapture(registry, textureBindings);
    return capture.read(engine, tick);
  }

  /** Opt-in material and pose snapshot at the current commit. No live sprites leave this thread. */
  public CombatView.Appearance appearance() {
    return appearance(List.of());
  }

  public CombatView.Appearance appearance(List<CombatView.OverlaySprite> overlays) {
    var pose = view();
    var weapons = WeaponSprites.read(registry, pose);
    var jets = EngineJets.read(registry, pose);
    var shields = ShipShields.read(registry, pose);
    var shots = capture.shotSprites(engine, jets);
    return new CombatView.Appearance(weapons, jets, shields, shots, overlays, CombatCapture.terrain(engine),
        PlanetCapture.snapshot(engine));
  }

  /** Claim the initial player ship so RC10 gives its selected group manual aim and fire. */
  public void pilot(int id) {
    checkBoundary();
    if (tick != 0 || !controlled.isEmpty()) throw new IllegalStateException("Select the pilot before taking control");
    var ship = registry.ship(id);
    if (ship.getOwner() != 0 || !ship.isAlive() || ship.isShuttlePod() || ship.controlsLocked())
      throw new IllegalArgumentException("Invalid player ship " + id);
    engine.setPlayerShipExternal(ship);
    if (engine.getPlayerShip() != ship) throw new IllegalStateException("RC10 did not assign the player ship");
    control(id);
  }

  /** Follow the ship chosen by RC10. Its transfer manager also owns the shuttle and the outgoing AI. */
  public int followFlagship() {
    checkBoundary();
    var next = engine.getPlayerShip();
    if (flagship != next) {
      flagship = next;
      pilot = null;
    }
    return registry.knownId(next);
  }

  public Instruments flagshipInstruments() {
    checkBoundary();
    if (flagship == null || flagship != engine.getPlayerShip()) throw new IllegalStateException("Refresh flagship first");
    return readInstruments(flagship);
  }

  /** Take control once, between steps. Ships that have not been claimed keep their existing AI. */
  public void control(int id) {
    checkBoundary();
    var ship = registry.ship(id);
    if (!controlled.get(id)) {
      ship.setShipAI(null);
      controlled.set(id);
    }
  }

  /** Only the controlling host reads these values, on the owner thread. */
  public Instruments instruments(int id) {
    checkBoundary();
    if (id <= 0 || !controlled.get(id)) throw new IllegalArgumentException("Uncontrolled ship " + id);
    return readInstruments(registry.ship(id));
  }

  private Instruments readInstruments(ShipAPI ship) {
    var target = ship.getShipTarget();
    var ui = (pilot != null || flagship != null) && ship == engine.getPlayerShip() ? engine.getCombatUI() : null;
    // The tactical selector keeps working after a loss and accepts friendly ships, including fighters.
    boolean visible = target != null && target != ship && (ui != null
        ? target.isAlive() && target.isTargetable() && engine.isEntityInPlay(target) : ship.isAlive() && enemy(ship, target));
    int targetId = visible ? registry.knownId(target) : 0;
    return Instruments.read(ship, targetId, (com.fs.starfarer.combat.CombatState) ui);
  }

  private boolean enemy(ShipAPI ship, ShipAPI other) {
    return other.getOwner() == 1 - ship.getOwner() && other.isAlive() && other.isTargetable()
        && !other.isShuttlePod() && engine.isEntityInPlay(other);
  }

  private void toggleTarget(ShipAPI ship, Aim aim) {
    ShipAPI pick = null;
    float best = Float.POSITIVE_INFINITY;
    for (ShipAPI candidate : engine.getShips()) {
      var p = candidate.getLocation();
      float dx = p.x - aim.x, dy = p.y - aim.y, d = dx * dx + dy * dy;
      float radius = candidate.getCollisionRadius();
      if (d < best && d <= radius * radius && enemy(ship, candidate)) {
        best = d;
        pick = candidate;
      }
    }
    ship.setShipTarget(pick == ship.getShipTarget() ? null : pick);
  }

  /** Reject a malformed batch before handing any command to the engine. Preserve input order. */
  public void step(List<Order> orders) throws ReflectiveOperationException {
    step(orders, null);
  }

  public void step(List<Order> orders, Aim aim) throws ReflectiveOperationException {
    step(orders, aim, 0, null, 0, 0, null);
  }

  /** Run the installed player's controls on a tick. Each edge carries the PIN2 key and its release bit. */
  public void fly(int held, byte[] edges, float x, float y) throws ReflectiveOperationException {
    fly(held, edges, x, y, 0, 0, 0);
  }

  /** PIN3 includes the lower left corner and world units per logical pixel. */
  public void fly(int held, byte[] edges, float x, float y, float llx, float lly, float zoom)
      throws ReflectiveOperationException {
    pilotInput(held, edges, x, y, llx, lly, zoom, false);
  }

  /** Process one RC10 pause input batch between ticks. The host owns the duration of the pause. */
  public void pausedInput(int held, byte[] edges, float x, float y, float llx, float lly, float zoom)
      throws ReflectiveOperationException {
    pilotInput(held, edges, x, y, llx, lly, zoom, true);
  }

  private void pilotInput(int held, byte[] edges, float x, float y, float llx, float lly, float zoom, boolean paused)
      throws ReflectiveOperationException {
    checkBoundary();
    if (zoom != 0 && !(zoom >= .01f && zoom <= 1000 && Math.abs(llx) <= 1_000_000 && Math.abs(lly) <= 1_000_000))
      throw new IllegalArgumentException("Invalid pilot viewport");
    if (!Float.isFinite(x) || !Float.isFinite(y)) throw new IllegalArgumentException("Invalid pilot cursor");
    for (byte edge : edges) if ((edge & 127) > 33) throw new IllegalArgumentException("Invalid pilot key");
    if (pilot == null) {
      if (!HeadlessAgent.hasPilotInput()) throw new IllegalStateException("Start with HeadlessAgent.loadPilot");
      if (flagship == null && (tick != 0 || !controlled.get(registry.knownId(engine.getPlayerShip()))))
        throw new IllegalStateException("Select the pilot before flying");
      pilot = new PilotControls(engine, inputs.getDeclaringClass());
    }
    pilot.begin(engine, held, x, y, llx, lly, zoom);
    try {
      if (!paused) {
        step(List.of(), null, held, edges, x, y, null);
        return;
      }
      stepping = true;
      boolean wasPaused = engine.isPaused();
      try {
        engine.setPaused(true);
        // The paused engine runs Ship.advance(0) for queued player commands and dispatches plugin input.
        frame(0f, held, edges, x, y, null);
      } finally {
        engine.setPaused(wasPaused);
      }
      stepping = false;
    } finally {
      pilot.end(engine);
    }
  }

  private record WindowInput(List<InputEventAPI> events, PanelCommands overlay) {}

  /** The campaign combat panel and the ship share the active RC10 device and event objects. */
  void flight(List<InputEventAPI> events, PanelCommands overlay) throws ReflectiveOperationException {
    checkBoundary();
    followFlagship();
    if (pilot == null) pilot = new PilotControls(engine, inputs.getDeclaringClass());
    var view = engine.getViewport();
    float x = view.convertScreenXToWorldX(PilotControls.x());
    float y = view.convertScreenYToWorldY(PilotControls.y());
    if (!engine.isPaused()) {
      step(List.of(), null, 0, null, x, y, new WindowInput(events, overlay));
    } else if (!events.isEmpty() || engine.getCombatUI().getTutorialOverlay() != null) {
      stepping = true;
      frame(0f, 0, null, x, y, new WindowInput(events, overlay));
      stepping = false;
    }
  }

  private void step(List<Order> orders, Aim aim, int held, byte[] edges, float x, float y,
      WindowInput panel)
      throws ReflectiveOperationException {
    checkBoundary();
    var commands = List.copyOf(orders);
    int next = Math.incrementExact(tick);
    if (aim != null && (aim.tick != next || !controlled.get(aim.ship)))
      throw new IllegalArgumentException("Cursor for another tick or uncontrolled ship");
    for (Order order : commands) {
      if (order.tick != next) throw new IllegalArgumentException("Wrong tick " + order.tick);
      if (!controlled.get(order.ship)) throw new IllegalArgumentException("Uncontrolled ship " + order.ship);
    }

    beginStep(next);
    if (aim != null) {
      var ship = registry.ship(aim.ship);
      if (ship.isAlive() && engine.isEntityInPlay(ship)) {
        ship.getMouseTarget().set(aim.x, aim.y);
        if (aim.toggleTarget) toggleTarget(ship, aim);
      }
    }
    for (Order order : commands) {
      var ship = registry.ship(order.ship);
      if (!ship.isAlive() || !engine.isEntityInPlay(ship)) continue;
      var target = switch (order.command) {
        case FIRE, USE_SELECTED_GROUP, USE_SYSTEM, TOGGLE_SHIELD_OR_PHASE_CLOAK -> new Vector2f(order.x, order.y);
        default -> null;
      };
      ship.giveCommand(order.command, target, order.group);
    }
    frame(DT, held, edges, x, y, panel);
    registry.afterAdvance(engine);
    if (aim != null) {
      var ship = registry.ship(aim.ship);
      var target = ship.getShipTarget();
      if (target != null && (!ship.isAlive() || !enemy(ship, target))) ship.setShipTarget(null);
    }
    commitStep(next);
  }

  // TitleScreenState processes the combat map and advances the same engine, including its animations.
  TitleOwner.Choice titleStep(TitleOwner title, List<InputEventAPI> input, float dt) throws ReflectiveOperationException {
    checkBoundary();
    int next = Math.incrementExact(tick);
    beginStep(next);
    var result = title.step(input, dt);
    registry.afterAdvance(engine);
    commitStep(next);
    return result;
  }

  private void beginStep(int next) throws ReflectiveOperationException {
    stepping = true;
    registry.beforeStep(engine);
    InputClock.advance(next);
  }

  private void commitStep(int next) {
    if (recording != null) events = recording.finishTick();
    tick = next;
    stepping = false;
  }

  private void frame(float dt, int held, byte[] edges, float x, float y, WindowInput panel)
      throws ReflectiveOperationException {
    // RC10's tutorials count paused time in their script. The engine still freezes physics.
    boolean stopped = dt == 0;
    if (stopped && panel != null && engine.getCombatUI().getTutorialOverlay() != null) dt = DT;
    Object input = inputs.newInstance();
    boolean flying = edges != null || panel != null;
    if (flying) pilot.prepare(engine, input, held, edges, x, y, panel == null ? null : panel.events());
    before.invoke(engine.getCombatMap(), dt, input);
    // Some animation clocks are read by gameplay callbacks. No view or frame is needed.
    if (panel == null) AnimationManager.getInstance("CENonPauseanim").advanceAll(dt);
    AnimationManager.getInstance("CEanim")
        .advanceAll(engine.isPaused() ? 0f : dt * engine.getTimeMult().getModifiedValue());
    if (flying) pilot.control(engine, input, x, y, dt, panel != null);
    float start = engine.getTotalElapsedTime(false);
    if (panel == null) advance.invoke(engine, dt, input);
    else {
      float amount = dt;
      panel.overlay().advance(() -> advance.invoke(engine, amount, input));
    }
    float elapsed = engine.getTotalElapsedTime(false);
    if (stopped ? elapsed != start : !(elapsed > start && Float.isFinite(elapsed)))
      throw new IllegalStateException("Invalid simulation time after combat tick " + tick);
    if (flying) pilot.after(engine, input);
  }
}
