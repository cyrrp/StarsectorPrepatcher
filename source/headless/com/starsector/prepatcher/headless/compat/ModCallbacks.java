package com.starsector.prepatcher.headless.compat;

import java.util.function.BiConsumer;

/** Disjoint mod classes adapted before Prepatcher. Report only completed edits. */
public enum ModCallbacks {
  MIXED, SOLACE, HIGGS, PACK, DRAWING;

  public static byte[] apply(String name, byte[] input, boolean original, BiConsumer<ModCallbacks, String> audit) {
    byte[] out;
    ModCallbacks group;
    if ((out = MixedCallbacks.apply(name, input)) != null) group = MIXED;
    else if ((out = Solace.apply(name, input)) != null) group = SOLACE;
    else if ((out = Higgs.apply(name, input)) != null) group = HIGGS;
    else if ((out = PackCompat.apply(name, input, original)) != null) group = PACK;
    else if ((out = Presentation.apply(name, input)) != null) group = DRAWING;
    else return null;
    if (audit != null) audit.accept(group, name);
    return out;
  }
}
