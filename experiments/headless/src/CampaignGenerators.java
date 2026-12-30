import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator.EntityLocation;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator.OrbitGap;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator.OrbitItem;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.campaign.CampaignEngine;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.lwjgl.util.vector.Vector2f;

/** Observe RC10 creation and optionally keep its first save in the disposable campaign. */
public final class CampaignGenerators implements ClassFileTransformer {
  private static final String MANAGER = "com/fs/starfarer/campaign/save/CampaignGameManager";
  private static final String CREATE =
      "(Lcom/fs/starfarer/campaign/save/OOoO;" + "Lcom/fs/starfarer/campaign/CampaignState;)Ljava/lang/String;";
  private static final String SAVE = "(Lcom/fs/starfarer/campaign/CampaignEngine$o;JZ)Ljava/lang/String;";
  private static final String LOAD = "(Ljava/lang/String;Lcom/fs/starfarer/campaign/G;"
      + "Lcom/fs/starfarer/campaign/CampaignEngine$o;ZZ)Ljava/lang/String;";
  static final boolean INITIAL_SAVE = Boolean.getBoolean("campaignSave");
  static final int SAVE_AT = Integer.getInteger("saveAt", 0);
  static final boolean RELOAD = Boolean.getBoolean("campaignReload");
  static final boolean OBSERVE_RELOAD = Boolean.getBoolean("observeReload");
  private static final String API = "com/fs/starfarer/api/";
  private static final String PROC = API + "campaign/SectorProcGenPlugin";
  private static final String CC = "L" + API + "characters/CharacterCreationData;";
  private static final ClassDesc HERE = ClassDesc.of("CampaignGenerators");
  private static volatile ClassLoader installed;
  private static volatile Throwable failure;
  private static int sequence;
  private static final boolean DETAIL = Boolean.getBoolean("traceCallers");
  private static final Set<Integer> UID_CALLBACKS = uidCallbacks();
  private static final ArrayList<Position> previous = new ArrayList<>();

  private record Position(String name, int type, int x, int y, long stars, boolean generated) {
  }

  private static Set<Integer> uidCallbacks() {
    String text = System.getProperty("traceUidCallbacks", "");
    if (text.isEmpty()) return Set.of();
    var result = new java.util.HashSet<Integer>();
    for (String value : text.split(",", -1)) {
      int index = Integer.parseInt(value);
      if (index <= 0) throw new IllegalArgumentException("Expected positive traceUidCallbacks");
      result.add(index);
    }
    return Set.copyOf(result);
  }

  // Open only at the actual invocation. UID allocations between callbacks
  // (notably construction of the economy) do not belong to either plugin.
  public static void beginUidTrace() {
    boolean selected = UID_CALLBACKS.contains(sequence + 1);
    if (selected && DETAIL && CampaignRandom.generating()) {
      orbitSamples.clear();
      locationSamples = 0;
    }
    CampaignRandom.beginUidCallback(sequence + 1, selected);
  }

  static void register(Instrumentation inst) {
    inst.addTransformer(new CampaignGenerators());
  }

  static void require(Class<?> manager) {
    if (failure != null || installed == null || installed != manager.getClassLoader())
      throw new IllegalStateException("Campaign generator trace is unavailable", failure);
  }

  private static String stage(InvokeInstruction i) {
    String owner = i.owner().asInternalName();
    String method = i.name().stringValue();
    String desc = i.type().stringValue();
    if (owner.equals(PROC)) {
      if (method.equals("prepare") && desc.equals("(" + CC + ")V")) return "prepare";
      if (method.equals("generate") && desc.equals("(" + CC + "L" + API + "campaign/SectorGenProgress;)V"))
        return "procgen";
    }
    if (owner.equals(API + "campaign/SectorGeneratorPlugin") && method.equals("generate")
        && desc.equals("(L" + API + "campaign/SectorAPI;)V"))
      return "generate";
    if (owner.equals(API + "ModPlugin")) {
      if (method.equals("onGameLoad") && desc.equals("(Z)V")) return method;
      if (desc.equals("()V") && (method.equals("onNewGame") || method.equals("onNewGameAfterProcGen")
          || method.equals("onNewGameAfterEconomyLoad") || method.equals("onNewGameAfterTimePass")))
        return method;
    }
    return null;
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain pd, byte[] input) {
    if (!MANAGER.equals(name) || previous != null) return null;
    try {
      var cf =
          ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(loader)));
      var found = new ArrayList<String>();
      var plan = ClassTransform.transformingMethodBodies(
          m -> m.methodName().equalsString("o00000") && m.methodType().equalsString(CREATE), (b, e) -> {
            if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
                && i.owner().asInternalName().equals(MANAGER) && i.name().equalsString("o00000")
                && i.type().equalsString("(Lcom/fs/starfarer/campaign/CampaignEngine$o;)Ljava/lang/String;")) {
              // Finish the original post-load work and reset isGeneratingNewGame. Exiting
              // by exception from a ModPlugin.onGameLoad would bypass both.
              found.add("initialSave");
              if (INITIAL_SAVE) b.with(i);
              else b.pop().aconst_null();
              return;
            }
            if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE) {
              String stage = stage(i);
              if (stage != null) {
                found.add(stage);
                if (!UID_CALLBACKS.isEmpty()) b.invokestatic(HERE, "beginUidTrace", MethodTypeDesc.ofDescriptor("()V"));
                // Keep the receiver of the original invocation for logging only after success.
                switch (i.typeSymbol().parameterCount()) {
                  case 0 -> b.dup().with(i);
                  case 1 -> b.dup2().with(i).pop();
                  case 2 -> {
                    int progress = b.allocateLocal(TypeKind.REFERENCE);
                    b.astore(progress).dup2().aload(progress).with(i).pop();
                  }
                  default -> throw new IllegalStateException(stage);
                }
                b.ldc(stage).invokestatic(HERE, "record",
                    MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/lang/String;)V"));
                return;
              }
            }
            b.with(e);
          });
      byte[] result = cf.transformClass(cf.parse(input), plan);
      if (!found.equals(List.of("prepare", "generate", "generate", "onNewGame", "procgen", "onNewGameAfterProcGen",
          "onNewGameAfterEconomyLoad", "onNewGameAfterTimePass", "onGameLoad", "initialSave")))
        throw new IllegalStateException("Unexpected RC10 generator callbacks " + found);
      if (RELOAD && !INITIAL_SAVE && SAVE_AT == 0) throw new IllegalStateException("Reload requires a save");
      if (OBSERVE_RELOAD && !RELOAD) throw new IllegalStateException("Observation requires reload");
      if (SAVE_AT < 0 || SAVE_AT > 0 && INITIAL_SAVE) throw new IllegalStateException("Expected one fresh slot");
      if (INITIAL_SAVE || SAVE_AT > 0) result = detachVsync(result, SAVE);
      if (RELOAD) result = detachVsync(result, LOAD);
      installed = loader;
      return result;
    } catch (RuntimeException | LinkageError error) {
      failure = error;
      return null;
    }
  }

  private static byte[] detachVsync(byte[] current, String descriptor) {
    // Keep RC10's OutputStream frame for local 21. Inferring BufferedOutputStream
    // here would invalidate the later PP saveOutputBufferDedup transformation.
    var cf = ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS);
    var model = cf.parse(current);
    var method = model.methods().stream()
        .filter(m -> m.methodName().equalsString("o00000") && m.methodType().equalsString(descriptor)).findFirst()
        .orElseThrow();
    var frames = method.code().orElseThrow().findAttribute(Attributes.stackMapTable()).orElseThrow();
    int[] calls = {0, 0};
    boolean traceReload = (DETAIL || OBSERVE_RELOAD || SAVE_AT > 0) && descriptor.equals(LOAD);
    CodeTransform vsync = (b, e) -> {
      if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
          && i.owner().asInternalName().equals("org/lwjgl/opengl/Display") && i.name().equalsString("setVSyncEnabled")
          && i.type().equalsString("(Z)V")) {
        calls[0]++;
        b.pop().nop().nop(); // Same input, output and length as the original call.
      } else if (traceReload && e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE
          && "onGameLoad".equals(stage(i))) {
            calls[1]++;
            b.invokestatic(HERE, "onGameLoad", MethodTypeDesc.ofDescriptor("(Lcom/fs/starfarer/api/ModPlugin;Z)V"))
                .nop().nop();
          } else
        b.with(e);
    };
    byte[] result = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m == method,
        vsync.andThen(CodeTransform.endHandler(b -> b.with(frames)))));
    if (calls[0] != 2) throw new IllegalStateException("Unexpected RC10 VSync calls " + calls[0] + " in " + descriptor);
    if (calls[1] != (traceReload ? 1 : 0)) throw new IllegalStateException("Unexpected RC10 reload hooks " + calls[1]);
    return result;
  }

  public static void onGameLoad(com.fs.starfarer.api.ModPlugin plugin, boolean newGame) {
    if (OBSERVE_RELOAD || SAVE_AT > 0) CampaignReload.beforePlugin(newGame);
    CampaignReload.trace("beforePlugin");
    plugin.onGameLoad(newGame);
    CampaignReload.trace(plugin.getClass().getName());
  }

  private static long add(long value, int bits) {
    return (value ^ Integer.toUnsignedLong(bits)) * 0x100000001b3L;
  }

  private static long point(long value, Vector2f v) {
    return v == null ? add(value, -1) : add(add(value, Float.floatToRawIntBits(v.x)), Float.floatToRawIntBits(v.y));
  }

  private static long star(long value, PlanetAPI star) {
    return star == null ? add(value, 0)
        : point(add(value, Float.floatToRawIntBits(star.getRadius())), star.getLocation());
  }

  private static int starCalls, traceStart;
  private static long lastIds;
  private static long lastCircular, lastSpin, lastSkillDefaults;
  private static final String SKILL_DEFAULTS = "com/fs/starfarer/api/impl/campaign/OfficerLevelupPluginImpl."
      + "pickLevelupSkillsV3(Lcom/fs/starfarer/api/characters/PersonAPI;Ljava/util/Random;)Ljava/util/List;/new";

  // RC10 allocates a default generator only for a null argument. Its seed uses
  // two draws. Reading the existing count does not touch any explicit source.
  static void traceSkills() {
    if (!DETAIL || !CampaignRandom.generating()) return;
    long count = CampaignRandom.draws(SKILL_DEFAULTS) / 2;
    if (count == lastSkillDefaults) return;
    System.out.printf("[SkillCalls] n=%d defaults=%d%n", sequence + 1, count);
    lastSkillDefaults = count;
  }
  private static final String ORBIT_ARGS =
      ".<init>(Lcom/fs/starfarer/api/campaign/SectorEntityToken;" + "Lcom/fs/starfarer/api/campaign/SectorEntityToken;";
  private static final String ORBIT = "com/fs/starfarer/campaign/CircularOrbit";

  // RC10 constructors draw one double for an ordinary orbit and three for spin.
  // Read existing streams, including when a callback has no UID allocations.
  static void traceOrbits() {
    long circular = CampaignRandom.draws(ORBIT + ORBIT_ARGS + "F)V/draw") / 2;
    long spin = CampaignRandom.draws(ORBIT + "WithSpin" + ORBIT_ARGS + "FFFF)V/draw") / 6;
    if (circular == lastCircular && spin == lastSpin) return;
    System.out.printf("[OrbitCalls] n=%d circular=%d spin=%d%n", sequence + 1, circular, spin);
    lastCircular = circular;
    lastSpin = spin;
  }
  private static int salvageCalls, salvageWrites;
  private static int nomadCalls;
  private static int avaliCalls;
  private static int engineSamples;
  private static final Set<String> orbitSamples = new java.util.HashSet<>();
  private static int locationSamples;
  private static int cacheSamples, weightSamples;

  // RC10 BaseLocation.getCustomEntities copies this exact list. ObjectRepository.getList
  // would install an empty list on a miss, so this diagnostic only reads the backing map.
  static final class CustomCounts {
    private static final java.lang.reflect.Field lists;
    private static final ArrayList<Integer> counts = new ArrayList<>();
    private static Class<?> entity;
    private static int rows;

    static {
      try {
        lists = com.fs.util.container.repo.ObjectRepository.class.getDeclaredField("lists");
        lists.setAccessible(true);
      } catch (ReflectiveOperationException error) {
        throw new ExceptionInInitializerError(error);
      }
    }

    static int count(com.fs.util.container.repo.ObjectRepository repository) {
      try {
        var existing = (java.util.Map<?, ?>) lists.get(repository);
        // Discover the class key only after RC10 itself has installed it.
        // Do not load an entity class or assign an identity hash to it early.
        if (entity == null) existing.forEach((key, value) -> {
          if (key instanceof Class<?> type && type.getName().equals("com.fs.starfarer.campaign.CustomCampaignEntity"))
            entity = type;
        });
        if (entity == null) return 0;
        var custom = (List<?>) existing.get(entity);
        return custom == null ? 0 : custom.size();
      } catch (IllegalAccessException error) {
        throw new IllegalStateException(error);
      }
    }

    static void sample(int index, String name, Object system) {
      if (!(system instanceof com.fs.starfarer.campaign.BaseLocation location) || rows >= 16384) return;
      int current = count(location.getObjects());
      while (counts.size() <= index) counts.add(0);
      int before = counts.get(index);
      if (before == current) return;
      counts.set(index, current);
      System.out.printf("[CustomEntities] n=%d index=%d count=%d delta=%+d system=%s%n", sequence + 1, index, current,
          current - before, name);
      if (++rows == 16384) System.out.println("[CustomEntities] truncated=true");
    }
  }

  public static void traceCache(Object result, Object type) {
    if (!DETAIL || !UID_CALLBACKS.contains(sequence + 1) || !CampaignRandom.generating() || cacheSamples >= 256) return;
    int n = sequence + 1;
    if (result instanceof com.fs.starfarer.api.util.WeightedRandomPicker<?> picker) {
      var choices = picker.getItems();
      for (int i = 0; i < choices.size() && weightSamples < 1024; i++, weightSamples++)
        if (choices.get(i) instanceof com.fs.starfarer.api.campaign.StarSystemAPI system)
          System.out.printf("[CacheWeight] n=%d index=%d weight=%s system=%s%n", n, i, picker.getWeight(i),
              system.getBaseName());
    } else if (result instanceof com.fs.starfarer.api.campaign.StarSystemAPI system) {
      long range = CampaignRandom.draws("unthemedweapons/util/MathUtils.randBetween(FF)F/direct");
      long ring = CampaignRandom.draws("unthemedweapons/util/MathUtils.randomPointInRing("
          + "Lorg/lwjgl/util/vector/Vector2f;FF)Lorg/lwjgl/util/vector/Vector2f;/direct");
      System.out.printf("[CachePick] n=%d index=%d type=%s range=%d ring=%d system=%s%n", n, ++cacheSamples,
          type instanceof Enum<?> value ? value.name() : type, range, ring, system.getBaseName());
    }
  }


  // Xhan requests clearance 50, RAT uses the station radius plus a margin.
  // Inspect the ready picker. Repeating getLocations would update the system's orbits.
  public static void traceLocations(Object result, Object location, float width) {
    if (!DETAIL || !UID_CALLBACKS.contains(sequence + 1) || locationSamples >= 128 || !CampaignRandom.generating()
        || !(location instanceof com.fs.starfarer.api.campaign.StarSystemAPI system)
        || !(result instanceof com.fs.starfarer.api.util.WeightedRandomPicker<?> picker))
      return;
    var choices = picker.getItems();
    var options = new StringBuilder();
    for (int i = 0; i < Math.min(choices.size(), 64); i++) {
      if (!(choices.get(i) instanceof EntityLocation loc)) continue;
      var focus = loc.orbit == null ? null : loc.orbit.getFocus();
      options.append(loc.type).append('@').append(focus == null ? "-" : focus.getId()).append('/')
          .append(picker.getWeight(i)).append(',');
    }
    long spin = CampaignRandom.draws(ORBIT + "WithSpin" + ORBIT_ARGS + "FFFF)V/draw") / 6;
    System.out.printf("[LocationChoices] n=%d index=%d spin=%d width=%s size=%d options=%s system=%s%n", sequence + 1,
        ++locationSamples, spin, width, choices.size(), options, system.getBaseName());
  }

  public static void traceOrbit(List<OrbitGap> gaps, Object focus, Object location, List<OrbitItem> entries,
      float start, float limit, float width) {
    if (!DETAIL || !UID_CALLBACKS.contains(sequence + 1) || orbitSamples.size() >= 2048 || !CampaignRandom.generating()
        || !(location instanceof com.fs.starfarer.api.campaign.StarSystemAPI system)
        || !(focus instanceof com.fs.starfarer.api.campaign.SectorEntityToken token))
      return;
    var name = system.getBaseName();
    // Nomads rechecks the same systems for each base. Keep only the first
    // observation per focus, without retaining live campaign objects.
    var id = token.getId();
    if (!orbitSamples.add(sequence + "/" + name + "/" + id + "/" + start + "/" + limit + "/" + width)) return;
    var obstacles = new StringBuilder();
    for (var entry : entries) {
      if (obstacles.length() > 4096) {
        obstacles.append("...");
        break;
      }
      obstacles.append(entry.item.getClass().getSimpleName()).append(':').append(entry.item.getId()).append('@')
          .append(entry.orbitRadius).append('/').append(entry.orbitalWidth).append(',');
    }
    System.out.println("[OrbitGap] n=" + (sequence + 1) + " focus=" + id + " margin=" + start + " limit=" + limit
        + " width=" + width + " gaps=" + gaps.stream().limit(32).map(g -> g.start + ".." + g.end).toList()
        + " obstacles=" + obstacles + " system=" + name);
  }

  // RC10 switches from Misc's UUID fallback to the sector's own increasing counter.
  // Sample startup and zoom in on the first differing fleet allocations near 580.
  public static void traceEngineId(long id) {
    CampaignWorldIds.observe(id);
    if (!DETAIL || UID_CALLBACKS.isEmpty() || id < 0 || id >= 0x2000 || engineSamples >= 512
        || id >= 32 && (id & 127) != 0 && (id < 0x500 || id >= 0x680) || !CampaignRandom.active())
      return;
    engineSamples++;
    var frames = StackWalker.getInstance().walk(s -> s.skip(2).limit(10)
        .map(f -> f.getClassName() + "." + f.getMethodName() + "@" + f.getByteCodeIndex()).toList());
    System.out.println("[EngineId] after=" + sequence + " id=" + Long.toHexString(id) + " stack=" + frames);
  }

  public static void traceAvali(float roll, float factor, Object candidate, float chance) {
    if (!DETAIL || !CampaignRandom.active() || !(candidate instanceof com.fs.starfarer.api.campaign.econ.MarketAPI m))
      return;
    if (avaliCalls >= 2048) {
      if (avaliCalls++ == 2048) System.out.println("[AvaliCall] truncated=true");
      return;
    }
    System.out.println("[AvaliCall] n=" + (sequence + 1) + " index=" + avaliCalls++ + " market=" + m.getId()
        + " faction=" + m.getFactionId() + " chance=" + chance + " factor=" + factor + " roll=" + roll);
  }

  // The validating getLocations call consumes the same source as both candidate
  // pools. Report the cumulative draw count after validation without rerunning it.
  public static void traceNomad(java.util.Random source, Object candidate) {
    if (!DETAIL || !CampaignRandom.active() || !(source instanceof SimulationRandomStream stream)
        || !(candidate instanceof com.fs.starfarer.api.campaign.StarSystemAPI system))
      return;
    if (nomadCalls >= 2048) {
      if (nomadCalls++ == 2048) System.out.println("[NomadCall] truncated=true");
      return;
    }
    System.out.printf("[NomadCall] n=%d index=%d directCalls=%d system=%s%n", sequence + 1, nomadCalls++,
        stream.calls(), String.valueOf(system.getBaseName()).replace('\n', ' ').replace('\r', ' '));
  }

  // Observe successful setter calls only. Do not query or initialize entity memory.
  public static void traceSalvageWrite(Object entity, Object special) {
    if (!DETAIL || sequence >= 1060 || !CampaignRandom.active()
        || !(entity instanceof com.fs.starfarer.api.campaign.SectorEntityToken token)
        || !"wreck".equals(token.getCustomEntityType()))
      return;
    if (salvageWrites >= 4096) {
      if (salvageWrites++ == 4096) System.out.println("[SalvageWrite] truncated=true");
      return;
    }
    var caller = StackWalker.getInstance().walk(frames -> frames.skip(2).limit(6)
        .map(f -> f.getClassName() + "." + f.getMethodName() + "@" + f.getByteCodeIndex()).toList());
    System.out.printf("[SalvageWrite] after=%d index=%d id=%s type=%s stack=%s%n", sequence, salvageWrites++,
        String.valueOf(token.getId()).replace('\n', ' ').replace('\r', ' '),
        special == null ? "null" : special.getClass().getName(), caller);
  }

  public static void traceSalvage(Object entity) {
    if (!DETAIL || sequence != 1060 || !CampaignRandom.active()) return;
    if (salvageCalls >= 4096) {
      if (salvageCalls++ == 4096) System.out.println("[SalvageCall] n=1061 truncated=true");
      return;
    }
    String id;
    if (entity instanceof com.fs.starfarer.api.campaign.StarSystemAPI system) id = "system:" + system.getBaseName();
    else if (entity instanceof com.fs.starfarer.api.campaign.SectorEntityToken token)
      id = token.getCustomEntityType() + ":" + token.getId();
    else id = "null";
    System.out.printf("[SalvageCall] n=1061 index=%d rng=%s ids=%d target=%s%n", salvageCalls++,
        CampaignSeed.fingerprint(StarSystemGenerator.random), CampaignRandom.generatedIds(),
        id.replace('\n', ' ').replace('\r', ' '));
  }

  // Sample the original RC10 random before a draw. Markers after Lost.Sector and IndEvo
  // subgenerators also expose draws made by aliases outside instrumented packages.
  public static void traceStar(java.util.Random source, String site) {
    if (!DETAIL || (sequence != 1060 && (sequence < 658 || sequence >= 668)) || !CampaignRandom.active()) return;
    var star = StarSystemGenerator.random;
    if (source != null && star != source) return;
    if (source == null) traceStart = starCalls + 1;
    if (source != null && starCalls - traceStart >= 4096) {
      if (starCalls++ - traceStart == 4096) System.out.printf("[StarCall] n=%d truncated=true%n", sequence + 1);
      return;
    }
    var caller = StackWalker.getInstance()
        .walk(frames -> frames.skip(2).limit(4).map(f -> f.getClassName() + "." + f.getMethodName()).toList());
    System.out.printf("[StarCall] n=%d index=%d rng=%s site=%s stack=%s%n", sequence + 1, starCalls++,
        CampaignSeed.fingerprint(star), site, caller);
  }

  public static void record(Object generator, String stage) {
    if (!UID_CALLBACKS.isEmpty()) CampaignRandom.beginUidGap();
    traceStart = starCalls = 0;
    if (DETAIL) {
      CampaignChanges.generation(CampaignEngine.getInstance(), sequence + 1, generator);
      traceOrbits();
      traceSkills();
      long ids = CampaignRandom.generatedIds();
      if (ids != lastIds) {
        System.out.printf("[GeneratorUID] n=%d total=%d%n", sequence + 1, ids);
        lastIds = ids;
      }
    }
    var systems = CampaignEngine.getInstance().getStarSystems();
    long names = 1, shape = 1, stars = 1;
    int generated = 0, index = 0;
    for (var system : systems) {
      String name = system.getBaseName();
      names = add(names, name == null ? 0 : name.hashCode());
      var type = system.getType();
      shape = point(add(shape, type == null ? -1 : type.ordinal()), system.getLocation());
      if (system.isProcgen()) generated++;
      // RC10 getPlanets() can insert an empty list in the entity repository. Read only
      // the existing star references and raw geometry. No generated IDs or orbit updates.
      stars = star(star(star(stars, system.getStar()), system.getSecondary()), system.getTertiary());
      if (DETAIL) {
        if (!UID_CALLBACKS.isEmpty() && CampaignRandom.generating()) CustomCounts.sample(index, name, system);
        var location = system.getLocation();
        var coordinates = new Position(name, type == null ? -1 : type.ordinal(),
            Float.floatToRawIntBits(location == null ? Float.NaN : location.x),
            Float.floatToRawIntBits(location == null ? Float.NaN : location.y),
            star(star(star(1, system.getStar()), system.getSecondary()), system.getTertiary()), system.isProcgen());
        if (index == previous.size()) previous.add(null);
        if (!coordinates.equals(previous.get(index))) {
          previous.set(index, coordinates);
          System.out.printf("[System] n=%d index=%d type=%d x=%08x y=%08x stars=%x procgen=%s name=%s%n", sequence + 1,
              index, coordinates.type, coordinates.x, coordinates.y, coordinates.stars, coordinates.generated,
              String.valueOf(name).replace('\n', ' ').replace('\r', ' '));
        }
        index++;
      }
    }
    if (DETAIL && previous.size() > index) previous.subList(index, previous.size()).clear();
    System.out.printf(
        "[Generators] n=%d stage=%s owner=%s systems=%d procgen=%d names=%x shape=%x stars=%x starRng=%s"
            + " lazyFloat=%d lazyInt=%d%n",
        ++sequence, stage, generator.getClass().getName(), systems.size(), generated, names, shape, stars,
        CampaignSeed.fingerprint(StarSystemGenerator.random), CampaignRandom.lazyDraws("(FF)F"),
        CampaignRandom.lazyDraws("(II)I"));
  }
}
