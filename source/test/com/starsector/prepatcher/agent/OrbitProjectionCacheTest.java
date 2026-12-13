package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.campaign.OrbitProjectionCache.TARGET;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.campaign.OrbitAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.starsector.prepatcher.agent.campaign.OrbitProjectionCache;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import java.io.*;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.*;

public final class OrbitProjectionCacheTest {
  private static final String UTILS = "com/fs/starfarer/prototype/Utils";
  private static final String V = "org/lwjgl/util/vector/Vector2f";
  private static final String CACHE = "smo$orbitProjection";
  private static final String ID = "orbitProjectionCache";
  private static final PrepatcherConfig CONFIG = PrepatcherConfig.load(null);

  public static void main(String[] args) throws Exception {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    for (String path : args) {
      try (var jar = new JarFile(path)) {
        ClassLoader resources = new ClassLoader() {
          @Override
          public InputStream getResourceAsStream(String name) {
            if (!name.startsWith("com/fs/")) return super.getResourceAsStream(name);
            try {
              var entry = jar.getJarEntry(name);
              return entry == null ? null : jar.getInputStream(entry);
            } catch (IOException e) {
              throw new UncheckedIOException(e);
            }
          }
        };
        var ns = GameNamespace.from(RoleBindings.discover(Path.of(path).toAbsolutePath().getParent()));
        byte[] original = bytes(resources, TARGET);
        byte[] input = ns.toCanonical(original);
        byte[] patched = apply(resources, input, "APPLIED");
        byte[] nativeBytes = ns.toNative(patched);
        apply(resources, ns.toCanonical(nativeBytes), "ALREADY_APPLIED");
        verifyClass(nativeBytes);
        damage(resources, input, patched);
        byte[] utils = bytes(resources, UTILS);
        compare(resources, original, nativeBytes, utils);
        // The helper still owns its arithmetic. A pure change must reach both paths.
        var u = readClass(utils);
        String scalar = only(calls(projection(readClass(nativeBytes)), INVOKESTATIC, UTILS, null, "(FF)F"), "lookup").name;
        var lookup = requireMethod(u, scalar, "(FF)F");
        lookup.instructions.set(first(lookup, FADD), new InsnNode(FSUB));
        requireMethod(u, "<clinit>", "()V").instructions.insert(new InsnNode(NOP));
        var modified = dependency(resources, u);
        byte[] changed = apply(modified, input, "APPLIED");
        compare(modified, original, ns.toNative(changed), bytes(modified, UTILS));
        System.out.println("OK orbit projection cache " + path);
      }
    }
  }

  private static void compare(ClassLoader resources, byte[] original, byte[] patched, byte[] utils) throws Exception {
    byte[] vanilla = new Fixture(resources, original, utils).run(false);
    byte[] actual = new Fixture(resources, patched, utils).run(true);
    int diff = Arrays.mismatch(vanilla, actual);
    if (diff != -1) throw new AssertionError("orbit trace mismatch at byte " + diff);
  }

  private static byte[] bytes(ClassLoader loader, String name) throws IOException {
    try (var in = loader.getResourceAsStream(name + ".class")) {
      if (in == null) throw new AssertionError(name);
      return in.readAllBytes();
    }
  }

  private static byte[] apply(ClassLoader resources, byte[] input, String expected) {
    var envelope = new StructuralPatchEnvelope(CONFIG);
    var state = new StructuralPatchEnvelope.TransformState(TARGET, input,
        PresentationStructuralContract.inspect(TARGET, input, CONFIG));
    String status = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + "." + ID;
    System.clearProperty(status);
    envelope.apply(state, ID, true, new OrbitProjectionCache(resources));
    if (!envelope.validateFinalComposition(state)) throw new AssertionError("composition");
    envelope.finalizeAppliedPatches(state);
    if (!expected.equals(System.getProperty(status)) || expected.equals("APPLIED") != state.changed
        || (!state.changed && state.bytes != input)) throw new AssertionError("expected " + expected);
    return state.bytes;
  }

  private static MethodNode projection(ClassNode node) {
    return requireMethod(node, "getUpdatedLoc", "()L" + V + ";");
  }

  private static AbstractInsnNode first(MethodNode method, int opcode) {
    for (var n : method.instructions) if (n.getOpcode() == opcode) return n;
    throw new AssertionError(method.name);
  }

  private static void reject(ClassLoader loader, byte[] input, Consumer<ClassNode> damage) {
    ClassNode node = readClass(input);
    damage.accept(node);
    apply(loader, writeClass(node), "SKIPPED_STRUCTURAL");
  }

  private static void damage(ClassLoader loader, byte[] input, byte[] patched) throws IOException {
    ClassNode earlier = readClass(input);
    requireMethod(earlier, "advance", "(F)V").instructions.insert(new InsnNode(NOP));
    byte[] composed = apply(loader, writeClass(earlier), "APPLIED");
    if (firstExecutable(requireMethod(readClass(composed), "advance", "(F)V")).getOpcode() != NOP)
      throw new AssertionError("earlier advance edit was lost");
    apply(loader, composed, "ALREADY_APPLIED");
    reject(loader, input, n -> ((FieldInsnNode) first(projection(n), GETFIELD)).name = "star");
    reject(loader, input, n -> n.fields.add(new FieldNode(ACC_PRIVATE, CACHE, "[F", null, null)));
    reject(loader, patched, n -> uniqueField(n, CACHE).access &= ~ACC_TRANSIENT);
    reject(loader, patched, n -> uniqueField(n, CACHE).access &= ~ACC_VOLATILE);
    reject(loader, patched, n -> n.fields.remove(uniqueField(n, CACHE)));
    reject(loader, patched, n -> ((MethodInsnNode) first(projection(n), INVOKEINTERFACE)).name = "getVelocity");
    reject(loader, patched, n -> ((FieldInsnNode) first(projection(n), GETSTATIC)).name = "other");
    reject(loader, patched, n -> {
      var m = projection(n);
      var branch = (JumpInsnNode) first(m, IFNULL);
      branch.label = ((JumpInsnNode) first(m, GOTO)).label;
    });
    reject(loader, patched, n -> {
      var m = requireMethod(n, "advance", "(F)V");
      var code = new InsnList();
      code.add(new VarInsnNode(ALOAD, 0));
      code.add(new FieldInsnNode(GETFIELD, TARGET, CACHE, "[F"));
      code.add(new InsnNode(POP));
      m.instructions.insert(code);
    });

    ClassNode u = readClass(bytes(loader, UTILS));
    String table = fields(requireMethod(u, "<clinit>", "()V"), PUTSTATIC, UTILS, null, "[F").get(0).name;
    String scalar = calls(projection(readClass(patched)), INVOKESTATIC, UTILS, null, "(FF)F").get(0).name;
    var lookup = requireMethod(u, scalar, "(FF)F");
    var effects = new InsnList();
    effects.add(new MethodInsnNode(INVOKESTATIC, "java/lang/System", "nanoTime", "()J", false));
    effects.add(new InsnNode(POP2));
    lookup.instructions.insert(effects);
    rejectDependency(loader, u, input, patched);
    u = readClass(bytes(loader, UTILS));
    var init = requireMethod(u, "<clinit>", "()V");
    var leak = new InsnList();
    leak.add(new InsnNode(DUP));
    leak.add(new FieldInsnNode(PUTSTATIC, UTILS, "escaped", "[F"));
    u.fields.add(new FieldNode(ACC_PUBLIC | ACC_STATIC, "escaped", "[F", null, null));
    init.instructions.insert(first(init, NEWARRAY), leak);
    rejectDependency(loader, u, input, patched);
    var member = readClass(bytes(loader, u.nestMembers.get(0)));
    var access = new InsnList();
    access.add(new LdcInsnNode(new Handle(H_GETSTATIC, UTILS, table, "[F", false)));
    access.add(new InsnNode(POP));
    member.methods.get(0).instructions.insert(access);
    rejectDependency(loader, member, input, patched);
    u = readClass(bytes(loader, UTILS));
    uniqueField(u, table).access &= ~ACC_FINAL;
    rejectDependency(loader, u, input, patched);
  }

  private static ClassLoader dependency(ClassLoader loader, ClassNode node) {
    byte[] altered = writeClass(node);
    return new ClassLoader(loader) {
      @Override
      public InputStream getResourceAsStream(String name) {
        return name.equals(node.name + ".class") ? new ByteArrayInputStream(altered) : loader.getResourceAsStream(name);
      }
    };
  }

  private static void rejectDependency(ClassLoader loader, ClassNode node, byte[] input, byte[] patched) {
    var changed = dependency(loader, node);
    apply(changed, input, "SKIPPED_STRUCTURAL");
    apply(changed, patched, "SKIPPED_STRUCTURAL");
  }

  // Define each pair separately so the real Utils factors and table belong to that native build.
  private static final class Fixture extends ClassLoader {
    private final Class<?> type;
    private final Field radians, degrees, radius, prev, last, elapsed, interval;
    private final OrbitAPI orbit;

    private final ClassLoader resources;

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
      String owner = name.replace('.', '/');
      try (var in = resources.getResourceAsStream(owner + ".class")) {
        if (in == null) throw new ClassNotFoundException(name);
        byte[] bytes = IllegalObfuscatedMemberNameRepair.repair(owner, in.readAllBytes());
        return defineClass(name, bytes, 0, bytes.length);
      } catch (IOException e) {
        throw new ClassNotFoundException(name, e);
      }
    }

    Fixture(ClassLoader resources, byte[] target, byte[] utils) throws Exception {
      this.resources = resources;
      utils = IllegalObfuscatedMemberNameRepair.repair(UTILS, utils);
      var u = defineClass(null, utils, 0, utils.length);
      type = defineClass(null, target, 0, target.length);
      var init = requireMethod(readClass(utils), "<clinit>", "()V");
      var factors = fields(init, PUTSTATIC, UTILS, null, "F");
      radians = u.getField(factors.get(0).name);
      degrees = u.getField(factors.get(1).name);
      prev = field("prev");
      last = field("last");
      interval = field("lastInterval");
      elapsed = field("elapsedSinceUpdate");
      radius = field("orbitRadius");
      orbit = (OrbitAPI) type.getConstructors()[0].newInstance(token('P'), token('S'), token('E'), token('J'), 11.5f);
    }

    Field field(String n) throws Exception {
      Field f = type.getDeclaredField(n);
      f.setAccessible(true);
      return f;
    }

    final StringBuilder trace = new StringBuilder();
    final Vector2f entity = new Vector2f(), point = new Vector2f(), jump = new Vector2f();
    final Vector2f other = new Vector2f();
    int scenario, jumpReads;
    boolean nested;
    Vector2f inner;
    final RuntimeException sentinel = new RuntimeException();

    SectorEntityToken token(char id) {
      return (SectorEntityToken) Proxy.newProxyInstance(getParent(),
          new Class<?>[]{SectorEntityToken.class}, (proxy, method, args) -> {
            if (!method.getName().equals("getLocation")) throw new AssertionError(method);
            trace.append(id);
            if (id == 'E') {
              if (scenario == 6) throw sentinel;
              return scenario == 8 ? null : entity;
            }
            if (id == 'P') {
              if (scenario == 1) {
                entity.x = -12;
                entity.y = 73;
                radius.setFloat(orbit, -21);
                radians.setFloat(null, -0.003f);
                degrees.setFloat(null, 0.125f);
              }
              if (scenario == 2) return entity;
              if (scenario == 3 && !nested) {
                nested = true;
                entity.set(-entity.y, entity.x);
                inner = orbit.computeCurrentLocation();
                nested = false;
              }
              if (scenario == 7) throw sentinel;
              return scenario == 9 ? null : point;
            }
            if (id == 'J') {
              if (scenario == 4 && jumpReads++ == 1) return other;
              return scenario == 5 ? point : jump;
            }
            throw new AssertionError("star read");
          });
    }

    void bits(DataOutputStream out, float f) throws IOException {
      out.writeInt(Float.floatToRawIntBits(f));
    }

    void vec(DataOutputStream out, Vector2f v) throws IOException {
      out.writeBoolean(v != null);
      if (v != null) {
        bits(out, v.x);
        bits(out, v.y);
      }
    }

    void step(DataOutputStream out, float dt) throws Exception {
      trace.setLength(0);
      jumpReads = 0;
      inner = null;
      try {
        Vector2f a = orbit.computeCurrentLocation();
        vec(out, a);
        vec(out, inner);
        a.set(-8172, 2317);
        Vector2f b = orbit.computeCurrentLocation();
        if (a == b || b == entity || b == point || b == jump || b == last.get(orbit)) throw new AssertionError();
        vec(out, b);
        orbit.advance(dt);
        out.writeByte(0);
      } catch (RuntimeException ex) {
        if (ex == sentinel) out.writeByte(1);
        else if (ex instanceof NullPointerException) out.writeByte(2);
        else throw ex;
      }
      out.writeUTF(trace.toString());
      vec(out, entity);
      vec(out, point);
      vec(out, jump);
      vec(out, other);
      vec(out, (Vector2f) prev.get(orbit));
      vec(out, (Vector2f) last.get(orbit));
      bits(out, elapsed.getFloat(orbit));
      bits(out, interval.getFloat(orbit));
    }

    byte[] run(boolean patched) throws Exception {
      float r = radians.getFloat(null), d = degrees.getFloat(null);
      if (patched) {
        Field cache = field(CACHE);
        if (cache.get(orbit) != null || !cache.isSynthetic()) throw new AssertionError("cache initialization");
        entity.set(1, 0);
        if (orbit.computeCurrentLocation().x != 11.5f) throw new AssertionError("first +0");
        Object first = cache.get(orbit);
        point.set(2, 5);
        orbit.computeCurrentLocation();
        if (first == null || cache.get(orbit) != first) throw new AssertionError("no reuse");
        entity.set(0, 1);
        orbit.computeCurrentLocation();
        if (cache.get(orbit) == first || cache.get(orbit.makeCopy()) != null) throw new AssertionError("stale");
        point.set(0, 0);
      }
      var data = new ByteArrayOutputStream();
      var out = new DataOutputStream(data);
      for (int i = 0; i < 80; i++) {
        entity.set(i / 10 + 3, i / 7 - 5);
        step(out, i % 11 == 0 ? 0f : 0.1f);
      }
      for (scenario = 1; scenario <= 9; scenario++) {
        for (int i = 0; i < 5; i++) {
          point.set(17 + i, -i);
          entity.set(i - 3, 5);
          step(out, i * 0.05f);
        }
        radians.setFloat(null, r);
        degrees.setFloat(null, d);
      }
      scenario = 0;
      float[] special = {0, -0f, 1, -1, Float.MIN_VALUE, -Float.MIN_VALUE, Float.MIN_NORMAL, Float.MAX_VALUE,
          -Float.MAX_VALUE, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN,
          Float.intBitsToFloat(0xffc00345), Float.intBitsToFloat(0x7f800123)};
      for (float x : special) for (float y : special) {
        entity.set(x, y);
        point.set(-0f, +0f);
        radius.setFloat(orbit, 71);
        step(out, 1);
        radius.setFloat(orbit, x);
        step(out, 0);
        radians.setFloat(null, y);
        step(out, -1);
        radians.setFloat(null, r);
        degrees.setFloat(null, x);
        step(out, 1);
        degrees.setFloat(null, d);
      }
      Random random = new Random(879);
      for (int i = 0; i < 512; i++) {
        if (i % 5 == 0) entity.set(random.nextFloat(-70000, 70000), random.nextFloat(-70000, 70000));
        if (i % 17 == 0) entity.set(Float.intBitsToFloat(random.nextInt()), Float.intBitsToFloat(random.nextInt()));
        if (i % 7 == 0) point.set(random.nextFloat(-30000, 30000), random.nextFloat(-30000, 30000));
        if (i % 9 == 0) radius.setFloat(orbit, random.nextFloat(-2500, 2500));
        step(out, random.nextFloat());
      }
      return data.toByteArray();
    }
  }
}
