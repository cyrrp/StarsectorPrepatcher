import com.starsector.prepatcher.headless.core.InputQueries;
import java.lang.constant.ClassDesc;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;

/** Bind the optional CLI input script and record transformer failures. */
final class InputPolling implements ClassFileTransformer {
  private final ClassDesc provider;
  private static volatile Throwable failure;

  InputPolling(boolean scripted) {
    provider = scripted ? ClassDesc.of("probe.HeldInput") : null;
  }

  static void check() {
    if (failure != null) throw new IllegalStateException("Logical input unavailable", failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    try {
      return InputQueries.apply(loader, name, input, provider);
    } catch (RuntimeException | LinkageError error) {
      failure = new IllegalStateException("Input in " + name, error);
      failure.printStackTrace();
      return null;
    }
  }
}
