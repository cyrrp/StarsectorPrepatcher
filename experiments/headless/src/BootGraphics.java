import com.starsector.prepatcher.headless.compat.CpuTextureHydro;
import com.starsector.prepatcher.headless.compat.ModDevices;
import com.starsector.prepatcher.headless.core.StartupDevice;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;

/** Install resource adapters and retain the runner's diagnostics. */
public final class BootGraphics implements ClassFileTransformer {
  static final String RESOURCES = StartupDevice.RESOURCES;
  static final String BATCH = StartupDevice.BATCH;
  private static final boolean ORIGINAL = Boolean.getBoolean("noStubs");
  private static volatile boolean resources;
  private static volatile Throwable failure;

  public static void register(Instrumentation inst) {
    inst.addTransformer(new BootGraphics());
  }

  public static void requireInstalled() {
    if (!resources || failure != null) throw new IllegalStateException("Boot graphics unavailable", failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (name == null) return null;
    try {
      byte[] out = apply(name, input);
      if (out != null) {
        if (RESOURCES.equals(name)) resources = true;
        if (ModDevices.BOX.equals(name)) boxInstalled();
        switch (name) {
          case CpuTextureHydro.LOGIC, CpuTextureHydro.DISTANT, CpuTextureHydro.ATLAS, CpuTextureHydro.SETTINGS,
              CpuTextureHydro.CORVUS -> {
            System.out.println("[Probe] CpuTextureHydro installed " + name);
            if (!name.equals(CpuTextureHydro.LOGIC) && !name.equals(CpuTextureHydro.DISTANT)) return out;
          }
        }
        System.out.println("[Probe] BootGraphics " + name);
      }
      return out;
    } catch (RuntimeException | LinkageError e) {
      failure = e;
      e.printStackTrace();
      return null;
    }
  }

  static void boxInstalled() {
    System.out.println("[Probe] BoxUtil 1.6.3 skip BoxConfigGUI.globalInitLater on no-GL backend");
  }

  static byte[] apply(String name, byte[] input) {
    if (RESOURCES.equals(name) || BATCH.equals(name)) return StartupDevice.apply(name, input);
    return ModDevices.apply(name, input, ORIGINAL);
  }
}
