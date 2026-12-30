import com.starsector.prepatcher.headless.core.CpuTextureLoader;
import com.starsector.prepatcher.headless.core.CpuTextureStore;
import java.lang.constant.ClassDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;

/** RC10 adapter for the headless experiment. Register before Prepatcher. */
public final class CpuTexture implements ClassFileTransformer {
  static final String TARGET = CpuTextureLoader.TARGET;
  private static final boolean CAPTURE = Boolean.getBoolean("captureTextures");
  private static volatile boolean installed;
  private static volatile Throwable failure;

  public static void register(Instrumentation instrumentation) {
    instrumentation.addTransformer(new CpuTexture());
  }

  public static void requireInstalled() {
    if (!installed || failure != null) {
      throw new IllegalStateException("RC10 CPU texture loader unavailable", failure);
    }
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    try {
      if (!TARGET.equals(name)) {
        byte[] hydro = CpuTextureHydro.apply(name, input);
        if (hydro != null) System.out.println("[Probe] CpuTextureHydro installed " + name);
        return hydro;
      }
      byte[] out = apply(input);
      installed = true;
      System.out.println("[Probe] CpuTexture installed");
      return out;
    } catch (Throwable t) {
      failure = t;
      t.printStackTrace();
      return null;
    }
  }

  public static void bind(int target, int id) {
    CpuTextureStore.bind(target, id);
  }

  public static int dimension(int target, int level, int parameter) {
    if (target != 3553 || level != 0 || (parameter != 4096 && parameter != 4097)) {
      throw new UnsupportedOperationException("RC10 texture query " + target + "/" + level + "/" + parameter);
    }
    var image = CpuTextureStore.image(CpuTextureStore.bound());
    if (image == null) return 0;
    return parameter == 4096 ? image.width() : image.height();
  }

  static byte[] apply(byte[] input) {
    return CpuTextureLoader.apply(input, ClassDesc.of("CpuTexturePixels"), CpuTexturePixels.PREPARE,
        CAPTURE ? ClassDesc.of("TextureCapture") : null);
  }
}
