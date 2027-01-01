import static com.starsector.prepatcher.headless.client.MissionProtocol.text;
import static org.lwjgl.opengl.GL11.*;

import com.fs.graphics.Sprite;
import com.fs.graphics.util.Fader;
import com.fs.graphics.util.GLListManager;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.combat.BattleObjectiveAPI;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatFleetManager;
import com.fs.starfarer.combat.entities.BattleObjective;
import com.fs.starfarer.api.combat.ShipSystemAPI;
import com.fs.starfarer.api.combat.ShipSystemAPI.SystemState;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.OoOO;
import com.fs.starfarer.combat.entities.terrain.Asteroid;
import com.fs.starfarer.combat.entities.terrain.Cloud;
import com.fs.starfarer.combat.systems.WeaponGroup;
import com.fs.starfarer.renderers.A;
import com.fs.starfarer.renderers.F;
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
import java.util.LinkedHashMap;
import org.lwjgl.util.vector.Vector2f;

/** RC10's own widgets, bound to detached display models. No ship is deployed on this side. */
final class CombatHud {
  private final CombatState ui;
  private final boolean fleet;
  private final CombatEngine engine = CombatEngine.getInstance();
  private final boolean[][] visibility;
  private Ship player;
  private final Ship enemy;
  private int playerId;
  private final LinkedHashMap<Integer, CombatFleetManager.O0> units = new LinkedHashMap<>();
  private int width, height;
  private final Field selected, capacity, vent;
  private final Object normal, venting;
  private final Method messageStep, messageDraw, fadeArc, switchArc, pivot;
  private final A arc;
  private final Object damage, status;
  private final Method setText, setColor, setSize, setAlpha, drawLabel;
  private final Sprite cursor = new Sprite("graphics/cursors/cursor_blue.png");
  private O objective;
  private com.fs.starfarer.ui.d orders, replacement;
  private boolean paused, autopilot;
  private PanelInput mapInput;
  private boolean onMap, centered;
  private long mapTime;
  private long lastFrame;
  private final Field indicator = field(Ship.class, "ffInd");
  private final Sprite allyCursor = new Sprite("graphics/cursors/cursor_red.png");
  private final LinkedHashMap<Integer, Contact> contacts = new LinkedHashMap<>();
  private Ship lastTarget, lastHover;
  private boolean vanished, abbreviated;

  private static final class Contact {
    final String variant;
    Ship ship;
    boolean seen, hover, mapped;

    Contact(String variant) {
      this.variant = variant;
    }
  }

  private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
    var f = type.getDeclaredField(name);
    f.setAccessible(true);
    return f;
  }

  CombatHud(FleetMember pilot, FleetMember opponent, int width, int height) throws Exception {
    this(new CombatState(), pilot, opponent, width, height);
  }

  CombatHud(CombatState ui, int width, int height) throws Exception {
    this(ui, null, null, width, height);
  }

  private CombatHud(CombatState ui, FleetMember pilot, FleetMember opponent, int width, int height) throws Exception {
    this.ui = ui;
    fleet = pilot == null;
    this.width = width;
    this.height = height;
    ui.init(AppDriver.getInstance().getSession());
    GameResources.activate(ui, GameState.COMBAT);
    engine.setCombatUI(ui);
    if (!fleet) engine.createDummyFleetsIfNeeded();
    var setup = CombatState.class.getDeclaredMethod("resetSomeUIThings");
    setup.setAccessible(true);
    setup.invoke(ui);
    // CombatFleetManager.spawnFleetMember would run ten Ship.advance calls even at deployment time zero.
    if (fleet) {
      player = engine.getFakePlayerShip();
      enemy = null;
    } else {
      pilot.setShipName("A");
      opponent.setShipName("B");
      opponent.setOwner(1);
      player = pilot.instantiateForCombat(null, 0, engine.getFleetManager(0));
      enemy = opponent.instantiateForCombat(null, 0, engine.getFleetManager(1));
      enemy.setOwner(1);
      enemy.setOriginalOwner(1);
      indicator(enemy);
    }
    ui.setPlayerShip(player);
    var fog = engine.getPlayerPOVFog();
    visibility = fleet ? (boolean[][]) field(fog.getClass(), "Ó00000").get(fog) : null;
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

  void resize(int width, int height) throws ReflectiveOperationException {
    this.width = width;
    this.height = height;
    GameResources.resize(ui, width, height);
    if (objective != null) objective.getPosition().setLocation(width - O.WIDTH - 20, height - O.HEIGHT - 20);
  }

  private Ship member(int id, int owner, int slot) throws IllegalAccessException {
    var manager = engine.getFleetManager(owner);
    var member = manager.getFleet().Ó00000().get(slot);
    var unit = units.get(id);
    if (unit == null) {
      var ship = member.instantiateForCombat(null, 0, manager);
      ship.setOwner(owner);
      ship.setOriginalOwner(owner);
      indicator(ship);
      unit = new CombatFleetManager.O0(member, ship);
      units.put(id, unit);
      manager.getDeployed().add(unit);
      manager.getAllEverDeployed().add(unit);
      manager.removeFromReserves(member);
      engine.getObjects().add(ship);
      // Direct membership skips RC10's combat callbacks. Mirror the flag
      // CombatEngine.isShipAlive reads for the war room's retreat prompt.
      ship.setWasRemoved(false);
    }
    require(unit.getMember() == member);
    return unit.getShip();
  }

  /** Fill only the display grid. RC10 renders this grid itself, with its low-resolution map atlas. */
  void nebula(ByteBuffer b) throws ReflectiveOperationException {
    var grid = engine.getCloudSystem();
    require(b.getInt() > 0 && b.getInt() == grid.getLeftOf() && b.getInt() == grid.getBelow()
        && b.getInt() == grid.getTilesHigh() && number(b) == grid.getTileSizeInPixels() && b.remaining() % 8 == 0);
    var tile = field(Cloud.class, "ô00000");
    while (b.hasRemaining()) {
      int packed = b.getInt(), index = packed >>> 4;
      int x = index / grid.getTilesHigh(), y = index % grid.getTilesHigh();
      float thickness = number(b);
      require(x < grid.getTilesWide() && thickness > 0);
      grid.setHasNebula(x, y, thickness);
      tile.set(grid.getCloud(x, y), new Cloud.o(packed & 3, packed >> 2 & 3));
    }
  }

  private final Field capTime = field(BattleObjective.class, "capTime"), capProgress = field(BattleObjective.class, "capProgress"),
      overlay = field(BattleObjective.class, "overlayFader"), bar = field(BattleObjective.class, "progress"),
      barColor = field(bar.getType(), "Ô00000"), objectiveMarker = field(BattleObjective.class, "ffInd"),
      markerList = field(F.class, "Õ00000");
  private static final F.o[] SHAPES = F.o.values();

  void terrain(ByteBuffer b) throws java.nio.charset.CharacterCodingException, IllegalAccessException {
    int count = b.getInt();
    var objectives = engine.getObjectives();
    for (int i = 0; i < count; ++i) {
      int length = b.getInt();
      String type = StandardCharsets.UTF_8.newDecoder().decode(b.slice(b.position(), length)).toString();
      b.position(b.position() + length);
      float x = number(b), y = number(b);
      int importance = b.getInt(), owner = b.getInt();
      if (i == objectives.size()) {
        var objective = new BattleObjective(type, new Vector2f(x, y), BattleObjectiveAPI.Importance.values()[importance]);
        engine.getObjects().add(objective);
      }
      var objective = (BattleObjective) objectives.get(i);
      objective.getLocation().set(x, y);
      objective.setOwner(owner);
      var marker = (F) objectiveMarker.get(objective);
      int index = b.getInt();
      require(index >= 0 && index < SHAPES.length);
      var shape = SHAPES[index];
      int rgb = b.getInt();
      if (shape != marker.o00000()) {
        // The GL list caches geometry for one shape, even across a skipped transition.
        GLListManager.invalidateList((GLListManager.GLListToken) markerList.get(marker));
        marker.o00000(shape);
        marker.o00000(new Color(rgb, true));
      }
      marker.Õ00000().setBrightness(number(b));
      capTime.setFloat(objective, number(b));
      capProgress.setFloat(objective, number(b));
      ((Fader) overlay.get(objective)).setBrightness(number(b));
      var progress = bar.get(objective);
      int tint = b.getInt();
      if (((Color) barColor.get(progress)).getRGB() != tint) barColor.set(progress, new Color(tint, true));
    }
    // RC10 centers once, even when the opening deployment is automatic.
    // Its mission maps are centered on (0,0), with objectives shown from the player's quarter.
    if (!centered) {
      ui.getWarroom().centerOn(0, objectives.isEmpty() ? 0 : -engine.getMapHeight() / 4);
      centered = true;
    }
    int rocks = b.getInt();
    require(rocks >= 0 && rocks <= b.remaining() / 16);
    var asteroids = engine.getAsteroids();
    for (int i = asteroids.size() - 1; i >= rocks; --i) engine.getObjects().remove(asteroids.get(i));
    for (int i = 0; i < rocks; ++i) {
      if (i == asteroids.size()) engine.getObjects().add(new Asteroid());
      var asteroid = (Asteroid) asteroids.get(i);
      asteroid.getLocation().set(number(b), number(b));
      asteroid.setCollisionRadius(number(b));
      asteroid.setOwner(b.getInt());
    }
    // RC10 owns the reveal sprites and their fades. Replay only this pass, then
    // restore the owner's exact grid for radar and command input before UI advance.
    var fog = engine.getPlayerPOVFog();
    int circles = b.getInt();
    require(circles >= 0 && circles <= b.remaining() / 16);
    for (int i = 0; i < circles; ++i)
      fog.revealAroundPoint(b.getInt(), number(b), number(b), number(b));
    require(b.getInt() == visibility.length && b.getInt() == visibility[0].length);
    for (var column : visibility) {
      int bits = 0;
      for (int y = 0; y < column.length; ++y) {
        if ((y & 7) == 0) bits = b.get();
        column[y] = (bits & (1 << (y & 7))) != 0;
      }
    }
    require(!b.hasRemaining());
  }

  private record FleetFrame(ByteBuffer roster, ByteBuffer terrain, ByteBuffer orders) {}

  private FleetFrame fleet(ByteBuffer b) throws Exception {
    require(b.getInt() == 0x31544c46);
    int id = b.getInt(), slot = b.getInt();
    if (id != playerId) {
      player = slot < 0 ? engine.getFakePlayerShip() : member(id, 0, slot);
      ui.setPlayerShip(player);
      playerId = id;
      orders = replacement = null;
      lastTarget = lastHover = null;
    }
    var own = engine.getPlayerFleetManager();
    fleetPoints(b);
    var members = own.getFleet().Ó00000();
    require(b.getInt() == members.size());
    var roster = b.slice(b.position(), members.size() * 4).order(ByteOrder.LITTLE_ENDIAN);
    b.position(b.position() + roster.remaining());
    int bytes = b.getInt();
    var terrain = b.slice(b.position(), bytes).order(ByteOrder.LITTLE_ENDIAN);
    b.position(b.position() + bytes);
    bytes = b.getInt();
    var assignments = b.slice(b.position(), bytes).order(ByteOrder.LITTLE_ENDIAN);
    b.position(b.position() + bytes);
    return new FleetFrame(roster, terrain, assignments);
  }

  void fleetPoints(ByteBuffer b) {
    var own = engine.getPlayerFleetManager();
    int max = b.getInt(), cp = b.getInt();
    // RC10 computes spent deployment points from the deployed members on the display.
    if (max != own.getMaxStrength()) own.setMaxStrength(max);
    var tasks = engine.getPlayerTaskManager();
    int delta = cp - tasks.getCommandPointsLeft();
    if (delta != 0) {
      var points = tasks.getCommandPointsStat();
      points.setBaseValue(points.getBaseValue() + delta);
    }
  }

  // Contacts instantiate newly deployed ships. Apply the roster after that
  // pass so the very first snapshot also restores their retreat state.
  private void roster(ByteBuffer b) {
    var own = engine.getPlayerFleetManager();
    for (var member : own.getFleet().Ó00000()) {
      int flags = b.getInt(), status = flags & 7;
      if (status == 1) own.addToReserves(member);
      else own.removeFromReserves(member);
      if (status == 1) continue;
      var unit = own.getDeployedFleetMember(member);
      if (unit == null) continue;
      if (status == 0) {
        unit.setDirectRetreat((flags & 8) != 0);
        unit.getShip().setRetreating((flags & 16) != 0, (flags & 32) != 0);
        continue;
      }
      own.getDeployed().remove(unit);
      engine.getObjects().remove(unit.getShip());
      unit.getShip().setWasRemoved(true);
      if (status == 2) own.getDestroyed().add(member);
      if (status == 3) own.getDisabled().add(unit);
      if (status == 4) own.getRetreated().add(member);
    }
  }

  void toggleArcs() { arc.Õ00000(); }

  void messages(int rows, float dt) throws ReflectiveOperationException {
    messageStep.invoke(ui.getMessageWidget(), dt);
    if (!ui.isHideHud() || ui.isShowingDialog())
      messageDraw.invoke(ui.getMessageWidget(), 20f, rows - 20f, 1f);
  }

  private void statuses(ByteBuffer b) {
    boolean present = b.remaining() >= 4 && b.getInt(b.position()) == 0x31535453;
    if (present) b.getInt();
    var speed = player.getStats().getMaxSpeed();
    if (present && flag(b)) speed.modifyFlat("zero_flux_boost", number(b));
    else speed.unmodifyFlat("zero_flux_boost");
    if (!present) return;
    var list = ui.getShipInfo().getStatusList();
    int count = b.getInt();
    require(count >= 0 && count <= b.remaining() / 20);
    for (int i = 0; i < count; ++i) {
      int key = b.getInt(), flags = b.getInt();
      require(key >= 0 && (flags & ~3) == 0);
      // API rows keep their position. RC10 moves system and travel drive rows to the end.
      list.maintainStatusFor(key, text(b), text(b), text(b), (flags & 1) != 0, (flags & 2) == 0);
    }
  }

  private void wings(ByteBuffer b) {
    if (b.remaining() < 4 || b.getInt(b.position()) != 0x31474e57) return;
    require(b.remaining() >= 12);
    b.getInt();
    boolean regroup = flag(b);
    int percent = b.getInt();
    // RC10 creates both labels even with no deployed wings on the display side.
    // ShipInfo's advance hides them again every frame, so restore them afterwards.
    if (orders == null) {
      var info = ui.getShipInfo();
      String type = info.getClass().getPackageName() + ".D";
      var pane = info.getChildrenCopy().stream().filter(c -> c.getClass().getName().equals(type))
          .findFirst().orElseThrow();
      var labels = ((com.fs.starfarer.ui.interfacenew) pane).getChildrenCopy();
      orders = (com.fs.starfarer.ui.d) labels.get(0);
      replacement = (com.fs.starfarer.ui.d) labels.get(1);
    }
    orders.setText(regroup ? "      orders: regroup" : "      orders: engage");
    orders.setOpacity(1);
    replacement.setText("replacement rate: " + (percent < 10 ? "  " : percent < 100 ? " " : "") + percent + "%");
    replacement.setOpacity(1);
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

  private void pose(ByteBuffer b, Ship ship) throws ReflectiveOperationException {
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
  }

  private void apply(ByteBuffer b, Ship ship) throws ReflectiveOperationException {
    pose(b, ship);
    system(b, ship.getSystem());
    system(b, ship.getPhaseCloak());
    int width = b.getInt(), height = b.getInt();
    var armor = ship.getArmorGrid();
    if (ship.isHulk()) {
      float cell = number(b);
      int left = b.getInt(), below = b.getInt();
      require(cell > 0 && width >= 4 && height >= 4 && width <= b.remaining() / 4 / height
          && left >= 2 && left <= width - 2 && below >= 2 && below <= height - 2);
      if (armor.getGridWidth() != width || armor.getGridHeight() != height || armor.getLeftOf() != left
          || armor.getBelow() != below || armor.getCellSize() != cell) {
        // The RC10 constructor rounds each extent up, then adds a two-cell
        // border. Choose a length inside the corresponding cell.
        armor = new OoOO(ship, ship.getHullSpec(), cell,
            (left - 2.5f) * cell, (width - left - 2.5f) * cell,
            (height - below - 2.5f) * cell, (below - 2.5f) * cell);
        field(Ship.class, "armorGrid").set(ship, armor);
      }
    }
    float[][] grid = armor.getGrid();
    require(width == grid.length && height == grid[0].length);
    for (var col : grid) for (int y = 0; y < col.length; ++y) col[y] = number(b);
    groups(b, ship);
  }

  private void groups(ByteBuffer b, Ship ship) throws ReflectiveOperationException {
    var groups = ship.getGroups();
    int count = b.getInt(), index = b.getInt();
    if (ship.isHulk() && count == 0) {
      // RC10 clears the list when the hull splits but keeps the selected group for the range readout.
      require(index == -1);
      groups.clear();
      return;
    }
    require(count == groups.size() && index >= -1 && index < count);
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

  private void indicator(Ship ship) throws IllegalAccessException {
    var marker = (F) indicator.get(ship);
    marker.o00000(0f, ship.getOwner(), ship.isAlly());
    marker.o00000(.25f, ship.getOwner(), ship.isAlly());
  }

  private Contact fighter(int owner, String variant) throws IllegalAccessException {
    var c = new Contact(variant);
    try {
      var m = new FleetMember(owner, variant, FleetMemberType.SHIP);
      if (!m.getVariant().isFighter() || !variant.equals(m.getVariant().getHullVariantId())) return c;
      var s = m.instantiateForCombat(null, 0, engine.getFleetManager(owner));
      s.setName(null);
      s.setOwner(owner);
      s.setOriginalOwner(owner);
      indicator(s);
      c.ship = s;
    } catch (RuntimeException missing) {
      // A dynamically generated loadout may be absent from the display installation.
      System.err.println("Skipping HUD fighter " + variant + ": " + missing);
    }
    return c;
  }

  private Ship fighters(ByteBuffer b, boolean map, Ship target) throws Exception {
    abbreviated = false;
    int count = 0;
    if (b.remaining() >= 4 && b.getInt(b.position()) == 0x31525446) {
      b.getInt();
      count = b.getInt();
      require(count > 0 && count <= (fleet ? b.remaining() / 72 : 32));
    }
    for (int i = 0; i < count; ++i) {
      int size = b.getInt();
      require(size > 68 && size <= 4096 && size <= b.remaining());
      var row = b.slice(b.position(), size).order(ByteOrder.LITTLE_ENDIAN);
      b.position(b.position() + size);
      int id = row.getInt(), owner = row.getInt(), bits = row.getInt(), n = row.getInt();
      require(id > 0 && (owner == 0 || owner == 1) && (bits & ~(fleet ? 31 : 15)) == 0 && n > 0 && n <= size - 68);
      String variant = StandardCharsets.UTF_8.newDecoder().decode(row.slice(row.position(), n)).toString();
      row.position(row.position() + n);
      int slot = (bits & 16) != 0 ? row.getInt() : -1;
      var c = contacts.get(id);
      if (c == null) {
        if (slot < 0) c = fighter(owner, variant);
        else {
          c = new Contact(variant);
          c.ship = member(id, owner, slot);
          require(variant.equals(c.ship.getSpec().getHullVariantId()));
          c.mapped = engine.getObjects().getList(Ship.class).contains(c.ship);
        }
        contacts.put(id, c);
      }
      require(!c.seen);
      if (!c.variant.equals(variant) || (c.ship != null && c.ship.getOwner() != owner)) continue;
      c.seen = true;
      if (c.ship == null) continue;
      pose(row, c.ship);
      c.ship.setShipTarget((bits & 4) != 0 ? player : null);
      c.hover = (bits & 2) != 0;
      if ((bits & 1) != 0) {
        require(target == null);
        target = c.ship;
        abbreviated = (bits & 8) == 0;
        if (!abbreviated) {
          try {
            groups(row, c.ship);
          } catch (IllegalArgumentException changed) {
            // A rebuilt weapon group can no longer back a detailed weapon list.
            abbreviated = true;
          }
        }
      }
    }
    vanished = false;
    for (var it = contacts.values().iterator(); it.hasNext();) {
      var c = it.next();
      boolean show = c.ship != null && (map || fleet) && (c.seen || fleet && player == c.ship);
      if (show != c.mapped) {
        if (show) engine.getObjects().add(c.ship);
        else engine.getObjects().remove(c.ship);
        c.mapped = show;
      }
      if (!c.seen) {
        it.remove();
        if (c.ship != null) vanished = true;
      }
      c.seen = false;
    }
    return target;
  }

  private float distance(Ship ship) {
    var p = ship.getLocation();
    var m = player.getMouseTarget();
    float x = m.x - p.x, y = m.y - p.y;
    return (float) Math.sqrt(x * x + y * y);
  }

  private Ship hover(boolean visible, float scale) {
    Ship near = visible ? enemy : null;
    float best = visible ? distance(enemy) : Float.MAX_VALUE;
    for (var c : contacts.values()) {
      if (c.ship == null || !c.hover) continue;
      float d = distance(c.ship);
      if (d < best) {
        near = c.ship;
        best = d;
      }
    }
    if (near == null || !near.isTargetable()) return null;
    float r = near.getCollisionRadius();
    return best <= r + 120 && best / scale < r + 50 ? near : null;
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
      mapInput = new PanelInput();
    }
    if (onMap != visible) {
      if (visible) engine.getObjects().add(enemy);
      else engine.getObjects().remove(enemy);
      onMap = visible;
    }
    var map = ui.getWarroom().getMapDisplay();
    engine.getPlayerPOVFog().updateVisibility();
    mapInput.navigate(map, (int) mx, (int) my, (int) wheel);
    if (dx != 0 || dy != 0) {
      var center = map.computeWorldLocation(width / 2f - dx, height / 2f + dy);
      map.centerOn(center.x, center.y);
    }
    // Zoom and fading continue on the presentation clock, including while paused.
    long now = System.nanoTime();
    map.advance(mapTime == 0 ? .25f : Math.clamp((now - mapTime) * 1e-9f, 0f, .1f));
    mapTime = now;
    glViewport(0, 0, width, height);
    glMatrixMode(GL_PROJECTION);
    glLoadIdentity();
    glOrtho(0, width, 0, height, -1000, 1000);
    glMatrixMode(GL_MODELVIEW);
    glLoadIdentity();
    // Warroom uses destination alpha as a temporary fog mask.
    org.lwjgl.opengl.GL14.glBlendEquation(org.lwjgl.opengl.GL14.GL_FUNC_ADD);
    map.renderGridAndIcons(1f);
    cursor.setNormalBlend();
    cursor.render(mx, my - cursor.getHeight());
    // Keep the map RGB and discard the temporary mask before Vulkan composition.
    glDisable(GL_SCISSOR_TEST);
    glColorMask(false, false, false, true);
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT);
    glColorMask(true, true, true, true);
  }

  void draw(ByteBuffer packet) throws Exception {
    require(packet.getInt(0) == 0x31434c46);
    float cx = packet.getFloat(12), cy = packet.getFloat(16), span = packet.getFloat(20);
    float mx = packet.getFloat(24), my = packet.getFloat(28);
    int flags = packet.getInt(32), events = packet.getInt(36);
    require(events >= 0 && events <= 56 && span > 0 && Float.isFinite(cx + cy + span + mx + my));
    if (!fleet) packet.position(DisplayUI.payload(packet));
    if ((flags & 8) != 0 || !packet.hasRemaining()) return;
    require(packet.getInt() == 0x31445548);
    int size = packet.getInt();
    require(size > 0 && size <= 60 * 1024 - 8 && size <= packet.remaining());
    var b = packet.slice(packet.position(), size).order(ByteOrder.LITTLE_ENDIAN);
    number(b); // HUD1 battle time stops on pause. CombatState advances UI on the display clock.
    long now = System.nanoTime();
    boolean first = lastFrame == 0;
    float dt = first ? .25f : Math.clamp((now - lastFrame) * 1e-9f, 0f, .1f);
    lastFrame = now;
    var snapshot = fleet ? fleet(b) : null;
    int state = b.getInt();
    require(state == 0 || state == 1 || fleet && state == 2);
    boolean instruments = state != 0, visible = false, targeted = false;
    if (state == 2) {
      player.setHulk(true);
      player.setOwner(b.getInt());
    }
    if (instruments) {
      apply(b, player);
      player.setHoldFire(flag(b));
      visible = flag(b);
      if (visible) apply(b, enemy);
      targeted = visible && flag(b);
      player.setAnyEnemiesInRange(flag(b));
      player.setSignificantEnemiesInRange(flag(b));
      player.setTimeDeployed(number(b));
      boolean threatened = flag(b);
      if (enemy != null) enemy.setShipTarget(threatened ? player : null);
    }
    float scale = span / height;
    var view = engine.getViewport();
    view.setWorldXtoScreenX(1);
    view.setWorldYtoScreenY(1);
    view.set(cx - width * scale / 2, cy - span / 2, width * scale, span);
    view.setViewMult(scale);
    view.setScale(scale);
    player.getMouseTarget().set(view.convertScreenXToWorldX(mx), view.convertScreenYToWorldY(my));
    if (!fleet || (flags & 2) == 0) messageStep.invoke(ui.getMessageWidget(), dt);
    if (!fleet && autopilot != ((flags & 32) != 0)) {
      autopilot = !autopilot;
      ui.getMessageWidget().o00000(autopilot
          ? "Autopilot enabled. Any attempt at manual ship control will disable it."
          : "Autopilot disabled.");
    }
    boolean pause = (flags & 1) != 0;
    if (!fleet) engine.setPaused(pause);
    // RC10 posts this on a pause command. The first, frozen pilot frame is not one.
    if (!first && pause && !paused && !fleet) ui.getMessageWidget().o00000("Paused. Press Space again to unpause.");
    paused = pause;
    boolean showPoints = instruments && points(b, dt);
    var target = fighters(b, instruments && (flags & 2) != 0, targeted ? enemy : null);
    if (fleet) {
      roster(snapshot.roster());
      terrain(snapshot.terrain());
      ((OrderInput) engine.getPlayerTaskManager()).read(snapshot.orders());
    }
    if (fleet && ((flags & 2) != 0 || ui.isShowingDialog())) {
      player.setShipTarget(target);
      return;
    }
    var hover = instruments ? hover(visible, scale) : null;
    var reticle = ui.getTargetReticleRenderer();
    player.setShipTarget(target);
    if (!instruments) {
      lastHover = lastTarget = null;
      reticle.o00000(0f);
      reticle.o00000(.25f);
    } else {
      boolean settle = vanished || !fleet && !visible && (lastTarget == enemy || lastHover == enemy);
      if (settle) {
        reticle.o00000(0f);
        reticle.o00000(.25f);
      }
      if (target != null && (!fleet || engine.getPlayerPOVFog().isVisible(target)))
        reticle.o00000(target, abbreviated ? .75f : 1f);
      if (hover != null && hover != target) reticle.o00000(hover, .75f);
      if (!player.isShuttlePod() && !player.isFighter() && !player.isStation() && !player.isStationModule()) reticle.o00000(player, .75f);
      lastTarget = target;
      lastHover = hover;
      // The pending ShipInfo widget only binds its ship at the end of its first advance.
      if (first) ui.getWidgetPanel().advance(0);
      statuses(b);
      ui.getWidgetPanel().advance(dt);
      wings(b);
      reticle.o00000(settle ? .25f : dt);
      fadeArc.invoke(arc, dt);
      if (arc.Ò00000() != player.getSelectedGroup()) switchArc.invoke(arc, player.getSelectedGroup());
    }
    if ((flags & 2) != 0) {
      packet.position(packet.position() + size);
      if (instruments) map(packet, visible, mx, my);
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
    if (visible) enemy.render(CombatEngineLayers.FF_INDICATORS_LAYER, view);
    for (var c : contacts.values())
      if (c.ship != null) c.ship.render(CombatEngineLayers.FF_INDICATORS_LAYER, view);
    if (fleet) {
      for (var o : engine.getObjectives()) ((BattleObjective) o).render(CombatEngineLayers.FF_INDICATORS_LAYER, view);
      for (var o : engine.getObjectives()) ((BattleObjective) o).render(CombatEngineLayers.JUST_BELOW_WIDGETS, view);
    }
    if (!ui.isHideHud()) labels(b);
    if (instruments && !player.isHulk()) arc.String();
    if (ui.isHideHud()) {
      GLListManager.nextFrame();
      return;
    }
    glMatrixMode(GL_PROJECTION);
    glLoadIdentity();
    glOrtho(0, width, 0, height, -1000, 1000);
    glMatrixMode(GL_MODELVIEW);
    glLoadIdentity();
    messageDraw.invoke(ui.getMessageWidget(), 20f, height - 20f, 1f);
    if (fleet) ui.getWarroom().getObjectiveWidget().renderJustFP(1f);
    if (instruments) {
      if (showPoints) objective.renderJustFP(1f);
      // CombatState dims the bottom-left panel as the target approaches it.
      var lock = reticle.o00000();
      var at = lock == null ? null : (Vector2f) pivot.invoke(lock);
      ui.getShipInfo().setBrightness(at == null ? 1f : Math.clamp((at.length() - 200) / 400, .25f, 1f));
      ui.getWidgetPanel().render(1f);
      var icon = !fleet || lock == null ? null : ui.getRibbon().getIconFor(lock.õ00000());
      reticle.o00000(scale, 1f, icon == null ? null : icon.o00000());
    }
    Sprite pointer = hover != null && hover.getOwner() == engine.getPlayerId()
        && distance(hover) / scale < hover.getCollisionRadius()
        ? allyCursor : cursor;
    pointer.setNormalBlend();
    pointer.render(mx, my - pointer.getHeight());
    GLListManager.nextFrame();
  }
}
