package data.scripts.world;

import com.fs.starfarer.api.util.Misc;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

public final class BridgeConsumer {
  public static double draw() {
    return Math.random();
  }
  public static long gameSeed() {
    return Misc.genRandomSeed();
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
