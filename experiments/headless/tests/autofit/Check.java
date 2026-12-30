package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.coreui.refit.auto.SavedVariantData;
import com.fs.starfarer.loading.B;
import com.fs.starfarer.loading.oO0O;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.O00o;
import java.lang.reflect.Proxy;
import java.util.*;

public class Check {
  static final class Stop extends Error {}
  static final Map<String, O00o> hulls = new LinkedHashMap<>();
  static final String REP = "sun_sl_famous";
  static SavedVariantData saved = new SavedVariantData();
  static O00o hull(String id) {
    return hulls.computeIfAbsent(id, k -> {
      var h = new O00o(k);
      oO0O.o00000(k, h);
      return h;
    });
  }
  static HullVariantSpec put(String id, O00o h, boolean goal, boolean stock) {
    var v = new HullVariantSpec(id, h);
    v.setSource(stock ? VariantSource.STOCK : VariantSource.REFIT);
    v.setGoalVariant(goal);
    v.setVariantDisplayName("ABC" + (id.hashCode() & 1));
    v.addPermaMod(REP);
    B.o00000(v);
    return v;
  }

  public static void main(String[] args) throws Exception {
    int n = Integer.parseInt(args[0]);
    for (int i = 0; i < n * 12; i++) put("stock." + i, hull("base." + (i % n)), i % 7 != 0, i % 11 != 0);
    var a = hull("test.base");
    var b = hull("test.skin");
    b.setBaseHullId(a.getHullId());
    b.setCompatibleWithBase(true);
    var c = hull("test.empty");
    var d = hull("test.preexisting");
    for (int i = 0; i < 10; i++) put("test." + i, i % 3 == 0 ? b : a, true, true);
    put("test.notgoal", a, false, true);
    put("test.notstock", a, true, false);
    put("test.visible", d, true, true);

    var cl = Check.class.getClassLoader();
    Global.setSettings((SettingsAPI) Proxy.newProxyInstance(cl, new Class[]{SettingsAPI.class}, (p, m, x) -> {
      if (m.getName().equals("getAllShipHullSpecs")) return new ArrayList<>(hulls.values());
      if (m.getName().equals("getBoolean")) return false;
      if (m.getName().equals("getFloat")) return 1f;
      if (m.getName().equals("getInt")) return 1;
      if (m.getName().equals("getColor")) return java.awt.Color.WHITE;
      throw new AssertionError(m.getName());
    }));
    Global.setSector((SectorAPI) Proxy.newProxyInstance(cl, new Class[]{SectorAPI.class}, (p, m, x) -> {
      return switch (m.getName()) {
        case "getAutofitVariants" -> saved;
        case "removeTransientScript", "removeListener" -> null;
        case "addListener", "addTransientScript" -> throw new Stop();
        default -> throw new AssertionError(m.getName());
      };
    }));
    saved.getTargetVariants(d.getHullId());
    put("test.new", d, true, true);
    var plugin = new starship_legends.ModPlugin();
    try {
      plugin.onGameLoad(true);
      throw new AssertionError("no stop");
    } catch (Stop ok) {}
    if (AutofitIndex.Scope.current.get() != null) throw new AssertionError("scope leaked");
    var digest = java.security.MessageDigest.getInstance("SHA-256");
    int removed = 0;
    for (String h : hulls.keySet()) {
      var list = saved.getTargetVariants(h);
      for (var v : list) {
        if (v.getPermaMods().contains(REP)) throw new AssertionError("not removed " + v.getHullVariantId());
        digest.update((h + "=" + v.getHullVariantId() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
      }
    }
    for (String id : B.o00000()) if (!B.o00000(id).getPermaMods().contains(REP)) removed++;
    if (saved.getTargetVariants(d.getHullId()).size() != 1 || saved.getTargetVariants(a.getHullId()).size() != 4
        || !saved.getTargetVariants(a.getHullId()).equals(saved.getTargetVariants(b.getHullId()))
        || !saved.getTargetVariants(c.getHullId()).isEmpty())
      throw new AssertionError("visible");
    put("test.after", c, true, true);
    if (SavedVariantData.getStockGoalVariants(c.getHullId()).size() != 1) throw new AssertionError("stale");
    System.out.println("hulls=" + hulls.size() + " removed=" + removed + " ordered_sha256="
        + HexFormat.of().formatHex(digest.digest()));
  }
}
