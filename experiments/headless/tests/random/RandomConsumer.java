package data.scripts.combat;

import com.fs.starfarer.api.util.IntervalUtil;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** A mod-style caller with both implicit and explicit randomness. */
public final class RandomConsumer {
  public static double draw() {
    return Math.random();
  }
  public static long implicit() {
    return new Random().nextLong();
  }
  public static long gameSeed() {
    return com.fs.starfarer.api.util.Misc.genRandomSeed();
  }
  public static long explicit() {
    return new Random(737L).nextLong();
  }
  public static IntervalUtil timer() {
    return new IntervalUtil(1f, 4f);
  }
  public static void next(IntervalUtil timer) {
    timer.nextInterval();
  }
  public static int shuffle() {
    var order = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7, 8));
    Collections.shuffle(order);
    int value = 0;
    for (int n : order) value = value * 10 + n;
    return value;
  }
}
