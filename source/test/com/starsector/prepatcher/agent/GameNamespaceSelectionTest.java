package com.starsector.prepatcher.agent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarFile;

/** The build view and premain must independently agree about the installed game. */
public final class GameNamespaceSelectionTest {
  public static void main(String[] args) throws Exception {
    GameNamespace namespace = GameNamespace.forRuntimeInstallation();
    if (!"structural".equals(System.getProperty("starsector.prepatcher.gameNamespace"))) {
      throw new AssertionError("game bindings were not selected");
    }
    try (JarFile agent = new JarFile(args[0])) {
      if (agent.stream().anyMatch(entry -> entry.getName().endsWith(".tsv"))) {
        throw new AssertionError("player agent contains a precomputed game mapping");
      }
    }
    int classBindings = 0;
    for (String line : Files.readAllLines(Path.of(args[1]))) {
      if (!line.startsWith("C\t")) continue;
      String[] parts = line.split("\t");
      if (!parts[1].equals(namespace.canonicalName(parts[2])) || !parts[2].equals(namespace.nativeName(parts[1]))) {
        throw new AssertionError("build/runtime mismatch: " + line);
      }
      classBindings++;
    }
    System.out.println("OK structural build/runtime class bindings=" + classBindings);
  }
}
