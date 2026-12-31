package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatFleetManager.O0;
import com.fs.starfarer.combat.entities.BattleObjective;
import com.fs.starfarer.combat.entities.BattlefieldWaypoint;
import com.fs.starfarer.combat.tasks.C;
import com.fs.starfarer.combat.tasks.CombatTask;
import com.fs.starfarer.combat.tasks.CombatTask.CombatTaskType;
import com.fs.starfarer.combat.tasks.CombatTask.Oo;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import org.lwjgl.util.vector.Vector2f;

/** Value representation of RC10 war room actions. Only the owner applies orders and assigns ships. */
public final class FleetOrders {
  private FleetOrders() {}

  public enum Action {
    ASSIGN, REMOVE, CLEAR, DIRECT, CANCEL, REASSIGN, ASSAULT, RETREAT, SEARCH, CLOSE, SPEND, OPEN, AUTOPILOT, TRANSFER
  }

  private static final Method TASK, CREATE, FLOOR, SET_FLOOR;
  static {
    try {
      TASK = C.class.getMethod("class");
      CREATE = CombatTask.class.getMethod("super", CombatTaskType.class, Oo.class);
      FLOOR = CombatTask.class.getMethod("super");
      SET_FLOOR = CombatTask.class.getMethod("super", float.class);
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  public static int slot(O0 member) {
    var fleet = CombatEngine.getInstance().getFleetManager(member.getOwner()).getFleet();
    return fleet.Ó00000().indexOf(member.getMember());
  }

  public static O0 member(int owner, int slot) {
    var fleet = CombatEngine.getInstance().getFleetManager(owner);
    var members = fleet.getFleet().Ó00000();
    return slot < 0 || slot >= members.size() ? null : fleet.getDeployedFleetMember(members.get(slot));
  }

  // The client and owner have different object identities. The accepted fleet slots,
  // mission objective order and coordinates of player waypoints survive the boundary.
  public static void target(ByteBuffer out, Oo target) {
    if (target instanceof BattlefieldWaypoint waypoint) {
      out.putInt(3).putFloat(waypoint.getLocation().x).putFloat(waypoint.getLocation().y);
    } else if (target instanceof BattleObjective objective) {
      out.putInt(2).putInt(CombatEngine.getInstance().getObjectives().indexOf(objective));
    } else {
      var member = target.getAsDFM();
      out.putInt(member.getOwner()).putInt(slot(member));
    }
  }

  public static Oo target(ByteBuffer in, boolean createWaypoint) {
    int kind = in.getInt();
    var engine = CombatEngine.getInstance();
    return switch (kind) {
      case 0, 1 -> member(kind, in.getInt());
      case 2 -> (BattleObjective) engine.getObjectives().get(in.getInt());
      case 3 -> {
        float x = in.getFloat(), y = in.getFloat();
        if (!Float.isFinite(x) || !Float.isFinite(y)) throw new IllegalArgumentException("Invalid waypoint");
        BattlefieldWaypoint match = null;
        for (var raw : engine.getObjects().getList(BattlefieldWaypoint.class)) {
          var point = (BattlefieldWaypoint) raw;
          if (point.getOwner() == 0 && !point.isAlly() && point.getLocation().x == x && point.getLocation().y == y) {
            match = point;
            break;
          }
        }
        if (match == null && createWaypoint) {
          match = engine.getPlayerTaskManager().createWaypoint(new Vector2f(x, y), false);
          engine.executeAdds();
        }
        yield match;
      }
      default -> throw new IllegalArgumentException("Invalid task target");
    };
  }

  public static CombatTask assigned(C order) {
    try {
      return (CombatTask) TASK.invoke(order);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  public static void task(ByteBuffer out, CombatTask task) {
    out.putInt(task.ÓO0000().ordinal());
    target(out, task.Ò00000());
    try {
      out.putFloat(task.Õ00000()).putFloat((float) FLOOR.invoke(task));
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  public static CombatTask task(ByteBuffer in) throws ReflectiveOperationException {
    var type = CombatTaskType.values()[in.getInt()];
    var target = target(in, true);
    float weight = in.getFloat(), floor = in.getFloat();
    if (target == null) return null;
    var task = (CombatTask) CREATE.invoke(null, type, target);
    task.Ò00000(weight);
    SET_FLOOR.invoke(task, floor);
    return task;
  }

  private static void direct(ByteBuffer in, int flags) {
    var tasks = CombatEngine.getInstance().getPlayerTaskManager();
    var unit = member(0, in.getInt());
    var type = C.o.values()[in.getInt()];
    var target = (flags & 8) != 0 ? target(in, false) : null;
    if (unit == null || unit.isAlly()) return;
    C order;
    if ((flags & 8) != 0) {
      var task = target == null ? null : tasks.getTaskForTarget(target);
      if (task == null) return;
      order = new C(type, task, unit);
    } else order = new C(type, (flags & 4) != 0);
    tasks.giveDirectOrder(unit, order, (flags & 1) != 0, (flags & 2) != 0);
  }

  public static void apply(ByteBuffer in) throws ReflectiveOperationException {
    var engine = CombatEngine.getInstance();
    var tasks = engine.getPlayerTaskManager();
    while (in.hasRemaining()) {
      var op = Action.values()[in.getInt()];
      int flags = in.getInt();
      boolean first = (flags & 1) != 0, second = (flags & 2) != 0;
      switch (op) {
        case ASSIGN -> {
          var task = task(in);
          if (task != null && tasks.canCreateAssignments()) tasks.addTask(task, first, second);
        }
        case REMOVE -> {
          var type = CombatTaskType.values()[in.getInt()];
          var target = target(in, false);
          if (target != null) tasks.removeTask(type, target);
        }
        case CLEAR -> {
          var target = target(in, false);
          if (target != null) tasks.removeTasksOnTarget(target, first);
        }
        case DIRECT -> direct(in, flags);
        case CANCEL -> {
          var unit = member(0, in.getInt());
          if (unit == null) continue;
          tasks.cancelDirectOrdersForMember(unit, first, second);
          unit.setDirectRetreat((flags & 4) != 0);
        }
        case REASSIGN -> tasks.reassignPlayerShipsOnly();
        case SPEND -> tasks.spendCP();
        case OPEN -> tasks.openCommChannel();
        case AUTOPILOT -> engine.getCombatUI().setAutopilot(first);
        case TRANSFER -> {
          var unit = member(0, in.getInt());
          if (unit == null || unit.isAlly()) continue;
          var from = engine.getPlayerShip();
          var to = unit.getShip();
          if (from == null || to == null || to.isInvalidTransferCommandTarget() || to.controlsLocked()) continue;
          var transfer = engine.getPlayerFleetManager().getTransferManager();
          if (transfer.ÓÔO000() == com.fs.starfarer.combat.B.o.Ò00000) continue;
          transfer.OO0000(first);
          if (first && from == engine.getFakePlayerShip())
            from.getLocation().set(to.getLocation().x, to.getLocation().y - 500f);
          transfer.o00000(from, to, null);
        }
        case ASSAULT -> tasks.setFullAssault(first);
        case RETREAT -> tasks.orderFullRetreat();
        case SEARCH -> tasks.orderSearchAndDestroy();
        case CLOSE -> {
          tasks.closeCommChannel();
          tasks.clearEmptyWaypoints();
          engine.executeRemoves();
        }
      }
    }
  }
}
