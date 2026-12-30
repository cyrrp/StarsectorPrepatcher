package com.starsector.prepatcher.headless.core;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;

/** Resolve stack map types by reading the same ordered JARs as ScriptStore, without defining any classes. */
public final class ScriptHierarchy {
  private ScriptHierarchy() {}

  private static volatile ClassHierarchyResolver scripts =
      ClassHierarchyResolver.ofResourceParsing(ClassLoader.getSystemClassLoader());

  public static void resources(List<String> jars) throws IOException {
    URL[] paths = new URL[jars.size()];
    for (int i = 0; i < paths.length; i++) paths[i] = Path.of(jars.get(i)).toUri().toURL();
    scripts = ClassHierarchyResolver.ofResourceParsing(new URLClassLoader(paths, ClassLoader.getSystemClassLoader()));
  }

  public static ClassFile reader(ClassLoader loader) {
    // ScriptClassLoader can define classes without exposing their .class resources.
    return ClassFile.of(
        ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(loader).orElse(scripts)));
  }
}
