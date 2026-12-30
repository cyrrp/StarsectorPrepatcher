package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.starsector.prepatcher.headless.core.CampaignRandom;
import java.util.Random;

/** Mod library adapters share the lifetime and phases of the RC10 world streams. */
public class ModCampaignRandom extends CampaignRandom {
  protected ModCampaignRandom(long seed) {
    super(seed);
  }

  public static void start(long seed) {
    activate(new ModCampaignRandom(seed));
  }

  private static ModCampaignRandom local() {
    return (ModCampaignRandom) owner();
  }

  @Override
  protected boolean wrapper(String type) {
    return type.equals(ModCampaignRandom.class.getName()) || type.equals("org.lazywizard.lazylib.MathUtils")
        || super.wrapper(type);
  }

  public static Random lazy(Random source, String site) {
    if (source == null || !active()) return source;
    String key = consumer(site);
    var result = stream(key);
    local().observeLazy(key, result);
    return result;
  }

  protected void observeLazy(String key, SimulationRandomStream result) {}

  public static Random commodity(String id) {
    return active() ? stream("AoTD.trade/" + id) : null;
  }

  // Stock picker.pick() multiplies a double by the float total before casting. Calling
  // picker.pick(Random) instead would change that calculation to Random.nextFloat().
  public static Object trade(com.fs.starfarer.api.util.WeightedRandomPicker<?> picker, Random source) {
    if (source == null || !active() || picker.getClass() != com.fs.starfarer.api.util.WeightedRandomPicker.class
        || picker.getRandom() != null)
      return picker.pick();
    var scope = local();
    Random previous = scope.tradePicker;
    try {
      scope.tradePicker = source;
      return picker.pick();
    } finally {
      scope.tradePicker = previous;
    }
  }

  // Invoked only inside the active branch of the scoped Kotlin collection adapters.
  public static Random collectionSource(String site) {
    return stream(site);
  }

  // NAGen.random is public. Remember the mod's own constructor result, so replacing
  // the field with an explicit generator also replaces the source on the owner thread.
  private static volatile Random originalNebula;

  public static void nebulaDefault(Random source) {
    originalNebula = source;
  }

  public static Random nebula(Random source, String site) {
    return source == originalNebula ? direct(source, site) : source;
  }
}
