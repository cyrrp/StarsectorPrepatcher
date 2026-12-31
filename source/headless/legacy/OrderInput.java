import static com.starsector.prepatcher.headless.core.FleetOrders.Action.*;

import com.fs.starfarer.combat.B;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatFleetManager;
import com.fs.starfarer.combat.CombatFleetManager.O0;
import com.fs.starfarer.combat.entities.BattlefieldWaypoint;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.tasks.C;
import com.fs.starfarer.combat.tasks.CombatTask;
import com.fs.starfarer.combat.tasks.CombatTask.CombatTaskType;
import com.fs.starfarer.combat.tasks.CombatTask.Oo;
import com.fs.starfarer.combat.tasks.CombatTaskManager;
import com.starsector.prepatcher.headless.core.FleetOrders;
import com.starsector.prepatcher.headless.core.FleetOrders.Action;
import java.nio.ByteBuffer;
import com.starsector.prepatcher.headless.client.MissionProtocol;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.lwjgl.util.vector.Vector2f;

/** War room command sink. The widgets still choose the task, target, weights and selected ships. */
final class OrderInput extends CombatTaskManager {
  private final List<Consumer<ByteBuffer>> actions = new ArrayList<>();
  private final List<CombatTask> tasks;
  private final Map<O0, C> orders = new HashMap<>(), direct = new HashMap<>();
  private float channel, next;
  private B.o transit = B.o.Ó00000;
  private Ship origin;

  final B transfer = new B(0) {
    private boolean cost;
    @Override public B.o ÓÔO000() { return transit; }
    @Override public Ship ØÔO000() { return origin; }
    @Override public void OO0000(boolean on) { cost = on; }
    @Override public void o00000(Ship from, Ship to, Vector2f start) {
      var engine = CombatEngine.getInstance();
      var unit = engine.getPlayerFleetManager().getDeployedFleetMember(to);
      if (unit == null || transit == B.o.Ò00000) return;
      emit(TRANSFER, cost ? 1 : 0, out -> out.putInt(FleetOrders.slot(unit)));
      engine.getCombatUI().hideWarroom();
    }
  };
  private boolean assault, retreat, search, autopilot;

  @SuppressWarnings("unchecked")
  OrderInput(CombatFleetManager manager) throws ReflectiveOperationException {
    super(manager, false);
    // RC10's getters use this list directly. Calling addTask on the display would spend points.
    var field = CombatTaskManager.class.getDeclaredField("ÕO0000");
    field.setAccessible(true);
    tasks = (List<CombatTask>) field.get(this);
  }

  private static int flags(boolean first, boolean second) { return (first ? 1 : 0) | (second ? 2 : 0); }

  private void emit(Action op, int flags, Consumer<ByteBuffer> body) {
    actions.add(out -> {
      out.putInt(op.ordinal()).putInt(flags);
      if (body != null) body.accept(out);
    });
  }

  ByteBuffer take() {
    if (actions.isEmpty()) return null;
    // A group order changes the task's weight after calling addTask. Read it only
    // when the widget has finished the entire gesture, including its reassignment.
    var out = MissionProtocol.packet(MissionProtocol.ORDERS, 40 * actions.size());
    for (var action : actions) action.accept(out);
    actions.clear();
    return out.flip();
  }

  @Override public BattlefieldWaypoint createWaypoint(Vector2f location, boolean ally) {
    // The map creates points directly and removes empty ones on close. A snapshot
    // still in flight can refer to a removed point. Reuse the previous task's
    // target without putting it back on the map or consuming another name.
    for (var task : tasks)
      if (task.Ò00000() instanceof BattlefieldWaypoint point && point.isAlly() == ally
          && point.getLocation().equals(location)) return point;
    return super.createWaypoint(location, ally);
  }

  @Override public void addTask(CombatTask task, boolean free, boolean assign) {
    emit(ASSIGN, flags(free, assign), out -> FleetOrders.task(out, task));
  }

  @Override public void giveDirectOrder(O0 member, C order, boolean free, boolean assign) {
    var task = FleetOrders.assigned(order);
    int flags = flags(free, assign) | (order.Ø00000() ? 4 : 0) | (task == null ? 0 : 8);
    emit(DIRECT, flags, out -> {
      out.putInt(FleetOrders.slot(member)).putInt(order.o00000().ordinal());
      if (task != null) FleetOrders.target(out, task.Ò00000());
    });
  }

  @Override public void cancelDirectOrdersForMember(O0 member, boolean free, boolean assign) {
    // RC10's retreat toggle clears the member flag after the callback.
    // The general Cancel button leaves it alone. Sample it at the end of the gesture.
    actions.add(out -> out.putInt(CANCEL.ordinal()).putInt(flags(free, assign) | (member.isDirectRetreat() ? 4 : 0))
        .putInt(FleetOrders.slot(member)));
  }

  @Override public void removeTasksOnTarget(Oo target, boolean refund) {
    if (target != null) emit(CLEAR, refund ? 1 : 0, out -> FleetOrders.target(out, target));
  }

  @Override public void removeTask(CombatTaskType type, Oo target) {
    emit(REMOVE, 0, out -> FleetOrders.target(out.putInt(type.ordinal()), target));
  }

  @Override public void reassignPlayerShipsOnly() { emit(REASSIGN, 0, null); }
  @Override public void setFullAssault(boolean on) { emit(ASSAULT, on ? 1 : 0, null); }
  @Override public void orderFullRetreat() { emit(RETREAT, 0, null); }
  @Override public void orderSearchAndDestroy() { emit(SEARCH, 0, null); }
  @Override public void spendCP() { emit(SPEND, 0, null); }
  @Override public void openCommChannel() { emit(OPEN, 0, null); }
  @Override public void closeCommChannel() { emit(CLOSE, 0, null); }

  void autopilot(boolean on) { emit(AUTOPILOT, on ? 1 : 0, null); }
  boolean autopilot() { return autopilot; }

  @Override public C getDirectOrders(O0 unit) { return direct.get(unit); }
  @Override public boolean hasDirectOrders(O0 unit) { return direct.containsKey(unit); }
  @Override public C getOrdersForFleetMember(O0 unit) {
    var order = orders.get(unit);
    return order == null ? super.getOrdersForFleetMember(unit) : order;
  }
  @Override public boolean isFullAssault() { return assault; }
  @Override public boolean isInFullRetreat() { return retreat; }
  @Override public boolean isOrderedSND() { return search; }
  @Override public float getSecondsUntilNextPoint() { return next; }
  @Override public float getCommChannelRemainingDuration() { return channel; }
  @Override public boolean isCommChannelOpen() { return channel > 0; }

  void read(ByteBuffer b) throws ReflectiveOperationException {
    int flags = b.getInt();
    assault = (flags & 1) != 0;
    retreat = (flags & 2) != 0;
    search = (flags & 4) != 0;
    autopilot = (flags & 8) != 0;
    transit = B.o.values()[b.getInt()];
    var from = FleetOrders.member(0, b.getInt());
    var last = FleetOrders.member(0, b.getInt());
    origin = from == null ? CombatEngine.getInstance().getFakePlayerShip() : from.getShip();
    transfer.o00000(last == null ? null : last.getShip());
    channel = b.getFloat();
    next = b.getFloat();
    direct.clear();
    orders.clear();
    int count = b.getInt();
    var all = new CombatTask[count];
    for (int i = 0; i < count; ++i) {
      var task = all[i] = FleetOrders.task(b);
      int members = b.getInt();
      for (int j = 0; j < members; ++j) {
        var unit = FleetOrders.member(0, b.getInt());
        if (unit == null || task == null) continue;
        task.Ò00000(unit);
        orders.put(unit, new C(C.o.valueOf("CARRY_OUT_COMBAT_TASK"), task, unit));
      }
    }
    tasks.clear();
    for (var task : all) if (task != null) tasks.add(task);
    for (int i = b.getInt(); i > 0; --i) {
      var unit = FleetOrders.member(0, b.getInt());
      var type = C.o.values()[b.getInt()];
      int task = b.getInt();
      boolean directRetreat = b.getInt() != 0;
      if (unit == null || task >= 0 && all[task] == null) continue;
      var order = task < 0 ? new C(type, directRetreat) : new C(type, all[task], unit);
      direct.put(unit, order);
      orders.put(unit, order);
    }
  }
}
