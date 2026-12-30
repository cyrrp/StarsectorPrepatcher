package com.starsector.prepatcher.headless.compat;

import java.lang.instrument.Instrumentation;

public final class AutofitAgent {
  public static void premain(String args, Instrumentation inst) {
    if (Boolean.getBoolean("indexed")) inst.addTransformer(new AutofitIndex());
    inst.addTransformer(new java.lang.instrument.ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> type, java.security.ProtectionDomain domain,
          byte[] input) {
        if (name == null || !name.startsWith("com/fs/")) return null;
        return com.starsector.prepatcher.agent.RepairFixture.apply(name, input);
      }
    });
  }
}
