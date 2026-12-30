import com.starsector.prepatcher.headless.compat.CampaignModDevices;
import com.starsector.prepatcher.headless.core.CampaignDevice;
import com.starsector.prepatcher.headless.core.StartupDevice;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/** Exercise the two library adapters without starting a game process. */
final class CampaignGuards implements ClassFileTransformer {
  private static final boolean NO_STUBS = Boolean.getBoolean("noStubs");
  private static final boolean ENCOUNTER = Boolean.getBoolean("encounter");
  private static volatile Throwable failure;

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    try {
      // StartupDevice owns this edit with original LWJGL. Only an encounter needs it on the diagnostic device.
      if (ENCOUNTER && !NO_STUBS && StartupDevice.GRID.equals(name)) return StartupDevice.apply(name, input);
      byte[] result = CampaignDevice.apply(loader, name, input, NO_STUBS, ENCOUNTER || NO_STUBS);
      if (result != null) return result;
      return CampaignModDevices.apply(loader, name, input);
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
