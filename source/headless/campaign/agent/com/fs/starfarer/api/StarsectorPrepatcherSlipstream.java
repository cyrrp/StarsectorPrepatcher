package com.fs.starfarer.api;

import com.fs.starfarer.api.impl.campaign.velfield.BoundingBox;
import com.fs.starfarer.api.impl.campaign.velfield.SlipstreamTerrainPlugin2.SlipstreamSegment;
import com.fs.starfarer.api.util.Misc;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

/** Short-lived intermediates of one RC10 slipstream recomputation. */
public final class StarsectorPrepatcherSlipstream {
  private StarsectorPrepatcherSlipstream() {}

  // Returning null leaves the original convex hull method in charge. Never
  // switch paths after the first call to getAngleInDegreesStrict or hashCode.
  public static List<Vector2f> hull(Object box, List<Vector2f> points, boolean computed) {
    if (computed || box.getClass() != BoundingBox.class || points.getClass() != ArrayList.class) return null;
    int n = points.size();
    if (n < 3 || n > 64) return null; // use RC10's O(n log n) sort for larger hulls
    int first = -1;
    float min = Float.MAX_VALUE;
    for (int i = 0; i < n; i++) {
      Object item = points.get(i);
      if (item == null || item.getClass() != Vector2f.class) return null;
      var p = (Vector2f) item;
      if (!ordinary(p.x) || !ordinary(p.y)) return null;
      if (p.y < min) { first = i; min = p.y; }
    }
    if (first < 0) return null;
    Vector2f[] a = points.toArray(new Vector2f[n]);
    Vector2f pivot = a[first];
    for (int i = first + 1; i < n; i++) if (a[i] == pivot) return null;
    System.arraycopy(a, 0, a, 1, first);
    a[0] = pivot;

    float[] angles = new float[n];
    for (int i = 1; i < n; i++) {
      Vector2f p = a[i];
      float angle = Misc.getAngleInDegreesStrict(pivot, p);
      p.hashCode(); // Preserve the identity-hash requests of HashMap.put, in input order.
      int k = i;
      while (k > 1 && angle < angles[k - 1]) k--;
      if (k != i) {
        System.arraycopy(angles, k, angles, k + 1, i - k);
        System.arraycopy(a, k, a, k + 1, i - k);
      }
      angles[k] = angle;
      a[k] = p;
    }
    int count = 1;
    for (int i = 1; i < n; i++) {
      var p = a[i];
      if (count > 1) {
        while (count > 1 && BoundingBox.getTurnDir(a[count - 2], a[count - 1], p) <= 0f) count--;
        if (count == 1) continue; // RC10 drops this candidate if the stack reaches the pivot.
      }
      a[count++] = p;
    }
    var result = new ArrayList<Vector2f>(count);
    for (int i = 0; i < count; i++) result.add(a[i]);
    return result;
  }

  private static boolean ordinary(float v) {
    // atan2 can distinguish negative zero where Vector2f.equals cannot.
    return Float.isFinite(v) && Float.floatToRawIntBits(v) != Integer.MIN_VALUE;
  }

  public static float[] bounds(List<Vector2f> hull, float angle, Object box) {
    if (box.getClass() != BoundingBox.class || hull == null || hull.getClass() != ArrayList.class
        || !Float.isFinite(angle))
      return BoundingBox.getBoundingBox(BoundingBox.rotate(hull, angle));
    float radians = angle * Misc.RAD_PER_DEG;
    float cos = (float) Math.cos(radians), sin = (float) Math.sin(radians);
    float x0 = Float.MAX_VALUE, y0 = x0, x1 = -x0, y1 = -x0;
    for (int i = 0, n = hull.size(); i < n; i++) {
      Object item = hull.get(i);
      if (item == null || item.getClass() != Vector2f.class)
        return BoundingBox.getBoundingBox(BoundingBox.rotate(hull, angle));
      var v = (Vector2f) item;
      float x = v.x * cos - v.y * sin;
      float y = v.x * sin + v.y * cos;
      if (x < x0) x0 = x;
      if (y < y0) y0 = y;
      if (x > x1) x1 = x;
      if (y > y1) y1 = y;
    }
    return new float[] {x0, y0, x1, y1};
  }

  public static void normal(SlipstreamSegment prev, SlipstreamSegment curr) {
    Vector2f a = prev.dir, b = curr.dir;
    float x = (a.x + b.x) * .5f, y = (a.y + b.y) * .5f;
    curr.normal.set(-y, x);
  }

  public static float edge(SlipstreamSegment a, SlipstreamSegment b, boolean plus) {
    float ax = a.loc.x, ay = a.loc.y;
    float u = a.normal.x * a.width * .5f, v = a.normal.y * a.width * .5f;
    float bx = b.loc.x, by = b.loc.y;
    float s = b.normal.x * b.width * .5f, t = b.normal.y * b.width * .5f;
    float dx = plus ? (ax + u) - (bx + s) : (ax - u) - (bx - s);
    float dy = plus ? (ay + v) - (by + t) : (ay - v) - (by - t);
    return (float) Math.sqrt(dx * dx + dy * dy);
  }
}
