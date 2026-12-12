package com.starsector.prepatcher.agent;

import java.io.IOException;
import java.net.URL;

/** Keep original resources for ASM, but resolve the game hierarchy with legal member names under -Xverify:all. */
public final class VerifiedGameLoader extends ClassLoader {
  private VerifiedGameLoader() {
    super(getPlatformClassLoader());
  }

  @Override
  protected URL findResource(String name) {
    return getSystemResource(name);
  }

  @Override
  protected Class<?> findClass(String name) throws ClassNotFoundException {
    String owner = name.replace('.', '/');
    try (var in = getSystemResourceAsStream(owner + ".class")) {
      if (in == null) throw new ClassNotFoundException(name);
      return define(owner, in.readAllBytes());
    } catch (IOException e) {
      throw new ClassNotFoundException(name, e);
    }
  }

  private Class<?> define(String owner, byte[] bytes) {
    byte[] repaired = IllegalObfuscatedMemberNameRepair.repair(owner, bytes);
    return defineClass(null, repaired, 0, repaired.length);
  }

  static void verify(String owner, byte[] bytes) {
    new VerifiedGameLoader().define(owner, bytes).getDeclaredMethods();
  }

  public static void main(String[] args) throws Exception {
    var loader = new VerifiedGameLoader();
    Thread.currentThread().setContextClassLoader(loader);
    var test = loader.loadClass(args[0]);
    test.getMethod("main", String[].class).invoke(null, (Object) new String[0]);
  }
}
