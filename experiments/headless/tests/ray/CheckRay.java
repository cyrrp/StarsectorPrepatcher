package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.combat.CollisionGridAPI;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

public final class CheckRay {
  static final Vector2f CENTER = new Vector2f();
  static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }
  static CollisionGridAPI grid() throws Exception {
    return (CollisionGridAPI) Class.forName("com.fs.starfarer.combat.E.G")
        .getConstructor(float.class, float.class, float.class, float.class, float.class)
        .newInstance(-3000f, 3000f, -3000f, 3000f, 300f);
  }
  static List<Object> drain(Iterator<Object> it) {
    var values = new ArrayList<>();
    it.forEachRemaining(values::add);
    return values;
  }
  static void compare(CollisionGridAPI grid, Vector2f p, float w, float h) throws Throwable {
    var actual = RayCells.query(grid, p, w, h);
    var pairs = RayCells.pairs(grid, p, w, h);
    var baseline = grid.getCheckIterator(p, w, h);
    while (baseline.hasNext()) {
      var value = baseline.next();
      check(actual.hasNext() && actual.next() == value && pairs.hasNext() && pairs.next() == value);
    }
    check(!actual.hasNext() && !pairs.hasNext());
  }
  static class Key {
    int calls;
    public int hashCode() {
      calls++;
      return 17;
    }
    public boolean equals(Object other) {
      calls++;
      return other instanceof Key;
    }
  }
  static class Ordered implements Comparable<Ordered> {
    public int compareTo(Ordered other) {
      return 0;
    }
  }
  static void separateRows() throws Throwable {
    var g = grid();
    Object one = new Object(), two = new Object();
    var left = new Vector2f(-750, 150);
    var right = new Vector2f(750, 150);
    var first = g.getCheckIterator(right, 1, 1);
    g.addObject(one, left, 1, 1);
    check(!g.getCheckIterator(right, 1, 1).hasNext());
    var open = RayCells.pairs(g, left, 1, 1);
    g.addObject(two, right, 1, 1);
    check(!first.hasNext() && drain(open).equals(List.of(one)));
    check(drain(RayCells.query(g, left, 1, 1)).equals(List.of(one)));
    check(drain(RayCells.target(g, right, 1, 1)).equals(List.of(two)));
    g.removeObject(two, right, 1, 1);
    check(drain(RayCells.assess(g, left, 1, 1)).equals(List.of(one)));
  }
  static void mutations() throws Throwable {
    var g = grid();
    var alias = g;
    Object x = new Object(), y = new Object(), z = new Object();
    g.addObject(x, CENTER, 700, 700);
    g.addObject(y, CENTER, 10, 10);
    g.addObject(y, CENTER, 10, 10);
    var first = RayCells.query(g, CENTER, 1000, 1000);
    check(first.next() == x);
    var before = RayCells.query(g, CENTER, 1000, 1000);
    var pair = RayCells.pairs(g, CENTER, 1000, 1000);
    alias.removeObject(y, CENTER, 10, 10);
    alias.removeObject(y, CENTER, 10, 10);
    alias.addObject(z, CENTER, 300, 300);
    check(drain(first).equals(List.of(y)));
    check(drain(before).equals(List.of(x, y)));
    check(drain(pair).equals(List.of(x, y)));
    check(drain(RayCells.query(g, CENTER, 1000, 1000)).equals(List.of(x, z)));
    var custom = new Key();
    g.addObject(custom, CENTER, 10, 10);
    g.addObject(new Key(), CENTER, 10, 10);
    compare(g, CENTER, 700, 700);
    int baseline = custom.calls;
    compare(g, CENTER, 700, 700);
    check(baseline > 0 && baseline * 2 == custom.calls && (!RayCells.COUNT || RayCells.rays.fallback == 2));
    alias.removeObject(custom, CENTER, 10, 10);
    alias.removeObject(custom, CENTER, 10, 10);
    Object remove = new Key() {
      @Override
      public boolean equals(Object value) {
        try {
          compare(g, CENTER, 700, 700);
        } catch (Throwable ex) {
          throw new AssertionError(ex);
        }
        return value == x;
      }
    };
    g.removeObject(remove, CENTER, 700, 700);
    check(drain(RayCells.query(g, CENTER, 700, 700)).equals(List.of(z)));
    g.addObject(new Ordered(), CENTER, 1, 1);
    compare(g, CENTER, 700, 700);
    if (RayCells.COUNT) check(RayCells.rays.fallback == 3);
    check(!RayCells.query(grid(), CENTER, 700, 700).hasNext());
  }
  static void dense() throws Throwable {
    var g = grid();
    var values = new Object[8192];
    for (int i = 0; i < values.length; i++) {
      values[i] = new Object();
      g.addObject(values[i], CENTER, 1, 1);
    }
    g.addObject(values[0], CENTER, 1, 1);
    long before = RayCells.COUNT ? RayCells.rays.fallback : 0;
    var snapshot = RayCells.query(g, CENTER, 1, 1);
    if (RayCells.COUNT) check(RayCells.rays.fallback == before);
    g.addObject(new Object(), CENTER, 1, 1);
    compare(g, CENTER, 1, 1);
    if (RayCells.COUNT) check(RayCells.rays.fallback == before + 1);
    var other = grid();
    other.addObject(values[0], CENTER, 1, 1);
    compare(other, CENTER, 1, 1);
    for (Object v : values) check(snapshot.next() == v);
    check(!snapshot.hasNext());
  }
  static void transfer() throws Throwable {
    Thread original = Thread.currentThread();
    var g = grid();
    g.addObject(new Object(), CENTER, 10, 10);
    var job = new java.util.concurrent.FutureTask<Void>(() -> {
      try {
        check(RayCells.query(g, CENTER, 10, 10).getClass().getNestHost() != RayCells.class);
        CollisionQueries.mission(Thread.currentThread());
        check(RayCells.query(g, CENTER, 10, 10).getClass().getNestHost() == RayCells.class);
        return null;
      } catch (Throwable problem) {
        throw new AssertionError(problem);
      } finally {
        CollisionQueries.mission(null);
      }
    });
    Thread.ofPlatform().start(job);
    job.get();
    check(CollisionQueries.owner() == null);
    CollisionQueries.mission(original);
  }
  // Every rejected line must miss in RC10 itself, including tangencies and exceptional inputs.
  static void circles() throws Throwable {
    var v = Vector2f.class;
    var circle = java.lang.invoke.MethodHandles.publicLookup().findStatic(Class.forName("com.fs.util.oOOO"), "super",
        java.lang.invoke.MethodType.methodType(v, v, v, v, float.class));
    var rng = new Random(951241L);
    var a = new Vector2f();
    var b = new Vector2f();
    var p = new Vector2f();
    int rejected = 0;
    for (int i = 0; i < 250000; i++) {
      a.set(rng.nextFloat(-6000, 6000), rng.nextFloat(-6000, 6000));
      b.set(a.x + rng.nextFloat(-128, 128), a.y + rng.nextFloat(-128, 128));
      p.set(a.x + rng.nextFloat(-300, 300), a.y + rng.nextFloat(-300, 300));
      float r = rng.nextFloat(300);
      switch (i % 10) {
        case 0 -> b.set(a);
        case 1 -> p.set(a);
        case 2, 3, 4 -> {
          b.y = a.y;
          p.set((a.x + b.x) * .5f, a.y + r);
          if (i % 10 == 3) p.y = Math.nextUp(p.y);
          if (i % 10 == 4) p.y = Math.nextDown(p.y);
        }
        case 5 -> {
          a.x = Float.intBitsToFloat(rng.nextInt());
          b.y = Float.intBitsToFloat(rng.nextInt());
          r = Float.intBitsToFloat(rng.nextInt());
        }
      }
      if (!RayCells.missesLine(a, b, p, r)) continue;
      if ((Vector2f) circle.invokeExact(a, b, p, r) != null) throw new AssertionError("Rejected RC10 hit " + i);
      rejected++;
    }
    check(rejected > 0);
  }
  static void fuzz() throws Throwable {
    var r = new Random(4096);
    var g = grid();
    var values = new Object[70];
    for (int i = 0; i < values.length; i++) values[i] = new Object();
    for (int i = 0; i < 10000; i++) {
      var p = new Vector2f(r.nextFloat(-4200, 4200), r.nextFloat(-4200, 4200));
      float w = r.nextFloat(1000), h = r.nextFloat(1000);
      if (i % 30 == 0) g.addObject(values[r.nextInt(values.length)], p, w, h);
      if (i % 70 == 0) g.removeObject(values[r.nextInt(values.length)], p, w, h);
      compare(g, p, w, h);
      compare(g, p, w, h);
    }
    for (float x : new float[]{-3300, -3000, -300, 0, 300, 3000, 3300, Float.NaN, Float.NEGATIVE_INFINITY,
        Float.POSITIVE_INFINITY})
      for (float delta : new float[]{0, Float.MIN_VALUE, -Float.MIN_VALUE, Math.ulp(x), -Math.ulp(x)})
        compare(g, new Vector2f(x + delta, x - delta), 0, 1);
  }
  public static void main(String[] args) throws Throwable {
    Class.forName("com.fs.starfarer.combat.E.A");
    check(RayAgent.confirmed);
    for (String name : List.of(RayCells.DEFENSE, RayCells.FIRE, RayCells.PILOT, RayCells.FIGHTER))
      Class.forName(name.replace('/', '.'), false, CheckRay.class.getClassLoader()).getDeclaredMethods();
    check(RayAgent.checked == 4);
    try (var vanilla = ClassLoader.getSystemResourceAsStream(RayCells.RAYS + ".class")) {
      try {
        ContourFilter.requirePreserved(java.lang.classfile.ClassFile.of().parse(vanilla.readAllBytes()));
        throw new AssertionError("Unmodified collision method accepted after the contour pass");
      } catch (IllegalStateException expected) {
        check(expected.getMessage().contains("lost its contour filter"));
      }
    }
    if (Boolean.getBoolean("rayCellsVerify")) {
      try {
        RayCells.query(grid(), CENTER, 0, 0);
        CollisionProbe.rays();
        throw new IllegalStateException("Verification passed without a cache hit");
      } catch (AssertionError expected) {
        check(expected.getMessage().contains("repeated query"));
      }
    }
    if (Boolean.getBoolean("aiCells")) {
      var g = grid();
      Object a = new Object(), b = new Object();
      g.addObject(a, CENTER, 500, 500);
      g.addObject(a, CENTER, 500, 500);
      var first = RayCells.assess(g, CENTER, 800, 800);
      check(drain(RayCells.assess(g, CENTER, 800, 800)).equals(List.of(a)));
      var nearby = RayCells.avoid(g, CENTER, 800, 800);
      g.addObject(b, CENTER, 100, 100);
      check(drain(RayCells.target(g, CENTER, 800, 800)).equals(List.of(a, b)));
      check(drain(RayCells.avoid(g, CENTER, 800, 800)).equals(List.of(a, b)));
      check(drain(nearby).equals(List.of(a)));
      check(drain(first).equals(List.of(a)));
      if (RayCells.COUNT) check(RayCells.defense.hits == 1 && RayCells.fire.misses == 1);
      var custom = new Key();
      g.addObject(custom, CENTER, 100, 100);
      check(drain(RayCells.target(g, CENTER, 800, 800)).equals(List.of(a, b, custom)));
      check(custom.calls > 0 && (!RayCells.COUNT || RayCells.fire.fallback == 1));
    }
    separateRows();
    mutations();
    dense();
    fuzz();
    circles();
    CollisionQueries.check();
    if (Boolean.getBoolean("standalone")) {
      transfer();
      check(RayCells.gridInstalled && RayCells.raysInstalled && !RayCells.COUNT && !ContourFilter.COUNT);
      check(RayCells.rays == null && RayCells.pairs == null && RayCells.defense == null && RayCells.fire == null);
    } else CollisionProbe.rays();
    System.out
        .println("PASS sequential and nested mutations, aliasing, independent iterators, custom keys, ordered fuzz");
  }
}
