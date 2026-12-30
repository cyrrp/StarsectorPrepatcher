package com.starsector.prepatcher.headless.core;

import java.lang.instrument.*;
import java.lang.classfile.*;
public final class RayAgent {
  static boolean confirmed;
  static int checked;
  public static void premain(String s, Instrumentation inst) {
    CollisionQueries.install(inst, false, false, false);
    CollisionQueries.check();
    if (Boolean.getBoolean("standalone")) CollisionQueries.install(inst, true, true, Boolean.getBoolean("aiCells"));
    else CollisionProbe.install(inst, true, true);
    var rays = RayCells.class.describeConstable().orElseThrow();
    var contours = ContourFilter.class.describeConstable().orElseThrow();
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> previous, java.security.ProtectionDomain domain,
          byte[] input) {
        if (name == null || !name.startsWith("com/fs/")) return null;
        if (name.equals(RayCells.DEFENSE) || name.equals(RayCells.FIRE) || name.equals(RayCells.PILOT)
            || name.equals(RayCells.FIGHTER)) {
          String call = name.equals(RayCells.FIRE) ? "target" : name.equals(RayCells.DEFENSE) ? "assess" : "avoid";
          int expected = name.equals(RayCells.PILOT) ? 5 : 1;
          int direct = 0, cached = 0;
          for (var m : ClassFile.of().parse(input).methods()) if (m.code().isPresent()) {
            for (var e : m.code().get()) if (e instanceof java.lang.classfile.instruction.InvokeInstruction i) {
              if (i.owner().asSymbol().equals(rays) && i.name().equalsString(call)) cached++;
              if (i.owner().asInternalName().equals(RayCells.GRID) && i.name().equalsString("getCheckIterator"))
                direct++;
            }
          }
          if (cached == (Boolean.getBoolean("aiCells") ? expected : 0)
              && direct + cached == expected + (name.equals(RayCells.FIRE) ? 1 : 0))
            checked++;
        }
        if (name.equals(RayCells.RAYS)) {
          int ours = 0, pairs = 0, theirs = 0, grid = 0;
          for (var m : ClassFile.of().parse(input).methods()) if (m.code().isPresent()) {
            for (var e : m.code().get()) if (e instanceof java.lang.classfile.instruction.InvokeInstruction i) {
              if (i.owner().asSymbol().equals(rays) && i.name().equalsString("query")) ours++;
              if (i.owner().asSymbol().equals(rays) && i.name().equalsString("pairs")
                  && m.methodType().equalsString("(Ljava/util/List;F)V"))
                pairs++;
              if (i.owner().asSymbol().equals(contours) && i.name().equalsString("query")) theirs++;
              if (i.owner().asInternalName().equals(RayCells.GRID) && i.name().equalsString("getCheckIterator")) grid++;
            }
          }
          confirmed = ours == 1 && pairs == 1 && theirs == 1 && grid == 0;
        }
        return com.starsector.prepatcher.agent.RepairFixture.apply(name, input);
      }
    });
  }
}
