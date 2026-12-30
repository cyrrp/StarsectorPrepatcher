package lostsector;

import java.util.Random;

public final class StarOperations {
  public static long draw(Random source) {
    source.setSeed(8127L);
    byte[] bytes = new byte[8];
    source.nextBytes(bytes);
    return (source.nextInt(13) ^ bytes[0]) + Float.floatToIntBits(source.nextFloat()) + source.nextLong();
  }
}
