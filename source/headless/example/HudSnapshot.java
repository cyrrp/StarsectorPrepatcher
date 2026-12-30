import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipSystemAPI.SystemState;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.E;
import com.fs.starfarer.combat.systems.F;
import com.fs.starfarer.combat.systems.Q;
import com.fs.starfarer.combat.systems.WeaponGroup;
import com.fs.starfarer.renderers.P;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import com.starsector.prepatcher.headless.core.HudCommands.Ripple;
import java.awt.Color;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** Pilot-only readout for the two RC10 ship widgets. Never select a weapon on the observer's behalf. */
final class HudSnapshot {
  private static final VarHandle ACTIVE, LABELS;
  private static final Method COLOR;
  static {
    try {
      // WeaponGroup.getActiveWeapon() can call selectNextActive().
      ACTIVE = MethodHandles.privateLookupIn(WeaponGroup.class, MethodHandles.lookup())
          .findVarHandle(WeaponGroup.class, "active", Q.class);
      LABELS = read(CombatEngine.class.getMethod("getFloatingTextManager").getReturnType(), "super");
      COLOR = P.class.getMethod("return");
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static final int PANEL = 60 * 1024, RINGS = 40;
  private final ByteBuffer b = ByteBuffer.allocate(PANEL + 8 + RINGS * 64).order(ByteOrder.LITTLE_ENDIAN);
  private record Wave(float start, Ripple r) {}
  private final ArrayDeque<Wave> waves = new ArrayDeque<>();

  byte[] capture(float elapsed, ShipAPI pilot, ShipAPI enemy, int target, List<Ripple> arrivals) {
    b.clear().limit(PANEL).putInt(0x31445548).putInt(0).putFloat(elapsed);
    var player = (Ship) pilot;
    // A wreck may split into smaller armor grids and lose its weapon groups in place.
    boolean controlled = player.isAlive();
    b.putInt(controlled ? 1 : 0);
    if (controlled) {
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
      points();
      fighters(player, target);
      wings(player);
    }
    labels();
    b.putInt(4, b.position() - 8);
    if (!waves.isEmpty() || !arrivals.isEmpty()) ripples(elapsed, arrivals);
    return Arrays.copyOf(b.array(), b.position());
  }

  // Repeat a complete list across dropped frames, including the 150 ms interpolation interval.
  private void ripples(float elapsed, List<Ripple> arrivals) {
    waves.removeIf(w -> {
      float age = elapsed - w.start - .15f;
      return w.r.frame() + age * w.r.rate() >= 60 || w.r.power() + age * w.r.slope() <= 0;
    });
    for (var r : arrivals) {
      if (waves.size() == RINGS) waves.removeFirst();
      waves.addLast(new Wave(elapsed, r));
    }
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

  // Optional FTR1 follows PTS1. WNG1 and the damage labels come after the contacts.
  // Rows carry a length, registered ID, owner, flags, variant, pose and (lock only) weapon groups.
  private void fighters(Ship player, int target) {
    if (b.remaining() < 8) return;
    var engine = CombatEngine.getInstance();
    var fog = engine.getFogOfWar(player.getOriginalOwner());
    int start = b.position(), count = 0;
    b.putInt(0x31525446).putInt(0);
    // Keep room for the lock even when a carrier has more than 32 visible fighters.
    var lock = player.getShipTarget();
    if (target > 0 && lock != null && lock.getClass() == Ship.class && lock.isFighter() && CombatRegistry.registeredId(lock) == target
        && engine.isEntityInPlay(lock) && (fog == null || fog.isVisible(lock)) && fighter(lock, true, player)) count++;
    for (var entry : engine.getShips()) {
      if (count == 32) break;
      if (entry == lock || entry.getClass() != Ship.class || !entry.isFighter()
          || (fog != null && !fog.isVisible(entry))) continue;
      if (fighter((Ship) entry, false, player)) count++;
    }
    if (count == 0) b.position(start);
    else b.putInt(start + 4, count);
  }

  private boolean fighter(Ship ship, boolean lock, Ship player) {
    int id = CombatRegistry.registeredId(ship);
    if (id <= 0 || !ship.isAlive() || ship.isDrone() || ship.getWing() == null
        || ship.getOwner() < 0 || ship.getOwner() > 1) return false;
    if (ship.getSpec() == null || ship.getSpec().getClass() != com.fs.starfarer.loading.specs.HullVariantSpec.class)
      return false;
    String variant = ship.getSpec().getHullVariantId();
    if (variant == null || variant.isBlank() || variant.length() > 128) return false;
    byte[] name = variant.getBytes(StandardCharsets.UTF_8);
    int size = 68 + name.length;
    if (size + 4 > b.remaining()) return false;
    int extra = lock ? weaponsSize(ship) : 0;
    boolean details = extra > 0 && size + extra <= 4096 && size + extra + 4 <= b.remaining();
    if (details) size += extra;
    // Ship.isTargetable() reads MutableStat.getModifiedValue(), which can recompute in place.
    boolean hover = !(boolean) DIRTY.get(ship.getStats().getHullDamageTakenMult()) && ship.isTargetable();
    int flags = (lock ? 1 : 0) | (hover ? 2 : 0) | (ship.getShipTarget() == player ? 4 : 0) | (details ? 8 : 0);
    b.putInt(size).putInt(id).putInt(ship.getOwner()).putInt(flags).putInt(name.length).put(name);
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
    float[][] grid = s.getArmorGrid().getGrid();
    b.putInt(grid.length).putInt(grid[0].length);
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
