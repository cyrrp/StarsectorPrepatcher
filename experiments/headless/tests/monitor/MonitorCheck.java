import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.*;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.jar.JarFile;
import java.nio.file.Files;
import java.nio.file.Path;

public final class MonitorCheck extends ClassLoader {
  static final String CLOUD = "org/shmo/icfb/campaign/entities/plugins/ShifterRiftCloud";

  // Match independently of Monitor's suffix prefilter and method matcher.
  static boolean callback(MethodModel m) {
    String suffix = "Lcom/fs/starfarer/api/combat/ViewportAPI;)V";
    return switch (m.methodName().stringValue()) {
      case "renderInWorldCoords", "renderInUICoords", "renderInUICoordsBelowUI", "renderInUICoordsAboveUIBelowTooltips",
          "renderInUICoordsAboveUIAndTooltips" ->
        m.methodType().equalsString("(" + suffix);
      case "render" -> m.methodType().equalsString("(Lcom/fs/starfarer/api/combat/CombatEngineLayers;" + suffix)
          || m.methodType().equalsString("(Lcom/fs/starfarer/api/campaign/CampaignEngineLayers;" + suffix);
      default -> false;
    };
  }

  private static void api(Path path) throws Exception {
    int declarations = 0;
    var signatures = new HashSet<String>();
    var cf = ClassFile.of();
    try (var jar = new JarFile(path.toFile())) {
      for (var entry : jar.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
        try (var in = jar.getInputStream(entry)) {
          var type = cf.parse(in.readAllBytes());
          if (!type.flags().has(AccessFlag.INTERFACE)) continue;
          for (var m : type.methods()) {
            boolean expected = m.methodName().stringValue().startsWith("render")
                && m.methodType().stringValue().contains("Lcom/fs/starfarer/api/combat/ViewportAPI;");
            if (callback(m) != expected || Monitor.callback(m) != expected)
              throw new AssertionError(entry + " " + m.methodName() + m.methodType());
            if (!expected) continue;
            declarations++;
            signatures.add(m.methodName().stringValue() + m.methodType().stringValue());
          }
        }
      }
    }
    if (declarations != 9 || signatures.size() != 7)
      throw new AssertionError("Unexpected RC10 API: " + declarations + " declarations " + signatures);
  }

  static void checkGuards(ClassFile cf, ClassModel source, byte[] marked) {
    var after = cf.parse(marked);
    if (source.methods().size() != after.methods().size()) throw new AssertionError("Method inventory changed");
    for (int i = 0; i < source.methods().size(); i++) {
      var a = source.methods().get(i);
      var b = after.methods().get(i);
      if (!a.methodName().equalsString(b.methodName().stringValue())
          || !a.methodType().equalsString(b.methodType().stringValue()) || a.code().isPresent() != b.code().isPresent())
        throw new AssertionError("Different method");
      if (a.code().isEmpty()) continue;
      var body = b.code().orElseThrow();
      if (callback(a)) {
        var instructions = body.elementStream().filter(Instruction.class::isInstance).limit(2).toList();
        String id = source.thisClass().asInternalName() + "." + a.methodName().stringValue();
        if (instructions.size() != 2 || !(instructions.getFirst() instanceof ConstantInstruction k)
            || !id.equals(k.constantValue()) || !(instructions.get(1) instanceof InvokeInstruction inv)
            || inv.opcode() != Opcode.INVOKESTATIC || !inv.owner().asInternalName().equals("Monitor")
            || !inv.name().equalsString("onVisual") || !inv.type().equalsString("(Ljava/lang/String;)V"))
          throw new AssertionError("Missing guard on " + a.methodName());
      } else if (!Arrays.equals(((CodeAttribute) a.code().get()).codeArray(), ((CodeAttribute) body).codeArray())) {
        throw new AssertionError("Modified unrelated method " + a.methodName());
      }
    }
  }

  private void shifter(Path path) throws Exception {
    byte[] source;
    try (var jar = new JarFile(path.toFile()); var in = jar.getInputStream(jar.getJarEntry(CLOUD + ".class"))) {
      source = in.readAllBytes();
    }
    // This is a dependency of the callback, not the class whose method is being transformed.
    String resource = "org/shmo/icfb/graphics/ShifterRiftCloudRenderer.class";
    if (getResource(resource) != null) throw new AssertionError("Unexpected renderer on parent classpath");
    var raw = ScriptHierarchy.reader(this);
    var model = raw.parse(source);
    // Recreate the failed stack-map merge before the ScriptStore JARs are known.
    try {
      raw.transformClass(model, ClassTransform.transformingMethodBodies(MonitorCheck::callback, new CodeTransform() {
        @Override
        public void atStart(CodeBuilder b) {
          b.ldc(CLOUD + ".render").invokestatic(ClassDesc.of("Monitor"), "onVisual",
              MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)V"));
        }
        @Override
        public void accept(CodeBuilder b, CodeElement e) {
          b.with(e);
        }
      }));
      throw new AssertionError("Missing regression fixture");
    } catch (IllegalArgumentException expected) {
      if (!expected.getMessage().contains("ShifterRiftCloudRenderer")) throw expected;
    }

    ScriptHierarchy.resources(List.of(path.toString()));
    byte[] out = new Monitor().transform(this, CLOUD, null, null, source);
    if (out == null || Monitor.failure != null || getResource(resource) != null)
      throw new AssertionError("Script hierarchy fallback failed", Monitor.failure);
    var resolved = ScriptHierarchy.reader(this);
    checkGuards(resolved, model, out);
    var errors = resolved.verify(out);
    if (!errors.isEmpty()) throw new AssertionError(errors.getFirst());
    System.out.println("ShifterRiftCloud.render verified with resource-only ShifterRiftCloudRenderer");
  }

  private void check(boolean anonymous) throws ReflectiveOperationException, java.io.IOException {
    byte[] source = Files.readAllBytes(Path.of("fixture/CallbackFixture.class"));
    byte[] marked = new Monitor().transform(this, anonymous ? null : "CallbackFixture", null, null, source);
    if (marked == null || !ClassFile.of().verify(marked).isEmpty()) throw new AssertionError("Invalid callback class");
    Class<?> type = defineClass(null, marked, 0, marked.length);
    Object fixture = type.getConstructor().newInstance();
    Monitor.failure = null;
    type.getMethod("run").invoke(fixture);
    if (Monitor.failure == null || !Monitor.failure.getMessage().contains("CallbackFixture.render")
        || type.getField("n").getInt(fixture) != 10)
      throw new AssertionError("Missing or excessive interception");
  }

  private void retransforms() throws Exception {
    var monitor = new Monitor();
    var cf = ScriptHierarchy.reader(this);
    for (String relative : List.of("combat/CombatState", "campaign/CampaignEngine")) {
      String owner = "com/fs/starfarer/" + relative;
      byte[] raw;
      try (var stream = getResourceAsStream(owner + ".class")) {
        raw = java.util.Objects.requireNonNull(stream).readAllBytes();
      }
      int expected = relative.startsWith("combat/") ? 1 : 5;
      Monitor.failure = null;
      var guarded = monitor.transform(this, owner, null, null, raw);
      if (guarded == null || Monitor.failure != null) throw new AssertionError(owner, Monitor.failure);
      for (var input : List.of(raw, guarded)) {
        var next = monitor.transform(this, owner, getClass(), null, input);
        if (next == null || Monitor.failure != null) throw new AssertionError(owner, Monitor.failure);
        int guards = 0;
        for (var method : cf.parse(next).methods()) {
          if (method.code().isEmpty()) continue;
          guards += (int) method.code().get().elementStream().filter(e -> e instanceof InvokeInstruction i
              && i.owner().asInternalName().equals("Monitor") && i.name().equalsString("onVisual")).count();
        }
        if (guards != expected) throw new AssertionError("Missing or repeated instrumentation on " + owner);
      }
      var invalid = cf.transformClass(cf.parse(raw), (builder, e) -> {
        if (!(e instanceof MethodModel m) || !m.methodName().equalsString(expected == 1 ? "traverse" : "render"))
          builder.with(e);
      });
      if (monitor.transform(this, owner, getClass(), null, invalid) != null
          || !(Monitor.failure instanceof IllegalStateException error)
          || !error.getMessage().contains("Unexpected methods on " + owner))
        throw new AssertionError("Accepted incomplete class after repeat " + owner, Monitor.failure);
      Monitor.failure = null;
    }
    System.out.println("Repeat RC10 definitions guarded exactly once. Both incomplete definitions rejected");
  }

  public static void main(String[] args) throws Exception {
    api(Path.of(args[1]));
    new MonitorCheck().retransforms();
    new MonitorCheck().shifter(Path.of(args[0]));
    new MonitorCheck().check(false);
    new MonitorCheck().check(true);
    System.out.println("Presentation guard OK, 9 API declarations, 14 callbacks blocked, 6 unrelated calls preserved");
  }
}
