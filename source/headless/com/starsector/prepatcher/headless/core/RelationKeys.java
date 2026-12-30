package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.MethodTypeDesc;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Reuse only the String for the first relations.get(). Both puts still build their own keys.
 * The manager, relation, reputation, faction policy and market state are read on every call. */
public final class RelationKeys {
  public static final String TARGET = "com/fs/starfarer/campaign/FactionManager";
  private static final String PAIR = "(Ljava/lang/String;Ljava/lang/String;)";
  private static final String RESULT = PAIR + "L" + TARGET + "$Relation;";
  private static volatile boolean installed;

  private RelationKeys() {}

  public static boolean installed() {
    return installed;
  }

  // Bounded per-thread working set. Retain no game objects or references to a sector.
  private static final class Table {
    private static final int LIMIT = 256;
    private final String[] ids = new String[2048];
    private final int[] rows = new int[ids.length];
    private final String[][] keys = new String[LIMIT][];
    private int size;
    private String last;
    private String[] row;
    private int index;
    private final String[] first = new String[LIMIT];
    private final int[] column = new int[LIMIT];

    int find(String id) {
      int p = id.hashCode() & (ids.length - 1);
      while (ids[p] != id) {
        String prior = ids[p];
        if (prior == null) {
          if (id.length() > 128) return -1;
          if (size == LIMIT) {
            Arrays.fill(ids, null);
            Arrays.fill(keys, null);
            Arrays.fill(first, null);
            last = null;
            row = null;
            size = 0;
            return -1;
          }
          ids[p] = id;
          rows[p] = size++;
          break;
        }
        if (prior.equals(id)) break;
        p = (p + 1) & (ids.length - 1);
      }
      return rows[p];
    }

    String lookup(String a, String b) {
      if (a != last) {
        int i = find(a);
        if (i < 0) return a + "_" + b;
        last = a;
        index = i;
        row = keys[i];
      }
      int j = find(b);
      if (j < 0) return a + "_" + b;
      if (row == null) {
        // ReputationChangeTracker queries every faction against a single counterpart.
        if (first[index] == null) {
          column[index] = j;
          return first[index] = a + "_" + b;
        }
        if (column[index] == j) return first[index];
        row = keys[index] = new String[LIMIT];
        row[column[index]] = first[index];
      }
      String value = row[j];
      if (value == null) row[j] = value = a + "_" + b;
      return value;
    }
  }

  private static final ThreadLocal<Table> tables = ThreadLocal.withInitial(Table::new);

  public static boolean plain(Map<?, ?> relations) {
    return relations != null && relations.getClass() == HashMap.class;
  }

  public static String key(String left, String right) {
    return tables.get().lookup(left, right);
  }

  private static boolean call(CodeElement elem, String owner, String name, String descriptor) {
    return elem instanceof InvokeInstruction i && i.owner().asInternalName().equals(owner)
        && i.name().equalsString(name) && i.type().equalsString(descriptor);
  }

  public static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var method = model.methods().stream()
        .filter(m -> m.methodName().equalsString("getRelation") && m.methodType().equalsString(RESULT)).findFirst()
        .orElseThrow();
    var code = method.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    String sb = "java/lang/StringBuilder";
    if (code.size() < 21 || code.get(0).opcode() != Opcode.ALOAD_1 || code.get(1).opcode() != Opcode.IFNULL
        || code.get(2).opcode() != Opcode.ALOAD_2 || code.get(3).opcode() != Opcode.IFNONNULL
        || code.get(4).opcode() != Opcode.ACONST_NULL || code.get(5).opcode() != Opcode.ARETURN
        || !(code.get(6) instanceof NewObjectInstruction n) || !n.className().asInternalName().equals(sb)
        || code.get(7).opcode() != Opcode.DUP || code.get(8).opcode() != Opcode.ALOAD_1
        || !call(code.get(9), "java/lang/String", "valueOf", "(Ljava/lang/Object;)Ljava/lang/String;")
        || !call(code.get(10), sb, "<init>", "(Ljava/lang/String;)V")
        || !(code.get(11) instanceof ConstantInstruction c) || !"_".equals(c.constantValue())
        || !call(code.get(12), sb, "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;")
        || code.get(13).opcode() != Opcode.ALOAD_2
        || !call(code.get(14), sb, "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;")
        || !call(code.get(15), sb, "toString", "()Ljava/lang/String;") || code.get(16).opcode() != Opcode.ASTORE_3
        || code.get(17).opcode() != Opcode.ALOAD_0 || !(code.get(18) instanceof FieldInstruction field)
        || field.opcode() != Opcode.GETFIELD || !field.owner().asInternalName().equals(TARGET)
        || !field.name().equalsString("relations") || !field.type().equalsString("Ljava/util/Map;")
        || code.get(19).opcode() != Opcode.ALOAD_3
        || !call(code.get(20), "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;"))
      throw new IllegalStateException("Unknown RC10 relation lookup");
    var here = RelationKeys.class.describeConstable().orElseThrow();
    byte[] result = cf.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("getRelation") && m.methodType().equalsString(RESULT), new CodeTransform() {
          int instruction;
          @Override
          public void accept(CodeBuilder b, CodeElement e) {
            if (e instanceof Instruction) {
              int index = instruction++;
              if (index == 6) {
                b.aload(0).with(field).invokestatic(here, "plain", MethodTypeDesc.ofDescriptor("(Ljava/util/Map;)Z"))
                    .ifThenElse(
                        yes -> yes.aload(1).aload(2).invokestatic(here, "key",
                            MethodTypeDesc.ofDescriptor(PAIR + "Ljava/lang/String;")),
                        no -> code.subList(6, 16).forEach(no::with));
              }
              if (index >= 6 && index <= 15) return;
            }
            b.with(e);
          }
        }));
    installed = true;
    return result;
  }
}
