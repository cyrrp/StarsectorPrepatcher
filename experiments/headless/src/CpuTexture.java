import com.starsector.prepatcher.headless.core.CpuTextureLoader;
import com.starsector.prepatcher.headless.core.TextureCapture;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** The CPU loader uses the runner's pixel statistics and optional capture list. */
final class CpuTexture {
  static final String TARGET = CpuTextureLoader.TARGET;
  private static volatile boolean installed;

  static void select() {
    if (!Boolean.getBoolean("captureTextures")) return;
    try {
      var file = Path.of("../textures.txt");
      if (Files.size(file) > 256 * 1024) throw new IOException("Texture request file exceeds 256 KiB");
      TextureCapture.select(Files.readAllLines(file));
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
  }

  static void requireInstalled() {
    if (!installed) throw new IllegalStateException("RC10 CPU texture loader unavailable");
  }

  static byte[] install(byte[] input) {
    byte[] out = apply(input);
    installed = true;
    System.out.println("[Probe] CpuTexture installed");
    return out;
  }

  static byte[] apply(byte[] input) {
    return CpuTextureLoader.apply(input, CpuTexturePixels.class.describeConstable().orElseThrow(),
        CpuTexturePixels.PREPARE, null);
  }
}
