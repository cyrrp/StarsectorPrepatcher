package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.combat.BoundsAPI;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.*;
import java.nio.file.*;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Compare the transformed static query to unmodified RC10 class bytes in a separate loader. */
class ContourAgent {
  public static void premain(String args, Instrumentation inst) {
    CollisionProbe.install(inst, true, false);
  }
}

public final class ContourChecks {

  static final Class<?> BOUND;
  static final MethodHandle ORIGINAL, FILTERED;
  static {
    try {
      BOUND = Class.forName("com.fs.starfarer.combat.E.String");
      String name = "com.fs.starfarer.combat.E.A";
      var app = ContourChecks.class.getClassLoader();
      byte[] bytes;
      try (var stream = app.getResourceAsStream(name.replace('.', '/') + ".class")) {
        bytes = stream.readAllBytes();
      }
      Class<?> vanilla = new ClassLoader(app) {
        Class<?> define() {
          return defineClass(name, bytes, 0, bytes.length);
        }
      }.define();
      ORIGINAL = bind(vanilla);
      FILTERED = bind(Class.forName(name));
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  static MethodHandle bind(Class<?> type) throws Exception {
    return MethodHandles.publicLookup().findStatic(type, "o00000", MethodType.methodType(Vector2f.class, BOUND, BOUND))
        .asType(MethodType.methodType(Vector2f.class, BoundsAPI.class, BoundsAPI.class));
  }

  static BoundsAPI shape() throws Exception {
    return (BoundsAPI) BOUND.getConstructor().newInstance();
  }

  static void require(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  record Query(BoundsAPI a, BoundsAPI b) {
  }
  static int bits(float x) {
    return Float.floatToRawIntBits(x);
  }
  static int checked;
  static Vector2f check(BoundsAPI a, BoundsAPI b) throws Throwable {
    Vector2f original = (Vector2f) ORIGINAL.invokeExact(a, b);
    Vector2f patched = (Vector2f) FILTERED.invokeExact(a, b);
    if (original == null) require(patched == null);
    else require(patched != null && patched != original && bits(original.x) == bits(patched.x)
        && bits(original.y) == bits(patched.y));
    checked++;
    return patched;
  }

  static BoundsAPI horizontal(int size, float y) throws Exception {
    var shape = shape();
    for (int i = 0; i < size; i++) shape.addSegment(0, y, 4, y);
    return shape;
  }

  static void ordered() throws Throwable {
    var a = horizontal(33, 0);
    var b = horizontal(41, 5);
    check(a, b); // Also loads the game's arithmetic class.
    long count = ContourFilter.filtered;
    require(check(a, b) == null && ContourFilter.filtered == count + 1);
    var left = a.getSegments();
    var right = b.getSegments();
    left.get(17).set(0, 3, 4, 3);
    right.get(40).set(3, 2, 3, 4);
    long pairs = ContourFilter.pairs;
    require(check(a, b).x == 3);
    if (ContourFilter.VERIFY) require(ContourFilter.pairs - pairs == 17 * 41 + 41);
    right.get(18).set(4, 3, 5, 3); // endpoint contact precedes a crossing
    require(check(a, b).x == 4);
    right.get(5).set(2, 3, 2, 3); // zero length
    require(check(a, b).x == 2);
    right.get(0).set(1, 3, 2, 3); // collinearity
    require(check(a, b).x == 1);
    left.get(3).set(4, 0, 4, 5);
    require(check(a, b).x == 4);
    check(a, a);
    check(b, a);
    // The helper must read the live vectors, independent of stored scalar fields.
    right.get(0).getP1().set(-1, -1);
    check(a, b);
    a.clear();
    check(a, b);
  }

  @SuppressWarnings("serial")
  static final class Observed extends ArrayList<BoundsAPI.SegmentAPI> {
    int calls;
    Observed(BoundsAPI shape) {
      super(shape.getSegments());
    }
    @Override
    public int size() {
      throw new AssertionError("Unexpected size()");
    }
    @Override
    public Iterator<BoundsAPI.SegmentAPI> iterator() {
      calls++;
      return super.iterator();
    }
  }

  static void fallback() throws Throwable {
    long count = ContourFilter.filtered;
    BoundsAPI a = horizontal(32, 0), b = horizontal(32, 5);
    check(null, b);
    check(a, null);
    check(shape(), b);
    check(a, horizontal(1, 0));
    check(a, horizontal(4097, 5));
    for (float v : new float[]{Float.NaN, Float.POSITIVE_INFINITY, -1e20f}) {
      check(a, horizontal(32, v));
      check(horizontal(32, v), b);
    }
    var segments = BOUND.getField("segments");
    var observed = new Observed(b);
    segments.set(b, observed);
    check(a, b);
    require(observed.calls == 64);
    segments.set(a, observed);
    check(a, b);
    require(observed.calls == 68);
    var invalid = new ArrayList<Object>(horizontal(32, 0).getSegments());
    segments.set(a, invalid);
    b = horizontal(32, 5);
    for (Object bad : new Object[]{null, new Object()}) {
      invalid.set(14, bad);
      check(a, horizontal(32, 0)); // never reached past an earlier contact
      for (var method : List.of(ORIGINAL, FILTERED)) {
        try {
          Vector2f ignored = (Vector2f) method.invokeExact(a, b);
          throw new AssertionError("Expected malformed edge to throw");
        } catch (NullPointerException | ClassCastException e) {
          require((bad == null) == (e instanceof NullPointerException));
        }
      }
    }
    require(count == ContourFilter.filtered - 2);
    var task = new java.util.concurrent.FutureTask<>(() -> {
      try {
        return ContourFilter.query(horizontal(32, 0), horizontal(32, 5)) == ContourFilter.ORIGINAL;
      } catch (Throwable t) {
        throw new AssertionError(t);
      }
    });
    new Thread(task).start();
    require(task.get());
  }

  static void stress() throws Throwable {
    Random random = new Random(737);
    for (int i = 0; i < 10_000; i++) {
      BoundsAPI a = shape(), b = shape();
      float s = Math.scalb(1f, random.nextInt(182) - 149);
      for (int j = 0; j < 17 + i % 19; j++) {
        float x = random.nextFloat() * s, y = random.nextFloat() * s;
        a.addSegment(x, y, x + s / 2, y + random.nextFloat() * s);
        float h = (i % 3 + random.nextFloat()) * s;
        b.addSegment(x, h, x - random.nextFloat() * s, h - s / 2);
      }
      check(a, b);
      check(b, a);
    }
  }

  static List<Query> recorded(Path file, float offset) throws Exception {
    var cases = new ArrayList<Query>();
    var polygons = new BoundsAPI[2];
    var shapes = new String[2];
    try (var reader = Files.newBufferedReader(file)) {
      for (String line; (line = reader.readLine()) != null;) {
        if (!line.startsWith("second.teraa\t")) continue;
        String[] f = line.split("\t");
        if (!f[6].equals(".")) continue;
        int side = Integer.parseInt(f[5]);
        if (!f[30].equals("=")) shapes[side] = f[30];
        var vertices = shapes[side].split(" ");
        var polygon = shape();
        for (int j = 0; j < vertices.length; j++) {
          var p = vertices[j].split(",");
          var q = vertices[(j + 1) % vertices.length].split(",");
          polygon.addSegment(Float.parseFloat(p[0]), Float.parseFloat(p[1]), Float.parseFloat(q[0]),
              Float.parseFloat(q[1]));
        }
        polygon.update(new Vector2f(Float.parseFloat(f[9]), Float.parseFloat(f[10]) + side * offset),
            Float.parseFloat(f[11]));
        polygons[side] = polygon;
        if (side == 1) {
          cases.add(new Query(polygons[0], polygons[1]));
          cases.add(new Query(polygons[1], polygons[0]));
        }
      }
    }
    require(cases.size() == 182);
    return cases;
  }

  static volatile int sink;
  static long measure(MethodHandle method, List<Query> cases, int repeat) throws Throwable {
    int h = 0;
    long start = System.nanoTime();
    for (int i = 0; i < repeat; i++) for (Query q : cases) {
      Vector2f hit = (Vector2f) method.invokeExact(q.a, q.b);
      h = h * 31 + (hit == null ? 0 : bits(hit.x) ^ bits(hit.y));
    }
    sink = h;
    return System.nanoTime() - start;
  }

  static void exercise(String label, List<Query> cases, int repeat) throws Throwable {
    long before = ContourFilter.filtered, skipped = ContourFilter.skipped, pairs = ContourFilter.pairs;
    int hits = 0;
    for (Query q : cases) if (check(q.a, q.b) != null) hits++;
    System.out.printf("%s queries=%d hits=%d filtered=%d ", label, cases.size(), hits, ContourFilter.filtered - before);
    if (ContourFilter.VERIFY) {
      System.out.printf("skipped=%d pairs=%d%n", ContourFilter.skipped - skipped, ContourFilter.pairs - pairs);
      return;
    }
    if (ContourFilter.COMPARE) {
      System.out.println("paired");
      return;
    }
    long[] plain = new long[9], fast = new long[9];
    for (int i = -6; i < plain.length; i++) {
      boolean reverse = i % 2 == 0;
      long a = measure(reverse ? ORIGINAL : FILTERED, cases, repeat);
      int hash = sink;
      long b = measure(reverse ? FILTERED : ORIGINAL, cases, repeat);
      require(hash == sink);
      if (i >= 0) {
        plain[i] = reverse ? a : b;
        fast[i] = reverse ? b : a;
      }
    }
    Arrays.sort(plain);
    Arrays.sort(fast);
    int n = cases.size() * repeat;
    System.out.printf(Locale.ROOT, "median ns/query original=%d filtered=%d ratio=%.2f%n", plain[4] / n, fast[4] / n,
        plain[4] / (double) fast[4]);
  }

  public static void main(String[] args) throws Throwable {
    ordered();
    fallback();
    stress();
    for (int n : new int[]{8, 16, 32, 64, 128}) {
      var a = horizontal(n, 0);
      exercise("separated " + n, List.of(new Query(a, horizontal(n, 5))), 1_000_000 / (n * n));
      exercise("early " + n, List.of(new Query(a, a)), 5000);
    }
    if (args.length > 0) for (int shift : new int[]{0, -750, -1700})
      exercise("Dragon–Tera dy=" + shift, recorded(Path.of(args[0]), shift), 3);
    if (ContourFilter.VERIFY) require(ContourFilter.skipped > 0);
    CollisionProbe.contours();
    System.out.println("PASS checked=" + checked);
  }
}
