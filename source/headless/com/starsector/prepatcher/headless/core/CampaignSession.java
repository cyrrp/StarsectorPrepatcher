package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.state.AppDriver;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * One RC10 sector. A scripted host steps the engine and responds to stops explicitly.
 * The interactive host runs CampaignState, which owns dialog input, time and the market group.
 */
public final class CampaignSession {
  public enum Stop {
    READY, DIALOG, MENU, PAUSE, TRANSITION
  }

  public sealed interface Command permits Action, Interaction {
    String id();
    boolean accepts(Stop stop, String dialog, String plugin);
  }

  /** A plugin-specific choice must name the exact owner of the active interaction. */
  public record Interaction(String id, String owner, Selection selection) implements Command {
    @FunctionalInterface
    public interface Selection {
      void choose(InteractionDialogAPI dialog) throws ReflectiveOperationException;
    }

    public Interaction {
      Objects.requireNonNull(id);
      Objects.requireNonNull(owner);
      Objects.requireNonNull(selection);
    }

    public boolean accepts(Stop stop, String dialog, String plugin) {
      return stop == Stop.DIALOG && "INTERACTION".equals(dialog) && owner.equals(plugin);
    }
  }

  public enum Action implements Command {
    CONFIRM_FACTION("confirm-faction"), CANCEL_FACTION("cancel-faction"), CONFIRM_MESSAGE(
        "confirm-message"), CANCEL_MESSAGE("cancel-message"), RESUME("resume");

    private final String id;

    Action(String id) {
      this.id = id;
    }

    public String id() {
      return id;
    }

    public static Action parse(String id) {
      for (var candidate : values()) if (candidate.id.equals(id)) return candidate;
      throw new IllegalArgumentException("Unknown campaign command " + id);
    }

    public boolean accepts(Stop stop, String dialog, String plugin) {
      return switch (this) {
        case RESUME -> stop == Stop.PAUSE && dialog == null && plugin == null;
        case CONFIRM_FACTION, CANCEL_FACTION ->
          stop == Stop.DIALOG && "FACTION_CONFIG".equals(dialog) && plugin == null;
        case CONFIRM_MESSAGE, CANCEL_MESSAGE ->
          stop == Stop.DIALOG && "MESSAGE_WITH_ACTION".equals(dialog) && plugin == null;
      };
    }
  }

  /** Values only, safe to retain after the next step. The clock uses sector milliseconds. */
  public record Snapshot(int tick, long elapsedMs, Stop stop, boolean paused, String dialog, String plugin,
      long marketInputs, long marketDeliveries) {
  }

  /** A null choice is unavailable. A pure notice has only one button and no associated scripts. */
  public record Message(String text, String confirm, String cancel, boolean notice) {
  }

  /** Counts refer to the original fleets, before a possible shuttle replacement. */
  public record BattleResult(int ticks, long timestamp, int callbacks, int playerRemaining, int enemyRemaining) {
  }

  @FunctionalInterface
  public interface Encounter {
    BattleResult run() throws Exception;
  }

  @FunctionalInterface
  public interface Save {
    void write() throws Exception;
  }

  @FunctionalInterface
  public interface Load {
    CampaignState reopen() throws Exception;
  }

  /** A direct order within the current location. Campaign movement, collisions and fuel stay in RC10. */
  public record Move(int tick, float x, float y) {
    public Move {
      if (tick <= 0 || !Float.isFinite(x) || !Float.isFinite(y))
        throw new IllegalArgumentException("Invalid destination");
    }
  }

  private final Thread owner = Thread.currentThread();
  private final CampaignState state;
  private final CampaignEngine engine;
  private final Method advance;
  private final Object input;
  private final CampaignMarkets markets;
  private final CampaignFrame frame;
  private final long start;
  private final int firstTick;
  private final long priorInputs, priorDeliveries;
  private int tick;
  private boolean busy;
  private Interactive interactive;

  /** Claim the scheduler of a newly prepared, active sector. A second owner is rejected. */
  public CampaignSession(CampaignState state, CampaignEngine engine) throws ReflectiveOperationException {
    this(state, engine, null);
  }

  private CampaignSession(CampaignState state, CampaignEngine engine, Snapshot previous)
      throws ReflectiveOperationException {
    this.state = Objects.requireNonNull(state);
    this.engine = Objects.requireNonNull(engine);
    if (!CampaignFrame.current(engine) || AppDriver.getInstance().getCurrentState() != state)
      throw new IllegalArgumentException("Inactive campaign");
    advance = Arrays.stream(CampaignEngine.class.getMethods())
        .filter(
            m -> m.getName().equals("advance") && m.getParameterCount() == 2 && m.getParameterTypes()[0] == float.class)
        .findFirst().orElseThrow();
    input = advance.getParameterTypes()[1].getConstructor().newInstance();
    // RecentUnrest registers its replay component on class initialization, even on an empty sector.
    Class.forName("com.fs.starfarer.api.impl.campaign.econ.RecentUnrest");
    markets = new CampaignMarkets(engine);
    frame = new CampaignFrame(engine);
    firstTick = tick = previous == null ? 0 : previous.tick();
    priorInputs = previous == null ? 0 : previous.marketInputs();
    priorDeliveries = previous == null ? 0 : previous.marketDeliveries();
    start = state instanceof PlayerCampaign player ? player.start(engine)
        : engine.getClock().getTimestamp() - (previous == null ? 0 : previous.elapsedMs());
    resolveFleet(stop());
  }

  private void boundary() {
    if (Thread.currentThread() != owner) throw new IllegalStateException("Campaign thread required");
    if (busy) throw new IllegalStateException("Campaign operation in progress or failed");
    markets.check(tick - firstTick);
  }

  public boolean fresh() {
    boundary();
    return tick == firstTick;
  }

  private Stop stop() {
    if (!CampaignFrame.current(engine) || AppDriver.getInstance().getCurrentState() != state
        || state.isTransitioningToNextState())
      return Stop.TRANSITION;
    if (state.isShowingMenu()) return Stop.MENU;
    if (state.isShowingDialog() || state.getCurrentInteractionDialog() != null) return Stop.DIALOG;
    return engine.isPaused() ? Stop.PAUSE : Stop.READY;
  }

  private void resolveFleet(Stop reason) throws ReflectiveOperationException {
    if (reason == Stop.READY || reason == Stop.PAUSE) frame.resolveFleet(state);
  }

  public Snapshot snapshot() {
    boundary();
    Stop reason = stop();
    var dialog = state.getCurrentInteractionDialog();
    var plugin = dialog == null ? null : dialog.getPlugin();
    var type = state.getDialogType();
    return new Snapshot(tick, engine.getClock().getTimestamp() - start, reason, engine.isPaused(),
        type == null ? null : type.name(), plugin == null ? null : plugin.getClass().getName(),
        priorInputs + markets.inputs(), priorDeliveries + markets.deliveries());
  }

  /** Obtain immutable strategic data only on demand. No game object escapes the owner thread. */
  public CampaignView view() {
    return CampaignView.read(snapshot(), engine);
  }

  public Message message() throws ReflectiveOperationException {
    var stateNow = snapshot();
    if (!Action.CONFIRM_MESSAGE.accepts(stateNow.stop(), stateNow.dialog(), stateNow.plugin()))
      throw new IllegalStateException("No message awaiting input");
    return CampaignMessage.read(state);
  }

  /** Keep the live sector, interaction plugin, focus and ability slots across a window resize. */
  public void resize(int width, int height) throws ReflectiveOperationException {
    if (interactive == null) throw new IllegalStateException("Expected an interactive campaign");
    if (!GameResources.resize(state.getScreenPanel(), width, height)) return;
    GameResources.resize(state.getOverlayPanelForCodex(), width, height);
    state.getMessageDisplay().setSize(width, 20);
    resizeMap(state.getCore());

    // The core constructor creates the radar even when the screen is too narrow to attach it.
    var core = state.getCore();
    float side = Math.min(200, width - 935);
    core.getCourse().setSize(side + 25, side).inBR(-5, side + 20);
    var field = com.fs.starfarer.ui.newui.oOOo.class.getDeclaredField("õÒô000");
    field.setAccessible(true);
    var radar = (com.fs.starfarer.ui.interfacenew) field.get(core);
    if (side < 100 || !Global.getSettings().getBoolean("showCampaignRadar")) {
      if (radar.getParent() != null) core.remove(radar);
      return;
    }
    if (radar.getParent() == null) {
      var background = core.getChildrenCopy().getFirst();
      core.add(radar);
      core.ensureCompRendersAbove(radar, background);
      radar.getFader().setDuration(.25f, .25f);
    }
    radar.setSize(side, side).inBR(35, 10);
    radar.setSlideData(0, -side - 100, .25f, .25f);
    // W.afterSizeFirstChanged builds these two widgets just once.
    var parts = radar.getChildrenCopy();
    parts.getFirst().setSize(side - 27, side - 27);
    parts.getLast().setSize(side + 50, 16);
  }

  private static void resizeMap(com.fs.starfarer.ui.newui.oOOo core) throws ReflectiveOperationException {
    var map = core.getCurrentTab();
    if (!(map instanceof com.fs.starfarer.api.ui.SectorMapAPI)) return;
    float w = core.computePanelWidth(true), h = core.computePanelHeight(true);
    float oldW = map.getWidth(), dh = h - map.getHeight();
    var scroller = (com.fs.starfarer.ui.interfacenew) map.getClass().getMethod("getScroller").invoke(map);
    var type = scroller.getClass();
    float x = (float) type.getMethod("getXOffset").invoke(scroller) + (w - oldW) / 2;
    float y = (float) type.getMethod("getYOffset").invoke(scroller) - dh / 2;
    // Keep the open tab, map zoom and filters. Resize its border, heading and scroll area in place.
    float top = Math.clamp(core.getHeight() - core.getButtons().getHeight() - h - 2, 2, 16);
    map.getParent().setSize(w + 2, h + 2).inTR((core.getWidth() - w - 2) / 2, top);
    map.setSize(w, h);
    scroller.setSize(w, scroller.getHeight() + dh);
    for (var child : map.getChildrenCopy())
      if (child != scroller && child.getWidth() == oldW) child.setSize(w, child.getHeight());
    type.getMethod("setOffset", float.class, float.class).invoke(scroller, x, y);
    type.getMethod("clampAndRecompute").invoke(scroller);
  }

  void interactive() throws ReflectiveOperationException {
    interactive = new Interactive(input.getClass());
    state.getFader().fadeIn();
  }

  /** One native campaign UI frame, including paused frames. In this mode tick counts UI frames,
   * and elapsedMs follows the sector clock. Use the returned owner for the next frame: a
   * successful quickload replaces the sector while retaining the same CampaignState. */
  public CampaignSession frame(List<InputEventAPI> events) throws ReflectiveOperationException {
    var previous = snapshot();
    if (interactive == null || previous.stop() == Stop.TRANSITION
        && (!(state instanceof PlayerCampaign player) || !player.fading()))
      throw new IllegalStateException("Expected an active interactive campaign");
    int next = Math.incrementExact(tick);
    busy = true;
    long before = CampaignState.frame;
    var batch = interactive.process(state, events);
    var current = this;
    // The loader has finished its zero-duration engine pass. Claim the new generation
    // before RC10 advances the first ordinary group, including any fast iterations.
    var loaded = state instanceof PlayerCampaign player ? player.takeLoadedSector() : null;
    if (loaded != null) {
      current = new CampaignSession(state, loaded, previous);
      if (markets.generation() == current.markets.generation())
        throw new IllegalStateException("Unchanged market generation");
      current.busy = true;
      current.interactive = interactive;
    }
    interactive.advance(state, batch);
    if (CampaignState.frame != before + 1) throw new IllegalStateException("Unexpected RC10 campaign frame");
    current.markets.acceptFrame(next - current.firstTick);
    current.tick = next;
    current.busy = false;
    return current;
  }

  private static final class Interactive {
    private final java.lang.reflect.Constructor<?> inputs;
    private final Method removeConsumed, process, advance;

    Interactive(Class<?> type) throws ReflectiveOperationException {
      inputs = type.getConstructor();
      removeConsumed = type.getMethod("o00000");
      process = CampaignState.class.getDeclaredMethod("processInput", type, float.class);
      advance = CampaignState.class.getDeclaredMethod("advance", float.class, type);
      process.setAccessible(true);
      advance.setAccessible(true);
      StarfarerSettings.class.getMethod("new", String.class, boolean.class)
          .invoke(null, "doRAMandVRAMChecksWhenRunningWithMods", false);
    }

    @SuppressWarnings("unchecked")
    Object process(CampaignState state, List<InputEventAPI> events) throws ReflectiveOperationException {
      var batch = (List<InputEventAPI>) inputs.newInstance();
      batch.addAll(events);
      CampaignInput.beginFrame();
      removeConsumed.invoke(batch);
      if (!state.isTransitioningToNextState()) {
        Global.getFocusManager().processInput(batch);
        process.invoke(state, batch, 1f / 60);
      }
      return batch;
    }

    void advance(CampaignState state, Object batch) throws ReflectiveOperationException {
      advance.invoke(state, 1f / 60, batch);
      state.getFader().advance(1f / 60);
    }
  }

  private void advance() {
    try {
      advance.invoke(engine, frame.begin(tick - firstTick + 1, 1f / 60), input);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Campaign advance failed", e);
    }
  }

  /** A failed advance leaves the session unusable. Never retry a partially closed market group. */
  public Snapshot step() throws Exception {
    return step(null);
  }

  public Snapshot step(Move order) throws Exception {
    boundary();
    if (interactive != null) throw new IllegalStateException("Use frame for an interactive campaign");
    Stop current = stop();
    if (current != Stop.READY) throw new IllegalStateException("Cannot step at " + current);
    int next = Math.incrementExact(tick);
    if (order != null && (order.tick != next || engine.getPlayerFleet() == null))
      throw new IllegalArgumentException("Expected a fleet order for tick " + next);
    busy = true;
    if (order != null) state.setMovementDestination(order.x, order.y);
    markets.advance(next - firstTick, this::advance);
    resolveFleet(stop());
    long elapsed = engine.getClock().getTimestamp() - start;
    if (elapsed != 144000L * next)
      throw new IllegalStateException("Unexpected RC10 campaign time at tick " + next + ": " + elapsed);
    tick = next;
    busy = false;
    return snapshot();
  }

  public Snapshot respond(Action action) throws Exception {
    return respond((Command) action);
  }

  public Snapshot respond(Command action) throws Exception {
    var before = snapshot();
    if (!action.accepts(before.stop, before.dialog, before.plugin))
      throw new IllegalStateException("Cannot apply " + action.id() + " at " + before.stop + " dialog=" + before.dialog);
    busy = true;
    CampaignCommands.apply(state, engine, action);
    resolveFleet(stop());
    if (engine.getClock().getTimestamp() - start != before.elapsedMs())
      throw new IllegalStateException("Campaign response advanced time");
    busy = false;
    return snapshot();
  }

  /** A manual save runs between complete groups. Flushing delayed market work is part of the save. */
  public Snapshot save(Save operation) throws Exception {
    Objects.requireNonNull(operation);
    var before = snapshot();
    if (before.stop() != Stop.READY) throw new IllegalStateException("Cannot save at " + before.stop());
    busy = true;
    var debt = CampaignMarkets.Debt.read();
    operation.write();
    debt.verify(CampaignMarkets.Debt.read());
    markets.check(tick - firstTick);
    if (engine.getClock().getTimestamp() - start != before.elapsedMs() || !CampaignFrame.current(engine)
        || AppDriver.getInstance().getCurrentState() != state)
      throw new IllegalStateException("Campaign changed during manual save");
    busy = false;
    return snapshot();
  }

  /** Retire the old owner, even on failure. Only closed campaign groups carry over.
   * The loader's mandatory zero-duration engine pass belongs to neither session. */
  public CampaignSession reload(Load operation) throws Exception {
    Objects.requireNonNull(operation);
    var before = snapshot();
    if (before.stop() != Stop.READY) throw new IllegalStateException("Cannot reload at " + before.stop());
    busy = true;
    var loaded = operation.reopen();
    if (loaded == state || !CampaignEngine.hasInstance() || CampaignEngine.getInstance() == engine)
      throw new IllegalStateException("Expected a fresh sector and state");
    var result = new CampaignSession(loaded, CampaignEngine.getInstance(), before);
    if (result.markets.generation() == markets.generation() || result.start != start)
      throw new IllegalStateException("Unchanged market generation or altered campaign clock");
    return result;
  }

  @FunctionalInterface
  public interface Flight {
    /** Deploy, call mission.start and fly until RC10 ends the fight. Throw to abort the session. */
    void run(long seed, FleetMission mission) throws Exception;
  }

  public boolean battleReady() {
    boundary();
    return state instanceof PlayerCampaign player && player.ready();
  }

  /** RC10 has finished fading after the player confirmed leaving this sector. */
  public boolean titleReady() {
    boundary();
    return state instanceof PlayerCampaign player && player.titleReady();
  }

  /** Run one engagement requested by the current dialog. The dialog owns every subsequent choice. */
  public Snapshot fight(Flight flight) throws Exception {
    Objects.requireNonNull(flight);
    var before = snapshot();
    if (!(state instanceof PlayerCampaign player) || !player.ready())
      throw new IllegalStateException("No campaign battle ready");
    busy = true;
    long campaignFrame = CampaignState.frame;
    player.fight(flight);
    verifyReturn(before, campaignFrame);
    busy = false;
    return snapshot();
  }

  /** A battle changes fleets at this boundary, without opening a campaign tick. */
  public BattleResult engage(Encounter encounter) throws Exception {
    Objects.requireNonNull(encounter);
    var before = snapshot();
    if (before.stop() != Stop.READY) throw new IllegalStateException("Cannot fight at " + before.stop());
    busy = true;
    long campaignFrame = CampaignState.frame;
    var result = encounter.run();
    if (result.ticks() < 1 || result.callbacks() != 1 || result.timestamp() != start + before.elapsedMs())
      throw new IllegalStateException("Incomplete campaign battle");
    verifyReturn(before, campaignFrame);
    busy = false;
    return result;
  }

  private void verifyReturn(Snapshot before, long campaignFrame) throws ReflectiveOperationException {
    Stop returned = stop();
    if (returned == Stop.TRANSITION || CampaignState.frame != campaignFrame)
      throw new IllegalStateException("Battle did not return to the original campaign frame");
    // A defeated player may need a replacement fleet and a dialog before the next
    // movement order or market tick. This applies even when the sector is paused.
    resolveFleet(returned);
    markets.check(tick - firstTick);
    if (engine.getClock().getTimestamp() != start + before.elapsedMs()
        || markets.inputs() + priorInputs != before.marketInputs()
        || markets.deliveries() + priorDeliveries != before.marketDeliveries())
      throw new IllegalStateException("Campaign advanced during battle");
  }

  public String marketCounters() {
    boundary();
    return markets.totals(firstTick, priorInputs, priorDeliveries);
  }
}
