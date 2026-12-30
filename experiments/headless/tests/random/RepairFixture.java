package com.starsector.prepatcher.agent;

/** Match the worker's transform order when checking raw obfuscated engine resources. */
public final class RepairFixture {
  public static byte[] apply(String name, byte[] input) {
    return IllegalObfuscatedMemberNameRepair.repair(name, input);
  }
}
