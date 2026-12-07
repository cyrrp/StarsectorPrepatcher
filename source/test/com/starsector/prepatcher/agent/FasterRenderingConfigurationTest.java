package com.starsector.prepatcher.agent;

import java.io.File;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/** Effective-argument classification for Java 27 with merged FR or vanilla. */
public final class FasterRenderingConfigurationTest {
  private FasterRenderingConfigurationTest() {}

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("spp-fr-configuration-");
    Path self = createAgent(directory.resolve("prepatcher.jar"), "com.starsector.prepatcher.agent.PrepatcherAgent");
    Path renamedFr =
        createAgent(directory.resolve("renamed-renderer-agent.jar"), FasterRenderingConfiguration.AGENT_PREMAIN);
    Path mergedFr = args.length == 1 ? Path.of(args[0]) : createAgent(directory.resolve("fr.jar"), FasterRenderingConfiguration.AGENT_PREMAIN);
    String frClasspath = directory.resolve("fr.jar") + File.pathSeparator + directory.resolve("game.jar");

    FasterRenderingConfiguration.Result none =
        inspect(self, List.of(agent(self)), directory.resolve("game.jar").toString());
    require(
        none.reliable() && !none.frAgentConfigured() && !none.frRuntimeOnClasspath() && !none.agentAfterPrepatcher(),
        "no-FR configuration was not recognized: " + none.detail());

    FasterRenderingConfiguration.Result manifestAgent =
        inspect(self, List.of(agent(renamedFr), agent(self)), frClasspath);
    require(
        manifestAgent.reliable() && manifestAgent.frAgentConfigured()
            && !manifestAgent.agentAfterPrepatcher(),
        "renamed FR agent manifest was not recognized: " + manifestAgent.detail());

    FasterRenderingConfiguration.Result mergedAgent =
        inspect(self, List.of(agent(mergedFr), agent(self)), frClasspath);
    require(mergedAgent.reliable() && mergedAgent.frAgentConfigured(),
        "merged FR agent was not recognized: " + mergedAgent.detail());

    FasterRenderingConfiguration.Result laterAgent =
        inspect(self, List.of(agent(self), agent(mergedFr)), frClasspath);
    require(laterAgent.reliable() && laterAgent.agentAfterPrepatcher(),
        "agent after Prepatcher was not detected: " + laterAgent.detail());

    FasterRenderingConfiguration.Result orphanedRuntime = inspect(self, List.of(agent(self)), frClasspath);
    require(orphanedRuntime.hasOrphanedFrRuntime(),
        "orphaned fr.jar classpath was not detected: " + orphanedRuntime.detail());

    FasterRenderingConfiguration.Result duplicate = inspect(self, List.of(agent(self), agent(self)), "");
    require(!duplicate.reliable(), "duplicate Prepatcher agent was accepted: " + duplicate.detail());

    System.out.println("OK faster-rendering-configuration"
        + " none agent-manifest merged-fr order orphan duplicate");
  }

  private static FasterRenderingConfiguration.Result inspect(Path self, List<String> arguments, String classPath) {
    return FasterRenderingConfiguration.inspect(arguments, self, classPath);
  }

  private static String agent(Path path) {
    return "-javaagent:" + path;
  }

  private static Path createAgent(Path path, String premainClass) throws Exception {
    Manifest manifest = new Manifest();
    Attributes attributes = manifest.getMainAttributes();
    attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
    attributes.putValue("Premain-Class", premainClass);
    try (OutputStream output = Files.newOutputStream(path);
        JarOutputStream ignored = new JarOutputStream(output, manifest)) {
      // Only the manifest is needed for configuration inspection.
    }
    return path;
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }
}
