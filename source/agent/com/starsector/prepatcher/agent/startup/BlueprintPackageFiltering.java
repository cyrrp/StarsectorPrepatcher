package com.starsector.prepatcher.agent.startup;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.List;
import org.objectweb.asm.tree.*;

/** Keep the game's nested tag tests. Collect survivors instead of shifting the tail on each rejection. */
public final class BlueprintPackageFiltering implements StructuredPatch<List<BlueprintPackageFiltering.Loop>> {
  public static final String ID = "blueprintPackageFiltering";
  private static final String API = "com/fs/starfarer/api/";
  public static final String TARGET = API + "campaign/impl/items/MultiBlueprintItemPlugin";
  private static final String LIST = "java/util/List", ARRAY = "java/util/ArrayList", ITER = "java/util/Iterator";
  private static final String ADD = "(Ljava/lang/Object;)Z";

  record Loop(InsnList code, AbstractInsnNode iteratorStore, AbstractInsnNode remove, AbstractInsnNode accepted) {
  }

  @Override
  public Match<List<Loop>> match(ClassNode node) {
    var loops =
        List.of(loop(node, "getWeaponIds", "getAllWeaponSpecs", API + "loading/WeaponSpecAPI", "$1", "getWeaponId"),
            loop(node, "getShipIds", "getAllShipHullSpecs", API + "combat/ShipHullSpecAPI", "$2", "getHullId"),
            loop(node, "getWingIds", "getAllFighterWingSpecs", API + "loading/FighterWingSpecAPI", null, "getId"));
    long patched = loops.stream().filter(loop -> loop.remove == null).count();
    if (patched == 3) return Match.alreadyApplied("verified three blueprint collection loops");
    if (patched != 0) throw mismatch("partially modified blueprint filters");
    return Match.plan(loops);
  }

  private static Loop loop(ClassNode node, String name, String getter, String spec, String comparator, String id) {
    var m = requireMethod(node, name, "(Ljava/util/Set;)Ljava/util/List;");
    if (m.access != (ACC_PUBLIC | ACC_STATIC) || !m.tryCatchBlocks.isEmpty()) throw mismatch(name + " shape");
    var c = new LoaderCursor(name, firstExecutable(m));
    c.call(INVOKESTATIC, API + "Global", "getSettings", "()L" + API + "SettingsAPI;");
    c.call(INVOKEINTERFACE, API + "SettingsAPI", getter, "()Ljava/util/List;");
    c.local(ASTORE, 1);
    c.iterator(LIST, 1, 2);
    c.local(ALOAD, 0);
    c.call(INVOKEINTERFACE, "java/util/Set", "isEmpty", "()Z");
    var empty = c.target(IFNE);
    var store = c.iterator(LIST, 1, 2);
    boolean patched = c.next instanceof TypeInsnNode;
    if (patched) {
      c.create(ARRAY);
      c.local(ASTORE, 1);
    }
    var specs = c.target(GOTO);
    var outer = c.next;
    c.element(2, spec, 3);
    c.iterator("java/util/Set", 0, 5);
    var tags = c.target(GOTO);
    var inner = c.next;
    c.element(5, "java/lang/String", 4);
    c.local(ALOAD, 4);
    requireString(c.take(LDC), "!", name);
    c.call(INVOKEVIRTUAL, "java/lang/String", "startsWith", "(Ljava/lang/String;)Z");
    c.local(ISTORE, 6);
    c.local(ILOAD, 6);
    var positive = c.target(IFEQ);
    c.local(ALOAD, 4);
    c.take(ICONST_1);
    c.call(INVOKEVIRTUAL, "java/lang/String", "substring", "(I)Ljava/lang/String;");
    var test = c.target(GOTO);
    c.at(positive);
    c.local(ALOAD, 4);
    c.at(test);
    c.local(ASTORE, 4);
    c.local(ALOAD, 3);
    c.local(ALOAD, 4);
    c.call(INVOKEINTERFACE, spec, "hasTag", "(Ljava/lang/String;)Z");
    c.local(ISTORE, 7);
    c.local(ILOAD, 6);
    c.local(ILOAD, 7);
    c.edge(IF_ICMPNE, tags);
    AbstractInsnNode remove = null;
    if (!patched) {
      c.local(ALOAD, 2);
      remove = c.call(INVOKEINTERFACE, ITER, "remove", "()V");
      requireNoStackMapFrame(previousMeaningful(remove), remove, "blueprint rejection");
    }
    c.edge(GOTO, specs);
    c.at(tags);
    var accepted = c.more(5, inner);
    if (patched) {
      c.local(ALOAD, 1);
      c.local(ALOAD, 3);
      c.add();
    }
    c.at(specs);
    c.more(2, outer);

    // Empty tags clear ships, but retain weapons and wings. The list is local until this join.
    if (name.equals("getShipIds")) {
      var sorted = c.target(GOTO);
      c.at(empty);
      c.local(ALOAD, 1);
      c.call(INVOKEINTERFACE, LIST, "clear", "()V");
      c.at(sorted);
    } else c.at(empty);
    if (comparator != null) {
      c.local(ALOAD, 1);
      c.create(TARGET + comparator);
      c.call(INVOKESTATIC, "java/util/Collections", "sort", "(Ljava/util/List;Ljava/util/Comparator;)V");
    }
    c.create(ARRAY);
    c.local(ASTORE, 3);
    c.iterator(LIST, 1, 5);
    var ids = c.target(GOTO);
    var map = c.next;
    c.element(5, spec, 4);
    c.local(ALOAD, 3);
    c.local(ALOAD, 4);
    c.call(INVOKEINTERFACE, spec, id, "()Ljava/lang/String;");
    c.add();
    c.at(ids);
    c.more(5, map);
    c.local(ALOAD, 3);
    c.take(ARETURN);
    if (c.next != null) throw mismatch(name + " unexpected tail");
    return new Loop(m.instructions, store, remove, accepted);
  }

  @Override
  public PatchReport mutate(List<Loop> plan) {
    for (Loop loop : plan) {
      // The input iterator in local 2 still owns its list. Only nonempty tag sets take this path.
      var init = new InsnList();
      init.add(new TypeInsnNode(NEW, ARRAY));
      init.add(new InsnNode(DUP));
      init.add(new MethodInsnNode(INVOKESPECIAL, ARRAY, "<init>", "()V"));
      init.add(new VarInsnNode(ASTORE, 1));
      loop.code.insert(loop.iteratorStore, init);
      loop.code.remove(previousMeaningful(loop.remove));
      loop.code.remove(loop.remove);
      var keep = new InsnList();
      keep.add(new VarInsnNode(ALOAD, 1));
      keep.add(new VarInsnNode(ALOAD, 3));
      keep.add(new MethodInsnNode(INVOKEINTERFACE, LIST, "add", ADD));
      keep.add(new InsnNode(POP));
      loop.code.insert(loop.accepted, keep);
    }
    var report = new PatchReport();
    report.add("blueprint filters", plan.size());
    return report;
  }
}
