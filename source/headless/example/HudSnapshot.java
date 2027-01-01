import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.combat.FogOfWarAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipSystemAPI.SystemState;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatFleetManager;
import com.fs.starfarer.combat.entities.BattleObjective;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.E;
import com.fs.starfarer.combat.entities.terrain.Asteroid;
import com.fs.starfarer.combat.systems.F;
import com.fs.starfarer.combat.systems.Q;
import com.fs.starfarer.combat.systems.WeaponGroup;
import com.fs.starfarer.renderers.P;
import com.starsector.prepatcher.headless.client.MissionProtocol;
import com.starsector.prepatcher.headless.client.MissionProtocol.Part;
import com.starsector.prepatcher.headless.client.PilotLink;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import com.starsector.prepatcher.headless.core.FleetOrders;
import com.starsector.prepatcher.headless.core.HudCommands;
import com.starsector.prepatcher.headless.core.HudCommands.Ripple;
import com.starsector.prepatcher.headless.core.PilotStatuses.Row;
import com.starsector.prepatcher.headless.core.PilotVisibility;
import java.awt.Color;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.lwjgl.util.vector.Vector2f;

/** Readout for RC10 ship widgets and the command map. Never select a weapon on the observer's behalf. */
final class HudSnapshot {
  private static final VarHandle ACTIVE, LABELS, VISIBILITY;
  private static final VarHandle STATUS_KEY, STATUS_ICON, STATUS_NAME, STATUS_TEXT, STATUS_DEBUFF;
  private static final Method COLOR;
  static {
    try {
      // WeaponGroup.getActiveWeapon() can call selectNextActive().
      ACTIVE = MethodHandles.privateLookupIn(WeaponGroup.class, MethodHandles.lookup())
          .findVarHandle(WeaponGroup.class, "active", Q.class);
      LABELS = read(CombatEngine.class.getMethod("getFloatingTextManager").getReturnType(), "super");
      VISIBILITY = read(CombatEngine.class.getMethod("getPlayerPOVFog").getReturnType(), "Ó00000");
      COLOR = P.class.getMethod("return");
      // F.advance has already run the script. Its row type has no public key getter.
      var rows = (ParameterizedType) F.class.getMethod("getStatusData").getGenericReturnType();
      var row = (Class<?>) rows.getActualTypeArguments()[0];
      STATUS_KEY = read(row, "Ò00000");
      STATUS_ICON = read(row, "super");
      STATUS_NAME = read(row, "Õ00000");
      STATUS_TEXT = read(row, "Ó00000");
      STATUS_DEBUFF = read(row, "String");
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static final int PANEL = 60 * 1024;
  private final ByteBuffer b = ByteBuffer.allocate(PANEL + Ripples.MAX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
  private final Ripples ripples = new Ripples();
  private final ArrayList<Object> statusKeys = new ArrayList<>();
  private final ArrayList<Row> maintained = new ArrayList<>();

  private final boolean fleet;
  private ByteBuffer messages;

  HudSnapshot(boolean fleet) { this.fleet = fleet; }

  byte[] capture(float elapsed, ShipAPI pilot, ShipAPI enemy, int target, List<Ripple> arrivals) {
    b.clear().limit(PANEL).putInt(0x31445548).putInt(0).putFloat(elapsed);
    var player = (Ship) pilot;
    // Fleet command and target selection remain available from the wreck.
    boolean hulk = fleet && player.isHulk();
    boolean instruments = hulk || player.isAlive() || fleet && player.isShuttlePod();
    if (fleet) fleet(player);
    b.putInt(hulk ? 2 : instruments ? 1 : 0);
    if (instruments) {
      if (hulk) b.putInt(player.getOwner());
      ship(player);
      b.putInt(player.isHoldFire() ? 1 : 0);
      b.putInt(enemy != null ? 1 : 0);
      if (enemy != null) {
        ship((Ship) enemy);
        b.putInt(player.getShipTarget() == enemy ? 1 : 0);
      }
      b.putInt(player.areAnyEnemiesInRange() ? 1 : 0);
      b.putInt(player.areSignificantEnemiesInRange() ? 1 : 0);
      b.putFloat(player.getTimeDeployedForCRReduction());
      b.putInt(enemy != null && enemy.getShipTarget() == player ? 1 : 0);
      if (!fleet) points();
    }
    if (instruments || fleet) fighters(player, target);
    if (instruments) {
      statuses(player);
      wings(player);
    }
    maintained.clear();
    labels();
    b.putInt(4, b.position() - 8);
    ripples.advance(elapsed, arrivals);
    ripples.write(b);
    return Arrays.copyOf(b.array(), b.position());
  }

  // Repeat a complete list across dropped frames, including the 150 ms interpolation interval.
  static final class Ripples {
    private static final int RINGS = HudCommands.MAX_RIPPLES;
    static final int MAX_BYTES = 8 + RINGS * 64;
    private record Wave(float start, Ripple r) {}
    private final ArrayDeque<Wave> waves = new ArrayDeque<>();

    void advance(float elapsed, List<Ripple> arrivals) {
      if (waves.isEmpty() && arrivals.isEmpty()) return;
      waves.removeIf(w -> {
        float age = elapsed - w.start - .15f;
        return w.r.frame() + age * w.r.rate() >= 60 || w.r.power() + age * w.r.slope() <= 0;
      });
      for (var r : arrivals) {
        if (waves.size() == RINGS) waves.removeFirst();
        waves.addLast(new Wave(elapsed, r));
      }
    }

    int bytes() { return waves.isEmpty() ? 0 : 8 + waves.size() * 64; }

    void write(ByteBuffer b) {
      if (waves.isEmpty()) return;
      b.limit(b.capacity()).putInt(0x314c5052).putInt(waves.size() * 64);
      for (var w : waves) {
        var r = w.r;
        b.putFloat(w.start).putFloat(r.x()).putFloat(r.y()).putFloat(r.vx()).putFloat(r.vy())
            .putFloat(r.size()).putFloat(r.growth()).putFloat(r.limit()).putFloat(r.power()).putFloat(r.slope())
            .putFloat(r.frame()).putFloat(r.rate()).putFloat(r.arcStart()).putFloat(r.arcEnd())
            .putFloat(r.attenuation()).putInt(r.flipped() ? 1 : 0);
      }
    }
  }

  private static VarHandle read(Class<?> type, String field) {
    try {
      return MethodHandles.privateLookupIn(type, MethodHandles.lookup())
          .unreflectVarHandle(type.getDeclaredField(field));
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static final VarHandle KIND = read(P.class, "class"),
      POSITION = read(P.class, "new"), OFFSET = read(P.class, "ÔO0000"),
      TEXT = read(P.class, "interface"), FADER = read(P.class, "while"), FADE = read(P.class, "öO0000"),
      SIZE = read(P.class, "Ø00000"), BASE = read(P.class, "o00000"), PULSE = read(P.class, "ö00000"),
      STRING = read(TEXT.varType(), "õo0000");

  private static final VarHandle DIRTY = read(MutableStat.class, "needsRecompute"),
      DIRTY_BONUS = read(StatBonus.class, "needsRecompute"), STATS = read(FleetMember.class, "stats");
  private static final VarHandle[] MODIFIERS = {read(MutableStat.class, "flatMods"),
      read(MutableStat.class, "percentMods"), read(MutableStat.class, "multMods")};

  // RC10 can leave the mission bonus dirty until the player spends a point. Recompute on a
  // detached stat. Even MutableStat.createCopy() initializes missing maps on its source.
  private static int value(MutableStat stat) {
    if (!(boolean) DIRTY.get(stat)) return (int) stat.getModifiedValue();
    var copy = new MutableStat(stat.getBaseValue());
    for (var field : MODIFIERS) field.set(copy, field.get(stat));
    DIRTY.set(copy, true);
    return (int) copy.getModifiedValue();
  }

  static void fleetPoints(ByteBuffer dst) {
    var engine = CombatEngine.getInstance();
    var tasks = engine.getPlayerTaskManager();
    dst.putInt(value(engine.getPlayerFleetManager().getMaxFleetPoints()));
    dst.putInt(tasks.isInFullRetreat() ? 0 : value(tasks.getCommandPointsStat()));
  }

  private void points() {
    var engine = CombatEngine.getInstance();
    var fleet = engine.getPlayerFleetManager();
    var tasks = engine.getPlayerTaskManager();
    if (b.remaining() < 12 || fleet.getCampaignFleet() != null || !fleet.getReserves().isEmpty()
        || (boolean) DIRTY.get(fleet.getMaxFleetPoints()) || (boolean) DIRTY.get(tasks.getCommandPointsStat())) return;
    // RC10's deployment getter can insert a missing bonus or recompute dirty stats.
    for (var entry : fleet.getDeployed()) {
      if (entry.isFighterWing()) continue;
      var stats = (E) STATS.get(entry.getMember());
      var bonus = stats.getDynamic().getMods().get("deployment_points_mod");
      if (bonus == null || (boolean) DIRTY_BONUS.get(bonus)) return;
    }
    b.putInt(0x31535450).putInt(fleet.getAvailableFleetPoints()).putInt(tasks.getCommandPointsLeft());
  }

  private static void string(ByteBuffer dst, String text) {
    byte[] data = text.getBytes(StandardCharsets.UTF_8);
    dst.putInt(data.length).put(data);
  }

  // Resolve references while RC10 still owns the deploy/loss notification, even for
  // a ship that will no longer be present in the next visible contacts snapshot.
  void message(int priority, Object[] parts) {
    if (messages == null) messages = MissionProtocol.packet(MissionProtocol.MESSAGES, 64000 - 4);
    var out = messages.putInt(priority);
    var engine = CombatEngine.getInstance();
    int count = out.position();
    out.putInt(0);
    int written = 0;
    for (var part : parts) {
      if (part instanceof String text) string(out.putInt(Part.TEXT.ordinal()), text);
      else if (part instanceof Color color) out.putInt(Part.COLOR.ordinal()).putInt(color.getRGB());
      else if (part instanceof BattleObjective objective) {
        int index = engine.getObjectives().indexOf(objective);
        if (index < 0) continue;
        out.putInt(Part.OBJECTIVE.ordinal()).putInt(index);
      } else {
        // The native widget resolves Ship and DeployedFleetMember to the same icon.
        FleetMember member;
        if (part instanceof FleetMember m) member = m;
        else if (part instanceof CombatFleetManager.O0 unit) member = unit.getMember();
        else if (part instanceof Ship ship) {
          var manager = engine.getFleetManager(ship.getOriginalOwner());
          if (manager == null) continue;
          var unit = manager.getDeployedFleetMemberEvenIfDisabled(ship);
          if (unit == null) unit = (CombatFleetManager.O0) manager.getDeployedFleetMemberFromAllEverDeployed(ship);
          member = unit == null ? null : unit.getMember();
        } else throw new IllegalArgumentException("Unknown RC10 combat message parameter");
        if (member == null) continue;
        int owner = member.getOwner();
        int slot = engine.getFleetManager(owner).getFleet().Ó00000().indexOf(member);
        if (slot < 0) continue;
        out.putInt((part instanceof FleetMember ? Part.MEMBER : Part.UNIT).ordinal()).putInt(owner).putInt(slot);
      }
      written++;
    }
    out.putInt(count, written);
  }

  void sendMessages(PilotLink link) {
    if (messages == null) return;
    link.dialog(messages.flip());
    messages = null;
  }

  /** RC10's final reports include ships that never became visible to the other side. */
  static ByteBuffer results() {
    var engine = CombatEngine.getInstance();
    engine.doEndOfCombatProcessing();
    var result = engine.getResults();
    var out = MissionProtocol.packet(MissionProtocol.RESULTS, 64000 - 4);
    out.putInt(result.Ó00000().getOwner()).putFloat(result.ö00000());
    string(out, result.õ00000());
    string(out, result.Ø00000());
    var scores = new java.util.IdentityHashMap<FleetMember, Integer>();
    for (var entry : result.OO0000()) scores.put(entry.o00000(), entry.Ò00000());
    for (var manager : List.of(result.Ó00000(), result.Ô00000())) {
      var members = manager.getFleet().Ó00000();
      out.putInt(members.size());
      for (var member : members) {
        string(out, manager.getFinalStatus(member));
        out.putInt(scores.getOrDefault(member, Integer.MIN_VALUE));
      }
    }
    return out.flip();
  }

  // Ship.getFleetMember() caches the live member and changes what RC10 sees when
  // command is transferred after a loss. Look up the existing deployment by identity.
  private static int slot(CombatFleetManager manager, ShipAPI ship) {
    var deployed = manager.getDeployedFleetMemberEvenIfDisabled(ship);
    return deployed == null ? -1 : manager.getFleet().Ó00000().indexOf(deployed.getMember());
  }

  private static final VarHandle CAP_TIME = read(BattleObjective.class, "capTime"),
      CAP_PROGRESS = read(BattleObjective.class, "capProgress"), OVERLAY = read(BattleObjective.class, "overlayFader"),
      BAR = read(BattleObjective.class, "progress"), BAR_COLOR = read(BAR.varType(), "Ô00000"),
      MARKER = read(BattleObjective.class, "ffInd"), MARKER_COLOR = read(MARKER.varType(), "Ø00000");

  static void terrain(ByteBuffer b) {
    var ce = CombatEngine.getInstance();
    var objectives = ce.getObjectives();
    b.putInt(objectives.size());
    for (var objective : objectives) {
      var key = objective.getType().getBytes(StandardCharsets.UTF_8);
      b.putInt(key.length).put(key).putFloat(objective.getLocation().x).putFloat(objective.getLocation().y)
          .putInt(objective.getImportance().ordinal()).putInt(objective.getOwner());
      // The marker can still be fading out in the previous owner's shape.
      var marker = (com.fs.starfarer.renderers.F) MARKER.get(objective);
      b.putInt(marker.o00000().ordinal()).putInt(((Color) MARKER_COLOR.get(marker)).getRGB())
          .putFloat(marker.Õ00000().getBrightness());
      b.putFloat((float) CAP_TIME.get(objective)).putFloat((float) CAP_PROGRESS.get(objective))
          .putFloat(((Fader) OVERLAY.get(objective)).getBrightness())
          .putInt(((Color) BAR_COLOR.get(BAR.get(objective))).getRGB());
    }
    // The command map ignores ring debris. Its asteroid icon takes position, radius and owner.
    int rocks = b.position();
    b.putInt(0);
    for (var entity : ce.getAsteroids()) {
      if (((Asteroid) entity).isFromRing()) continue;
      b.putFloat(entity.getLocation().x).putFloat(entity.getLocation().y)
          .putFloat(entity.getCollisionRadius()).putInt(entity.getOwner());
    }
    b.putInt(rocks, (b.position() - rocks - 4) / 16);
    // Ships alone cannot reproduce objective and mission reveals (e.g. Dire Straits).
    // RC10's fog stores the exact cells used for map hits and radar, in column order.
    var fog = ce.getPlayerPOVFog();
    var circles = PilotVisibility.circles(fog);
    b.putInt(circles.size());
    for (var c : circles) b.putInt(c.id()).putFloat(c.x()).putFloat(c.y()).putFloat(c.radius());
    var cells = (boolean[][]) VISIBILITY.get(fog);
    b.putInt(cells.length).putInt(cells[0].length);
    for (var column : cells) {
      int bits = 0;
      for (int y = 0; y < column.length; ++y) {
        if (column[y]) bits |= 1 << (y & 7);
        if ((y & 7) == 7 || y + 1 == column.length) {
          b.put((byte) bits);
          bits = 0;
        }
      }
    }
  }

  private void fleet(Ship player) {
    var ce = CombatEngine.getInstance();
    var own = ce.getPlayerFleetManager();
    var tasks = ce.getPlayerTaskManager();
    var members = own.getFleet().Ó00000();
    b.putInt(0x31544c46).putInt(CombatRegistry.registeredId(player)).putInt(slot(own, player));
    fleetPoints(b);
    var disabled = own.getDisabledCopy();
    b.putInt(members.size());
    int roster = b.position();
    for (var member : members) {
      b.putInt(own.getReserves().contains(member) ? 1 : own.getDestroyed().contains(member) ? 2
          : disabled.contains(member) ? 3 : own.getRetreated().contains(member) ? 4 : 0);
    }
    int map = b.position();
    b.putInt(0);
    terrain(b);
    b.putInt(map, b.position() - map - 4);
    int start = b.position();
    b.putInt(0).putInt((tasks.isFullAssault() ? 1 : 0) | (tasks.isInFullRetreat() ? 2 : 0)
        | (tasks.isOrderedSND() ? 4 : 0) | (ce.getCombatUI().isAutopilotOn() ? 8 : 0));
    var transfer = own.getTransferManager();
    var from = transfer.ØÔO000();
    var last = transfer.ÖÔO000();
    b.putInt(transfer.ÓÔO000().ordinal()).putInt(slot(own, from)).putInt(slot(own, last));
    b.putFloat(tasks.getCommChannelRemainingDuration()).putFloat(tasks.getSecondsUntilNextPoint());
    var all = tasks.getAllTasks();
    b.putInt(all.size());
    for (var task : all) {
      FleetOrders.task(b, task);
      var units = task.Ó00000();
      b.putInt(units.size());
      for (var unit : units) b.putInt(FleetOrders.slot(unit));
    }
    int count = 0, pos = b.position();
    b.putInt(0);
    for (var unit : own.getDeployed()) {
      if (unit.isFighterWing()) continue;
      // The command panel can leave the member marked for direct retreat
      // even after the ship and the order have both stopped retreating.
      var ship = unit.getShip();
      int status = (unit.isDirectRetreat() ? 8 : 0) | (ship.isRetreating() ? 16 : 0) | (ship.isDirectRetreat() ? 32 : 0);
      // getOrdersForFleetMember() would create idle orders on the observer thread.
      var order = tasks.getDirectOrders(unit);
      if (status == 0 && order == null) continue;
      int slot = FleetOrders.slot(unit);
      if (slot < 0) continue;
      if (status != 0) {
        int posInRoster = roster + slot * 4;
        b.putInt(posInRoster, b.getInt(posInRoster) | status);
      }
      if (order == null) continue;
      b.putInt(slot).putInt(order.o00000().ordinal()).putInt(all.indexOf(FleetOrders.assigned(order)))
          .putInt(order.Ø00000() ? 1 : 0);
      count++;
    }
    b.putInt(pos, count).putInt(start, b.position() - start - 4);
  }

  // Optional FTR1 follows PTS1. STS1, WNG1 and the damage labels come after the contacts.
  // Rows carry a length, registered ID, owner, flags, variant, pose and (lock only) weapon groups.
  private void fighters(Ship player, int target) {
    if (b.remaining() < 8) return;
    var engine = CombatEngine.getInstance();
    var fog = engine.getFogOfWar(fleet ? 0 : player.getOriginalOwner());
    int start = b.position(), count = 0;
    b.putInt(0x31525446).putInt(0);
    // Keep room for the lock even when a carrier has more than 32 visible fighters.
    var lock = player.getShipTarget();
    if (target > 0 && lock != null && lock.getClass() == Ship.class && (fleet || lock.isFighter())
        && CombatRegistry.registeredId(lock) == target && engine.isEntityInPlay(lock)
        && contact(lock, true, player, fog)) count++;
    int fighters = count > 0 && lock.isFighter() ? 1 : 0;
    // RC10 renders a ship's friend/foe indicator in the viewport even outside sensor range.
    // The map and radar test their own fog grid. A lock survives loss of sensor contact.
    if (fleet) for (var entry : engine.getShips()) {
      if (entry == player || entry == lock || entry.getClass() != Ship.class || entry.isFighter()) continue;
      if (contact((Ship) entry, false, player, fog)) count++;
    }
    for (var entry : engine.getShips()) {
      if (fighters == 32) break;
      if (entry == lock || entry.getClass() != Ship.class || !entry.isFighter()) continue;
      if (contact((Ship) entry, false, player, fog)) { count++; fighters++; }
    }
    if (count == 0) b.position(start);
    else b.putInt(start + 4, count);
  }

  private boolean contact(Ship ship, boolean lock, Ship player, FogOfWarAPI fog) {
    boolean visible = fog == null || fog.isVisible(ship);
    if (!visible && (!fleet || ship.isFighter())) return false;
    int id = CombatRegistry.registeredId(ship);
    if (id <= 0 || !ship.isAlive() || ship.isDrone() || ship.isFighter() && ship.getWing() == null
        || ship.getOwner() < 0 || ship.getOwner() > 1) return false;
    if (ship.getSpec() == null || ship.getSpec().getClass() != com.fs.starfarer.loading.specs.HullVariantSpec.class)
      return false;
    String variant = ship.getSpec().getHullVariantId();
    if (variant == null || variant.isBlank() || variant.length() > 128) return false;
    byte[] name = variant.getBytes(StandardCharsets.UTF_8);
    int slot = ship.isFighter() ? -1 : slot(CombatEngine.getInstance().getFleetManager(ship.getOwner()), ship);
    if (!ship.isFighter() && slot < 0) return false;
    int size = 68 + name.length + (slot < 0 ? 0 : 4);
    if (size + 4 > b.remaining()) return false;
    int extra = lock && visible ? weaponsSize(ship) : 0;
    boolean details = extra > 0 && size + extra <= 4096 && size + extra + 4 <= b.remaining();
    if (details) size += extra;
    // Ship.isTargetable() reads MutableStat.getModifiedValue(), which can recompute in place.
    boolean hover = visible && !(boolean) DIRTY.get(ship.getStats().getHullDamageTakenMult()) && ship.isTargetable();
    int flags = (lock ? 1 : 0) | (hover ? 2 : 0) | (ship.getShipTarget() == player ? 4 : 0)
        | (details ? 8 : 0) | (slot < 0 ? 0 : 16);
    b.putInt(size).putInt(id).putInt(ship.getOwner()).putInt(flags).putInt(name.length).put(name);
    if (slot >= 0) b.putInt(slot);
    pose(ship);
    if (details) groups(ship);
    return true;
  }

  // Keep the marker and bars if the groups cannot be read as stock RC10 weapons.
  private static int weaponsSize(Ship ship) {
    int size = 8;
    for (var group : ship.getGroups()) {
      if (group.getClass() != WeaponGroup.class) return 0;
      for (var w : group.getWeapons()) {
        var type = w.getClass();
        if (type.getModule() != Ship.class.getModule()
            || !type.getPackageName().equals("com.fs.starfarer.combat.entities.ship.oOOO")) return 0;
      }
      size += 12 + 16 * group.getWeapons().size();
      if (size > 4096) return 0;
    }
    return size;
  }

  void maintain(Row row) { maintained.add(row); }

  private void statuses(Ship player) {
    if (b.remaining() < 16) return;
    // getFlatStatMod creates the map if absent. ShipInfo needs only this one existing modifier.
    var flat = (Map<?, ?>) MODIFIERS[0].get(player.getStats().getMaxSpeed());
    var boost = flat == null ? null : (MutableStat.StatMod) flat.get("zero_flux_boost");
    int start = b.position();
    b.putInt(0x31535453).putInt(boost == null ? 0 : 1);
    if (boost != null) b.putFloat(boost.getValue());
    int size = b.position();
    b.putInt(0);
    int count = 0;
    for (var row : maintained) count += status(row);
    count += statuses(player.getSystem());
    var drive = player.getTravelDrive();
    if (drive != null && drive.isOn()) count += statuses(drive);
    if (count == 0 && boost == null) b.position(start);
    else b.putInt(size, count);
  }

  private int statuses(F system) {
    if (system == null) return 0;
    int count = 0;
    for (var row : system.getStatusData()) {
      count += status(new Row(STATUS_KEY.get(row), (String) STATUS_ICON.get(row), (String) STATUS_NAME.get(row),
          (String) STATUS_TEXT.get(row), (boolean) STATUS_DEBUFF.get(row), true));
    }
    return count;
  }

  private int status(Row row) {
    byte[] icon = row.icon().getBytes(StandardCharsets.UTF_8);
    byte[] name = row.name().getBytes(StandardCharsets.UTF_8);
    byte[] text = row.text().getBytes(StandardCharsets.UTF_8);
    if (20L + icon.length + name.length + text.length > b.remaining()) return 0;
    // ShipInfo compares keys by identity or value. A plugin may recreate its key on every frame.
    int id = 0;
    while (id < statusKeys.size() && !java.util.Objects.equals(statusKeys.get(id), row.key())) ++id;
    if (id == statusKeys.size()) statusKeys.add(row.key());
    b.putInt(id).putInt((row.debuff() ? 1 : 0) | (row.reorder() ? 0 : 2));
    b.putInt(icon.length).put(icon).putInt(name.length).put(name).putInt(text.length).put(text);
    return 1;
  }

  private void wings(Ship player) {
    // Match ShipInfo's deployed wings. The shared-rate getter reads a mutable stat.
    if (player.getLaunchBays().isEmpty() || b.remaining() < 12
        || (boolean) DIRTY.get(player.getStats().getNumFighterBays())) return;
    var fleet = CombatEngine.getInstance().getFleetManager(player.getOriginalOwner());
    for (var member : fleet.getDeployed()) {
      if (!member.isFighterWing()) continue;
      var wing = member.getWingIfFighter();
      if (wing == null || wing.getSourceShip() != player || wing.getSource() == null) continue;
      b.putInt(0x31474e57).putInt(player.isPullBackFighters() ? 1 : 0)
          .putInt((int) (player.getSharedFighterReplacementRate() * 100f));
      return;
    }
  }

  private static Color color(P p) {
    try {
      return (Color) COLOR.invoke(p);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  private void labels() {
    // RC10 P.o00000(1) follows its manager's merge, attachment, drift and flash updates.
    var list = (List<?>) LABELS.get(CombatEngine.getInstance().getFloatingTextManager());
    for (var entry : list) {
      // Only whole UTF-8 records fit. Never displace the ship instruments.
      if (b.remaining() <= 28) break;
      var p = (P) entry;
      var font = TEXT.get(p);
      var text = (String) STRING.get(font);
      if (text == null || text.isEmpty() || text.length() > b.remaining() - 28) continue;
      byte[] utf = text.getBytes(StandardCharsets.UTF_8);
      if (utf.length > b.remaining() - 28) continue;
      boolean status = ((Enum<?>) KIND.get(p)).ordinal() == 1;
      var at = (Vector2f) POSITION.get(p);
      var offset = (Vector2f) OFFSET.get(p);
      float pulse = ((Fader) FADER.get(p)).getBrightness();
      float size = status ? -(float) SIZE.get(p) * (1 + pulse * .25f)
          : (float) BASE.get(p) + Math.min(1, pulse * 2) * (float) PULSE.get(p);
      float override = p.Õ00000();
      float alpha = (float) FADE.get(p) * (override > 0 ? override : status ? .85f : .75f);
      float x = status ? at.x : at.x + offset.x, y = status ? at.y : at.y + offset.y;
      Color tint = color(p);
      // A caller-supplied zero hold time can make RC10's later drift non-finite.
      if (tint == null || !Float.isFinite(x) || !Float.isFinite(y)
          || !Float.isFinite(size) || !Float.isFinite(alpha)) continue;
      b.putInt(status ? 1 : 0).putFloat(x).putFloat(y).putFloat(size).putFloat(alpha);
      b.putInt(tint.getRGB()).putInt(utf.length).put(utf);
    }
  }

  private void pose(Ship s) {
    var p = s.getLocation();
    var v = s.getVelocity();
    var f = s.getFluxTracker();
    b.putFloat(p.x).putFloat(p.y).putFloat(v.x).putFloat(v.y).putFloat(s.getFacing());
    b.putFloat(s.getHitpoints()).putFloat(s.getMaxHitpoints()).putFloat(s.getCurrentCR());
    b.putFloat(s.getCurrFlux()).putFloat(s.getMaxFlux()).putFloat(f.getHardFlux());
    b.putFloat(f.isOverloaded() ? f.getOverloadTimeRemaining() : 0).putInt(f.isVenting() ? 1 : 0);
  }

  private void ship(Ship s) {
    pose(s);
    system(s.getSystem());
    system(s.getPhaseCloak());
    var armor = s.getArmorGrid();
    float[][] grid = armor.getGrid();
    b.putInt(grid.length).putInt(grid[0].length);
    // A wreck can split repeatedly, changing the dimensions and origin of the grid.
    if (fleet && s.isHulk()) b.putFloat(armor.getCellSize()).putInt(armor.getLeftOf()).putInt(armor.getBelow());
    for (var column : grid) for (float cell : column) b.putFloat(cell);
    groups(s);
  }

  private void groups(Ship s) {
    var groups = s.getGroups();
    b.putInt(groups.size()).putInt(groups.indexOf(s.getSelectedGroup()));
    for (var g : groups) {
      var weapons = g.getWeapons();
      var active = g.isAlternating() ? ACTIVE.get(g) : null;
      b.putInt(g.isAutofiring() ? 1 : 0).putInt(weapons.size()).putInt(weapons.indexOf(active));
      for (var w : weapons) {
        b.putFloat(w.getCurrAngle()).putInt(w.getAmmo()).putFloat(w.getCooldownRemaining());
        b.putInt(w.isDisabled() ? 1 : 0);
      }
    }
  }

  private void system(F s) {
    if (s == null) {
      b.putInt(-1);
      return;
    }
    var state = s.getState();
    // Effect level stays at 1 for the entire ACTIVE phase. The widget shows its progress.
    float level = state == SystemState.ACTIVE && s.getChargeTracker().OO0000() > 0
        ? s.getChargeTracker().ö00000() : s.getEffectLevel();
    b.putInt(state.ordinal()).putFloat(level).putInt(s.getAmmo())
        .putFloat(s.getCooldownRemaining()).putFloat(s.getAmmoReloadProgress());
  }
}
