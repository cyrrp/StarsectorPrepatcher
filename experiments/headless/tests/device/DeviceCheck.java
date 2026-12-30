import java.lang.classfile.ClassFile;
import java.lang.invoke.MethodType;
import java.lang.instrument.*;
import java.security.ProtectionDomain;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.jar.JarFile;
import probe.Counts;

/** Check intercepted entry points, not OpenGL results. No game code or native libraries. */
public final class DeviceCheck {
  private static Map<?, ?> calls;
  private static int direct, indirect;

  public static void premain(String args, Instrumentation inst) {
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input)
          throws IllegalClassFormatException {
        if (name == null || !name.startsWith("org/lwjgl/")) return null;
        var file = Path.of("stubs", name + ".class");
        try {
          return Files.isRegularFile(file) ? StubSymbols.supplement(name, input, Files.readAllBytes(file)) : null;
        } catch (java.io.IOException e) {
          throw new IllegalClassFormatException(e.toString());
        }
      }
    });
  }

  private static Object[] defaults(Executable op) {
    return Arrays.stream(op.getParameterTypes()).map(t -> Array.get(Array.newInstance(t, 1), 0)).toArray();
  }

  private static void invoke(Executable op, Object receiver, boolean stub) throws Exception {
    calls.clear();
    // Empty arguments may be rejected. Counting must happen first, even for caught exceptions.
    var args = defaults(op);
    try {
      if (op instanceof Method method) method.invoke(receiver, args);
      else((Constructor<?>) op).newInstance(args);
    } catch (InvocationTargetException error) {
      var cause = error.getCause();
      if (!(cause instanceof RuntimeException || !stub && cause instanceof NoSuchFieldError)) throw error;
    }
    String id = "boot " + (stub
        ? op.getDeclaringClass().getSimpleName() + "." + (op instanceof Method ? op.getName() : "create") : "GL");
    if (stub) {
      if (calls.size() != 1) throw new AssertionError(op + " " + calls);
      var entry = calls.entrySet().iterator().next();
      String key = (String) entry.getKey();
      if (!(key.equals(id) || key.startsWith(id + "(")) || ((LongAdder) entry.getValue()).sum() != 1)
        throw new AssertionError(op + " " + calls);
      direct++;
    } else {
      if (calls.keySet().stream().noneMatch(k -> k.toString().startsWith(id)))
        throw new AssertionError("GL entry escaped counting: " + op + " " + calls);
      indirect++;
    }
  }

  private static void check(byte[] original, String name, boolean stub) throws Exception {
    var entries = ClassFile.of().parse(original).methods().stream()
        .filter(m -> m.flags().has(AccessFlag.PUBLIC) && (stub || m.methodName().stringValue().startsWith("gl")))
        .toList();
    if (entries.isEmpty()) return;
    var type = Class.forName(name.replace('/', '.'), false, DeviceCheck.class.getClassLoader());
    var methods = new HashMap<String, Executable>();
    for (var m : type.getDeclaredMethods())
      methods.put(m.getName() + MethodType.methodType(m.getReturnType(), m.getParameterTypes()).descriptorString(), m);
    for (var c : type.getDeclaredConstructors())
      methods.put("<init>" + MethodType.methodType(void.class, c.getParameterTypes()).descriptorString(), c);
    Object receiver = null;
    for (var m : entries) {
      String sig = m.methodName().stringValue() + m.methodType().stringValue();
      var op = methods.get(sig);
      if (op == null || !Modifier.isPublic(op.getModifiers())
          || Modifier.isStatic(op.getModifiers()) != m.flags().has(AccessFlag.STATIC))
        throw new AssertionError(name + "." + sig);
      if (op instanceof Method && !Modifier.isStatic(op.getModifiers()) && receiver == null) {
        var ctor = type.getConstructors()[0];
        receiver = ctor.newInstance(defaults(ctor));
      }
      invoke(op, receiver, stub);
    }
  }

  public static void main(String[] args) throws Exception {
    var field = Counts.class.getDeclaredField("calls");
    field.setAccessible(true);
    calls = (Map<?, ?>) field.get(null);
    var stubs = new TreeMap<String, byte[]>();
    var extensions = new TreeMap<String, byte[]>();
    try (var jar = new JarFile(args[0])) {
      for (var entry : jar.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
        var path = Path.of("stubs", entry.getName());
        String name = entry.getName().replace(".class", "");
        if (!Files.isRegularFile(path) && !name.startsWith("org/lwjgl/opengl/")) continue;
        try (var in = jar.getInputStream(entry)) {
          byte[] bytes = in.readAllBytes();
          (Files.isRegularFile(path) ? stubs : extensions).put(name, bytes);
        }
      }
    }
    if (stubs.size() != 15) throw new AssertionError(stubs.keySet());
    for (var e : stubs.entrySet()) check(e.getValue(), e.getKey(), true);
    for (var e : extensions.entrySet()) check(e.getValue(), e.getKey(), false);
    if (direct == 0 || indirect == 0) throw new AssertionError();
    System.out.printf("Device entries OK: %d public stub signatures, %d indirect OpenGL calls%n", direct, indirect);
  }
}
