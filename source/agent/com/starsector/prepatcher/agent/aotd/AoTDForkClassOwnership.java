package com.starsector.prepatcher.agent.aotd;

import static com.fs.starfarer.api.StarsectorPrepatcherRuntimeBridge.AOTD_CURRENT_DECLARED_CAPABILITIES;
import static com.fs.starfarer.api.StarsectorPrepatcherRuntimeBridge.AOTD_REQUIRED_CAPABILITIES;

import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;

/** Byte-resource proof; never loads or initializes an optional mod class. */
final class AoTDForkClassOwnership {
  private static final String CONTRACT = "data/kaysaar/aotd/tot/compat/PrepatcherContract";

  private AoTDForkClassOwnership() {}

  static boolean matches(ClassLoader loader, ProtectionDomain domain) throws Exception {
    if (loader == null || domain == null || domain.getCodeSource() == null
        || domain.getCodeSource().getLocation() == null)
      return false;
    URL origin = domain.getCodeSource().getLocation();
    // A same-named upstream class must not borrow a marker/bridge from another JAR,
    // including a disabled fork or a parent loader's resources.
    if (ownedResource(loader, origin, AoTDForkCompatibilityTransformer.TARGET) == null) return false;
    if (!matchesContract(loader, domain)) return false;
    URL bridgeResource = ownedResource(loader, origin, AoTDSchedulerBridge.TARGET);
    URL stateResource = ownedResource(loader, origin, AoTDSchedulerBridge.TARGET + "$State");
    if (bridgeResource == null || stateResource == null) return false;
    ClassNode bridge = read(bridgeResource);
    if (!matchesBridge(bridge)) return false;
    // Reuse the transformation's ABI matcher, including callbacks and the local
    // after-mutation handoff. Registration/activation still belongs to runtime.
    new AoTDSchedulerBridge().match(bridge);
    return true;
  }

  static boolean matchesContract(ClassLoader loader, ProtectionDomain domain) throws Exception {
    if (loader == null || domain == null || domain.getCodeSource() == null) return false;
    URL origin = domain.getCodeSource().getLocation();
    if (origin == null) return false;
    URL resource = ownedResource(loader, origin, CONTRACT);
    if (resource == null) return false;
    ClassNode contract = read(resource);
    return CONTRACT.equals(contract.name)
        && constant(contract, "MOD_ID", "Ljava/lang/String;", "aotd_theory_of_toolbox")
        // The injected GETSTATIC needs a linkable field. Its value is for diagnostics.
        && publicStaticFinalField(contract, "FORK_VERSION", "Ljava/lang/String;") != null
        && constant(contract, "PRODUCTION_CAPABILITIES", "J", AOTD_REQUIRED_CAPABILITIES)
        && constant(contract, "DECLARED_CAPABILITIES", "J", AOTD_CURRENT_DECLARED_CAPABILITIES);
  }

  private static URL ownedResource(ClassLoader loader, URL origin, String name) throws Exception {
    String entry = name + ".class";
    URL resource = loader.getResource(entry);
    if (resource == null) return null;
    URLConnection connection = resource.openConnection();
    connection.setUseCaches(false);
    if (connection instanceof JarURLConnection jar) {
      return entry.equals(jar.getEntryName()) && sameLocation(origin, jar.getJarFileURL()) ? resource : null;
    }
    if ("file".equals(origin.getProtocol()) && "file".equals(resource.getProtocol())) {
      Path expected = fileLocation(origin, false).resolve(entry).normalize();
      return expected.equals(fileLocation(resource, false)) ? resource : null;
    }
    return null;
  }

  private static boolean sameLocation(URL left, URL right) throws Exception {
    if ("file".equals(left.getProtocol()) && "file".equals(right.getProtocol())) {
      return fileLocation(left, true).equals(fileLocation(right, true));
    }
    return left.toURI().normalize().equals(right.toURI().normalize());
  }

  private static Path fileLocation(URL location, boolean archiveRoot) throws Exception {
    String external = location.toExternalForm();
    // Legacy FR removes the class entry from a jar URL but keeps its terminal !/.
    // Its URL may also contain literal spaces; encode those without decoding or
    // changing existing escapes, literal plus signs, or other path characters.
    if (archiveRoot && external.endsWith("!/")) external = external.substring(0, external.length() - 2);
    return Path.of(new URI(external.replace(" ", "%20"))).normalize();
  }

  private static ClassNode read(URL resource) throws Exception {
    URLConnection connection = resource.openConnection();
    connection.setUseCaches(false);
    try (InputStream input = connection.getInputStream()) {
      ClassNode node = new ClassNode();
      new ClassReader(input).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
      return node;
    }
  }

  static boolean matchesBridge(ClassNode bridge) {
    return AoTDSchedulerBridge.TARGET.equals(bridge.name)
        && constant(bridge, "BRIDGE_SCHEMA", "I", AoTDSchedulerBridgeTransformer.CURRENT_BRIDGE_SCHEMA)
        && constant(bridge, "BRIDGE_MARKER", "Ljava/lang/String;", AoTDSchedulerBridgeTransformer.CURRENT_BRIDGE_MARKER);
  }

  static boolean constant(ClassNode node, String name, String descriptor, Object value) {
    FieldNode field = publicStaticFinalField(node, name, descriptor);
    return field != null && value.equals(field.value);
  }

  private static FieldNode publicStaticFinalField(ClassNode node, String name, String descriptor) {
    FieldNode found = null;
    for (FieldNode field : node.fields) {
      if (!name.equals(field.name)) continue;
      if (found != null) return null;
      found = field;
    }
    int required = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL;
    return found != null && (found.access & required) == required && descriptor.equals(found.desc) ? found : null;
  }
}
