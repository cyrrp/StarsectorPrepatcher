import java.util.Random;
import java.util.UUID;

/**
 * Seed selection and draw accounting shared by combat and campaign. Bind by a stable name
 * once. Count requests for bits, including bounded integer retries. No allocation per draw.
 */
@SuppressWarnings("serial")
final class SimulationRandomStream extends Random {
  long digest;
  long calls;

  static SimulationRandomStream named(long seed, String name) {
    long key = seed;
    for (int i = 0; i < name.length(); i++) key = mix(key + name.charAt(i));
    return new SimulationRandomStream(key);
  }

  private SimulationRandomStream(long key) {
    super(key);
    digest = key;
  }

  static long mix(long x) {
    x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
    x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
    return x ^ (x >>> 31);
  }

  @Override
  protected int next(int bits) {
    int value = super.next(bits);
    digest = Long.rotateLeft(digest, 19) * 0x9e3779b97f4a7c15L + ((long) bits << 32) + Integer.toUnsignedLong(value);
    calls++;
    return value;
  }

  // Only Misc.genUID's in-game entity identifiers.
  UUID entityId() {
    return new UUID((nextLong() & ~0xf000L) | 0x4000L, (nextLong() & (Long.MAX_VALUE >>> 1)) | Long.MIN_VALUE);
  }
}
