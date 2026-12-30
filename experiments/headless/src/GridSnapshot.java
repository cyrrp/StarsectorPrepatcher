import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.util.*;

/** Private backing set for one RC10 grid query. G$o and its copies retain independent cursors. */
public final class GridSnapshot extends AbstractSet<Object> {
  static final String TARGET = "com/fs/starfarer/combat/E/G$o";
  private static final String INIT = "(Lcom/fs/starfarer/combat/E/G;IIII)V";
  private static final int LIMIT = 12;
  static volatile boolean installed;

  // Replaying the prefix in LinkedHashSet is safe only when none of these methods can
  // have mod-defined side effects. Make the decision before calling a custom method.
  private static final ClassValue<Boolean> IDENTITY = new ClassValue<>() {
    @Override
    protected Boolean computeValue(Class<?> type) {
      try {
        return type.getMethod("hashCode").getDeclaringClass() == Object.class
            && type.getMethod("equals", Object.class).getDeclaringClass() == Object.class;
      } catch (ReflectiveOperationException | SecurityException | LinkageError unknown) {
        return false;
      }
    }
  };

  private Object[] ordered;
  private int count;
  private Class<?> last;
  private LinkedHashSet<Object> full;

  private LinkedHashSet<Object> expand() {
    if (full == null) {
      full = new LinkedHashSet<>();
      for (int i = 0; i < count; i++) full.add(ordered[i]);
      ordered = null;
    }
    return full;
  }

  @Override
  public boolean addAll(Collection<?> items) {
    if (full != null) return full.addAll(items);
    if (items.getClass() == ArrayList.class) {
      if (items.isEmpty()) return false;
      if (items.size() > LIMIT) return expand().addAll(items);
    }
    return super.addAll(items);
  }

  @Override
  public boolean add(Object item) {
    if (full != null) return full.add(item);
    var type = item == null ? Object.class : item.getClass();
    if (type != last && !IDENTITY.get(type)) return expand().add(item);
    last = type;
    if (item != null) item.hashCode(); // Preserve the first hash assignment at insertion.
    for (int i = 0; i < count; i++) if (ordered[i] == item) return false;
    if (count == LIMIT) return expand().add(item);
    if (ordered == null) ordered = new Object[LIMIT];
    ordered[count++] = item;
    return true;
  }

  @Override
  public int size() {
    return full == null ? count : full.size();
  }
  @Override
  public boolean contains(Object value) {
    return expand().contains(value);
  }
  @Override
  public boolean remove(Object value) {
    return expand().remove(value);
  }

  @Override
  public Iterator<Object> iterator() {
    if (full != null) return full.iterator();
    if (count == 0) return Collections.emptyIterator();
    // The RC10 constructor completes all writes before obtaining its first iterator.
    var values = ordered;
    int size = count;
    return new Iterator<>() {
      int position;
      @Override
      public boolean hasNext() {
        return position < size;
      }
      @Override
      public Object next() {
        if (!hasNext()) throw new NoSuchElementException();
        return values[position++];
      }
    };
  }

  static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var ctor =
        model.methods().stream().filter(m -> m.methodName().equalsString("<init>") && m.methodType().equalsString(INIT))
            .findFirst().orElseThrow();
    var ops = ctor.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    var original = ClassDesc.of("java.util.LinkedHashSet");
    var replacement = ClassDesc.of("GridSnapshot");
    if (ops.size() < 13 || !(ops.get(9) instanceof NewObjectInstruction n) || !n.className().asSymbol().equals(original)
        || ops.get(10).opcode() != Opcode.DUP || !(ops.get(11) instanceof InvokeInstruction init)
        || init.opcode() != Opcode.INVOKESPECIAL || !init.owner().asSymbol().equals(original)
        || !init.name().equalsString("<init>") || !init.type().equalsString("()V")
        || !(ops.get(12) instanceof FieldInstruction f) || f.opcode() != Opcode.PUTFIELD
        || !f.owner().asInternalName().equals(TARGET) || !f.type().equalsString("Ljava/util/Set;"))
      throw new IllegalStateException("Unknown RC10 collision grid query");
    var result =
        cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m.equals(ctor), new CodeTransform() {
          int position;
          @Override
          public void accept(CodeBuilder b, CodeElement e) {
            int index = e instanceof Instruction ? position++ : -1;
            if (index == 9) b.new_(replacement);
            else if (index == 11) b.invokespecial(replacement, "<init>", init.typeSymbol());
            else b.with(e);
          }
        }));
    installed = true;
    System.out.println("[Probe] Compact combat grid snapshots installed");
    return result;
  }
}
