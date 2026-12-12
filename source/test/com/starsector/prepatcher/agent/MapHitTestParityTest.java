package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.readClass;
import static com.starsector.prepatcher.agent.bytecode.Contract.requireMethod;
import static com.starsector.prepatcher.agent.bytecode.Queries.calls;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.StarsectorPrepatcherHooks;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.TypeInsnNode;

/** Run the real hit-test control flow and scratch hooks with an in-memory local map. */
final class MapHitTestParityTest {
  interface Entity {
    Vector2f getLocation();
  }
  static final class Special {}

  final MapHitTestParityTest map = this;
  final Vector2f position = new Vector2f(.5f, .5f);
  final Entity first = () -> position;
  final Entity second = () -> new Vector2f(2.5f, .5f);
  final LinkedHashMap<Entity, MapHitTestParityTest> icons = new LinkedHashMap<>();
  int reads;
  RuntimeException failure;

  MapHitTestParityTest getLocation() { reads++; return this; }
  float getFactor() { return 1f; }
  MapHitTestParityTest getZoomTracker() { return this; }
  float zoom() { return 1f; }
  MapHitTestParityTest getObjects() { return this; }
  List<Entity> getList(Class<?> type) { return List.of(first); }
  List<Entity> getIntelData() {
    if (failure != null) throw failure;
    return List.of(second);
  }
  LinkedHashMap<Entity, MapHitTestParityTest> getIcons() { return icons; }
  boolean isHyperspace() { return false; }
  boolean enabled() { return true; }
  float size() { return .75f; }
  static float distance(Vector2f a, Vector2f b) { return (float) Math.hypot(a.x - b.x, a.y - b.y); }

  static void verify(byte[] original, byte[] patched, PrepatcherConfig config) throws Exception {
    var field = StarsectorPrepatcherHooks.class.getDeclaredField("config");
    field.setAccessible(true);
    Object previous = field.get(null);
    StarsectorPrepatcherHooks.beginScratchScope();
    try {
      field.set(null, config);
      var outerPoint = StarsectorPrepatcherHooks.borrowHitPoint(-1f, -2f);
      var outerList = StarsectorPrepatcherHooks.borrowHitList(List.of(outerPoint));
      new MapHitTestParityTest().exercise(probe(original), probe(patched));
      if (outerPoint.x != -1f || outerPoint.y != -2f || outerList.size() != 1 || outerList.get(0) != outerPoint
          || outerPoint != StarsectorPrepatcherHooks.borrowHitPoint(0f, 0f)
          || outerList != StarsectorPrepatcherHooks.borrowHitList(List.of()))
        throw new AssertionError("nested hit test corrupted or leaked a scratch frame");
    } finally {
      StarsectorPrepatcherHooks.endScratchScope();
      field.set(null, previous);
    }
  }

  private void exercise(Method vanilla, Method patched) throws Exception {
    icons.put(first, this);
    icons.put(second, this);
    // Both targets and the gap fall inside one 3x3 pixel cell.
    check(vanilla, patched, .5f, .5f, 0f, first);
    check(vanilla, patched, 2.5f, .5f, 0f, second);
    check(vanilla, patched, 1.5f, .5f, 0f, null);
    check(vanilla, patched, 90f, .5f, 0f, null);
    check(vanilla, patched, .5f, 2.5f, 0f, null);
    position.y = 2.5f;
    check(vanilla, patched, .5f, 2.5f, 0f, first);
    check(vanilla, patched, .5f, 2.5f, 100f, first);
    check(vanilla, patched, 1.5f, 2.5f, 100f, null);
    failure = new IllegalStateException("map lookup");
    int before = reads;
    try {
      patched.invoke(null, this, 1.5f, 2.5f, 100f);
      throw new AssertionError("map failure swallowed");
    } catch (InvocationTargetException ex) {
      if (ex.getCause() != failure || reads != before + 1) throw ex;
    }
    failure = null;
    check(vanilla, patched, 2.5f, .5f, 0f, second);
  }

  private void check(Method vanilla, Method patched, float x, float y, float third, Entity expected) throws Exception {
    int before = reads;
    if (vanilla.invoke(null, this, x, y, third) != expected || patched.invoke(null, this, x, y, third) != expected
        || reads != before + 2) throw new AssertionError("map hit test at " + x + ", " + y + ", " + third);
  }

  // Keep the receiver in slot zero. Only external game types and calls are bound to fixtures.
  private static Method probe(byte[] bytes) throws Exception {
    var hit = requireMethod(readClass(bytes), "for", "(FFF)Lcom/fs/starfarer/api/campaign/SectorEntityToken;");
    String fixture = Type.getInternalName(MapHitTestParityTest.class);
    var zoom = calls(hit, INVOKEVIRTUAL, PrepatcherTransformer.H, "getZoomTracker", null).get(0);
    String tracker = Type.getReturnType(zoom.desc).getInternalName();
    // Neither ordinary entity is a terrain/custom entity or has a special map-tab icon.
    // Keep instanceof checks false without loading those obfuscated UI implementations.
    var specialTypes = new HashSet<String>();
    for (var insn : hit.instructions) {
      if (insn instanceof TypeInsnNode type && type.getOpcode() == INSTANCEOF) specialTypes.add(type.desc);
    }
    Remapper names = new Remapper(ASM9) {
      @Override public String map(String type) {
        if (specialTypes.contains(type)) return Type.getInternalName(Special.class);
        if (type.equals(tracker)) return fixture;
        return switch (type) {
          case PrepatcherTransformer.A, PrepatcherTransformer.H, "com/fs/starfarer/coreui/oOOO/B",
              "com/fs/starfarer/campaign/BaseLocation", "com/fs/util/container/repo/ObjectRepository",
              "com/fs/starfarer/prototype/Utils" -> fixture;
          case "com/fs/starfarer/campaign/CampaignEntity", "com/fs/starfarer/api/campaign/SectorEntityToken",
              "com/fs/starfarer/api/campaign/PlanetAPI" -> Type.getInternalName(Entity.class);
          default -> type;
        };
      }

      @Override public String mapFieldName(String owner, String name, String desc) {
        return owner.equals(PrepatcherTransformer.A) ? "map" : name;
      }

      @Override public String mapMethodName(String owner, String name, String desc) {
        if (owner.equals(tracker)) return "zoom";
        if (owner.equals("com/fs/starfarer/coreui/oOOO/B")) return desc.equals("()Z") ? "enabled" : "size";
        if (owner.equals("com/fs/starfarer/prototype/Utils")) return "distance";
        return name;
      }
    };
    var writer = new ClassWriter(0);
    writer.visit(V17, ACC_PUBLIC, fixture + "$Probe", null, "java/lang/Object", null);
    String desc = "(L" + fixture + ";" + names.mapMethodDesc(hit.desc).substring(1);
    hit.accept(new MethodRemapper(writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "probe", desc, null, null), names));
    writer.visitEnd();
    var probe = MethodHandles.lookup().defineHiddenClass(writer.toByteArray(), true).lookupClass();
    return probe.getDeclaredMethod("probe", MapHitTestParityTest.class, float.class, float.class, float.class);
  }
}
