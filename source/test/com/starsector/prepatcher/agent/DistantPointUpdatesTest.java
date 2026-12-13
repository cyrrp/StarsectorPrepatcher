package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.Allocations.*;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.campaign.DistantPointUpdates.TARGET;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.StarsectorPrepatcherPointUpdates;
import com.starsector.prepatcher.agent.bytecode.AllocationSpec;
import com.starsector.prepatcher.agent.campaign.CampaignSnapshotReuse;
import com.starsector.prepatcher.agent.campaign.DistantPointUpdates;
import com.starsector.prepatcher.agent.patch.PatchState;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import java.awt.Color;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.*;

public final class DistantPointUpdatesTest {
  private static final String CAM = "com/fs/starfarer/campaign/", API = "com/fs/starfarer/api/campaign/";
  private static final String ID = "distantPointUpdates", SNAP = "campaignSnapshotReuse";
  private static final String STATUS = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + ".";
  private static final PrepatcherConfig CONFIG = PrepatcherConfig.load(null);
  private static DistantPointUpdates patch;

  public static void main(String[] args) throws Exception {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    var outer = StarsectorPrepatcherPointUpdates.borrow();
    outer.set(17652);
    var inner = StarsectorPrepatcherPointUpdates.borrow();
    check(inner != outer && inner.isEmpty(), "recursive checkout");
    StarsectorPrepatcherPointUpdates.release(inner);
    check(outer.get(17652), "inner cleared outer");
    StarsectorPrepatcherPointUpdates.release(outer);
    check(StarsectorPrepatcherPointUpdates.borrow() == outer && outer.isEmpty(), "reuse");
    outer.set(65536);
    StarsectorPrepatcherPointUpdates.release(outer);
    check(StarsectorPrepatcherPointUpdates.borrow() != outer, "retained oversized marks");
    for (String path : args) {
      Path core = Path.of(path).toAbsolutePath().getParent();
      try (var jar = new JarFile(path);
          var resources = new URLClassLoader(new URL[]{Path.of(path).toUri().toURL()}, null)) {
        byte[] raw = jar.getInputStream(jar.getJarEntry(TARGET + ".class")).readAllBytes();
        patch = new DistantPointUpdates(new ClassLoader(null) {});
        apply(raw, "SKIPPED_STRUCTURAL", ID);
        patch = new DistantPointUpdates(resources);
        var ns = GameNamespace.from(RoleBindings.discover(core));
        var direct = apply(raw, "APPLIED", ID);
        apply(direct, "ALREADY_APPLIED", ID);
        var canonical = ns.toCanonical(raw);
        var isolated = apply(canonical, "APPLIED", ID);
        var both = apply(canonical, "APPLIED", SNAP, ID);
        var reverse = apply(canonical, "APPLIED", ID, SNAP);
        for (byte[] bytes : List.of(isolated, both, reverse)) {
          boolean snapshot = bytes != isolated;
          var nativeOutput = ns.toNative(bytes);
          verifyJvm(core, nativeOutput);
          apply(nativeOutput, "ALREADY_APPLIED", ID);
          apply(ns.toCanonical(nativeOutput), "ALREADY_APPLIED", snapshot ? new String[]{SNAP, ID} : new String[]{ID});
          var paused = method(readClass(bytes));
          var spec = new AllocationSpec("java/util/ArrayList", "(Ljava/util/Collection;)V",
              "borrowPausedLocationSnapshot", "(Ljava/util/Collection;)Ljava/util/List;", 2);
          var scope = scratchScopeState(TARGET, paused, SNAP);
          var state = snapshotAllocationGroupState(TARGET, paused, spec, scope == PatchState.ORIGINAL, SNAP);
          check(scope == state && (state == PatchState.PATCHED) == snapshot, "paused snapshots");
        }
        reject(raw, m -> call(m, "getIndicator").name = "foreign");
        reject(raw, m -> call(m, "\u00d500000").name = "foreign");
        reject(raw, m -> call(m, "setContainingLocation").itf = false);
        reject(canonical, m -> call(m, "advanceEvenIfPaused").name = "foreign");
        reject(canonical, m -> m.instructions.insert(call(m, "getMemoryWithoutUpdate"), new InsnNode(NOP)));
        reject(both, m -> call(m, "set").name = "clear");
        reject(both, m -> {
          var branch = (JumpInsnNode) nextMeaningful(only(calls(m, -1, "java/util/BitSet", "get", null), ID));
          branch.label = ((JumpInsnNode) nextMeaningful(calls(m, -1, "java/util/Iterator", "hasNext", null).get(1))).label;
        });
        reject(isolated, m -> calls(m, -1, null, "isIdle", null).get(1).name = "foreign");
        reject(direct, m -> {
          for (var n : m.instructions) if (n instanceof LdcInsnNode l && Float.valueOf(36000000f).equals(l.cst))
            l.cst = 1f;
        });
        reject(direct, m -> {
          var light = only(calls(m, -1, "java/util/BitSet", "get", null), ID);
          ((JumpInsnNode) nextMeaningful(light)).setOpcode(IFEQ);
        });
        for (String name : List.of("borrow", "skipPausedCallback", "release"))
          reject(both, m -> call(m, name).name = "foreign");
        var before = loop(raw);
        cases(before, loop(direct));
        cases(before, loop(ns.toNative(both)));
        System.out.println("OK distant point updates " + path);
      }
    }
  }

  private static byte[] apply(byte[] input, String expected, String... ids) {
    var envelope = new StructuralPatchEnvelope(CONFIG);
    var state = new StructuralPatchEnvelope.TransformState(TARGET, input,
        PresentationStructuralContract.inspect(TARGET, input, CONFIG));
    for (var id : ids) {
      System.clearProperty(STATUS + id);
      if (id.equals(ID)) envelope.apply(state, ID, true, patch);
      else envelope.apply(state, SNAP, true, new CampaignSnapshotReuse());
    }
    check(!state.compositionFailed && envelope.validateFinalComposition(state), "composition");
    envelope.finalizeAppliedPatches(state);
    for (var id : ids) check(expected.equals(System.getProperty(STATUS + id)), id + " expected " + expected);
    check(state.changed == expected.equals("APPLIED") && (state.changed || state.bytes == input), expected);
    return state.bytes;
  }

  private static MethodNode method(ClassNode n) {
    return only(n.methods.stream().filter(m -> m.name.equals("advanceEvenIfPaused")).toList(), ID);
  }

  private static MethodInsnNode call(MethodNode m, String name) {
    return only(calls(m, -1, null, name, null), name);
  }

  private static void reject(byte[] input, Consumer<MethodNode> change) {
    var node = readClass(input);
    change.accept(method(node));
    apply(writeClass(node), "SKIPPED_STRUCTURAL", ID);
  }

  // Verify against the matching native hierarchy without initializing any game classes.
  private static void verifyJvm(Path core, byte[] output) throws Exception {
    URL[] urls = {core.resolve("starfarer_obf.jar").toUri().toURL(), core.resolve("starfarer.api.jar").toUri().toURL(),
        core.resolve("fs.common_obf.jar").toUri().toURL(), core.resolve("fs.sound_obf.jar").toUri().toURL()};
    try (var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
      @Override
      protected Class<?> findClass(String name) throws ClassNotFoundException {
        if (!name.startsWith("com.fs.")) return getSystemClassLoader().loadClass(name);
        String owner = name.replace('.', '/');
        try (var in = getResourceAsStream(owner + ".class")) {
          if (in == null) throw new ClassNotFoundException(name);
          byte[] bytes = IllegalObfuscatedMemberNameRepair.repair(owner, owner.equals(TARGET) ? output : in.readAllBytes());
          return defineClass(name, bytes, 0, bytes.length);
        } catch (IOException e) {
          throw new ClassNotFoundException(name, e);
        }
      }
    }) {
      var location = loader.loadClass(TARGET.replace('/', '.'));
      location.getDeclaredMethods();
      var indicator = loader.loadClass((CAM + "CampaignEntity").replace('/', '.')).getMethod("getIndicator").getReturnType();
      for (var name : List.of("Object", "\u00f400000"))
        check(indicator.getMethod(name).getReturnType().getMethod("isIdle").getReturnType() == boolean.class, name);
    }
  }

  private static void check(boolean ok, String detail) {
    if (!ok) throw new AssertionError(detail);
  }

  // Execute the two actual loop bodies with their stack maps. Substitute only the game types.
  private static Method loop(byte[] bytes) throws Exception {
    var m = method(readClass(bytes));
    var start = previousMeaningful(calls(m, -1, "java/util/List", "iterator", null).get(0));
    var end = nextMeaningful(calls(m, -1, "java/util/Iterator", "hasNext", null).get(1));
    if (!calls(m, -1, null, "skipPausedCallback", null).isEmpty()) {
      end = call(m, "release");
      call(m, "skipPausedCallback").owner = "fixture/PointLoops";
    }
    var types = new HashMap<String, Class<?>>();
    types.put("com/fs/starfarer/api/Global", Engine.class);
    types.put(API + "SectorAPI", Engine.class);
    types.put(Type.getArgumentTypes(m.desc)[1].getInternalName(), Object.class);
    types.put(Type.getReturnType(call(m, "getIndicator").desc).getInternalName(), Indicator.class);
    types.put("com/fs/graphics/util/Fader", Fade.class);
    types.put(TARGET, Location.class);
    types.put(CAM + "Hyperspace", Hyper.class);
    types.put(CAM + "StarSystem", Star.class);
    types.put(CAM + "CampaignEngine", Engine.class);
    types.put(CAM + "fleet/CampaignFleet", Fleet.class);
    types.put(CAM + "CampaignEntity", Entity.class);
    types.put(CAM + "BaseCampaignEntity", Base.class);
    types.put(CAM + "JumpPoint", Jump.class);
    types.put(CAM + "NascentGravityWell", Well.class);
    types.put(API + "LocationAPI", Location.class);
    types.put(API + "SectorEntityToken", Entity.class);
    types.put(API + "PlanetAPI", Planet.class);
    types.put(API + "rules/MemoryAPI", Memory.class);
    var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
    writer.visit(V17, ACC_PUBLIC, "fixture/PointLoops", null, "java/lang/Object", null);
    String desc = "(" + Type.getDescriptor(Location.class) + "FLjava/lang/Object;Ljava/util/List;)V";
    var remapper = new Remapper(ASM9) {
          @Override public String map(String name) {
            return types.containsKey(name) ? Type.getInternalName(types.get(name)) : name;
          }
        };
    try (var in = StarsectorPrepatcherPointUpdates.class.getResourceAsStream("StarsectorPrepatcherPointUpdates.class")) {
      var skip = readClass(in.readAllBytes()).methods.stream()
          .filter(x -> x.name.equals("skipPausedCallback")).findFirst().orElseThrow();
      skip.accept(new MethodRemapper(writer.visitMethod(skip.access, skip.name, skip.desc, null, null), remapper));
    }
    var visitor = new MethodRemapper(writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", desc, null, null), remapper);
    visitor.visitCode();
    for (var n = start; n != end.getNext(); n = n.getNext()) n.accept(visitor);
    visitor.visitInsn(RETURN);
    visitor.visitMaxs(0, 0);
    visitor.visitEnd();
    writer.visitEnd();
    byte[] code = writer.toByteArray();
    return new ClassLoader() {
      Class<?> load() { return defineClass(null, code, 0, code.length); }
    }.load().getMethod("run", Location.class, float.class, Object.class, List.class);
  }

  private static final List<String> trace = new ArrayList<>();
  private static Engine engine;
  private static Location location;
  private static final Color DEFAULT = Color.WHITE;
  private static final float DT = 0.125f;

  public static class Location { public Color lightColor = DEFAULT; }
  public static class Hyper extends Location {}
  public static class Star extends Location { public Entity getCenter() { return null; } }
  public static class Engine {
    boolean paused;
    Location current = location;
    Fleet fleet = new Fleet();
    public static Engine getSector() { return engine; }
    public static boolean hasInstance() { return engine != null; }
    public static Engine getInstance() { return engine; }
    public Location getCurrentLocation() { return current; }
    public boolean isPaused() { return paused; }
    public Fleet getPlayerFleet() { return fleet; }
  }
  public static class Fleet {
    Location containing = location;
    Vector2f position = new Vector2f(300, -400);
    public Location getContainingLocation() { return containing; }
    public Vector2f getLocation() { return position; }
  }
  public interface Entity {
    Indicator getIndicator();
    void setContainingLocation(Location l);
    Memory getMemoryWithoutUpdate();
    void setLightSource(Entity source, Color color);
    void advanceEvenIfPaused(float dt);
    Entity getOrbitFocus();
  }
  public interface Planet extends Entity {
    boolean isStar();
    Color getLightColorOverrideIfStar();
  }
  public interface Memory { Object get(String key); }
  public record Fade(boolean isIdle) {}
  public static class Indicator {
    String id;
    boolean first = true, second = true;
    Runnable onAdvance = () -> {};
    public Fade Object() { return new Fade(first); }
    public Fade \u00f400000() { return new Fade(second); }
    public void \u00d500000(float dt) {
      check(dt == DT, "indicator time");
      trace.add(id + " advance");
      onAdvance.run();
    }
  }

  public static class Base implements Entity {
    final Indicator indicator = new Indicator();
    Vector2f position = new Vector2f(300, 5601);
    boolean override;
    Runnable callback = () -> {};
    Base(String id) { indicator.id = id; }
    public Vector2f getLocation() { return position; }
    public Indicator getIndicator() { event("indicator"); return indicator; }
    Location containing = location;
    public Location getContainingLocation() { return containing; }
    public void setContainingLocation(Location l) { check(l == location, "location"); containing = l; event("set"); }
    public Memory getMemoryWithoutUpdate() {
      event("memory");
      return key -> {
        event(key);
        if (!override) return null;
        return key.equals("$lightSourceOverride") ? this : Color.RED;
      };
    }
    public void setLightSource(Entity source, Color color) {
      check(source == (override ? this : null) && color == (override ? Color.RED : DEFAULT), "light");
      event("light");
    }
    public void advanceEvenIfPaused(float dt) {
      check(dt == DT, "entity time");
      event("callback");
      callback.run();
    }
    public Entity getOrbitFocus() { return null; }
    private void event(String name) { trace.add(indicator.id + " " + name); }
  }
  public static class Jump extends Base { Jump(String id) { super(id); } }
  public static class Well extends Base { Well(String id) { super(id); } }

  private enum Mode { ACTIVE, MID_PAUSE, MOVED, PAUSED, SYSTEM, SUBCLASS, OTHER, NO_ENGINE, NO_FLEET, WRONG_FLEET, NO_POSITION }

  private static List<String> run(Method loop, Mode mode) throws Exception {
    trace.clear();
    location = switch (mode) {
      case SUBCLASS -> new Hyper() {};
      case SYSTEM -> new Star();
      default -> new Hyper();
    };
    engine = new Engine();
    switch (mode) {
      case PAUSED -> engine.paused = true;
      case OTHER -> engine.current = new Hyper();
      case NO_ENGINE -> engine = null;
      case NO_FLEET -> engine.fleet = null;
      case WRONG_FLEET -> engine.fleet.containing = new Hyper();
      case NO_POSITION -> engine.fleet.position = null;
    }
    var jump = new Jump("jump");
    jump.override = true;
    var active = new Jump("first");
    active.indicator.first = false;
    var second = new Well("second");
    second.indicator.second = false;
    var boundary = new Well("edge");
    boundary.position.set(3900, 4400);
    boundary.override = true;
    var near = new Jump("near");
    near.position.set(300, 5599);
    var unknown = new Well("missing");
    unknown.position = null;
    var nan = new Jump("nan");
    nan.position.x = Float.NaN;
    var terrain = new Base("terrain");
    var well = new Well("well");
    if (mode == Mode.ACTIVE) {
      terrain.indicator.onAdvance = () -> engine.fleet.position.set(300, 5601);
      terrain.callback = () -> { well.position.set(300, -400); near.position.set(300, 9000); };
    }
    if (mode == Mode.MID_PAUSE) terrain.callback = () -> engine.paused = true;
    if (mode == Mode.MOVED) terrain.callback = () -> well.containing = new Hyper();
    var list = new ArrayList<Entity>(Arrays.asList(terrain, jump, null, boundary, near, active, second, unknown,
        nan, new Jump("subjump") {}, new Well("subwell") {}));
    for (int i = 0; i < 70; i++) list.add(new Base("other"));
    list.add(well);
    list.add(jump);
    loop.invoke(null, location, DT, null, list);
    return List.copyOf(trace);
  }

  private static void cases(Method before, Method after) throws Exception {
    for (var mode : Mode.values()) {
      var vanilla = run(before, mode);
      var expected = new ArrayList<>(vanilla);
      if (mode == Mode.ACTIVE || mode == Mode.MID_PAUSE || mode == Mode.MOVED) {
        for (String id : List.of("jump", "well", "first", "second")) {
          for (String event : List.of("memory", "$lightSourceOverride", "$lightColorOverride", "light"))
            expected.removeIf(s -> s.equals(id + " " + event));
        }
        expected.removeAll(List.of("jump advance", "well advance"));
        check(vanilla.size() - expected.size() == 23, "vanilla events");
        if (mode != Mode.MID_PAUSE) {
          for (String id : List.of("jump", "well", "first", "second")) {
            if (mode == Mode.MOVED && id.equals("well")) continue;
            expected.removeAll(List.of(id + " set", id + " callback"));
          }
        }
      }
      check(expected.equals(run(after, mode)), "event order or eligibility " + mode);
    }
  }
}
