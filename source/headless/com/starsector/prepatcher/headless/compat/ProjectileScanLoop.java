package com.starsector.prepatcher.headless.compat;

import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;

import static java.lang.classfile.Opcode.*;

/** Only a terminal foreach with a pure continue path. No assumption about the matching body. */
public final class ProjectileScanLoop {
  private ProjectileScanLoop() {}

  private static final String SHOT = "com/fs/starfarer/api/combat/DamagingProjectileAPI";
  private static final byte[] NEEDLE = "getProjectiles".getBytes(StandardCharsets.US_ASCII);

  static boolean candidate(byte[] bytes) {
    for (int p = 0; p <= bytes.length - NEEDLE.length; p++)
      if (bytes[p] == 'g' && Arrays.equals(bytes, p, p + NEEDLE.length, NEEDLE, 0, NEEDLE.length)) return true;
    return false;
  }

  public static String field(ClassModel model) {
    if (model.superclass().isEmpty() || !model.superclass().get().name()
        .equalsString("com/fs/starfarer/api/combat/BaseEveryFrameCombatPlugin")) return null;
    for (var m : model.methods()) {
      if (!m.methodName().equalsString("advance") || !m.methodType().equalsString("(FLjava/util/List;)V")
          || m.code().isEmpty()) continue;
      var code = m.code().get();
      if (!code.exceptionHandlers().isEmpty()) return null;
      var match = new ProjectileScanLoop();
      for (var e : code) {
        if (e instanceof LabelTarget t) match.targets.put(t.label(), match.ops.size());
        if (e instanceof Instruction i) {
          match.ops.add(i);
          if (i instanceof InvokeInstruction call && ProjectileScan.projectiles(call)) {
            if (match.p != 0) return null;
            match.p = match.ops.size();
          }
        }
      }
      return match.p == 0 ? null : match.check(model);
    }
    return null;
  }

  private final ArrayList<Instruction> ops = new ArrayList<>();
  private final HashMap<Label, Integer> targets = new HashMap<>();
  private int p, head, shot;

  private Instruction at(int i) {
    return i < 0 || i >= ops.size() ? null : ops.get(i);
  }

  private boolean take(Opcode op) {
    if (at(p) == null || at(p).opcode() != op) return false;
    p++;
    return true;
  }

  private boolean call(String owner, String name, String desc) {
    if (!(at(p) instanceof InvokeInstruction i) || !i.owner().name().equalsString(owner)
        || !i.name().equalsString(name) || !i.type().equalsString(desc)) return false;
    return take(INVOKEINTERFACE);
  }

  private int target(int pos) {
    return at(pos) instanceof BranchInstruction b ? targets.getOrDefault(b.target(), -1) : -1;
  }

  // Compilers emit either a direct continue, or the opposite test skipping a goto.
  private boolean skips(Opcode direct, Opcode inverse) {
    int to = target(p);
    if (!take(direct) && !(to == p + 2 && take(inverse) && take(GOTO))) return false;
    int dest = target(p - 1);
    return dest == head || at(dest) != null && at(dest).opcode() == GOTO && target(dest) == head;
  }

  private int store() {
    if (!(at(p) instanceof StoreInstruction i) || i.typeKind() != TypeKind.REFERENCE) return -1;
    p++;
    return i.slot();
  }

  private boolean load(int slot) {
    if (!(at(p) instanceof LoadInstruction i) || i.typeKind() != TypeKind.REFERENCE || i.slot() != slot) return false;
    p++;
    return true;
  }

  private boolean id() {
    return load(shot) && call(SHOT, "getProjectileSpecId", "()Ljava/lang/String;");
  }

  private String check(ClassModel model) {
    if (!call("java/util/List", "iterator", "()Ljava/util/Iterator;")) return null;
    int it = store();
    head = p;
    if (!load(it) || !call("java/util/Iterator", "hasNext", "()Z")
        || target(p) != ops.size() - 1 || ops.getLast().opcode() != RETURN || !take(IFEQ)
        || !load(it) || !call("java/util/Iterator", "next", "()Ljava/lang/Object;") || !take(CHECKCAST)
        || !((TypeCheckInstruction) at(p - 1)).type().name().equalsString(SHOT)) return null;
    shot = store();
    if (shot == it || !id() || !skips(IFNULL, IFNONNULL)) return null;
    for (String method : new String[]{"didDamage", "isFading"}) {
      if (!load(shot)) break;
      if (!call(SHOT, method, "()Z") || !skips(IFNE, IFEQ)) return null;
    }
    if (!(at(p) instanceof FieldInstruction field) || !take(GETSTATIC) || !field.owner().equals(model.thisClass())
        || !field.type().equalsString("Ljava/util/Map;")) return null;
    boolean keys = call("java/util/Map", "keySet", "()Ljava/util/Set;");
    if (!id() || !call(keys ? "java/util/Set" : "java/util/Map", keys ? "contains" : "containsKey", "(Ljava/lang/Object;)Z")
        || !skips(IFEQ, IFNE)) return null;
    for (var f : model.fields()) if (f.fieldName().equals(field.name()) && f.fieldType().equals(field.type())
        && f.flags().has(AccessFlag.PRIVATE) && f.flags().has(AccessFlag.STATIC) && f.flags().has(AccessFlag.FINAL))
      return field.name().stringValue();
    return null;
  }
}
