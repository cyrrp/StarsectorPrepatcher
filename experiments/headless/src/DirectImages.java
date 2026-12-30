import java.lang.constant.ClassDesc;

/** Keep installation diagnostics and the worker's timing and checksum callbacks in the host. */
public final class DirectImages {
  static boolean installed;
  static final String TARGET = com.starsector.prepatcher.headless.core.DirectImages.TARGET;

  static byte[] apply(byte[] input) {
    var bytes = com.starsector.prepatcher.headless.core.DirectImages.apply(input, ClassDesc.of("ImagePrefetch"));
    System.out.println("[Probe] L direct image read with optional CPU prefetch");
    installed = true;
    return bytes;
  }
}
