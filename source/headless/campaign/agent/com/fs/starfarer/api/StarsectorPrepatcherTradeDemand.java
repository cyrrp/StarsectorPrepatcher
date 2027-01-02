package com.fs.starfarer.api;

import com.fs.starfarer.api.combat.MutableStat;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;

/** The public map getter exposes a mutable view to mods. A read here must never expose or create one. */
public final class StarsectorPrepatcherTradeDemand {
  private StarsectorPrepatcherTradeDemand() {}

  private static final VarHandle FLAT = modifiers();

  private static VarHandle modifiers() {
    try {
      return MethodHandles.privateLookupIn(MutableStat.class, MethodHandles.lookup())
          .findVarHandle(MutableStat.class, "flatMods", LinkedHashMap.class);
    } catch (ReflectiveOperationException | SecurityException | LinkageError unavailable) {
      return null;
    }
  }

  public static int sources(MutableStat demand, MutableStat supply) {
    if (FLAT == null) return -1;
    var requested = (LinkedHashMap<?, ?>) FLAT.get(demand);
    var produced = (LinkedHashMap<?, ?>) FLAT.get(supply);
    return standard(requested) && standard(produced) ? requested.size() : -1;
  }

  private static boolean standard(LinkedHashMap<?, ?> mods) {
    if (mods == null || mods.getClass() != LinkedHashMap.class) return false;
    // The public flat map accepts StatMod subclasses with observable getters.
    if (!mods.isEmpty()) for (Object value : mods.values()) {
      if (value == null || value.getClass() != MutableStat.StatMod.class) return false;
    }
    return true;
  }
}
