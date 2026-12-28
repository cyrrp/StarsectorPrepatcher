package com.starsector.prepatcher.runtime;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;

/** Record the real post-remap inputs between FR and the packaged agent for structural mutation tests. */
public final class FasterRenderingStartupTest implements ClassFileTransformer {
  private static final String FR = "com/genir/renderer/overrides/loading/";
  private static final String NORMALS = "graphicsLibPerSpriteNormalCache";
  private static final String TEXTURES = "com/fs/graphics/TextureLoader";
  private final Path output;

  private FasterRenderingStartupTest(Path output) {
    this.output = output;
  }

  public static void premain(String directory, Instrumentation instrumentation) {
    instrumentation.addTransformer(new FasterRenderingStartupTest(Path.of(directory)));
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (name == null || loader != getClass().getClassLoader()) return null;
    String file = switch (name) {
      case TEXTURES -> "texture.class";
      case "com/fs/starfarer/loading/G", "com/fs/starfarer/loading/void" -> "csv.class";
      case FR + "FileLoaderFast" -> "catalog.class";
      case FR + "ResourceHandle", FR + "ResourceHandleAdapter" -> name + ".class";
      default -> null;
    };
    if (file != null) {
      Path path = output.resolve(file);
      try {
        Files.createDirectories(path.getParent());
        Files.write(path, input);
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
    }
    return null;
  }

  public static void main(String[] args) throws Exception {
    applied("com/fs/starfarer/loading/ResourceLoaderState", "startupScope");
    applied("com/fs/starfarer/loading/LoadingUtils", "startupJsonDocuments");
    applied(TEXTURES, NORMALS);
    applied(FR + "FileLoaderFast", NORMALS);
    String csv = FasterRenderingStartupTest.class.getResource("/com/fs/starfarer/loading/G.class") == null
        ? "com.fs.starfarer.loading.void" : "com.fs.starfarer.loading.G";
    var loader = Class.forName(csv, false, FasterRenderingStartupTest.class.getClassLoader());
    boolean frParser = java.util.Arrays.stream(loader.getDeclaredMethods()).anyMatch(m -> m.getName().equals("parseCSV"));
    String status = System.getProperty("starsector.prepatcher.patchStatus." + csv + ".csvRowDiagnostic");
    if (!(frParser ? "NOT_NEEDED" : "APPLIED").equals(status)) throw new AssertionError(csv + " " + status);
    System.out.println("OK Faster Rendering startup composition");
  }

  private static void applied(String type, String patch) throws Exception {
    String name = type.replace('/', '.');
    Class.forName(name, false, FasterRenderingStartupTest.class.getClassLoader());
    String status = System.getProperty("starsector.prepatcher.patchStatus." + name + "." + patch);
    if (!"APPLIED".equals(status)) throw new AssertionError(name + " " + patch + " " + status);
  }
}
