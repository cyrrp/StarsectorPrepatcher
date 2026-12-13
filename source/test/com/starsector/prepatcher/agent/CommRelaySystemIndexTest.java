package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.INTEL_MANAGER;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Names.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.StarsectorPrepatcherHooks;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.campaign.BaseLocation;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.Hyperspace;
import com.fs.starfarer.campaign.StarSystem;
import com.fs.util.container.repo.ObjectRepository;
import java.io.IOException;
import java.lang.ref.Reference;
import java.lang.reflect.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.jar.JarFile;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.tree.*;

/** Exercise the actual player lookup in an isolated game loader, without starting a campaign. */
public final class CommRelaySystemIndexTest {
  private static final String FIND = "findNearestCommRelayToReceive";
  private static final String TAGS = "hyperspaceCommRelays";
  private static final String SYSTEMS = "commRelayCandidateSystems";
  private static final PrepatcherConfig CONFIG = config(true, 1000);
  private static final String STATUS = "starsector.prepatcher.patchStatus."
      + INTEL_MANAGER.replace('/', '.') + ".commRelaySystemIndex";

  public static void main(String[] args) throws Exception {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    for (String file : args) {
      var ns = GameNamespace.from(RoleBindings.discover(Path.of(file).toAbsolutePath().getParent()));
      try (var jar = new JarFile(file)) {
        byte[] raw = jar.getInputStream(jar.getJarEntry(INTEL_MANAGER + ".class")).readAllBytes();
        byte[] input = ns.toCanonical(raw);
        var disabled = new PrepatcherTransformer(config(false, 1000), null, null);
        check(disabled.transform(null, INTEL_MANAGER, null, null, input) == null,
            "disabled group changed IntelManager");
        byte[] patched = apply(input, "APPLIED");
        byte[] nativeBytes = ns.toNative(patched);
        verifyClass(nativeBytes);
        apply(ns.toCanonical(nativeBytes), "ALREADY_APPLIED");
        damage(input, patched);
        run(jar, ns, raw, false);
        run(jar, ns, nativeBytes, true);
        System.out.println("OK comm-relay system and hyperspace tag indexes " + file);
      }
    }
  }

  private static PrepatcherConfig config(boolean enabled, int ttlMs) {
    try {
      var properties = new Properties();
      properties.setProperty("patch.commRelaySystemIndex", Boolean.toString(enabled));
      properties.setProperty("commRelay.indexTtlMs", Integer.toString(ttlMs));
      var constructor = PrepatcherConfig.class.getDeclaredConstructor(Properties.class);
      constructor.setAccessible(true);
      return constructor.newInstance(properties);
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  private static byte[] apply(byte[] input, String expected) {
    System.clearProperty(STATUS);
    var transformer = new PrepatcherTransformer(CONFIG, null, null);
    byte[] result = transformer.transform(null, INTEL_MANAGER, null, null, input);
    check(expected.equals(System.getProperty(STATUS)) && (result != null) == expected.equals("APPLIED"),
        "expected " + expected + ", got " + System.getProperty(STATUS));
    return result;
  }

  private static void reject(byte[] bytes, Consumer<MethodNode> edit) {
    ClassNode node = readClass(bytes);
    edit.accept(requireMethod(node, FIND, "(" + ENTITY_TOKEN_DESC + ")" + ENTITY_TOKEN_DESC));
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
  }

  private static MethodInsnNode call(MethodNode m, String name) {
    return only(calls(m, -1, null, name, null), name);
  }

  private static void damage(byte[] input, byte[] patched) {
    for (byte[] bytes : List.of(input, patched)) {
      var node = readClass(bytes);
      call(requireMethod(node, "isPlayerInRangeOfCommRelay", "()Z"), "getPlayerFleet").name = "other";
      apply(writeClass(node), "SKIPPED_STRUCTURAL");
      reject(bytes, m -> m.access = ACC_PUBLIC);
      reject(bytes, m -> call(m, "getHyperspace").name = "other");
      reject(bytes, m -> ((LdcInsnNode) nextMeaningful(call(m, "getHyperspace"))).cst = "other");
      reject(bytes, m -> ((LdcInsnNode) nextMeaningful(calls(m, INVOKEINTERFACE, null,
          "getMemoryWithoutUpdate", null).get(0))).cst = "other");
      reject(bytes, m -> calls(m, INVOKEINTERFACE, null, "getLocationInHyperspace", null).get(1).name = "other");
      reject(bytes, m -> onlyField(m, GETSTATIC, INTEL_MANAGER, "MAX_RELAY_RANGE_IN_HYPER_IN_LY", "F", FIND)
          .name = "other");
      reject(bytes, m -> calls(m, INVOKEINTERFACE, null, "getEntitiesWithTag", null).get(0).name = "other");
      reject(bytes, m -> requireJump(nextMeaningful(call(m, "isInHyperspace")), IFEQ, FIND).setOpcode(IFNE));
      reject(bytes, m -> {
        var site = nextMeaningful(nextMeaningful(call(m, "getHyperspace")));
        m.instructions.insert(site, new InsnNode(NOP));
      });
    }
    reject(input, m -> call(m, "getStarSystems").name = "other");
    reject(patched, m -> call(m, "beginScratchScope").name = "other");
    reject(patched, m -> {
      var gap = new LabelNode();
      m.instructions.insert(call(m, TAGS), gap);
      m.tryCatchBlocks.get(0).start = gap;
    });
    reject(patched, m -> call(m, SYSTEMS).name = "other");
    reject(patched, m -> ((VarInsnNode) previousMeaningful(previousMeaningful(call(m, SYSTEMS)))).var = 5);
    reject(patched, m -> {
      var site = call(m, TAGS);
      m.instructions.set(site, new MethodInsnNode(INVOKEVIRTUAL, "com/fs/starfarer/campaign/Hyperspace",
          "getEntitiesWithTag", "(Ljava/lang/String;)Ljava/util/List;", false));
    });
    reject(patched, m -> {
      var site = call(m, TAGS);
      m.instructions.insertBefore(site, new InsnNode(DUP2));
      m.instructions.insertBefore(site, site.clone(null));
      m.instructions.insertBefore(site, new InsnNode(POP));
    });
  }

  private static void run(JarFile jar, GameNamespace ns, byte[] target, boolean patched) throws Exception {
    var loader = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
      @Override
      protected Class<?> findClass(String name) throws ClassNotFoundException {
        String owner = name.replace('.', '/');
        var entry = jar.getJarEntry(owner + ".class");
        try (var in = entry == null ? getSystemResourceAsStream(owner + ".class") : jar.getInputStream(entry)) {
          if (in == null) throw new ClassNotFoundException(name);
          byte[] bytes = owner.equals(INTEL_MANAGER) ? target : in.readAllBytes();
          if (owner.startsWith("com/fs/starfarer/api/StarsectorPrepatcher")) bytes = ns.runtimePayload(bytes);
          bytes = IllegalObfuscatedMemberNameRepair.repair(owner, bytes);
          return defineClass(name, bytes, 0, bytes.length);
        } catch (IOException e) {
          throw new ClassNotFoundException(name, e);
        }
      }
    };
    Thread thread = Thread.currentThread();
    ClassLoader previous = thread.getContextClassLoader();
    try {
      thread.setContextClassLoader(loader);
      loader.loadClass(Fixture.class.getName()).getMethod("exercise", boolean.class).invoke(null, patched);
    } finally {
      thread.setContextClassLoader(previous);
    }
  }

  private static void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }

  public static final class Fixture {
    private static final String RUNTIME = "com.fs.starfarer.api.StarsectorPrepatcher";
    private static final AtomicLong now = new AtomicLong();
    private static Hyperspace hyper;
    private static final Token player = new Token(0);
    private static Object manager;
    private static Method find;

    private static final class Repo extends ObjectRepository {
      List<SectorEntityToken> all = new ArrayList<>();

      @Override
      public List<SectorEntityToken> getList(Class type) {
        check(type == SectorEntityToken.class, "unexpected repository query");
        return all;
      }
    }

    private static final class Token implements InvocationHandler {
      boolean tagged = true, offline, inHyper = true;
      int reads;
      final Vector2f position = new Vector2f();
      final MemoryAPI memory = (MemoryAPI) Proxy.newProxyInstance(getClass().getClassLoader(),
          new Class<?>[]{MemoryAPI.class}, (p, m, args) -> {
            check(m.getName().equals("getBoolean") && args[0].equals("$objectiveNonFunctional"), m.toString());
            return offline;
          });
      final SectorEntityToken token = (SectorEntityToken) Proxy.newProxyInstance(getClass().getClassLoader(),
          new Class<?>[]{SectorEntityToken.class}, this);

      Token(float x) { position.x = x; }

      public Object invoke(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
          case "hasTag" -> {
            check("comm_relay".equals(args[0]), "wrong tag");
            reads++;
            yield tagged;
          }
          case "isInHyperspace" -> inHyper;
          case "getLocationInHyperspace", "getLocation" -> position;
          case "getMemoryWithoutUpdate" -> memory;
          case "getContainingLocation" -> hyper;
          default -> throw new AssertionError(method);
        };
      }
    }

    private static Field field(Class<?> owner, String name) throws Exception {
      var f = owner.getDeclaredField(name);
      f.setAccessible(true);
      return f;
    }

    private static <T> T blank(Class<T> type) throws Exception {
      Class<?> unsafe = Class.forName("sun.misc.Unsafe");
      return type.cast(unsafe.getMethod("allocateInstance", Class.class).invoke(field(unsafe, "theUnsafe").get(null),
          type));
    }

    private static void expect(Token expected) throws Exception {
      check(find.invoke(manager, player.token) == (expected == null ? null : expected.token), "wrong nearest relay");
    }

    private static void activate(CampaignEngine engine) throws Exception {
      long generation = StarsectorPrepatcherHooks.beginCampaignEngineChange(engine);
      field(CampaignEngine.class, "instance").set(null, engine);
      StarsectorPrepatcherHooks.completeCampaignEngineChange(engine, generation);
    }

    public static void exercise(boolean patched) throws Exception {
      var settings = Class.forName("com.fs.starfarer.settings.StarfarerSettings");
      var ranges = new JSONObject().put("maxRelayRangeInHyperspace", 4).put("commRelayRangeAroundSystem", 2);
      for (Field f : settings.getDeclaredFields()) {
        if (!Modifier.isStatic(f.getModifiers()) || Modifier.isFinal(f.getModifiers())) continue;
        f.setAccessible(true);
        if (f.getType() == JSONObject.class) f.set(null, ranges);
        if (f.getType() == float.class) f.setFloat(null, 1f);
      }
      field(StarsectorPrepatcherHooks.class, "config").set(null, CONFIG);
      field(Class.forName(RUNTIME + "CampaignCaches"), "NANO_CLOCK").set(null, (LongSupplier) now::get);
      Class<?> intel = Class.forName(INTEL_MANAGER.replace('/', '.'));
      manager = blank(intel);
      find = intel.getDeclaredMethod(FIND, SectorEntityToken.class);
      find.setAccessible(true);
      CampaignEngine engine = blank(CampaignEngine.class);
      hyper = blank(Hyperspace.class);
      Repo repo = new Repo();
      field(BaseLocation.class, "objects").set(hyper, repo);
      field(CampaignEngine.class, "hyperspace").set(engine, hyper);
      field(CampaignEngine.class, "starSystems").set(engine, new ArrayList<>());
      activate(engine);

      Token miss = new Token(0), a = new Token(1), b = new Token(3);
      miss.tagged = false;
      repo.all.addAll(List.of(miss.token, a.token, b.token));
      expect(a);
      a.offline = true;
      expect(b);
      a.offline = false;
      a.position.x = 5;
      expect(b);
      b.position.x = 6;
      expect(null);
      player.position.x = 1;
      expect(a);
      player.position.x = 0;
      a.position.x = b.position.x = 1;
      expect(a);
      Collections.swap(repo.all, 1, 2);
      expect(b);
      b.tagged = false;
      expect(a);
      repo.all.remove(2);
      expect(null);
      var empty = patched ? StarsectorPrepatcherHooks.hyperspaceCommRelays(hyper, "comm_relay") : null;
      b.tagged = true;
      now.set(249_999_999L);
      expect(patched ? null : b);
      player.inHyper = false;
      expect(b);
      player.inHyper = true;
      expect(patched ? null : b);
      Reference.reachabilityFence(empty);
      now.incrementAndGet();
      expect(b);
      if (patched) invalidation(engine, repo, miss, b);
      compose(engine, b, patched);
    }

    private static void invalidation(CampaignEngine engine, Repo repo, Token miss, Token relay) throws Exception {
      var first = StarsectorPrepatcherHooks.hyperspaceCommRelays(hyper, "comm_relay");
      int reads = miss.reads;
      expect(relay);
      check(miss.reads == reads, "ordinary hit scanned non-matches");
      Reference.reachabilityFence(first);
      repo.all = new ArrayList<>(repo.all);
      expect(relay);
      check(miss.reads == ++reads, "list replacement");
      hyper = blank(Hyperspace.class);
      field(BaseLocation.class, "objects").set(hyper, repo);
      field(CampaignEngine.class, "hyperspace").set(engine, hyper);
      expect(relay);
      check(miss.reads == ++reads, "location replacement");
      repo.all.addAll(Collections.nCopies(5, relay.token));
      var duplicates = StarsectorPrepatcherHooks.hyperspaceCommRelays(hyper, "comm_relay");
      check(duplicates.size() == 6, "duplicate matches lost");
      expect(relay);
      Reference.reachabilityFence(duplicates);
      check(miss.reads == ++reads, "growth or duplicate slots");
      repo.all.subList(2, repo.all.size()).clear();
      expect(relay);
      check(miss.reads == ++reads, "shrink");
      var slot = (AtomicReference<?>) field(Class.forName(RUNTIME + "IntelRuntime"), "RELAY_TAGS").get(null);
      Object tags = slot.get();
      ((Reference<?>) field(tags.getClass(), "matches").get(tags)).clear();
      expect(relay);
      check(miss.reads == ++reads, "cleared weak result");
      var held = StarsectorPrepatcherHooks.hyperspaceCommRelays(hyper, "comm_relay");
      activate(null);
      activate(engine);
      expect(relay);
      check(miss.reads == ++reads, "campaign reset");
      Reference.reachabilityFence(held);
      var configField = field(StarsectorPrepatcherHooks.class, "config");
      for (var disabled : List.of(config(true, 0), config(false, 1000))) {
        configField.set(null, disabled);
        expect(relay);
        expect(relay);
        reads += 2;
        check(miss.reads == reads, "disabled group reused tag cache");
      }
      configField.set(null, CONFIG);
    }

    private static long metric(String suffix) throws Exception {
      return ((Number) field(Class.forName(RUNTIME + "Metrics"), "COMM_RELAY_INDEX_" + suffix).get(null)).longValue();
    }

    private static void compose(CampaignEngine engine, Token local, boolean patched) throws Exception {
      var systems = new ArrayList<StarSystem>();
      Token remote = new Token(0);
      for (int i = 0; i < 128; i++) {
        var system = blank(StarSystem.class);
        field(BaseLocation.class, "location").set(system, new Vector2f(i == 0 ? 0.25f : i * 20, 0));
        var repo = new Repo();
        if (i == 0) repo.all.add(remote.token);
        field(BaseLocation.class, "objects").set(system, repo);
        systems.add(system);
      }
      field(CampaignEngine.class, "starSystems").set(engine, systems);
      long before = metric("FALLBACKS");
      expect(remote);
      remote.offline = true;
      expect(local);
      remote.offline = false;
      remote.tagged = false;
      expect(local);
      remote.tagged = true;
      expect(remote);
      if (patched) check(metric("BUILDS") > 0 && metric("HITS") > 0 && metric("FALLBACKS") == before,
          "system index inactive");
    }
  }
}
