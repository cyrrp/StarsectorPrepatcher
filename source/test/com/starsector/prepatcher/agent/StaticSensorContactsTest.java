package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.campaign.StaticSensorContacts.TARGET;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.campaign.StaticSensorContacts;
import com.starsector.prepatcher.agent.presentation.FastForwardPresentationTransformer;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import java.awt.Color;
import java.lang.reflect.Field;
import java.util.*;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.*;

/** Run the manager's actual control flow with deterministic game services and real faders. */
public final class StaticSensorContactsTest extends ClassLoader {
  private static final String ID = "staticSensorContacts";
  private static final String CAM = "com/fs/starfarer/campaign/";
  private static final String ENTITY = CAM + "BaseCampaignEntity";
  private static final String JUMP = CAM + "JumpPoint";
  private static final String WELL = CAM + "NascentGravityWell";
  private static final String IND = TARGET + "$SensorContactIndicator";
  private static final String SELF = Type.getInternalName(StaticSensorContactsTest.class);
  private static final PrepatcherConfig CONFIG = PrepatcherConfig.load(null);

  public static void main(String[] args) throws Exception {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    for (String file : args) {
      try (var jar = new JarFile(file)) {
        byte[] raw = jar.getInputStream(jar.getJarEntry(TARGET + ".class")).readAllBytes();
        var pre = new FastForwardPresentationTransformer(CONFIG);
        for (boolean wrapped : new boolean[]{false, true}) {
          byte[] input = wrapped ? Objects.requireNonNull(pre.transformBytesForTest(TARGET, raw)) : raw;
          byte[] patched = apply(input, "APPLIED");
          apply(patched, "ALREADY_APPLIED");
          verifyClass(patched);
          if (wrapped) require(pre.transformBytesForTest(TARGET, patched) == null, "presentation repeat");
          compare(input, patched, wrapped);
          if (!wrapped) damage(raw, patched);
        }
        System.out.println("OK static sensor contacts " + file);
      }
    }
  }

  private static byte[] apply(byte[] input, String expected) {
    var envelope = new StructuralPatchEnvelope(CONFIG);
    var state = new StructuralPatchEnvelope.TransformState(TARGET, input,
        PresentationStructuralContract.inspect(TARGET, input, CONFIG));
    String status = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + "." + ID;
    System.clearProperty(status);
    envelope.apply(state, ID, true, new StaticSensorContacts());
    require(envelope.validateFinalComposition(state), "composition");
    envelope.finalizeAppliedPatches(state);
    require(expected.equals(System.getProperty(status)) && expected.equals("APPLIED") == state.changed
        && (state.changed || input == state.bytes), "expected " + expected + ", got " + System.getProperty(status));
    return state.bytes;
  }

  private static void reject(byte[] input, Consumer<MethodNode> edit) {
    var node = readClass(input);
    edit.accept(requireMethod(node, "advance", "(F)V"));
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
  }

  private static void damage(byte[] input, byte[] patched) {
    var markerOnly = readClass(input);
    addPatchMarker(markerOnly, ID);
    apply(writeClass(markerOnly), "SKIPPED_STRUCTURAL");
    var missingMarker = readClass(patched);
    missingMarker.fields.removeIf(f -> f.name.equals(PATCH_MARKER_PREFIX + ID));
    apply(writeClass(missingMarker), "SKIPPED_STRUCTURAL");
    apply(writeClass(readClassExpanded(patched)), "ALREADY_APPLIED");
    var renamed = readClass(input);
    var advance = requireMethod(renamed, "advance", "(F)V");
    ((LdcInsnNode) firstExecutable(advance)).cst = "unrelated instrumentation";
    var result = readClass(apply(writeClass(renamed), "APPLIED"));
    requireString(firstExecutable(requireMethod(result, "advance", "(F)V")), "unrelated instrumentation", ID);
    for (byte[] bytes : List.of(input, patched)) {
      reject(bytes,
          m -> fields(m, PUTFIELD, TARGET, "sinceLastLostSightPing", "F").get(0).name = "sinceLastNoticedPing");
      reject(bytes, m -> calls(m, INVOKEVIRTUAL, ENTITY, "isVisibleToPlayerFleet", "()Z").get(0).name = "wrong");
      reject(bytes, m -> calls(m, INVOKEVIRTUAL, "java/awt/Color", "getAlpha", "()I").get(0).name = "getRed");
      reject(bytes, m -> {
        var discovery = calls(m, INVOKEVIRTUAL, ENTITY, "isDiscoverable", "()Z");
        requireJump(nextMeaningful(discovery.get(discovery.size() - 1)), IFEQ, ID).setOpcode(IFNE);
      });
    }
    for (String type : List.of(JUMP, WELL)) {
      reject(patched, m -> {
        for (var p : m.instructions) {
          if (p instanceof LdcInsnNode c && Type.getObjectType(type).equals(c.cst)) c.cst = Type.getObjectType(ENTITY);
        }
      });
    }
    reject(patched, m -> fields(m, GETFIELD, TARGET, "prevLevel", null).get(0).name = "other");
    reject(patched, m -> {
      var first = previousMeaningful(fields(m, GETFIELD, TARGET, "prevLevel", null).get(0));
      ((FrameNode) first.getPrevious()).local.set(1, INTEGER);
    });
    for (String name : List.of("hasSensorProfile", "isDiscoverable")) {
      reject(patched, m -> requireJump(nextMeaningful(calls(m, INVOKEVIRTUAL, ENTITY, name, "()Z").get(0)), IFNE, ID)
          .setOpcode(IFEQ));
    }
    reject(patched, m -> calls(m, INVOKEVIRTUAL, null, "fadeIn", "()V").get(0).name = "fadeOut");
    reject(patched, m -> {
      var location = calls(m, INVOKEVIRTUAL, null, "getContainingLocation", null);
      requireJump(nextMeaningful(location.get(1)), IF_ACMPNE, ID).setOpcode(IF_ACMPEQ);
    });
    reject(patched, m -> {
      var empty = requireJump(nextMeaningful(fields(m, GETFIELD, TARGET, "sensorInds", null).get(0)), IFNULL, ID);
      empty.label = requireJump(previousMeaningful(empty.label), GOTO, ID).label;
    });
    // A switch in the contact loop must not route a non-null list into the shortcut.
    for (boolean table : new boolean[] {false, true}) {
      var damaged = readClass(patched);
      var m = requireMethod(damaged, "advance", "(F)V");
      var entry = requireJump(nextMeaningful(fields(m, GETFIELD, TARGET, "sensorInds", null).get(0)), IFNULL, ID);
      var loop = (JumpInsnNode) meaningfulInstructions(m).stream()
          .filter(i -> i.getOpcode() == GOTO).findFirst().orElseThrow();
      m.instructions.insertBefore(loop, new InsnNode(ICONST_0));
      m.instructions.set(loop, table ? new TableSwitchInsnNode(1, 1, entry.label, loop.label)
          : new LookupSwitchInsnNode(loop.label, new int[] {0}, new LabelNode[] {entry.label}));
      byte[] bytes = writeClass(damaged);
      verifyClass(bytes);
      new StaticSensorContactsTest().fixture(bytes).getDeclaredMethods();
      apply(bytes, "SKIPPED_STRUCTURAL");
    }
    reject(patched, m -> {
      var fade = calls(m, INVOKEVIRTUAL, null, "fadeIn", "()V").get(1);
      var prev = fields(m, GETFIELD, TARGET, "prevLevel", null).get(0);
      requireJump(nextMeaningful(fade), GOTO, ID).label = requireJump(nextMeaningful(prev), IFNONNULL, ID).label;
    });
  }

  private static void require(boolean ok, String detail) {
    if (!ok) throw new AssertionError(detail);
  }

  public enum Level {
    NONE, SENSOR_CONTACT, COMPOSITION_DETAILS, COMPOSITION_AND_FACTION_DETAILS
  }
  static StringBuilder log;
  static boolean finalStep;
  static Level reverse;
  static StringBuilder calls;
  static int alpha;

  static void getter(String which) {
    calls.append(which);
  }
  static class TestColor extends Color {
    TestColor() {
      super(255, 255, 255, alpha);
    }
    @Override
    public int getAlpha() {
      getter("A");
      return super.getAlpha();
    }
  }
  static void event(Object s) {
    log.append(s).append('|');
  }

  public static class Fade {
    public final String name;
    public float brightness;
    final com.fs.graphics.util.Fader real = new com.fs.graphics.util.Fader(1f, 0.2f, 0.2f);
    Fade(String name) {
      this.name = name;
    }
    public void fadeOut() {
      event(name + "-");
      real.fadeOut();
      brightness = 0;
    }
    public void fadeIn() {
      event(name + "+");
      real.fadeIn();
      brightness = 1;
    }
    public void forceIn() {
      event(name + "!");
      real.forceIn();
      brightness = 1;
    }
    public boolean isFadedIn() {
      event(name + "==1");
      return brightness == 1;
    }
    public boolean isFadedOut() {
      event(name + "==0");
      return brightness == 0;
    }
    public float getBrightness() {
      event(name + "?");
      return brightness;
    }
  }
  public static class Entity {
    boolean player, visible, hidden, current, discover, profile, despawn, render;
    Level level;
    StaticSensorContactsTest where = SERVICE;
    public StaticSensorContactsTest getContainingLocation() { return where; }
    final Fade sensor = new Fade("sensor"), contact = new Fade("contact");
    public boolean isPlayerFleet() {
      event("player");
      return player;
    }
    public boolean isVisibleToPlayerFleet() {
      event("visible");
      return visible;
    }
    public boolean isInCurrentLocation() {
      event("current");
      return current;
    }
    public boolean isHidden() {
      event("hidden");
      return hidden;
    }
    public boolean isDiscoverable() {
      event("discoverable");
      return discover;
    }
    public boolean hasSensorProfile() {
      event("profile");
      return profile;
    }
    public boolean isRenderCircleIndicator() {
      getter("R");
      return render;
    }
    public Level getVisibilityLevelToPlayerFleet() {
      event("level");
      return level;
    }
    public Fade getSensorFader() {
      event("getSensor");
      return sensor;
    }
    public Fade getSensorContactFader() {
      event("getContact");
      return contact;
    }
    public float getSensorProfile() { return 30; }
    public float getRadius() { return 20; }
    public StaticSensorContactsTest getLocation() {
      event("location");
      return SERVICE;
    }
    public StaticSensorContactsTest getVelocity() {
      event("velocity");
      return SERVICE;
    }
    public StaticSensorContactsTest getFaction() { return SERVICE; }
    public StaticSensorContactsTest getIndicator() {
      getter("I");
      return SERVICE;
    }
    public StaticSensorContactsTest getMemoryWithoutUpdate() {
      event("memory");
      return SERVICE;
    }
  }
  public static class Jump extends Entity {}
  public static class Well extends Entity {}
  public static class ChildJump extends Jump {}
  public static class ChildWell extends Well {}
  public static class Fleet extends Entity {
    public Level getVisibilityLevelTo(Entity target) {
      event("reverse");
      return reverse;
    }
    public boolean isDespawning() {
      event("despawn");
      return despawn;
    }
  }
  public static class Dot {
    public Fade fader = new Fade("dot");
    int age;
    public Dot(Object owner) {
      event("new");
    }
    public void advance(float amount) {
      event("advance" + Float.floatToRawIntBits(amount));
      age++;
    }
    public boolean isDone() {
      event("done?" + age);
      return age >= 2;
    }
  }
  public static void advanceSensorContactIndicator(Dot dot, float amount) {
    event("hook" + Float.floatToRawIntBits(amount));
    if (finalStep) dot.age++;
  }
  public static void begin(String name) {
    event("begin");
  }
  public static void end() {
    event("end");
  }
  static final StaticSensorContactsTest SERVICE = new StaticSensorContactsTest();
  public static StaticSensorContactsTest getInstance() { return SERVICE; }
  public static StaticSensorContactsTest getSector() { return SERVICE; }
  public StaticSensorContactsTest getGenericPlugins() { return SERVICE; }
  public Object pickPlugin(Class<?> kind, Object arg) {
    event("pick");
    return SERVICE;
  }
  public void discoverEntity(Entity e) {
    event("discover");
  }
  public static void reportDetectedEntity(Entity e, Level l) {
    event("report" + l);
  }
  public StaticSensorContactsTest addPing(Entity e, String kind, Color color) {
    event(kind);
    return SERVICE;
  }
  public static StaticSensorContactsTest playSound(String name, float a, float b, StaticSensorContactsTest pos,
      StaticSensorContactsTest vel) {
    event(name);
    return SERVICE;
  }
  static Fleet player = new Fleet();
  public Fleet getPlayerFleet() { return player; }
  public StaticSensorContactsTest getPlayerFaction() { return SERVICE; }
  public StaticSensorContactsTest getFaction(String id) {
    return SERVICE;
  }
  public StaticSensorContactsTest getSpec() { return SERVICE; }
  public Color getColor() { return Color.WHITE; }
  public Color indicatorColor() {
    getter("C");
    return new TestColor();
  }
  public Color getSecondaryUIColor() { return Color.GREEN; }
  public Color getBaseUIColor() { return Color.BLUE; }
  public int getSecondarySegments() { return 4; }
  public static Color baseColor = Color.BLACK;
  public static Color blend(Color a, Color b, float t) {
    return a;
  }
  public static Color tint(Color a, int alpha) {
    return a;
  }
  public void setIndicator(Color a, Color b, int count) {
    event("indicator" + count);
    event(a.getRGB());
    event(b.getRGB());
  }
  public int getInt(String key) {
    event(key);
    return 1;
  }
  public boolean contains(String key) {
    event(key);
    return false;
  }

  Class<?> fixture(byte[] bytes) {
    var n = readClass(bytes);
    n.methods.removeIf(m -> !m.name.equals("<init>") && !m.name.equals("advance"));
    n.innerClasses.clear();
    n.nestMembers = null;
    n.interfaces.clear();
    // Substitute external types at linkage only. Leave all manager instructions, real JDK
    // lists, float math, branch decisions, and field reads/writes in the method under test.
    for (var m : n.methods) for (var p : m.instructions) {
      if (p instanceof FieldInsnNode f && f.owner.startsWith("com/fs/starfarer/renderers/")
          && f.desc.equals("Ljava/awt/Color;"))
        f.name = "baseColor";
      if (!(p instanceof MethodInsnNode c)) continue;
      if (c.owner.startsWith("java/") || c.owner.equals(TARGET)) continue;
      if (c.itf) {
        c.itf = false;
        c.setOpcode(INVOKEVIRTUAL);
      }
      if (c.owner.equals(IND) && c.name.equals("<init>")) c.desc = "(Ljava/lang/Object;)V";
      if (c.owner.equals("com/fs/profiler/Profiler")) c.name = c.desc.equals("()V") ? "end" : "begin";
      if (c.owner.startsWith(CAM + "util/") && c.desc.equals("()Ljava/awt/Color;")) c.name = "indicatorColor";
      if (c.owner.startsWith(CAM + "util/") && c.desc.equals("(Ljava/awt/Color;Ljava/awt/Color;I)V"))
        c.name = "setIndicator";
      if (c.desc.endsWith(")Lsound/Sound;")) c.name = "playSound";
      if (c.desc.equals("(Ljava/awt/Color;Ljava/awt/Color;F)Ljava/awt/Color;")) c.name = "blend";
      if (c.owner.startsWith("com/fs/graphics/util/") && c.desc.contains(";I)")) c.name = "tint";
    }
    var w = new ClassWriter(0);
    n.accept(new ClassRemapper(w, new Remapper(ASM9) {
      public String map(String t) {
        if (t.startsWith("java/") || t.equals(TARGET)) return t;
        if (t.equals(JUMP)) return SELF + "$Jump";
        if (t.equals(WELL)) return SELF + "$Well";
        if (t.equals(ENTITY) || t.endsWith("/SectorEntityToken")) return SELF + "$Entity";
        if (t.equals(CAM + "fleet/CampaignFleet")) return SELF + "$Fleet";
        if (t.equals(IND)) return SELF + "$Dot";
        if (t.endsWith("$VisibilityLevel")) return SELF + "$Level";
        if (t.endsWith("/Fader")) return SELF + "$Fade";
        return SELF;
      }
    }));
    byte[] code = w.toByteArray();
    return defineClass(null, code, 0, code.length);
  }

  static Object field(Object manager, String name) throws Exception {
    Field f = manager.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(manager);
  }
  static List<String> scenario(Class<?> type, Entity e) throws Exception {
    var states = new ArrayList<String>();
    var manager = type.getConstructor(Entity.class).newInstance(e);
    var advance = type.getMethod("advance", float.class);
    var random = new Random(567);
    for (int i = 0; i < 512; i++) {
      log = new StringBuilder();
      calls = new StringBuilder();
      alpha = switch (i % 3) {
        case 0 -> 0;
        case 1 -> 1;
        default -> 255;
      };
      e.render = (i % 2) == 0;
      int flags = random.nextInt(256);
      e.player = (flags & 31) == 0;
      e.visible = (flags & 1) != 0;
      e.hidden = (flags & 6) == 6;
      e.current = (flags & 8) != 0;
      e.discover = (flags & 16) != 0;
      e.profile = (flags & 32) != 0;
      e.despawn = (flags & 64) != 0;
      finalStep = (flags & 128) != 0;
      e.level = Level.values()[random.nextInt(4)];
      reverse = Level.values()[random.nextInt(4)];
      float amount = switch (i % 5) {
        case 0 -> 0f;
        case 1 -> 1000f;
        case 2 -> 0.016f;
        case 3 -> 1001f;
        default -> 0.125f;
      };
      advance.invoke(manager, amount);
      event(field(manager, "prevLevel"));
      event(field(manager, "sinceLastNoticedPing"));
      event(field(manager, "sinceLastLostSightPing"));
      event(e.sensor.brightness);
      event(e.contact.brightness);
      var dots = (List<?>) field(manager, "sensorInds");
      if (dots == null) event("null");
      else for (var d : dots) event(((Dot) d).age);
      states.add(log.toString());
    }
    return states;
  }

  static void put(Object manager, String name, Object value) throws Exception {
    Field f = manager.getClass().getDeclaredField(name);
    f.setAccessible(true);
    f.set(manager, value);
  }

  static String state(Fade f) {
    return f.real.getState() + ":" + Float.floatToRawIntBits(f.real.getBrightness());
  }

  // Reuse a manager across discovery, contact cleanup and location changes.
  static List<String> sequence(Class<?> type, Class<? extends Entity> kind, boolean wrapped, boolean enabled)
      throws Exception {
    var e = kind.getConstructor().newInstance();
    var manager = type.getConstructor(Entity.class).newInstance(e);
    var advance = type.getMethod("advance", float.class);
    var results = new ArrayList<String>();
    var here = new StaticSensorContactsTest();
    var away = new StaticSensorContactsTest();
    boolean exact = kind == Jump.class || kind == Well.class;
    for (int i = 0; i < 256; i++) {
      log = new StringBuilder();
      calls = new StringBuilder();
      int k = i % 16;
      player = k == 3 ? null : new Fleet();
      if (player != null) player.where = here;
      e.where = k == 4 ? away : here;
      e.visible = player != null && player.where == e.where;
      e.current = i % 3 != 0;
      e.profile = k == 1 || k == 10 || k == 11;
      e.discover = k == 2;
      e.level = k == 10 ? Level.SENSOR_CONTACT : Level.COMPOSITION_AND_FACTION_DETAILS;
      e.render = !exact;
      alpha = (i / 16) % 2 == 0 ? 0 : 255;
      if (k == 0 || k == 12) {
        // Both a fully out and a partially faded-out state on return from Abyss.
        for (var fade : List.of(e.contact, e.sensor)) {
          fade.real.forceOut();
          if (k == 12) {
            fade.real.setBrightness(0.35f);
            fade.real.fadeOut();
          }
          fade.brightness = fade.real.getBrightness();
        }
      }
      if (k == 5) put(manager, "prevLevel", Level.NONE);
      if (k == 6) put(manager, "sensorInds", new LinkedList<>());
      if (k == 7) {
        var dot = new Dot(manager);
        dot.age = 1;
        put(manager, "sensorInds", new LinkedList<>(List.of(dot)));
      }
      finalStep = k != 7;
      boolean probe = enabled && exact && field(manager, "prevLevel") == null && field(manager, "sensorInds") == null;
      boolean eligible = exact && !e.profile && !e.discover && e.visible && field(manager, "prevLevel") == null
          && field(manager, "sensorInds") == null;
      float amount = switch (i % 4) {
        case 0 -> 0.016f;
        case 1 -> 0;
        case 2 -> 1001f;
        default -> 0.125f;
      };
      advance.invoke(manager, amount);
      String trace = log.toString();
      require(trace.contains("visible|") != (enabled && eligible), "guard " + kind + " " + i + " " + trace);
      if (eligible) {
        String fade = "getContact|contact+|getSensor|sensor+|end|";
        if (enabled)
          require(trace.equals("begin|profile|discoverable|" + fade) && calls.length() == 0, "fast effects " + trace);
        else {
          String prefix =
              "begin|player|visible|hidden|level|discoverable|" + "getContact|contact+|profile|getSensor|sensor==0|";
          require(trace.equals(prefix + "getSensor|sensor+|end|")
              || trace.equals(prefix + "current|getSensor|sensor+|end|"), "original effects " + trace);
          require(calls.toString().equals(alpha == 0 ? "ICA" : "ICAR"), "original colors");
        }
        trace = fade;
      } else {
        if (probe) {
          // Both guard reads are inherited field tests on the exact RC10 classes.
          String reads = e.profile ? "profile|" : "profile|discoverable|";
          String prefix = "begin|";
          require(trace.startsWith(prefix + reads + "player|"), "original path after checks " + trace);
          trace = prefix + trace.substring(prefix.length() + reads.length());
        }
        if (k == 2) require(trace.contains("pick|discover|reportCOMPOSITION_AND_FACTION_DETAILS|"), "discovery");
        if (k == 7 || (wrapped && k == 8)) require(trace.contains(wrapped ? "hook" : "advance"), "presentation");
        trace += calls;
      }
      for (var fade : List.of(e.contact, e.sensor)) {
        trace += state(fade);
        fade.real.advance(0.04f);
        trace += state(fade);
        fade.brightness = fade.real.getBrightness();
        if (k == 0 || k == 12) require(fade.brightness > 0 && fade.real.isFadingIn(), "fade recovery");
      }
      for (String name : List.of("prevLevel", "sinceLastNoticedPing", "sinceLastLostSightPing"))
        trace += "|" + field(manager, name);
      var dots = (List<?>) field(manager, "sensorInds");
      trace += dots == null ? "null" : "size" + dots.size();
      if (dots != null) for (var dot : dots) trace += "|" + ((Dot) dot).age;
      results.add(trace);
    }
    player = new Fleet();
    return results;
  }

  private static void compare(byte[] before, byte[] after, boolean wrapped) throws Exception {
    var a = new StaticSensorContactsTest().fixture(before);
    var b = new StaticSensorContactsTest().fixture(after);
    var all = new StringBuilder();
    for (boolean fleet : new boolean[]{false, true}) {
      var expected = scenario(a, fleet ? new Fleet() : new Entity());
      var actual = scenario(b, fleet ? new Fleet() : new Entity());
      require(expected.equals(actual), "effect mismatch fleet=" + fleet);
      all.append(expected);
    }
    for (var kind : List.of(Jump.class, Well.class, ChildJump.class, ChildWell.class)) {
      var expected = sequence(a, kind, wrapped, false);
      var actual = sequence(b, kind, wrapped, true);
      for (int i = 0; i < expected.size(); i++) {
        require(expected.get(i).equals(actual.get(i)), kind + " " + i + " " + expected.get(i) + " / " + actual.get(i));
      }
    }
    for (String event : List.of("noticed_player", "lost_sight_of_player", "new_sensor_contact",
        "lost_sight_of_by_player", "reportNONE", "discover|", "sensor!", "despawn|", wrapped ? "hook" : "advance",
        "done?2", "indicator8", "indicator4"))
      require(all.indexOf(event) >= 0, "untested " + event);
  }
}
