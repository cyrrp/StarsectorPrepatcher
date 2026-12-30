import java.lang.instrument.Instrumentation;
import java.nio.file.*;
import java.util.*;
import probe.Counts;

/** Diagnostic entry point. Excluded entirely from the original LWJGL stage. */
public final class StubBackend implements Backend.Diagnostics {
  private final Map<String, byte[]> stubs;

  private StubBackend() throws java.io.IOException {
    stubs = new HashMap<>();
    for (String file : List.of("opengl/ContextCapabilities", "opengl/GLContext", "opengl/GL11", "opengl/GL13",
        "opengl/GL14", "opengl/GL15", "opengl/GL30", "opengl/GL20", "opengl/GL40", "opengl/Display",
        "opengl/SharedDrawable", "input/Keyboard", "input/Mouse", "input/Cursor", "Sys")) {
      String name = "org/lwjgl/" + file;
      stubs.put(name, Files.readAllBytes(Path.of("nullgl", name + ".class")));
    }
  }

  public static void premain(String variant, Instrumentation instrumentation) throws Exception {
    Backend.register(variant, instrumentation, new StubBackend());
  }

  public byte[] apply(String name, byte[] input) {
    byte[] stub = stubs.get(name);
    return stub == null ? null : StubSymbols.supplement(name, input, stub);
  }

  public void verify() {
    Counts.verify(Boolean.getBoolean("strictTick"), Boolean.getBoolean("cpuTextures"));
  }

  public void report() {
    Counts.report();
  }
}
