package com.starsector.prepatcher.agent;

import java.io.*;
import java.util.*;
import java.util.function.Predicate;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Single-install role discovery. Scans game bytecode as data and never loads game classes. */
final class RoleDiscovery {
  static final String BASE = "com/fs/starfarer/", CAM = BASE + "campaign/", ENGINE = CAM + "CampaignEngine";
  static final String INTEL = BASE + "api/campaign/comm/IntelInfoPlugin";
  record Binding(String owner, String name, String desc) {
    Binding(ClassNode c, MethodNode m) {
      this(c.name, m.name, m.desc);
    }
    Binding(ClassNode c) {
      this(c.name, "", "");
    }
    String[] parts() {
      return new String[]{owner, name, desc};
    }
  }
  static final String JAR = "starfarer_obf.jar";
  // A # stands for one native JVM internal name. Empty descriptors denote class roles.
  record Role(String id, String descriptor, String parent) {
    Role(String id, String descriptor) {
      this(id, descriptor, null);
    }
    boolean accepts(String[] value) {
      if (value.length != 3 || !internal(value[0])) return false;
      if (descriptor.isEmpty()) return value[1].isEmpty() && value[2].isEmpty();
      // Raw game member dots stay intact. The incoming-byte repair stage owns normalization.
      if (value[1].isEmpty()
          || value[1].codePoints().anyMatch(c -> Character.isISOControl(c) || "/;[<>()".indexOf(c) >= 0))
        return false;
      int k = descriptor.indexOf('#');
      if (k < 0) return descriptor.equals(value[2]);
      String desc = value[2];
      int end = desc.length() - descriptor.length() + k + 1;
      return end > k && desc.startsWith(descriptor.substring(0, k)) && desc.endsWith(descriptor.substring(k + 1))
          && internal(desc.substring(k, end));
    }
    private static boolean internal(String s) {
      return !s.isEmpty() && !s.startsWith("/") && !s.endsWith("/") && !s.contains("//")
          && s.codePoints().noneMatch(c -> Character.isISOControl(c) || ".;[<>()".indexOf(c) >= 0);
    }
  }
  static final List<Role> ROLES = List.of(new Role("campaign.state.advance", "(FL#;)V"),
      new Role("campaign.advance", "(FL#;)V", "campaign.state.advance"),

      new Role("industry.dialog", ""), new Role("industry.dismiss", "(L#;I)V", "industry.dialog"),

      new Role("map.arrows.draw", "(FF)V"), new Role("map.arrows", "", "map.arrows.draw"), new Role("map.course", ""),
      new Role("map.input", ""),
      new Role("map.input.hit", "(FFF)Lcom/fs/starfarer/api/campaign/SectorEntityToken;", "map.input"),
      new Role("map.input.location", "(L#;)V", "map.input"), new Role("map.render", ""),
      new Role("map.render.draw", "(FZ)V", "map.render"), new Role("map.render.grid", "(F)V", "map.render"),
      new Role("progress.input.tick", "(Z)V"), new Role("progress.input", "", "progress.input.tick"),
      new Role("progress.output.tick", "(Z)V"), new Role("progress.output", "", "progress.output.tick"),
      new Role("save.serialize", "(L#;JZ)Ljava/lang/String;"), new Role("selection.advance", "(F)V"),
      new Role("sensor.advance", "(F)V")

  );
  private final Map<String, List<Binding>> candidates = new TreeMap<>();
  final Map<String, byte[]> raw = new HashMap<>();
  private final Map<String, ClassNode> classes = new HashMap<>();
  private void found(String role, Binding value) {
    candidates.computeIfAbsent(role, k -> new ArrayList<>()).add(value);
  }
  private Binding require(String role) {
    var options = candidates.get(role);
    return options != null && options.size() == 1 ? options.get(0) : null;
  }
  // Each non-fixed class matcher in scan() requires at least one of these UTF8 constants,
  // or an InputStream/OutputStream superclass. Inspect every class, including duplicates.
  private static final Set<String> FIXED = Set.of(ENGINE, CAM + "fleet/CampaignFleet", CAM + "BaseCampaignEntity",
      CAM + "CampaignState", CAM + "save/CampaignGameManager");
  private static final List<String> ANCHORS =
      List.of("getArrowData", "getIntelIconEntity", "layInCourseForNextStep", "fromMap", "computeShutdownRefund");
  private final Map<String, Set<String>> index = new HashMap<>();
  private final Map<Integer, List<String>> byLength = new HashMap<>();
  RoleDiscovery() {
    for (var group : List.of(ANCHORS, UiBindings.ANCHORS)) for (String text : group) {
      index.put(text, new TreeSet<>());
      byLength.computeIfAbsent(text.length(), k -> new ArrayList<>()).add(text);
    }
  }
  // Match ASCII constants without allocating a String for every constant pool entry.
  private boolean indexConstants(ClassReader reader, byte[] bytes, String name) {
    boolean eligible = false;
    for (int i = 1; i < reader.getItemCount(); i++) {
      int p = reader.getItem(i);
      if (p == 0 || bytes[p - 1] != 1) continue;
      int len = reader.readUnsignedShort(p);
      var choices = byLength.get(len);
      if (choices == null) continue;
      for (String text : choices) if (bytes[p + 2] == text.charAt(0)) {
        int k = 1;
        while (k < len && bytes[p + 2 + k] == text.charAt(k)) k++;
        if (k == len) {
          index.get(text).add(name);
          if (ANCHORS.contains(text)) eligible = true;
        }
      }
    }
    return eligible;
  }
  Set<String> containing(String text) {
    return Objects.requireNonNull(index.get(text), "Unindexed constant " + text);
  }
  private ClassNode add(ClassReader reader) {
    ClassNode c = new ClassNode();
    reader.accept(c, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    classes.put(c.name, c);
    return c;
  }
  ClassNode lookup(String owner) {
    if (classes.containsKey(owner)) return classes.get(owner);
    byte[] bytes = raw.get(owner);
    return bytes == null ? null : add(new ClassReader(bytes));
  }
  private void indexClass(String resource, byte[] bytes) throws IOException {
    ClassReader reader = new ClassReader(bytes);
    String name = reader.getClassName();
    if (!resource.equals(name + ".class")) throw new IOException("Wrong game class for " + resource);
    if (raw.putIfAbsent(name, bytes) != null) throw new IOException("AMBIGUOUS class " + name);
    if (indexConstants(reader, bytes, name) || FIXED.contains(name)
        || "java/io/InputStream".equals(reader.getSuperName()) || "java/io/OutputStream".equals(reader.getSuperName()))
      add(reader);
  }

  void index(BindingSources sources) throws IOException {
    for (var e : sources.preceding().entrySet()) indexClass(e.getKey(), e.getValue());
    try (var jar = new java.util.zip.ZipInputStream(new ByteArrayInputStream(sources.game()))) {
      byte[] buf = new byte[16384];
      for (var entry = jar.getNextEntry(); entry != null; entry = jar.getNextEntry()) {
        if (!entry.getName().endsWith(".class") || sources.preceding().containsKey(entry.getName())) continue;
        int len = 0, n;
        while ((n = jar.read(buf, len, buf.length - len)) >= 0) {
          len += n;
          if (len > 2 * 1024 * 1024) throw new IOException("Oversized game class " + entry.getName());
          if (len == buf.length) buf = Arrays.copyOf(buf, Math.multiplyExact(len, 2));
        }
        indexClass(entry.getName(), Arrays.copyOf(buf, len));
      }
    }
    if (raw.isEmpty()) throw new IOException("Empty or invalid " + JAR);
    for (String id : List.of(CAM + "fleet/CampaignFleet", CAM + "BaseCampaignEntity")) {
      ClassNode c = classes.get(id);
      if (c != null) for (var field : c.fields)
        if (field.name.equals("sensorRangeIndicator") || field.name.equals("selectionIndicator"))
          lookup(Type.getType(field.desc).getInternalName());
    }
  }
  static int count(MethodNode m, Predicate<AbstractInsnNode> p) {
    int n = 0;
    for (AbstractInsnNode i : m.instructions) if (p.test(i)) n++;
    return n;
  }
  static int calls(MethodNode m, String owner, String name, String desc) {
    return count(m,
        i -> i instanceof MethodInsnNode x && owner.equals(x.owner) && name.equals(x.name) && desc.equals(x.desc));
  }
  private static boolean var(AbstractInsnNode n, int op, int slot) {
    return n instanceof VarInsnNode v && v.getOpcode() == op && v.var == slot;
  }
  private static List<AbstractInsnNode> code(MethodNode m) {
    return Arrays.stream(m.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
  }
  private void matchIndicator(ClassNode c, MethodNode m, String field, String role) {
    if (!m.name.equals("advance") || !m.desc.equals("(F)V")) return;
    var a = code(m);
    for (int i = 3; i < a.size(); i++) {
      if (!var(a.get(i - 3), ALOAD, 0) || !var(a.get(i - 1), FLOAD, 1)) continue;
      if (!(a.get(i - 2) instanceof FieldInsnNode f) || f.getOpcode() != GETFIELD || !field.equals(f.name)
          || !c.name.equals(f.owner))
        continue;
      if (!(a.get(i) instanceof MethodInsnNode call) || call.getOpcode() != INVOKEVIRTUAL || !"(F)V".equals(call.desc)
          || !f.desc.equals("L" + call.owner + ";"))
        continue;
      ClassNode target = classes.get(call.owner);
      if (target == null || c.fields.stream().noneMatch(k -> k.name.equals(f.name) && k.desc.equals(f.desc))) continue;
      for (MethodNode dest : target.methods)
        if (dest.name.equals(call.name) && dest.desc.equals(call.desc) && (dest.access & ACC_STATIC) == 0)
          found(role, new Binding(target, dest));
    }
  }
  private void scan(ClassNode c) {
    Set<String> names = new HashSet<>(), strings = new HashSet<>();
    for (MethodNode m : c.methods) {
      names.add(m.name);
      for (AbstractInsnNode n : m.instructions)
        if (n instanceof LdcInsnNode x && x.cst instanceof String text) strings.add(text);
      if (c.name.equals(CAM + "fleet/CampaignFleet")) matchIndicator(c, m, "sensorRangeIndicator", "sensor.advance");
      if (c.name.equals(CAM + "BaseCampaignEntity")) matchIndicator(c, m, "selectionIndicator", "selection.advance");
      if (c.name.equals(CAM + "CampaignState") && m.name.equals("advance") && m.desc.matches("\\(FL[^;]+;\\)V")
          && calls(m, ENGINE, "advance", m.desc) == 1 && calls(m, ENGINE, "setFastForwardIteration", "(Z)V") == 3)
        found("campaign.state.advance", new Binding(c, m));
      if (c.name.equals(CAM + "save/CampaignGameManager") && m.desc.matches("\\(L[^;]+;JZ\\)Ljava/lang/String;"))
        found("save.serialize", new Binding(c, m));
      if (m.desc.equals("(Z)V")
          && ("java/io/InputStream".equals(c.superName) || "java/io/OutputStream".equals(c.superName))
          && count(m, i -> i instanceof LdcInsnNode k && Float.valueOf(1f / 60f).equals(k.cst)) == 1)
        found(c.superName.equals("java/io/InputStream") ? "progress.input.tick" : "progress.output.tick",
            new Binding(c, m));
      if (m.desc.equals("(FF)V")
          && calls(m, INTEL, "getArrowData", "(Lcom/fs/starfarer/api/ui/SectorMapAPI;)Ljava/util/List;") == 1)
        found("map.arrows.draw", new Binding(c, m));
    }
    if (names.containsAll(Set.of("renderStuff", "getIntelIconEntity", "updateSystemNebulas")))
      found("map.render", new Binding(c));
    if (names.containsAll(Set.of("getLastLegDistance", "getNextStep", "layInCourseForNextStep")))
      found("map.course", new Binding(c));
    if (names.containsAll(Set.of("preProcessInput", "showTooltip", "hideTooltip")) && strings.contains("fromMap"))
      found("map.input", new Binding(c));
    if (names.containsAll(Set.of("computeShutdownRefund", "showDialog"))) found("industry.dialog", new Binding(c));
  }
  private void ownerOf(String role, String methodRole) {
    Binding m = require(methodRole);
    if (m != null) found(role, new Binding(classes.get(m.owner)));
  }
  static boolean grid(ClassNode c, MethodNode m) {
    var a = code(m);
    int bounds = 0, steps = 0;
    for (int i = 1; i < a.size(); i++) if (a.get(i) instanceof LdcInsnNode x && Float.valueOf(2000f).equals(x.cst)) {
      if (i + 3 < a.size() && a.get(i - 1).getOpcode() == FLOAD && a.get(i + 1).getOpcode() == FDIV
          && a.get(i + 2).getOpcode() == F2I && a.get(i + 3).getOpcode() == ISTORE)
        bounds++;
      if (i + 4 < a.size() && var(a.get(i + 1), ALOAD, 0) && a.get(i + 2) instanceof FieldInsnNode f
          && f.getOpcode() == GETFIELD && c.name.equals(f.owner) && f.desc.equals("F")
          && a.get(i + 3).getOpcode() == FMUL && a.get(i + 4).getOpcode() == FSTORE)
        steps++;
    }
    return bounds == 4 && steps == 1;
  }
  private void dependentMethods() {
    String token = "L" + BASE + "api/campaign/SectorEntityToken;";
    String intelLocation = "(L" + BASE + "api/ui/SectorMapAPI;)" + token;
    Binding input = require("map.input");
    if (input != null) {
      ClassNode c = classes.get(input.owner);
      for (MethodNode m : c.methods) {
        if (m.desc.equals("(FFF)" + token)
            && calls(m, "java/util/ArrayList", "<init>", "(Ljava/util/Collection;)V") == 1
            && calls(m, "org/lwjgl/util/vector/Vector2f", "<init>", "(FF)V") == 1)
          found("map.input.hit", new Binding(c, m));
        if (calls(m, INTEL, "getMapLocation", intelLocation) == 1) found("map.input.location", new Binding(c, m));
      }
    }
    Binding render = require("map.render");
    if (render != null) {
      ClassNode c = classes.get(render.owner);
      for (MethodNode m : c.methods) {
        if (m.desc.equals("(F)V") && calls(m, c.name, "isStarscapeMode", "()Z") == 1 && grid(c, m))
          found("map.render.grid", new Binding(c, m));
        if (m.name.equals("renderStuff")) found("map.render.draw", new Binding(c, m));
      }
    }
    Binding dialog = require("industry.dialog");
    if (dialog != null) {
      ClassNode c = classes.get(dialog.owner);
      for (MethodNode m : c.methods) if (m.name.equals("dialogDismissed") && m.desc.equals("(L" + c.superName + ";I)V")
          && calls(m, BASE + "api/campaign/econ/Industry", "startUpgrading", "()V") == 1)
        found("industry.dismiss", new Binding(c, m));
    }
  }
  Map<String, String[]> resolve(Map<String, String> issues) {
    for (ClassNode c : classes.values()) scan(c);
    ownerOf("progress.input", "progress.input.tick");
    ownerOf("progress.output", "progress.output.tick");

    ownerOf("map.arrows", "map.arrows.draw");
    Binding state = require("campaign.state.advance");
    ClassNode engine = classes.get(ENGINE);
    if (state != null && engine != null) for (MethodNode m : engine.methods)
      if (m.name.equals("advance") && m.desc.equals(state.desc)) found("campaign.advance", new Binding(engine, m));
    dependentMethods();
    Map<String, String[]> good = new TreeMap<>();
    for (Role r : ROLES) {
      List<Binding> options = candidates.getOrDefault(r.id, List.of());
      if (r.parent != null && !good.containsKey(r.parent)) issues.put(r.id, "DEPENDENCY " + r.parent);
      else if (options.isEmpty()) issues.put(r.id, "NO_MATCH");
      else if (options.size() > 1) issues.put(r.id, "AMBIGUOUS " + options.size());
      else if (!r.accepts(options.get(0).parts())) issues.put(r.id, "INVALID_SHAPE");
      else good.put(r.id, options.get(0).parts());
    }
    return good;
  }
}
