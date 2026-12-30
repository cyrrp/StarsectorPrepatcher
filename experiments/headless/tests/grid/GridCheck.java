import com.fs.starfarer.api.combat.CollisionGridAPI;
import java.lang.instrument.*;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

public final class GridCheck {
  public static void premain(String args, Instrumentation inst) {
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> type, java.security.ProtectionDomain domain,
          byte[] input) {
        if (name == null || !name.startsWith("com/fs/")) return null;
        if (name.equals(GridSnapshot.TARGET)) input = GridSnapshot.apply(input);
        return com.starsector.prepatcher.agent.RepairFixture.apply(name, input);
      }
    });
  }

  static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  private static final List<String> calls = new ArrayList<>();
  private record Special(int value) {
    @Override
    public int hashCode() {
      calls.add("h" + value);
      return value % 2;
    }
    @Override
    public boolean equals(Object other) {
      calls.add("e" + value);
      return other instanceof Special(int x) && x == value;
    }
  }

  private static List<String> custom(Set<Object> set, Object first) {
    calls.clear();
    check(set.addAll(Arrays.asList(first, first, null, null)));
    check(set.addAll(List.of(new Special(2), new Special(4), new Special(2))));
    check(set.size() == 4 && set.contains(first) && set.contains(null) && set.contains(new Special(4)));
    check(set.remove(new Special(2)) && !set.remove(new Special(2)) && set.remove(null));
    check(set.iterator().next() == first && set.size() == 2);
    return List.copyOf(calls);
  }

  public static void main(String[] args) throws Exception {
    Object first = new Object();
    check(custom(new LinkedHashSet<>(), first).equals(custom(new GridSnapshot(), first)));
    // A query can span many small cells with a partly overlapping membership.
    var merged = new GridSnapshot();
    var union = new LinkedHashSet<>();
    for (int i = 0; i < 16; i++) {
      var cell = new ArrayList<>(Arrays.asList(first, null, new Object()));
      check(merged.addAll(cell) && !merged.addAll(cell));
      union.addAll(cell);
      check(Arrays.equals(merged.toArray(), union.toArray()));
    }
    check(merged.contains(first) && merged.remove(first) && !merged.contains(first));
    var type = Class.forName("com.fs.starfarer.combat.E.G");
    var constructor = type.getConstructor(float.class, float.class, float.class, float.class, float.class);
    var center = new Vector2f();
    for (int n : new int[]{0, 1, 3, 12, 13, 512}) {
      var grid = (CollisionGridAPI) constructor.newInstance(-3000f, 3000f, -3000f, 3000f, 100f);
      var expected = new ArrayList<>();
      for (int i = 0; i < n; i++) {
        Object value = new Object();
        grid.addObject(value, center, 60, 60); // repeated in four cells
        expected.add(value);
      }
      var original = grid.getCheckIterator(center, 120, 120);
      var clone = original.getClass().getMethod("super");
      clone.setAccessible(true);
      if (n > 0) check(original.next() == expected.getFirst());
      for (var value : expected) grid.removeObject(value, center, 60, 60);
      check(!grid.getCheckIterator(center, 120, 120).hasNext());
      for (int i = 0; i < 2; i++) {
        var copy = (Iterator<?>) clone.invoke(original);
        for (Object value : expected) check(copy.next() == value);
        check(!copy.hasNext());
        try {
          copy.next();
          throw new AssertionError();
        } catch (NoSuchElementException exhausted) {}
      }
      for (int i = 1; i < n; i++) check(original.next() == expected.get(i));
      check(!original.hasNext());
      try {
        original.remove();
        throw new AssertionError();
      } catch (UnsupportedOperationException rejected) {}
    }
    check(GridSnapshot.installed);
    System.out.println("PASS grid snapshots, independent copies, custom equality, removal and large cells");
  }
}
