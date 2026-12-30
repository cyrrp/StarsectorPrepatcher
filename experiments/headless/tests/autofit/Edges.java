package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.coreui.refit.auto.SavedVariantData;
import com.fs.starfarer.loading.B;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.voidsuper;
import java.lang.reflect.Proxy;
import java.util.List;

public class Edges extends Check {
  static void load() {
    try {
      new starship_legends.ModPlugin().onGameLoad(false);
      throw new AssertionError("no stop");
    } catch (Stop ok) {}
    if (AutofitIndex.Scope.current.get() != null) throw new AssertionError("scope leaked");
  }

  public static void main(String[] args) throws Exception {
    Check.main(new String[]{"100"});
    var base = hull("extra");
    var damaged = hull("extra_default_D");
    damaged.setDParentHullId(base.getHullId());
    var parent = put("parent", base, true, true);
    var child = put("damaged", damaged, true, true);
    var module = put("module", hull("test.module"), false, true);
    var slot = new voidsuper("M", WeaponAPI.WeaponType.STATION_MODULE, WeaponAPI.WeaponSize.SMALL, null,
        new org.lwjgl.util.vector.Vector2f(), null, 0, 0);
    base.addWeaponSlot(slot);
    parent.getStationModules().put("M", module.getHullVariantId());
    if (!parent.getModuleSlots().equals(List.of("M"))) throw new AssertionError("missing slot");
    var custom = put("user", hull("test.custom"), false, false);
    saved.addToVisible(0, custom.getHullVariantId());
    load();
    var targets = saved.getTargetVariants("extra");
    if (!targets.equals(saved.getTargetVariants("extra_default_D")) || targets.size() != 2 || !targets.contains(parent)
        || !targets.contains(child) || module.getPermaMods().contains(REP) || custom.getPermaMods().contains(REP)
        || !saved.getTargetVariants("test.custom").equals(List.of(custom)))
      throw new AssertionError("D-hull, module or preselected custom variant");

    // A second load should respect the existing visible slots, even if goal changed.
    parent.setGoalVariant(false);
    parent.addPermaMod(REP);
    load();
    if (parent.getPermaMods().contains(REP) || SavedVariantData.getStockGoalVariants("extra").contains(parent))
      throw new AssertionError("warm cache or scope recovery");

    // Unknown subclasses must cause a vanilla scan.
    var unknown = new HullVariantSpec("subclass", hull("test.subclass")) {};
    B.o00000(unknown);
    load();
    if (Boolean.getBoolean("indexed") && AutofitIndex.Scope.declined != 1)
      throw new AssertionError("custom subclass accepted");
    var sentinel = new Stop();
    Global.setSector(
        (SectorAPI) Proxy.newProxyInstance(Edges.class.getClassLoader(), new Class[]{SectorAPI.class}, (p, m, x) -> {
          throw sentinel;
        }));
    try {
      new starship_legends.ModPlugin().onGameLoad(true);
      throw new AssertionError("missing error");
    } catch (Stop e) {
      if (e != sentinel || AutofitIndex.Scope.current.get() != null) throw new AssertionError("exception cleanup");
    }
    AutofitIndex.report();
    if (Boolean.getBoolean("indexed") && AutofitIndex.Scope.indexed != 2)
      throw new AssertionError("Expected an index for each cold cleanup");
    System.out
        .println("OK D-hull, module, preselected custom variant, warm cache, subclass fallback, exceptional exit");
  }
}
