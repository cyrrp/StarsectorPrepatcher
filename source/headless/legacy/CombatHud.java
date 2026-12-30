import static org.lwjgl.opengl.GL11.*;

import com.fs.graphics.Sprite;
import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.ShipSystemAPI;
import com.fs.starfarer.api.combat.ShipSystemAPI.SystemState;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.systems.WeaponGroup;
import com.fs.starfarer.renderers.A;
import com.fs.starfarer.renderers.P;
import com.fs.starfarer.ui.impl.O;
import com.fs.state.AppDriver;
import com.starsector.prepatcher.headless.core.GameResources;
import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.lwjgl.util.vector.Vector2f;

/** RC10's own widgets, bound to detached display models. Neither ship is deployed. */
final class CombatHud {
  private final CombatState ui = new CombatState();
  private final CombatEngine engine = CombatEngine.getInstance();
  private final Ship player, enemy;
  private final int width, height;
  private final Field selected, capacity, vent;
  private final Object normal, venting;
  private final Method messageStep, messageDraw, fadeArc, switchArc, pivot;
  private final A arc;
  private final Object damage, status;
  private final Method setText, setColor, setSize, setAlpha, drawLabel;
  private final Sprite cursor = new Sprite("graphics/cursors/cursor_blue.png");
  private O objective;
  private boolean paused, autopilot;
  private DisplayUI.RefitInput mapInput;
  private boolean onMap;
  private long mapTime;
  private float last = -1, enemyStatus;

  private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
    var f = type.getDeclaredField(name);
    f.setAccessible(true);
    return f;
  }

  CombatHud(FleetMember pilot, FleetMember opponent, int width, int height) throws Exception {
    this.width = width;
    this.height = height;
    ui.init(AppDriver.getInstance().getSession());
    GameResources.activate(ui, GameState.COMBAT);
    engine.setCombatUI(ui);
    engine.createDummyFleetsIfNeeded();
    var setup = CombatState.class.getDeclaredMethod("resetSomeUIThings");
    setup.setAccessible(true);
    setup.invoke(ui);
    // CombatFleetManager.spawnFleetMember would run ten Ship.advance calls even at deployment time zero.
    pilot.setShipName("A");
    opponent.setShipName("B");
    opponent.setOwner(1);
    player = pilot.instantiateForCombat(null, 0, engine.getFleetManager(0));
    enemy = opponent.instantiateForCombat(null, 0, engine.getFleetManager(1));
    enemy.setOwner(1);
    enemy.setOriginalOwner(1);
    // The F/F indicator starts neutral. Resolve its allegiance and finish its fade.
    var marker = (com.fs.starfarer.renderers.F) field(Ship.class, "ffInd").get(enemy);
    marker.o00000(0f, enemy.getOwner(), enemy.isAlly());
    marker.o00000(.25f, enemy.getOwner(), enemy.isAlly());
    ui.setPlayerShip(player);
    selected = field(Ship.class, "selected");
    var flux = player.getFluxTracker();
    capacity = field(flux.getClass(), "ÔO0000");
    vent = field(flux.getClass(), "Ô00000");
    normal = vent.get(flux);
    venting = field(vent.getType(), "Ó00000").get(null);
    pivot = com.fs.starfarer.renderers.oOOO.H.class.getMethod("null");
    var messages = ui.getMessageWidget().getClass();
    messageStep = messages.getMethod("class_super", float.class);
    messageDraw = messages.getMethod("class", float.class, float.class, float.class);
    arc = (A) field(CombatState.class, "arcRenderer").get(ui);
    // A pending group would enqueue a transition on the absent simulation clock.
    // Bind the steady state instead; the renderer still draws RC10's real arcs.
    var mode = field(A.class, "Ø00000");
    mode.set(arc, field(mode.getType(), "Õ00000").get(null));
    fadeArc = A.class.getMethod("super", float.class);
    switchArc = A.class.getMethod("super", WeaponGroup.class);
    // P owns RC10's font selection, spacing, outline and alignment. The label type's
    // package collides with com.fs.graphics.A and cannot be named by javac.
    var label = field(P.class, "interface");
    damage = label.get(new P(0, 0, 1, Color.WHITE));
    status = label.get(new P(0, 0, "", Color.WHITE, 18));
    var type = label.getType();
    setText = type.getMethod("Object", String.class);
    setColor = type.getMethod("Ò00000", Color.class);
    setSize = type.getMethod("Ô00000", float.class);
    setAlpha = type.getMethod("o00000", float.class);
    drawLabel = type.getMethod("oO0000", float.class, float.class);
    var screen = type.getMethod("ö00000", boolean.class);
    screen.invoke(damage, false);
    screen.invoke(status, false);
  }

  private boolean points(ByteBuffer b, float dt) {
    if (b.remaining() < 4 || b.getInt(b.position()) != 0x31535450) return false;
    require(b.remaining() >= 12);
    b.getInt();
    int dp = b.getInt(), cp = b.getInt();
    var fleet = engine.getPlayerFleetManager();
    var tasks = engine.getPlayerTaskManager();
    // Display fleets are empty. Set the available points directly on the source
    // stats of the detached widget. No deployment and no war room input.
    fleet.getMaxFleetPoints().setBaseValue(dp);
    tasks.getCommandPointsStat().setBaseValue(cp);
    if (fleet.getAvailableFleetPoints() != dp || tasks.getCommandPointsLeft() != cp) return false;
    if (objective == null) {
      objective = new O(null);
      objective.getPosition().setLocation(width - O.WIDTH - 20, height - O.HEIGHT - 20);
    }
    objective.advance(dt);
    return true;
  }

  private void labels(ByteBuffer b) throws Exception {
    while (b.hasRemaining()) {
      require(b.remaining() >= 28);
      Object label = flag(b) ? status : damage;
      float x = number(b), y = number(b), size = number(b), alpha = number(b);
      int argb = b.getInt(), n = b.getInt();
      require(n > 0 && n <= b.remaining());
      String text = StandardCharsets.UTF_8.newDecoder().decode(b.slice(b.position(), n)).toString();
      b.position(b.position() + n);
      setText.invoke(label, text);
      setColor.invoke(label, new Color(argb, true));
      setSize.invoke(label, size);
      setAlpha.invoke(label, alpha);
      drawLabel.invoke(label, x, y);
    }
  }

  private static void require(boolean valid) {
    if (!valid) throw new IllegalArgumentException("Invalid HUD1 or inconsistent loadout");
  }

  private static float number(ByteBuffer b) {
    float x = b.getFloat();
    require(Float.isFinite(x));
    return x;
  }

  private static boolean flag(ByteBuffer b) {
    int bit = b.getInt();
    require(bit == 0 || bit == 1);
    return bit != 0;
  }

  private void apply(ByteBuffer b, Ship ship) throws ReflectiveOperationException {
    ship.getLocation().set(number(b), number(b));
    ship.getVelocity().set(number(b), number(b));
    ship.setFacing(number(b));
    float hp = number(b);
    ship.setMaxHitpoints(number(b));
    ship.setHitpoints(hp);
    ship.setCurrentCR(number(b));
    var f = ship.getFluxTracker();
    f.setCurrFlux(number(b));
    capacity.setFloat(f, number(b));
    f.setHardFlux(number(b));
    f.setOverloadProgress(0);
    f.setOverloadDuration(number(b));
    vent.set(f, flag(b) ? venting : normal);
    system(b, ship.getSystem());
    system(b, ship.getPhaseCloak());
    float[][] grid = ship.getArmorGrid().getGrid();
    require(b.getInt() == grid.length && b.getInt() == grid[0].length);
    for (var col : grid) for (int y = 0; y < col.length; ++y) col[y] = number(b);
    var groups = ship.getGroups();
    require(b.getInt() == groups.size());
    int index = b.getInt();
    require(index >= -1 && index < groups.size());
    selected.set(ship, index == -1 ? null : groups.get(index));
    for (var group : groups) {
      boolean auto = flag(b);
      if (auto != group.isAutofiring()) {
        if (auto) group.toggleOn();
        else group.toggleOff();
      }
      var weapons = group.getWeapons();
      require(b.getInt() == weapons.size());
      int active = b.getInt();
      require(active >= -1 && active < weapons.size());
      if (active >= 0) group.setCurrentActive(active);
      for (var w : weapons) {
        w.setCurrAngle(number(b));
        w.setAmmo(b.getInt());
        w.setRemainingCooldownTo(number(b));
        w.setForceDisabled(flag(b));
      }
    }
  }

  private static final SystemState[] STATES = SystemState.values();

  private static void system(ByteBuffer b, ShipSystemAPI system) {
    int index = b.getInt();
    require(system == null ? index == -1 : index >= 0 && index < STATES.length);
    if (system == null) return;
    var state = STATES[index];
    float level = number(b);
    system.setAmmo(b.getInt());
    float remaining = number(b);
    // In RC10 setCooldownRemaining also forces COOLDOWN, even for zero.
    if (state == SystemState.COOLDOWN) system.setCooldownRemaining(remaining);
    else system.forceState(state, state == SystemState.OUT ? 1f - level : level);
    system.setAmmoReloadProgress(number(b));
  }

  // Use only RC10's map pane. Warroom.show(), the order buttons and command input
  // would act on the detached display fleet and could never affect the real battle.
  private void map(ByteBuffer packet, boolean visible, float mx, float my) throws Exception {
    require(packet.remaining() == 16);
    float side = number(packet), dx = number(packet), dy = number(packet), wheel = number(packet);
    require(side > 0 && side < 1_000_000);
    if (mapInput == null) {
      var world = engine.getCombatMap();
      float half = side / 2;
      world.o00000(-half, half, -half, half);
      engine.setCombatMap(world);
      engine.getObjects().add(player);
      var room = field(CombatState.class, "warroom");
      room.set(ui, room.getType().getConstructor(CombatState.class, com.fs.starfarer.ui.interfacenew.class)
          .newInstance(ui, ui.getWidgetPanel()));
      mapInput = new DisplayUI.RefitInput();
    }
    if (onMap != visible) {
      if (visible) engine.getObjects().add(enemy);
      else engine.getObjects().remove(enemy);
      onMap = visible;
    }
    var map = ui.getWarroom().getMapDisplay();
    engine.getPlayerPOVFog().updateVisibility();
    int rows = org.lwjgl.opengl.Display.getHeight();
    my += (rows - height) / 2;
    mapInput.navigate(map, (int) mx, (int) my, (int) wheel);
    if (dx != 0 || dy != 0) {
      var center = map.computeWorldLocation(width / 2f - dx, rows / 2f + dy);
      map.centerOn(center.x, center.y);
    }
    // Zoom and fading continue on the presentation clock, including while paused.
    long now = System.nanoTime();
    map.advance(mapTime == 0 ? .25f : Math.clamp((now - mapTime) * 1e-9f, 0f, .1f));
    mapTime = now;
    glViewport(0, 0, width, rows);
    glMatrixMode(GL_PROJECTION);
    glLoadIdentity();
    glOrtho(0, width, 0, rows, -1000, 1000);
    glMatrixMode(GL_MODELVIEW);
    glLoadIdentity();
    map.renderGridAndIcons(1f);
    cursor.setNormalBlend();
    cursor.render(mx, my - cursor.getHeight());
  }

  void draw(ByteBuffer packet) throws Exception {
    require(packet.getInt(0) == 0x31434c46);
    float cx = packet.getFloat(12), cy = packet.getFloat(16), span = packet.getFloat(20);
    float mx = packet.getFloat(24), my = packet.getFloat(28);
    int flags = packet.getInt(32), events = packet.getInt(36);
    require(events >= 0 && events <= 56 && span > 0 && Float.isFinite(cx + cy + span + mx + my));
    packet.position(40 + events * 20);
    if ((flags & 8) != 0 || !packet.hasRemaining()) return;
    require(packet.getInt() == 0x31445548);
    int size = packet.getInt();
    require(size > 0 && size <= 60 * 1024 - 8 && size <= packet.remaining());
    var b = packet.slice(packet.position(), size).order(ByteOrder.LITTLE_ENDIAN);
    float elapsed = number(b);
    float dt = last < 0 ? .25f : Math.clamp(elapsed - last, 0, .1f);
    boolean controlled = flag(b), visible = false, targeted = false;
    if (controlled) {
      apply(b, player);
      player.setHoldFire(flag(b));
      visible = flag(b);
      if (visible) apply(b, enemy);
      targeted = visible && flag(b);
      player.setAnyEnemiesInRange(flag(b));
      player.setSignificantEnemiesInRange(flag(b));
      player.setTimeDeployed(number(b));
      enemy.setShipTarget(flag(b) ? player : null);
      player.setShipTarget(targeted ? enemy : null);
    }
    float scale = span / height;
    var view = engine.getViewport();
    view.setWorldXtoScreenX(1);
    view.setWorldYtoScreenY(1);
    view.set(cx - width * scale / 2, cy - span / 2, width * scale, span);
    view.setViewMult(scale);
    view.setScale(scale);
    player.getMouseTarget().set(view.convertScreenXToWorldX(mx), view.convertScreenYToWorldY(my));
    if (autopilot != ((flags & 32) != 0)) {
      autopilot = !autopilot;
      ui.getMessageWidget().o00000(autopilot
          ? "Autopilot enabled. Any attempt at manual ship control will disable it."
          : "Autopilot disabled.");
    }
    boolean pause = (flags & 1) != 0;
    engine.setPaused(pause);
    boolean enteringPause = pause && !paused;
    if (paused != pause) {
      dt = .25f; // Complete the GUI fade even when the game clock is stopped.
      paused = pause;
      if (pause) ui.getMessageWidget().o00000("Paused. Press Space again to unpause.");
    }
    boolean showPoints = controlled && points(b, dt);
    var reticle = ui.getTargetReticleRenderer();
    if (controlled) {
      float status = targeted ? 1f : 0f;
      if (!targeted && visible && enemy.isTargetable()) {
        float distance = Vector2f.sub(player.getMouseTarget(), enemy.getLocation(), null).length();
        float radius = enemy.getCollisionRadius();
        if (distance <= radius + 120 && distance / scale < radius + 50) status = .75f;
      }
      boolean friendly = !player.isFighter() && !player.isStation() && !player.isStationModule();
      boolean settle = (pause || !visible) && status != enemyStatus;
      // The first pass starts fade-out for unmarked ships. Finish it even on a frozen clock.
      if (settle && status == 0) {
        if (friendly) reticle.o00000(player, .75f);
        reticle.o00000(0f);
      }
      if (status > 0) reticle.o00000(enemy, status);
      if (friendly) reticle.o00000(player, .75f);
      enemyStatus = status;
      // The pending ShipInfo widget only binds its ship at the end of its first advance.
      if (last < 0) ui.getWidgetPanel().advance(0);
      ui.getWidgetPanel().advance(dt);
      reticle.o00000(settle ? .25f : dt);
      fadeArc.invoke(arc, dt);
      if (arc.Ò00000() != player.getSelectedGroup()) switchArc.invoke(arc, player.getSelectedGroup());
    }
    last = elapsed;
    messageStep.invoke(ui.getMessageWidget(), enteringPause ? .5f : dt);
    if ((flags & 2) != 0) {
      packet.position(packet.position() + size);
      if (controlled) map(packet, visible, mx, my);
      GLListManager.nextFrame();
      return;
    }
    glMatrixMode(GL_PROJECTION);
    glLoadIdentity();
    glOrtho(view.getLLX(), view.getLLX() + width * scale, view.getLLY(), view.getLLY() + span, -1000, 1000);
    glMatrixMode(GL_MODELVIEW);
    glLoadIdentity();
    glEnable(GL_TEXTURE_2D);
    glColor4f(1, 1, 1, 1);
    glEnable(GL_BLEND);
    glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    labels(b);
    if (visible) enemy.render(CombatEngineLayers.FF_INDICATORS_LAYER, view);
    if (controlled) arc.String();
    glMatrixMode(GL_PROJECTION);
    glLoadIdentity();
    glOrtho(0, width, 0, height, -1000, 1000);
    glMatrixMode(GL_MODELVIEW);
    glLoadIdentity();
    messageDraw.invoke(ui.getMessageWidget(), 20f, height - 20f, 1f);
    if (controlled) {
      if (showPoints) objective.renderJustFP(1f);
      // CombatState dims the bottom-left panel as the target approaches it.
      var lock = reticle.o00000();
      var at = lock == null ? null : (Vector2f) pivot.invoke(lock);
      ui.getShipInfo().setBrightness(at == null ? 1f : Math.clamp((at.length() - 200) / 400, .25f, 1f));
      ui.getWidgetPanel().render(1f);
      reticle.o00000(scale, 1f, null);
    }
    cursor.setNormalBlend();
    cursor.render(mx, my - cursor.getHeight());
    GLListManager.nextFrame();
  }
}
