package bench;

import java.nio.file.Files;
import java.nio.file.Path;
import org.objectweb.asm.*;
import static org.objectweb.asm.Opcodes.*;

/** Optional high-frequency counters. Only the campaign thread writes measured rows. */
public final class Counts {
  private static final String CAM = "com/fs/starfarer/campaign/";
  private static final String BASE = CAM + "BaseCampaignEntity";
  private static final String MEMORY = CAM + "rules/Memory";
  private static final String CONTACT = CAM + "SensorContactIndicatorManager";
  private static final String[] NAMES = {"entity_has_tag", "entity_memory_access", "memory_get",
      "contact_advance", "reported_detection", "discovery_callback",
      "entity_market_advance", "jump_point_market_advance", "well_market_advance"};
  private static final int[] sites = new int[NAMES.length];
  private static int[][] totals;
  private static int frame;
  private static Thread main;

  static boolean target(String name) {
    return BASE.equals(name) || MEMORY.equals(name) || CONTACT.equals(name);
  }

  static void begin(int capacity) {
    for (int i = 0; i < sites.length; i++) {
      if (sites[i] < 1) throw new IllegalStateException("Missing call counter " + NAMES[i]);
    }
    totals = new int[sites.length][capacity];
    main = Thread.currentThread();
  }

  public static void hit(int id) {
    if (Thread.currentThread() == main) totals[id][frame]++;
  }

  // Sample the guarded invocation itself. JFR can attribute nearby inlined work to this call.
  public static void market(Object entity) {
    if (Thread.currentThread() != main) return;
    totals[6][frame]++;
    switch (entity.getClass().getName()) {
      case "com.fs.starfarer.campaign.JumpPoint" -> totals[7][frame]++;
      case "com.fs.starfarer.campaign.NascentGravityWell" -> totals[8][frame]++;
    }
  }

  static void next(int index) {
    frame = index + 1;
  }

  static void finish(Path dir, int frames) throws Exception {
    main = null;
    try (var w = Files.newBufferedWriter(dir.resolve("counts.csv"))) {
      w.write("frame," + String.join(",", NAMES) + "\n");
      for (int i = 0; i < frames; i++) {
        w.write(Integer.toString(i));
        for (int[] values : totals) w.write("," + values[i]);
        w.newLine();
      }
    }
  }

  static byte[] instrument(byte[] bytes) {
    var reader = new ClassReader(bytes);
    var writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
    String type = reader.getClassName();
    reader.accept(new ClassVisitor(ASM9, writer) {
      public MethodVisitor visitMethod(int access, String method, String desc, String sig, String[] errors) {
        var mv = super.visitMethod(access, method, desc, sig, errors);
        int id;
        if (type.equals(BASE) && method.equals("hasTag") && desc.equals("(Ljava/lang/String;)Z")) id = 0;
        else if (type.equals(BASE) && method.equals("getMemoryWithoutUpdate")
            && desc.equals("()Lcom/fs/starfarer/api/campaign/rules/MemoryAPI;")) id = 1;
        else if (type.equals(MEMORY) && method.equals("get") && desc.equals("(Ljava/lang/String;)Ljava/lang/Object;")) id = 2;
        else if (type.equals(CONTACT) && method.equals("advance") && desc.equals("(F)V")) id = 3;
        else if (type.equals(BASE) && method.equals("advance") && desc.equals("(F)V")) id = -1;
        else return mv;
        return new MethodVisitor(ASM9, mv) {
          private void count(int index) {
            sites[index]++;
            mv.visitInsn(ICONST_0 + index);
            mv.visitMethodInsn(INVOKESTATIC, "bench/Counts", "hit", "(I)V", false);
          }
          public void visitCode() {
            super.visitCode();
            if (id >= 0) count(id);
          }
          public void visitMethodInsn(int op, String owner, String name, String descriptor, boolean iface) {
            if (id == -1 && (op == INVOKEINTERFACE && owner.equals("com/fs/starfarer/api/campaign/econ/MarketAPI")
                && name.equals("advance") && descriptor.equals("(F)V")
                || op == INVOKESTATIC && owner.equals("com/fs/starfarer/api/StarsectorPrepatcherHooks")
                && name.equals("advanceMarketScheduled")
                && descriptor.equals("(Lcom/fs/starfarer/api/campaign/econ/MarketAPI;FI)V"))) {
              sites[6]++;
              sites[7]++;
              sites[8]++;
              mv.visitVarInsn(ALOAD, 0);
              mv.visitMethodInsn(INVOKESTATIC, "bench/Counts", "market", "(Ljava/lang/Object;)V", false);
            }
            if (id == 3 && owner.endsWith("/listeners/ListenerUtil") && name.equals("reportDetectedEntity")) count(4);
            if (id == 3 && owner.endsWith("/listeners/DiscoverEntityPlugin") && name.equals("discoverEntity")) count(5);
            super.visitMethodInsn(op, owner, name, descriptor, iface);
          }
        };
      }
    }, 0);
    return writer.toByteArray();
  }
}
