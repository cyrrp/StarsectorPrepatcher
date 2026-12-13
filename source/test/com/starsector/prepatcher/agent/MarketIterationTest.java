package com.starsector.prepatcher.agent;

import com.starsector.prepatcher.agent.economy.DirectMarketObservationEntry;
import com.starsector.prepatcher.agent.economy.MarketAdvancePlan;
import com.starsector.prepatcher.agent.economy.MarketEconGroupMutationBarrier;
import com.starsector.prepatcher.agent.patch.StructuralMismatchException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.*;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.*;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.patch.PatchAction.structured;
import static org.objectweb.asm.Opcodes.*;

/** Offline native Market.advance composition and differential callback tests. */
public final class MarketIterationTest {
  private static final String RUNTIME = "com/fs/starfarer/api/StarsectorPrepatcherMarketIteration";
  private static final List<String> WALKS = List.of("conditions", "submarkets", "people", "industries");

  public static void main(String[] args) throws Throwable {
    check(args.length > 0, "Supply one or more native starfarer_obf jars");
    for (String path : args) {
      try (var jar = new JarFile(path)) {
        byte[] raw = jar.getInputStream(jar.getJarEntry(MARKET + ".class")).readAllBytes();
        byte[] full = null;
        for (int mask = 17; mask <= 31; mask += 2) full = apply(raw, mask, mask);
        apply(raw, 15, 15);
        damage(raw, full);
        compare(raw, full);
        System.out.println("OK Market iteration " + path);
      }
    }
  }

  private static MarketAdvancePlan plan(int mask) {
    return new MarketAdvancePlan(mask, 60, new DirectMarketObservationEntry());
  }

  private static MethodNode body(ClassNode node) {
    var method = optionalMethod(node, "smo$marketAdvancePlanBody", "(F)V");
    return method == null ? requireMethod(node, "advance", "(F)V") : method;
  }

  private static byte[] apply(byte[] raw, int requested, int selected) {
    var node = readClass(raw);
    var patch = plan(requested);
    structured(patch).apply(node);
    addPatchMarker(node, MARKET_ADVANCE_PLAN_PATCH_ID);
    check(findField(node, "smo$marketAdvancePlanMask").value.equals(selected), "mask " + selected);
    var names = calls(body(node), INVOKESTATIC, RUNTIME, null, null).stream().map(c -> c.name).toList();
    check(names.equals((selected & 16) != 0 ? WALKS : List.of()), "walk order " + names);
    structured(new MarketEconGroupMutationBarrier()).apply(node);
    byte[] result = writeClass(node);
    verifyClass(result);
    check(patch.match(readClass(result)).alreadyApplied, "repeat after group barrier " + selected);
    return result;
  }

  private static void damage(byte[] raw, byte[] full) {
    check(plan(16).match(readClass(raw)).plan == null, "iteration without snapshots");
    for (String name : WALKS) {
      ClassNode node = readClass(full);
      var call = only(calls(body(node), INVOKESTATIC, RUNTIME, name, null), name);
      ((VarInsnNode) previousMeaningful(call)).var = 2;
      reject(node, name + " elapsed days substituted for amount");
    }
    ClassNode node = readClass(full);
    only(calls(body(node), INVOKESTATIC, RUNTIME, "conditions", null), "snapshot").name = "industries";
    reject(node, "swapped helper");
    node = readClass(full);
    only(calls(body(node), INVOKEVIRTUAL, MARKET, "getConditions", null), "conditions").name = "getIndustries";
    reject(node, "changed snapshot source");
    node = readClass(full);
    findField(node, "smo$marketAdvancePlanMask").value = 15;
    reject(node, "unowned iteration");
    node = readClass(raw);
    var person = only(calls(body(node), INVOKEVIRTUAL, "com/fs/starfarer/rpg/Person", "advance", "(F)V"), "person");
    ((VarInsnNode) previousMeaningful(person)).var = 2;
    apply(writeClass(node), 31, 15);
    apply(writeClass(node), 17, 1);
    node = readClass(raw);
    var guard = nextMeaningful(fields(body(node), GETFIELD, MARKET, "people", "Ljava/util/Set;").get(0));
    ((JumpInsnNode) guard).setOpcode(IFNONNULL);
    apply(writeClass(node), 31, 15);
    node = readClass(raw);
    var plugin = only(calls(body(node), INVOKEVIRTUAL, "com/fs/starfarer/campaign/econ/Submarket",
        "getPlugin", null), "submarket");
    plugin.name = "differentPlugin";
    apply(writeClass(node), 31, 15);
    node = readClass(raw);
    var test = calls(body(node), INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z").get(0);
    ((JumpInsnNode) nextMeaningful(test)).setOpcode(IFEQ);
    apply(writeClass(node), 31, 15);
  }

  private static void reject(ClassNode node, String label) {
    try {
      plan(31).match(node);
      throw new AssertionError(label);
    } catch (StructuralMismatchException expected) {}
  }

  public interface Callback { void advance(float amount); }
  public interface Condition { Callback getPlugin(); }
  public record Item(int id, Callback getPlugin) implements Condition, Callback {
    @Override public int hashCode() { return id % 7; }
    @Override public void advance(float amount) { getPlugin.advance(amount); }
  }

  // Put the four native loop bodies and the actual runtime methods in one hidden class.
  // Substitute just the callback types, keeping the JVM's real collection implementations.
  private static MethodHandles.Lookup fixture(byte[] raw, List<MethodInsnNode> helpers) throws Exception {
    ClassNode fixture;
    try (var in = MarketIterationTest.class.getResourceAsStream("/" + RUNTIME + ".class")) {
      fixture = readClass(in.readAllBytes());
    }
    var loops = calls(body(readClass(raw)), -1, null, "iterator", "()Ljava/util/Iterator;");
    check(loops.size() == 5, "native loop count");
    for (int i = 0; i < helpers.size(); i++) {
      var helper = helpers.get(i);
      var out = fixture.visitMethod(ACC_PUBLIC | ACC_STATIC, "original" + i, helper.desc, null, null);
      out.visitCode();
      out.visitVarInsn(ALOAD, 0);
      // The untouched commodity loop precedes industries.
      for (AbstractInsnNode n = loops.get(i == 3 ? 4 : i); ; n = n.getNext()) {
        if (!(n instanceof FrameNode || n instanceof LineNumberNode)) n.accept(out);
        if (n.getOpcode() == IFNE) break;
      }
      out.visitInsn(RETURN);
      out.visitMaxs(0, 0);
      out.visitEnd();
    }
    String callback = Type.getInternalName(Callback.class);
    String item = Type.getInternalName(Item.class);
    String econ = "com/fs/starfarer/api/campaign/econ/";
    var names = Map.of(RUNTIME, Type.getInternalName(MarketIterationTest.class) + "$Walks",
        econ + "MarketConditionAPI", Type.getInternalName(Condition.class),
        econ + "MarketConditionPlugin", callback, econ + "Industry", callback,
        "com/fs/starfarer/api/campaign/SubmarketPlugin", callback,
        "com/fs/starfarer/campaign/econ/Submarket", item, "com/fs/starfarer/rpg/Person", item);
    ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
    fixture.accept(new ClassRemapper(writer, new SimpleRemapper(ASM9, names)));
    return MethodHandles.lookup().defineHiddenClass(writer.toByteArray(), true);
  }

  private static void compare(byte[] raw, byte[] full) throws Throwable {
    var helpers = calls(body(readClass(full)), INVOKESTATIC, RUNTIME, null, null);
    var lookup = fixture(raw, helpers);
    for (int i = 0; i < helpers.size(); i++) {
      var helper = helpers.get(i);
      var type = MethodType.fromMethodDescriptorString(helper.desc, null);
      MethodHandle before = lookup.findStatic(lookup.lookupClass(), "original" + i, type);
      MethodHandle after = lookup.findStatic(lookup.lookupClass(), helper.name, type);
      Collection<Item> same = i == 2 ? new HashSet<>() : new ArrayList<>();
      StringBuilder order = new StringBuilder();
      for (int size = 0; size < 100; size++) {
        order.setLength(0);
        before.invoke(same, 0.125f);
        String original = order.toString();
        order.setLength(0);
        after.invoke(same, 0.125f);
        check(original.contentEquals(order), helper.name + " order, size " + size);
        int id = size;
        same.add(new Item(id, f -> order.append(id).append('/').append(f).append(' ')));
      }
      for (int where : new int[]{0, 3, 4}) {
        for (int mode = 0; mode <= 7; mode++) {
          for (boolean custom : new boolean[]{false, true}) {
            String a = run(before, i, where, mode, custom);
            String b = run(after, i, where, mode, custom);
            check(a.equals(b), helper.name + " " + where + "/" + mode + ": " + a + " != " + b);
          }
        }
      }
    }
  }

  private static String run(MethodHandle walk, int index, int where, int mode, boolean custom) throws Throwable {
    StringBuilder trace = new StringBuilder();
    Collection<Item> live = index == 2 ? (custom ? new LinkedHashSet<>() : new HashSet<>())
        : (custom ? new LinkedList<>() : new ArrayList<>());
    boolean snapshot = index == 0 || index == 3;
    boolean[] nested = {false};
    for (int i = 0; i < 5; i++) {
      int id = i;
      live.add(new Item(id, amount -> {
        trace.append(id).append('/').append(Float.floatToRawIntBits(amount)).append(' ');
        if (nested[0] || id != where) return;
        switch (mode) {
          case 1 -> live.clear();
          case 2 -> live.removeIf(item -> item.id == id);
          case 3 -> live.add(new Item(8, f -> trace.append("added")));
          case 4 -> throw new IllegalArgumentException();
          case 5 -> {
            if (live instanceof List<Item> list) list.set(4, list.get(1));
            else live.removeIf(item -> item.id == 4);
          }
          case 6 -> {
            nested[0] = true;
            if (snapshot) live.removeIf(item -> item.id == 4);
            try {
              walk.invoke(snapshot ? new ArrayList<>(live) : live, -0.0f);
            } catch (Throwable ex) {
              throw new AssertionError(ex);
            }
          }
        }
      }));
    }
    if (mode == 7) live.add(null);
    try {
      walk.invoke(snapshot ? new ArrayList<>(live) : live, Float.intBitsToFloat(0x7fc00003));
    } catch (ConcurrentModificationException | IllegalArgumentException | NullPointerException ex) {
      trace.append(ex.getClass().getName());
    }
    return trace.toString();
  }

  private static void check(boolean ok, String label) {
    if (!ok) throw new AssertionError(label);
  }
}
