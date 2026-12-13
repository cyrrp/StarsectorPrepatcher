package com.fs.starfarer.api;

import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.Hyperspace;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.NascentGravityWell;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** Short-lived ordered candidates. Visibility, picking and icon reconciliation remain live. */
public final class StarsectorPrepatcherCursorRadar {
  private static final float TRAVEL = 1500f, DRIFT = 3072f;
  private static WeakReference<StarsectorPrepatcherCursorRadar> cached = new WeakReference<>(null);

  private final List<?> source;
  private final BaseLocation location;
  private final IdentityHashMap<Object, Boolean> included = new IdentityHashMap<>();
  private LinkedHashMap<?, ?> icons;
  private Object[] previous = new Object[0];
  private List<Object> nearby;
  private int age, size;
  private float x, y, range, mouseX, mouseY, extra;

  private StarsectorPrepatcherCursorRadar(List<?> source, BaseLocation location) {
    this.source = source;
    this.location = location;
  }

  static void reset() {
    cached.clear();
  }

  public static List<?> pick(List<?> source, BaseLocation location, Vector2f mouse, float scale) {
    if (mouse == null || !Float.isFinite(mouse.x) || !Float.isFinite(mouse.y) || !(scale > 0 && scale < 10000))
      return source;
    return select(source, location, mouse, 150f * scale, null);
  }

  public static Collection<?> radar(List<?> source, boolean radar, boolean update, LinkedHashMap<?, ?> icons) {
    if (!radar || update || icons == null || !CampaignEngine.hasInstance()) {
      reset();
      return source;
    }
    return select(source, CampaignEngine.getInstance().getCurrentLocation(), null, 0, icons);
  }

  private static List<?> select(List<?> source, BaseLocation location, Vector2f mouse, float cap,
      LinkedHashMap<?, ?> icons) {
    if (location == null || location.getClass() != Hyperspace.class || source.getClass() != ArrayList.class
        || source.size() < 512 || !CampaignEngine.hasInstance()) {
      reset();
      return source;
    }
    var engine = CampaignEngine.getInstance();
    var player = engine.getPlayerFleet();
    if (player == null || player.getContainingLocation() != location || engine.getCurrentLocation() != location
        || engine.isPaused()) {
      reset();
      return source;
    }
    var pos = player.getLocation();
    float range = Global.getSettings().getFloat("campaignRadarRadius") * 1.5f;
    if (pos == null || !(range > 0) || !Float.isFinite(range + pos.x + pos.y)) return source;

    var window = cached.get();
    if (window == null || window.source != source || window.location != location) {
      window = new StarsectorPrepatcherCursorRadar(source, location);
      cached = new WeakReference<>(window);
    }
    if (icons != null) window.icons = icons;
    if (!window.covers(pos, range, mouse, cap, icons)) window.build(pos, range, mouse, cap);
    window.age++;
    return window.nearby;
  }

  private static boolean point(Object o) {
    return o != null && (o.getClass() == JumpPoint.class || o.getClass() == NascentGravityWell.class);
  }

  private static float distance(Vector2f v, float x, float y) {
    return Math.max(Math.abs(v.x - x), Math.abs(v.y - y));
  }

  private boolean covers(Vector2f pos, float radius, Vector2f mouse, float cap, LinkedHashMap<?, ?> current) {
    if (nearby == null || age >= 12 || range != radius || distance(pos, x, y) > TRAVEL || size != source.size())
      return false;
    if (mouse != null && distance(mouse, x, y) + cap > range + TRAVEL
        && distance(mouse, mouseX, mouseY) + cap > extra) return false;
    // Includes List.set and reordering without a change of size.
    for (int i = 0; i < size; i++) if (previous[i] != source.get(i)) return false;
    if (current != null) {
      for (Object key : current.keySet()) if (point(key) && !included.containsKey(key)) return false;
    }
    return true;
  }

  private void build(Vector2f pos, float radius, Vector2f mouse, float cap) {
    x = pos.x;
    y = pos.y;
    range = radius;
    extra = 0;
    if (mouse != null && distance(mouse, x, y) + cap > range + TRAVEL) {
      mouseX = mouse.x;
      mouseY = mouse.y;
      extra = cap + TRAVEL;
    }
    included.clear();
    if (icons != null) for (Object key : icons.keySet()) if (point(key)) included.put(key, true);
    // A nested query can rebuild the window while an outer tooltip is still iterating its list.
    var result = new ArrayList<Object>(nearby == null ? 256 : nearby.size());
    if (source.size() < size) java.util.Arrays.fill(previous, source.size(), size, null);
    size = source.size();
    previous = source.toArray(previous);
    for (int i = 0; i < size; i++) {
      Object o = previous[i];
      if (point(o)) {
        var entity = (BaseCampaignEntity) o;
        var v = entity.getLocation();
        float r = entity.getRadius();
        if (v != null && r >= 0 && entity.getContainingLocation() == location
            && distance(v, x, y) > range + r + TRAVEL + DRIFT
            && (extra == 0 || distance(v, mouseX, mouseY) > extra + DRIFT)
            && !included.containsKey(o)) continue;
        included.put(o, true);
      }
      result.add(o);
    }
    nearby = result;
    age = 0;
  }
}
