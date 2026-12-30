package com.starsector.prepatcher.headless.compat;

import java.util.function.BiConsumer;

/** Report completed edits before Prepatcher, including both stages on shared device classes. */
public enum ModCallbacks {
  MIXED, SOLACE, HIGGS, PACK, DRAWING, CAMPAIGN, DEVICE, BOX, MAGIC, HUD;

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
