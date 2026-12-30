import com.starsector.prepatcher.headless.compat.CampaignModDevices;
import com.starsector.prepatcher.headless.core.CampaignDevice;
import com.starsector.prepatcher.headless.core.StartupDevice;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/** CLI device selection and diagnostics. BootGraphics also edits the QoL clock constructor. */
final class CampaignGuards implements ClassFileTransformer {
  private static final boolean NO_STUBS = Boolean.getBoolean("noStubs");
  private static final boolean ENCOUNTER = Boolean.getBoolean("encounter");
  private static volatile Throwable failure;

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    try {
      // CoreTimer owns this edit with original LWJGL. Only an encounter needs it on the diagnostic device.
      if (ENCOUNTER && !NO_STUBS && StartupDevice.GRID.equals(name)) return StartupDevice.apply(name, input);
      byte[] result = CampaignDevice.apply(loader, name, input, NO_STUBS, ENCOUNTER || NO_STUBS);
      if (result != null) return result;
      result = CampaignModDevices.apply(loader, name, input);
      if (result != null) {
        switch (name) {
          case CampaignModDevices.SHADER -> System.out.println("[Campaign] CPG shader source only");
          case CampaignModDevices.SENSORS ->
            System.out.println("[Campaign] Mnemonic Sensors contact tracking without compass drawing");
          case CampaignModDevices.CLOCK -> System.out.println("[Campaign] QoL wall clock display detached");
          default -> {
            if (CampaignModDevices.BUFFERS.containsKey(name))
              System.out.println("[Campaign] optional render buffers in " + name);
          }
        }
      }
      return result;
    } catch (RuntimeException | LinkageError e) {
      failure = e;
      e.printStackTrace();
      return null;
    }
  }

  static void require(Class<?> type) {
    if (failure != null) throw new IllegalStateException("Missing campaign guard", failure);
    CampaignDevice.require(type);
  }
}
