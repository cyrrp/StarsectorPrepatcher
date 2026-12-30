package data.scripts.world;

import com.fs.starfarer.api.util.Misc;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

public final class WorldConsumer {
  public static double draw() {
    return Math.random();
  }
  public static double distant() {
    return Math.random();
  }
  public static float direct() {
    return Misc.random.nextFloat();
  }
  public static Random alias() {
    return Misc.random;
  }
  public static int aliasBound() {
    Random source = Misc.random;
    return source.nextInt(7);
  }
  public static int runtimeBound(int n) {
    return Misc.random.nextInt(n);
  }
  public static int invalidBound() {
    return Misc.random.nextInt(0);
  }
  public static int explicit() {
    return new Random(91L).nextInt();
  }
  public static int implicit() {
    return new Random().nextInt();
  }

  public static List<Integer> shuffled() {
    var list = new ArrayList<Integer>();
    for (int i = 0; i < 32; i++) list.add(i);
    Collections.shuffle(list);
    return list;
  }
}
