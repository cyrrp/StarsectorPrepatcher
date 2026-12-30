import com.starsector.prepatcher.headless.compat.CpuTextureHydro;
import com.starsector.prepatcher.headless.compat.ModDevices;
import com.starsector.prepatcher.headless.core.StartupDevice;

/** Install resource adapters and retain the runner's diagnostics. */
public final class BootGraphics {
  static final String RESOURCES = StartupDevice.RESOURCES;
  static final String BATCH = StartupDevice.BATCH;
  private static final boolean ORIGINAL = Boolean.getBoolean("noStubs");
  private static volatile boolean resources;
  public static void requireInstalled() {
    if (!resources) throw new IllegalStateException("Boot graphics unavailable");
  }

  static void record(String name) {
    if (RESOURCES.equals(name)) resources = true;
    if (ModDevices.BOX.equals(name)) boxInstalled();
    switch (name) {
      case CpuTextureHydro.LOGIC, CpuTextureHydro.DISTANT, CpuTextureHydro.ATLAS, CpuTextureHydro.SETTINGS,
          CpuTextureHydro.CORVUS -> {
        System.out.println("[Probe] CpuTextureHydro installed " + name);
        if (!name.equals(CpuTextureHydro.LOGIC) && !name.equals(CpuTextureHydro.DISTANT)) return;
      }
    }
    System.out.println("[Probe] BootGraphics " + name);
  }

  static void boxInstalled() {
    System.out.println("[Probe] BoxUtil 1.6.3 skip BoxConfigGUI.globalInitLater on no-GL backend");
  }

  static byte[] apply(String name, byte[] input) {
    if (RESOURCES.equals(name) || BATCH.equals(name)) return StartupDevice.apply(name, input);
    return ModDevices.apply(name, input, ORIGINAL);
  }
}
