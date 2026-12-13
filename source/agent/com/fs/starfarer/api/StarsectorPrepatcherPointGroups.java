package com.fs.starfarer.api;

import static com.fs.starfarer.api.StarsectorPrepatcherHooks.privateVarHandle;

import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.BaseLocation.LocationToken;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.Hyperspace;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.NascentGravityWell;
import com.fs.starfarer.campaign.StarSystem.UpdateFromHyperspaceLocation;
import com.fs.starfarer.campaign.StarSystem.UpdateFromSystemLocationOrbit;
import com.fs.starfarer.campaign.rules.Memory;
import com.fs.starfarer.combat.CombatViewport;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.RandomAccess;
import org.lwjgl.util.vector.Vector2f;

/** Only the two defensive copies inside BaseLocation see a reduced list. The repository stays complete. */
public final class StarsectorPrepatcherPointGroups {
  private static volatile StarsectorPrepatcherPointGroups current;

  private final Thread owner = Thread.currentThread();
  // Use the hook's declared type. Proving Hyperspace extends BaseLocation during payload
  // verification would load the target before the transformer is registered.
  private final BaseLocation location;
  private final List<?> source;
  private final Object[] original;
  private final ArrayList<Group> groups = new ArrayList<>();
  private final IdentityHashMap<Object, Group> events, sources;
  private final Group shared = new Group();
  private final ArrayList<Object> visible = new ArrayList<>(256);
  private final BitSet active;
  private boolean dirty = true, scanning;
  private int phase;
  private float px, py, cx, cy, width;

  private StarsectorPrepatcherPointGroups(BaseLocation location, List<?> list) {
    this.location = location;
    source = list;
    original = list.toArray();
    events = new IdentityHashMap<>(original.length * 2);
    sources = new IdentityHashMap<>(original.length);
    active = new BitSet(original.length);
    active.set(0, original.length);
  }

  static void reset() {
    current = null;
  }

  public static void touch(Object changed) {
    var pass = current;
    if (pass == null || pass.owner != Thread.currentThread() || pass.scanning) return;
    var group = pass.events.get(changed);
    if (group != null) group.wake = true;
  }

  // Replacing a dependency must release the old memory or orbit and index the new one.
  public static void rebind(Object changed) {
    var pass = current;
    if (pass != null && pass.owner == Thread.currentThread() && !pass.scanning
        && pass.events.containsKey(changed)) reset();
  }

  public static void moved(Object changed) {
    var pass = current;
    if (pass == null || pass.owner != Thread.currentThread() || pass.scanning) return;
    var group = pass.events.get(changed);
    if (group != null) group.wake = true;
    var system = pass.sources.get(changed);
    if (system != null) system.project = true;
  }

  private static boolean applied(Class<?> type, String patch) {
    String value = System.getProperty("starsector.prepatcher.patchStatus." + type.getName() + "." + patch);
    return "APPLIED".equals(value) || "ALREADY_APPLIED".equals(value);
  }

  private static boolean ready() {
    return applied(BaseLocation.class, "distantPointSleep") && applied(BaseLocation.class, "distantPointUpdates")
        && applied(UpdateFromSystemLocationOrbit.class, "distantOrbitCadence")
        && applied(BaseCampaignEntity.class, "hyperspacePointGroups") && applied(Memory.class, "hyperspacePointGroups")
        && applied(JumpPoint.class, "hyperspacePointGroups") && applied(LocationToken.class, "hyperspacePointGroups");
  }

  public static Collection<?> filter(List<?> list, BaseLocation where, float amount, boolean pausedPass) {
    if (where.getClass() != Hyperspace.class) return list;
    var pass = current;
    if (pass != null && (pass.owner != Thread.currentThread() || pass.scanning)) return list;
    if (!(list instanceof RandomAccess) || list.size() < 1024 || !(amount > 0 && Float.isFinite(amount))
        || !CampaignEngine.hasInstance() || !StarsectorPrepatcherPointSleep.begin(where)) {
      reset();
      return list;
    }
    var engine = CampaignEngine.getInstance();
    long generation = StarsectorPrepatcherCampaignCaches.campaignCacheGeneration;
    var player = engine.getPlayerFleet();
    var view = engine.getViewport();
    if (!StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation, engine)
        || engine.isPaused() || engine.getCurrentLocation() != where || player == null
        || player.getContainingLocation() != where || view == null || player.getLocation() == null) {
      reset();
      return list;
    }
    boolean rebuild = pass == null || pass.location != where || !pass.retained(list);
    if (rebuild) {
      if (!ready()) return list;
      pass = new StarsectorPrepatcherPointGroups(where, list);
      synchronized (StarsectorPrepatcherCampaignCaches.CAMPAIGN_CACHE_LIFECYCLE_LOCK) {
        if (!StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation, engine)) return list;
        current = pass;
      }
    }
    pass.scanning = true;
    try {
      var p = player.getLocation();
      var center = view.getCenter();
      if (!Float.isFinite(p.x) || !Float.isFinite(p.y) || center == null
          || !Float.isFinite(center.x) || !Float.isFinite(center.y)) {
        reset();
        return list;
      }
      boolean moved = rebuild || distant(p, pass.px, pass.py, 1000) || distant(center, pass.cx, pass.cy, 1000)
          || pass.width != view.getVisibleWidth();
      if (moved) {
        pass.px = p.x;
        pass.py = p.y;
        pass.cx = center.x;
        pass.cy = center.y;
        pass.width = view.getVisibleWidth();
      }
      if (rebuild) pass.build(view);
      else pass.refresh(view, moved, !pausedPass);
      if (!pausedPass) pass.phase++;
      if (pass.dirty) pass.copyActive();
      return pass.visible;
    } catch (RuntimeException | Error failure) {
      if (current == pass) reset();
      throw failure;
    } finally {
      pass.scanning = false;
    }
  }

  private boolean retained(List<?> list) {
    if (list != source || original.length != list.size()) return false;
    // Remove/add and List.set can both leave the size unchanged.
    for (int i = 0; i < original.length; i++) if (list.get(i) != original[i]) return false;
    return true;
  }

  private void copyActive() {
    visible.clear();
    for (int i = active.nextSetBit(0); i >= 0; i = active.nextSetBit(i + 1)) visible.add(original[i]);
    dirty = false;
  }

  private static boolean distant(Vector2f v, float x, float y, float radius) {
    float dx = v.x - x, dy = v.y - y;
    return dx * dx + dy * dy > radius * radius;
  }

  // The 8000-unit guard covers the normal 6000-unit cutoff even between 1000-unit moves.
  private boolean far(BaseCampaignEntity point, CombatViewport view) {
    var pos = point.getLocation();
    float radius = point.getRadius();
    return pos != null && Float.isFinite(pos.x) && Float.isFinite(pos.y) && distant(pos, px, py, 8000)
        && radius >= 0 && !view.isNearViewport(pos, radius * 5 + 2400);
  }

  // Resolve the transient cadence field only after the actual orbit transform has succeeded.
  private static final class Projection {
    static final VarHandle REMAINING, ORIGIN, TARGET, PREV, LAST, MEMORY;
    static {
      try {
        var type = UpdateFromSystemLocationOrbit.class;
        REMAINING = privateVarHandle(type, "smo$distantOrbitRemaining");
        ORIGIN = privateVarHandle(type, "inSystemEntity");
        TARGET = privateVarHandle(type, "inHyperJumpPoint");
        PREV = privateVarHandle(type, "prev");
        LAST = privateVarHandle(type, "last");
        MEMORY = privateVarHandle(BaseCampaignEntity.class, "memory");
      } catch (Exception e) {
        throw new ExceptionInInitializerError(e);
      }
    }

    final int index;
    final UpdateFromSystemLocationOrbit orbit;
    final Projection next;
    float x, y;

    Projection(int index, UpdateFromSystemLocationOrbit orbit, Projection next) {
      this.index = index;
      this.orbit = orbit;
      this.next = next;
    }

    void rebase(BaseCampaignEntity point) {
      // A zero-time refresh resets both interpolation endpoints, including on every roster rebuild.
      REMAINING.set(orbit, 1);
      orbit.advance(0f);
      var pos = point.getLocation();
      x = pos.x;
      y = pos.y;
    }
  }

  private static final class Group {
    Projection first;
    LocationToken anchor;
    float x, y;
    boolean wake, project;
  }

  private void bind(IdentityHashMap<Object, Group> index, Object key, Group group) {
    if (key == null) return;
    var old = index.put(key, group);
    if (old != null && old != group) index.put(key, shared);
  }

  private void build(CombatViewport view) {
    var anchors = new IdentityHashMap<LocationToken, Group>();
    for (int i = original.length - 1; i >= 0; i--) {
      var entry = original[i];
      if (entry == null || entry.getClass() != JumpPoint.class && entry.getClass() != NascentGravityWell.class) continue;
      var point = (BaseCampaignEntity) entry;
      if (!(point.getOrbit() instanceof UpdateFromSystemLocationOrbit orbit)
          || orbit.getClass() != UpdateFromSystemLocationOrbit.class || Projection.TARGET.get(orbit) != point
          || Projection.PREV.get(orbit) == null || Projection.LAST.get(orbit) == null
          || !(orbit.getFocus() instanceof LocationToken focus) || focus.getClass() != LocationToken.class
          || focus.getOrbit() == null || focus.getOrbit().getClass() != UpdateFromHyperspaceLocation.class) continue;
      var group = anchors.get(focus);
      if (group == null) {
        group = new Group();
        group.anchor = focus;
        group.x = focus.getLocation().x;
        group.y = focus.getLocation().y;
        anchors.put(focus, group);
        groups.add(group);
      }
      group.first = new Projection(i, orbit, group.first);
      bind(events, point, group);
      bind(sources, Projection.ORIGIN.get(orbit), group);
      admit(point, group, group.first, view);
    }
  }

  private void admit(BaseCampaignEntity point, Group group, Projection projection, CombatViewport view) {
    var v = point.getVelocity();
    if (point.isExpired() || point.getContainingLocation() != location || v == null || v.x != 0 || v.y != 0
        || !far(point, view) || !StarsectorPrepatcherPointSleep.settled(point)) return;
    projection.rebase(point);
    if (!far(point, view)) return;
    bind(events, Projection.MEMORY.get(point), group);
    active.clear(projection.index);
    dirty = true;
  }

  private void refresh(CombatViewport view, boolean moved, boolean main) {
    for (int k = 0; k < groups.size(); k++) {
      var group = groups.get(k);
      var a = group.anchor.getLocation();
      boolean shifted = a.x != group.x || a.y != group.y;
      boolean due = main && ((k + phase) & 15) == 0;
      boolean project = group.project || shared.project;
      boolean wake = group.wake || shared.wake;
      if (!moved && !shifted && !project && !wake && !due) continue;
      group.x = a.x;
      group.y = a.y;
      group.project = group.wake = false;
      for (var item = group.first; item != null; item = item.next) {
        int i = item.index;
        var point = (BaseCampaignEntity) original[i];
        if (active.get(i)) {
          if (due && point.getOrbit() == item.orbit) admit(point, group, item, view);
          continue;
        }
        var v = point.getVelocity();
        var pos = point.getLocation();
        if (point.getOrbit() == item.orbit && !point.isExpired() && point.getContainingLocation() == location
            && v != null && v.x == 0 && v.y == 0 && pos != null && pos.x == item.x && pos.y == item.y) {
          // On hand-off the ordinary orbit starts its own countdown. Refresh now so the
          // two 16-step windows cannot add up, including when a script wakes one point.
          boolean refresh = shifted || wake || due || project;
          if (refresh) item.rebase(point);
          if (!shifted && !wake && far(point, view) && StarsectorPrepatcherPointSleep.settled(point)) continue;
          if (!refresh) item.rebase(point);
        } else if (point.getOrbit() == item.orbit) {
          Projection.REMAINING.set(item.orbit, 1);
        }
        active.set(i);
        dirty = true;
      }
    }
    shared.wake = shared.project = false;
  }
}
