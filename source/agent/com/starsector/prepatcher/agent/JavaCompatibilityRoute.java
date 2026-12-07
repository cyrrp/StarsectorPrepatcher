package com.starsector.prepatcher.agent;

import java.lang.instrument.Instrumentation;
import java.nio.file.Path;

/** Selects a Java route by executing behavior probes, never by FR version or checksum. */
final class JavaCompatibilityRoute {
  enum Profile {
    JAVA17_STANDARD, JAVA27_STANDARD, FR_AGENT_CHAIN
  }

  private final Profile profile;

  private JavaCompatibilityRoute(Profile profile) {
    this.profile = profile;
  }

  static JavaCompatibilityRoute select(Instrumentation instrumentation, Path prepatcherAgentJar) {
    int feature = Runtime.version().feature();
    if (feature < 27) {
      publish(Profile.JAVA17_STANDARD, "PASSED");
      PrepatcherLog.info("Java compatibility route: JAVA17_STANDARD (runtime feature " + feature + ").");
      return new JavaCompatibilityRoute(Profile.JAVA17_STANDARD);
    }

    FasterRenderingConfiguration.Result configuration = FasterRenderingConfiguration.inspect(prepatcherAgentJar);
    System.setProperty("starsector.prepatcher.fasterRenderingConfiguration", configuration.detail());
    FasterRenderingAgentProbe.Result agentProbe = FasterRenderingAgentProbe.run(instrumentation);
    System.setProperty("starsector.prepatcher.javaCompatibilityAgentProbe",
        format(agentProbe.passed(), agentProbe.detail()));

    if (!configuration.reliable()) {
      return fatal(feature, "effective JVM configuration could not be proven: " + configuration.detail()
          + "; agent probe: " + agentProbe.detail());
    }
    if (configuration.agentAfterPrepatcher()) {
      return fatal(feature,
          "Prepatcher is not the last javaagent; " + configuration.detail() + "; agent probe: " + agentProbe.detail());
    }
    if (configuration.hasOrphanedFrRuntime()) {
      return fatal(feature, "fr.jar is active on the classpath without the Faster "
          + "Rendering javaagent; " + configuration.detail());
    }
    if (agentProbe.passed()) {
      publish(Profile.FR_AGENT_CHAIN, "PASSED");
      PrepatcherLog.info("Java compatibility route: FR_AGENT_CHAIN; " + agentProbe.detail());
      return new JavaCompatibilityRoute(Profile.FR_AGENT_CHAIN);
    }

    if (agentProbe.changedProbeBytes()) {
      return fatal(feature, "an earlier agent changed the Faster Rendering probe but did "
          + "not produce a safe class: " + agentProbe.detail() + "; " + configuration.detail());
    }
    if (configuration.frAgentConfigured()) {
      return fatal(feature, "a Faster Rendering javaagent is configured but its live " + "probe failed: "
          + agentProbe.detail() + "; " + configuration.detail());
    }

    publish(Profile.JAVA27_STANDARD, "PASSED");
    PrepatcherLog.info("Java compatibility route: JAVA27_STANDARD; no active Faster "
        + "Rendering route is present in the effective JVM configuration. Agent probe "
        + "failed unchanged as expected: " + agentProbe.detail());
    return new JavaCompatibilityRoute(Profile.JAVA27_STANDARD);
  }

  private static JavaCompatibilityRoute fatal(int feature, String reason) {
    System.setProperty("starsector.prepatcher.javaCompatibilityProfile", "UNAVAILABLE");
    System.setProperty("starsector.prepatcher.javaCompatibilityProbe", "FAILED:" + sanitize(reason));
    System.setProperty("starsector.prepatcher.status", "fatal-incompatible-java-route");
    String message =
        "StarsectorPrepatcher cannot prove a safe configured bytecode route " + "on Java " + feature + ". " + reason;
    PrepatcherLog.error(message, null);
    System.err.println("[StarsectorPrepatcher] " + message);
    throw new FatalCompatibilityException(message);
  }

  boolean repairsIllegalNamesInAgentPipeline() {
    return profile == Profile.JAVA27_STANDARD;
  }

  private static void publish(Profile profile, String probe) {
    System.setProperty("starsector.prepatcher.javaCompatibilityProfile", profile.name());
    System.setProperty("starsector.prepatcher.javaCompatibilityProbe", probe);
  }

  private static String format(boolean passed, String detail) {
    return passed ? "PASSED" : "FAILED:" + sanitize(detail);
  }

  private static String sanitize(String text) {
    if (text == null) return "unknown failure";
    return text.replace('\r', ' ').replace('\n', ' ');
  }

  static final class FatalCompatibilityException extends RuntimeException {
    FatalCompatibilityException(String message) {
      super(message);
    }
  }
}
