package com.fs.starfarer.api;

import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.campaign.econ.Market;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Set;

/** The public map getter exposes a mutable view to mods. A read here must never expose or create one. */
public final class StarsectorPrepatcherTradeDemand {
  private StarsectorPrepatcherTradeDemand() {}

  // Mobile bases may customize travel. Demand only depends on the RC10
  // commodity enumeration, identity and targeting rules.
  public static boolean stockMarket(Class<?> type) {
    if (type == Market.class) return true;
    return MARKETS.get(type);
  }

  private static final ClassValue<Boolean> MARKETS = new ClassValue<>() {
    @Override protected Boolean computeValue(Class<?> type) {
      if (!Market.class.isAssignableFrom(type)) return false;
      try {
        return type.getMethod("getAllCommodities").getDeclaringClass() == Market.class
            && type.getMethod("getCommodityData", String.class).getDeclaringClass() == Market.class
            && type.getMethod("getId").getDeclaringClass() == Market.class
            && type.getMethod("getFactionId").getDeclaringClass() == Market.class
            && type.getMethod("isHidden").getDeclaringClass() == Market.class
            && type.getMethod("isPlayerOwned").getDeclaringClass() == Market.class;
      } catch (ReflectiveOperationException | SecurityException | LinkageError unknown) {
        return false;
      }
    }
  };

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

  // Private to the existing iterator of one collectValidEvents. Skips and foreign
  // callbacks break the chain even if canEvenFireEvent was never entered.
  public static final class Pass implements Iterator<Object> {
    private final Iterator<?> entries;
    private static final ThreadLocal<Pass> OFFER = new ThreadLocal<>();
    private Object owner, manager;
    private Set<String> previous, completed;

    private Pass(Iterator<?> entries) { this.entries = entries; }
    public static Iterator<?> wrap(Iterator<?> entries) { return new Pass(entries); }
    @Override public boolean hasNext() { return entries.hasNext(); }
    @Override public Object next() {
      previous = completed;
      completed = null;
      owner = entries.next();
      return owner;
    }

    public void open(Object manager) { this.manager = manager; OFFER.set(this); }
    public void close() { OFFER.remove(); manager = null; }
    public boolean owns(Object manager) { return this.manager == manager; }

    public static Pass take(Object event) {
      // Keep null outside the cast. Unpaired queries otherwise deoptimize this hot call during warm-up.
      Object offered = OFFER.get();
      if (offered == null) return null;
      Pass pass = (Pass) offered;
      if (pass.owner != event) return null;
      OFFER.remove();
      return pass;
    }

    // The full set can include a different event's orders. A hit never rules out
    // a candidate. Only absence proves that no later market can veto this source.
    public boolean clear(String source) {
      if (previous == null || previous.contains(source)) return false;
      completed = previous;
      return true;
    }

    public void complete(Set<String> blocked) { completed = blocked; }
  }
}
