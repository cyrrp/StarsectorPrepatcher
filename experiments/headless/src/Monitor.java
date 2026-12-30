import java.lang.classfile.*;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/** Stop at a presentation entry instead of letting an accidental frame mutate the world. */
public final class Monitor implements ClassFileTransformer {
  private static final String COMBAT = "com/fs/starfarer/combat/CombatEngine";
  private static final String STATE = "com/fs/starfarer/combat/CombatState";
  private static final String CAMPAIGN = "com/fs/starfarer/campaign/CampaignEngine";
  private static final String SECTOR = "com/fs/starfarer/campaign/CampaignState";
  private static final String LOADER = "com/fs/starfarer/loading/ResourceLoaderState";
  private static final String SPRITE = "com/fs/graphics/Sprite";
  private static final ClassDesc HERE = ClassDesc.of("Monitor");
  private static final String VIEWPORT = "Lcom/fs/starfarer/api/combat/ViewportAPI;";
  private static final String VIEW_ONLY = "(" + VIEWPORT + ")V";
  private static final String COMBAT_LAYER = "(Lcom/fs/starfarer/api/combat/CombatEngineLayers;" + VIEWPORT + ")V";
  private static final String CAMPAIGN_LAYER =
      "(Lcom/fs/starfarer/api/campaign/CampaignEngineLayers;" + VIEWPORT + ")V";
  private static final byte[] VIEW_SUFFIX = "ViewportAPI;)V".getBytes(StandardCharsets.US_ASCII);
  private static final ConcurrentHashMap<String, Integer> counts = new ConcurrentHashMap<>();
  private static final java.util.Set<String> callbacks = ConcurrentHashMap.newKeySet();
  private static int tick, visual;
  static volatile Throwable failure;

  public static void onAdvance() {
    tick++;
  }

  public static void onVisual(String name) {
    visual++;
    var error = new IllegalStateException("Presentation attempted during " + probe.RunPhase.current + " in " + name);
    failure = error;
    throw error;
  }

  // The viewport descriptors all end this way in modified UTF-8. Avoid parsing every loaded
  // library class or using Class.forName on a partially defined mod or generated script.
  private static boolean hasViewport(byte[] bytes) {
    int n = VIEW_SUFFIX.length;
    for (int p = 0; p <= bytes.length - n; p++) {
      if (bytes[p] == 'V' && Arrays.equals(bytes, p, p + n, VIEW_SUFFIX, 0, n)) return true;
    }
    return false;
  }

  static boolean callback(MethodModel m) {
    return switch (m.methodName().stringValue()) {
      case "renderInWorldCoords", "renderInUICoords", "renderInUICoordsAboveUIAndTooltips",
          "renderInUICoordsAboveUIBelowTooltips", "renderInUICoordsBelowUI" ->
        m.methodType().equalsString(VIEW_ONLY);
      case "render" -> m.methodType().equalsString(COMBAT_LAYER) || m.methodType().equalsString(CAMPAIGN_LAYER);
      default -> false;
    };
  }

  private static byte[] loader(ClassModel input) {
    var cf = ClassFile.of();
    var ordered = cf.parse(ResourceOrder.install(input));
    int[] sites = {0};
    byte[] result = cf.transformClass(ordered, ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("init") && m.methodType().equalsString("(Ljava/util/Map;)V"), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
              && i.owner().asInternalName().equals(LOADER)) {
            if (i.name().equalsString("renderBg") && i.type().equalsString("()V")) {
              sites[0]++;
              b.pop();
              return;
            }
            if (i.name().equalsString("renderProgress") && i.type().equalsString("(F)V")) {
              sites[0]++;
              b.pop2();
              return;
            }
          }
          b.with(e);
        }));
    if (sites[0] != 5) throw new IllegalStateException("Unexpected RC10 loader calls: " + sites[0]);
    counts.put(LOADER, sites[0]);
    return result;
  }

  private static boolean step(String owner, MethodModel m) {
    return COMBAT.equals(owner) && m.methodName().equalsString("advance");
  }

  private static boolean selected(String owner, MethodModel m) {
    return switch (owner) {
      case STATE -> m.methodName().equalsString("traverse");
      case COMBAT, CAMPAIGN, SECTOR, SPRITE -> step(owner, m) || m.methodName().stringValue().startsWith("render");
      default -> callback(m) && m.code().isPresent();
    };
  }

  private static boolean guarded(String owner, MethodModel m) {
    boolean advance = step(owner, m);
    var prefix =
        m.code().orElseThrow().elementStream().filter(Instruction.class::isInstance).limit(advance ? 1 : 2).toList();
    if (prefix.isEmpty() || !(prefix.getLast() instanceof InvokeInstruction i) || i.opcode() != Opcode.INVOKESTATIC
        || !i.owner().asInternalName().equals("Monitor"))
      return false;
    if (advance) return i.name().equalsString("onAdvance") && i.type().equalsString("()V");
    return prefix.getFirst() instanceof ConstantInstruction k
        && (owner + "." + m.methodName().stringValue()).equals(k.constantValue()) && i.name().equalsString("onVisual")
        && i.type().equalsString("(Ljava/lang/String;)V");
  }

  // A mod can ask for more than one definition. Check the actual output of each
  // transformation independently. Summing installations can mask a missing guard.
  private static void validate(ClassModel result, ClassLoader loader, boolean redefining) {
    String owner = result.thisClass().asInternalName();
    int expected = switch (owner) {
      case COMBAT, CAMPAIGN -> 5;
      case STATE -> 1;
      case SECTOR -> 2;
      case SPRITE -> 15;
      default -> 0;
    };
    int n = 0;
    for (var m : result.methods()) {
      if (!selected(owner, m)) continue;
      if (!guarded(owner, m)) throw new IllegalStateException("Missing guard on " + owner + "." + m.methodName());
      if (expected == 0) callbacks.add(owner + "." + m.methodName().stringValue() + m.methodType().stringValue());
      n++;
    }
    if (expected == 0) return;
    if (n != expected) throw new IllegalStateException("Unexpected methods on " + owner + ": " + n);
    if (counts.put(owner, n) != null) System.out.printf("[Probe] rechecked %s methods=%d redefinition=%s loader=%s%n",
        owner, n, redefining, loader.getClass().getName());
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (loader == null) return null;
    boolean known = name != null && switch (name) {
      case COMBAT, STATE, CAMPAIGN, SECTOR, LOADER, SPRITE -> true;
      default -> false;
    };
    if (!known && !hasViewport(input)) return null;
    try {
      var cf = ScriptHierarchy.reader(loader);
      var model = cf.parse(input);
      if (LOADER.equals(name)) return loader(model);
      if (!known && model.methods().stream().noneMatch(m -> callback(m) && m.code().isPresent())) return null;
      String owner = model.thisClass().asInternalName();
      byte[] result = cf.transformClass(model, (c, e) -> {
        if (e instanceof MethodModel m && selected(owner, m) && !guarded(owner, m)) {
          var method = m.methodName().stringValue();
          boolean step = step(owner, m);
          c.transformMethod(m, MethodTransform.transformingCode(new CodeTransform() {
            public void atStart(CodeBuilder code) {
              if (step) code.invokestatic(HERE, "onAdvance", MethodTypeDesc.ofDescriptor("()V"));
              else code.ldc(owner + "." + method).invokestatic(HERE, "onVisual",
                  MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)V"));
            }

            public void accept(CodeBuilder b, CodeElement i) {
              b.with(i);
            }
          }));
          return;
        }
        c.with(e);
      });
      validate(cf.parse(result), loader, cls != null);
      return result;
    } catch (RuntimeException | LinkageError problem) {
      failure = problem;
      problem.printStackTrace();
      return null;
    }
  }

  static void report(int expected) {
    int engineMethods = counts.getOrDefault(COMBAT, 0), stateMethods = counts.getOrDefault(STATE, 0);
    int sectorMethods = counts.getOrDefault(CAMPAIGN, 0), sectorStateMethods = counts.getOrDefault(SECTOR, 0);
    int spriteMethods = counts.getOrDefault(SPRITE, 0), loaderSites = counts.getOrDefault(LOADER, 0);
    System.out.printf(
        "[Probe] observed methods combat=%d state=%d sprite=%d campaign=%d campaignState=%d viewportCallbacks=%d loaderCallsOmitted=%d calls CombatEngine.advance=%d visualOrTraverse=%d%n",
        engineMethods, stateMethods, spriteMethods, sectorMethods, sectorStateMethods, callbacks.size(), loaderSites,
        tick, visual);
    // A combat-only run can load CampaignEngine without requesting CampaignState.
    boolean missing = expected > 0 && (engineMethods != 5 || stateMethods != 1) || sectorMethods != 5
        || (expected == 0 || sectorStateMethods > 0) && sectorStateMethods != 2;
    if (failure != null || missing || spriteMethods != 15 || callbacks.isEmpty() || loaderSites != 5 || tick != expected
        || visual != 0)
      throw new IllegalStateException("Incomplete presentation boundary", failure);
  }
}
