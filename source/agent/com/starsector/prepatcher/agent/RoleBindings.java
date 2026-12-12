package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.RoleDiscovery.BASE;
import static com.starsector.prepatcher.agent.RoleDiscovery.CAM;
import static com.starsector.prepatcher.agent.RoleDiscovery.ENGINE;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;

/** Local bindings between the matchers' internal labels and one installation. No game classes are loaded. */
public final class RoleBindings {
  private static volatile Set<String> unavailable = Set.of();
  public static boolean available(String id) {
    return !unavailable.contains(id);
  }
  void publish() {
    unavailable = Set.copyOf(issues.keySet());
  }
  static final String ARROWS =
      "com/fs/starfarer/coreui/oOOO/OoooOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOO";
  private static final String MAP = BASE + "coreui/oOOO/", INPUT = BASE + "util/oOOO/new";
  private static final String SENSOR = CAM + "E", SELECTION = CAM + "ui/k", SAVE = CAM + "save/CampaignGameManager";
  private static final String STREAM_IN = BASE + "util/void", STREAM_OUT = BASE + "util/do";
  private final Map<String, String> labels = new TreeMap<>();
  private final Set<String> reserved = new TreeSet<>();
  final Map<String, String> issues = new TreeMap<>();
  private Map<String, String[]> roles = Map.of();
  private RoleDiscovery scan;
  private List<String> rows;
  final String starfield;

  RoleBindings(List<String> rows, Map<String, String> issues, String starfield) {
    this.starfield = starfield;
    this.rows = List.copyOf(rows);
    this.issues.putAll(issues);
    for (String row : rows) if (row.startsWith("C\t")) {
      int p = row.lastIndexOf('\t');
      labels.put(row.substring(0, p), row.substring(p + 1));
    }
  }

  private RoleBindings(BindingSources bytes) throws IOException {
    scan = new RoleDiscovery();
    scan.index(bytes);
    var receiver = StarfieldBinding.resolve(scan.raw::get);
    starfield = receiver.plan;
    if (starfield == null) missing("starfield", receiver.reason);
    roles = scan.resolve(issues);
    common();
    OtherBindings.discover(this);
    UiBindings.discover(this);
    rows = finish();
    scan = null;
  }

  static RoleBindings discover(BindingSources input) throws IOException {
    return new RoleBindings(input);
  }
  static RoleBindings discover(byte[] input) throws IOException {
    return discover(new BindingSources(input, Map.of()));
  }
  static RoleBindings discover(Path core) throws IOException {
    return discover(Files.readAllBytes(core.resolve(RoleDiscovery.JAR)));
  }
  List<String> rows() {
    return rows;
  }
  String[] role(String id) {
    return roles.get(id);
  }
  Set<String> containing(String anchor) {
    return scan.containing(anchor);
  }
  ClassNode node(String nativeName) {
    return scan.lookup(nativeName);
  }
  String nativeName(String label) {
    return labels.getOrDefault("C\t" + label, label);
  }
  void missing(String id, String detail) {
    issues.put(id, Objects.toString(detail, "NO_MATCH"));
  }
  void group(String id, Runnable discovery) {
    Map<String, String> before = new TreeMap<>(labels);
    try {
      discovery.run();
      if (!issues.containsKey(id)) return;
    } catch (RuntimeException e) {
      missing(id, e.getMessage());
    }
    labels.clear();
    labels.putAll(before);
  }
  void reserveClass(String name) {
    reserved.add("C\t" + name);
  }
  void reserveMethod(String owner, String name, String desc) {
    reserved.add(key("M", owner, name, desc));
  }
  void reserveField(String owner, String name, String desc) {
    reserved.add(key("F", owner, name, desc));
  }
  private static String key(String kind, String owner, String name, String desc) {
    return kind + "\t" + owner + "\t" + name + "\t" + desc;
  }
  private void bind(String id, String key, String value) {
    reserved.add(key);
    if (value == null || value.isEmpty()) throw new IllegalArgumentException("Absent binding " + id);
    String old = labels.get(key);
    if (old != null && !old.equals(value)) throw new IllegalStateException("Conflicting binding " + id + " " + key);
    labels.put(key, value);
  }
  void bindClass(String id, String label, String name) {
    bind(id, "C\t" + label, name);
  }
  void bindMethod(String id, String owner, String name, String desc, String actual) {
    bind(id, key("M", owner, name, desc), actual);
  }
  void bindField(String id, String owner, String name, String desc, String actual) {
    bind(id, key("F", owner, name, desc), actual);
  }

  private void owner(String id, String label) {
    reserveClass(label);
    if (role(id) != null) bindClass(id, label, role(id)[0]);
  }
  private void method(String id, String owner, String label, String desc) {
    reserveMethod(owner, label, desc);
    if (role(id) != null) bindMethod(id, owner, label, desc, role(id)[1]);
  }
  private void argument(String id, String label, int index) {
    reserveClass(label);
    if (role(id) != null) bindClass(id, label, Type.getArgumentTypes(role(id)[2])[index].getInternalName());
  }
  private void common() {
    owner("map.render", MAP + "H");
    owner("map.input", MAP + "A");
    owner("map.arrows", ARROWS);
    owner("map.course", MAP + "V");
    owner("progress.input", STREAM_IN);
    owner("progress.output", STREAM_OUT);
    owner("industry.dialog", CAM + "ui/marketinfo/b");
    argument("industry.dismiss", BASE + "ui/public", 0);
    argument("campaign.advance", INPUT, 1);
    argument("save.serialize", ENGINE + "$o", 0);
    owner("sensor.advance", SENSOR);
    owner("selection.advance", SELECTION);
    method("sensor.advance", SENSOR, "\u00d200000", "(F)V");
    method("selection.advance", SELECTION, "new", "(F)V");
    method("save.serialize", SAVE, "super", "(L" + ENGINE + "$o;JZ)Ljava/lang/String;");
    method("progress.input.tick", STREAM_IN, "o00000", "(Z)V");
    method("progress.output.tick", STREAM_OUT, "o00000", "(Z)V");
    method("map.arrows.draw", ARROWS, "o00000", "(FF)V");
    method("map.input.hit", MAP + "A", "for", "(FFF)L" + BASE + "api/campaign/SectorEntityToken;");
    method("map.input.location", MAP + "A", "o00000", "(L" + INPUT + ";)V");
    method("map.render.grid", MAP + "H", "\u00d800000", "(F)V");
  }

  static String inverseKey(String key, String target) {
    String[] parts = key.split("\t", -1);
    if (parts[0].equals("C")) return "C\t" + target;
    return key(parts[0], parts[1], target, parts[3]);
  }
  private List<String> finish() throws IOException {
    Set<String> incoming = new HashSet<>();
    for (var e : labels.entrySet()) if (!incoming.add(inverseKey(e.getKey(), e.getValue())))
      throw new IOException("Non-bijective native role " + e.getKey());
    // Unpaired native names equal to a reserved label must not appear as a match or be
    // translated into some other symbol on output. Keep them in a private reversible slot.
    int alias = 0;
    for (String key : reserved) {
      if (incoming.contains(key)) continue;
      String[] p = key.split("\t", -1);
      if (p[0].equals("C")) {
        if (scan.raw.containsKey(p[1])) labels.put("C\tspp/unmapped/native/" + p[1], p[1]);
      } else {
        labels.put(key(p[0], p[1], "spp$native$" + (++alias), p[3]), p[2]);
      }
    }
    return labels.entrySet().stream().map(e -> e.getKey() + "\t" + e.getValue()).toList();
  }

  public static void main(String[] args) throws IOException {
    if (args.length != 2) throw new IllegalArgumentException("Usage: RoleBindings <core-dir> <out.tsv>");
    var result = discover(Path.of(args[0]));
    Files.write(Path.of(args[1]), result.rows());
    System.out.println("Native binding rows=" + result.rows().size() + " unavailable=" + result.issues);
  }
}
