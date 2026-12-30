package originem.al.scripts.weapons;

import java.util.Random;

/** Verify that routing a draw cannot expose a battle generator through a field, cache or return value. */
public final class WeaponDefaults {
  private static final Random SEEDED = new Random(733);
  private static final Random DEFAULT = new Random();
  private static Random cache;

  public static Random original() {
    return DEFAULT;
  }

  public static int bounded() {
    Random local = DEFAULT;
    cache = local;
    return local.nextInt(19);
  }

  public static void verify(Random expected) {
    if (cache != DEFAULT || DEFAULT.getClass() != Random.class || SEEDED.nextLong() != expected.nextLong())
      throw new AssertionError();
  }
}
