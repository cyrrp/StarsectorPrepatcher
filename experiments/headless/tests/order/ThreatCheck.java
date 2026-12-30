import com.starsector.prepatcher.headless.core.CombatOrder;
import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.util.Map;

/** Run the actual RC10 threat selection, stopping its constructor before the engine is needed. */
final class ThreatCheck {
  static boolean shieldHook;

  static byte[] fixture(byte[] input) {
    var cf = ClassFile.of();
    return cf.transformClass(cf.parse(input),
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("<init>"), new CodeTransform() {
          boolean done;
          @Override
          public void accept(CodeBuilder b, CodeElement e) {
            if (done) return;
            b.with(e);
            if (e instanceof FieldInstruction f && f.opcode() == Opcode.PUTFIELD && f.name().equalsString("ÓO0000")) {
              b.return_();
              done = true;
            }
          }
        }));
  }

  @SuppressWarnings("unchecked")
  static void run() throws Exception {
    Class.forName(OrderProbe.SHIELD.replace('/', '.'), false, ThreatCheck.class.getClassLoader())
        .getDeclaredMethods();
    if (!shieldHook) throw new AssertionError("Missing omni shield comparison");
    var type = Class.forName(CombatOrder.EVALUATOR.replace('/', '.'));
    var entry = Class.forName(type.getName() + "$Oo");
    var score = entry.getDeclaredField("Ø00000");
    score.setAccessible(true);
    var first = entry.getConstructor().newInstance();
    var second = entry.getConstructor().newInstance();
    var registry = type.getDeclaredField("õ00000");
    var cache = type.getDeclaredField("ÓO0000");
    registry.setAccessible(true);
    cache.setAccessible(true);
    var select = type.getMethod("Ò00000");
    var ai = type.getConstructors()[0].newInstance(null, null, null);
    if (cache.get(ai).getClass() != java.util.HashMap.class) throw new AssertionError();
    var map = (Map<Object, Object>) registry.get(ai);
    var repo = new com.fs.util.container.repo.ObjectRepository();
    repo.add(1);
    repo.add(2);
    for (int key : new int[]{1, 2}) {
      map.clear();
      for (Object candidate : repo.getList(Integer.class)) map.put(candidate, candidate.equals(key) ? first : second);
      score.setFloat(first, 12f);
      score.setFloat(second, 12f);
      if (select.invoke(ai) != first) throw new AssertionError("Threat tie");
      score.setFloat(second, 13f);
      if (select.invoke(ai) != second) throw new AssertionError("Larger threat");
      repo.remove(key);
      repo.add(key);
    }
  }
}
