package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.specs.whilesuper;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.util.C;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.*;
import java.lang.constant.MethodTypeDesc;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Observe RC10's already selected effects and engine loops. OpenAL stays disabled. */
public final class PilotSounds {
  private static final Pattern FILE = Pattern.compile(
      "sounds/(?:sfx_(?:wpn_guns|wpn_energy|wpn_missiles|impacts|shields|systems|engines)|guns)/"
          + "(?!.*(?:loop|ambien|music|background|theme|track))[a-z0-9_-]+[.]ogg", Pattern.CASE_INSENSITIVE);
  private static final ThreadLocal<Session> listener = new ThreadLocal<>();
  private static final Supplier<ByteBuffer> MISSING = () -> null;
  private static volatile boolean installed;

  @FunctionalInterface
  public interface Sink {
    void effect(int channel, String key, float pitch, float gain, float x, float y, Supplier<ByteBuffer> pcm);
  }

  public static void listen(Sink sink) {
    if (sink == null) listener.remove();
    else {
      if (!installed) throw new IllegalStateException("Missing pilot sound hook");
      listener.set(new Session(sink));
    }
  }

  // An engine controller stays on the owner thread. Only its mixer channel crosses the link.
  private static final class Engine {
    Object source;
    String key;
    int last;
    float x, y, pitch;

    float distance2(float ax, float ay) {
      float dx = x - ax, dy = y - ay;
      return dx * dx + dy * dy;
    }
  }

  public static void beginStep(float cameraX, float cameraY) {
    var session = listener.get();
    if (session == null) return;
    session.cx = cameraX;
    session.cy = cameraY;
    session.tick++;
    // RC10 moves unrenewed voices out of the active group after one missed step.
    // The client continues playing their fade without retaining the controller here.
    for (var engine : session.engines)
      if (session.tick - engine.last > 1) engine.source = null;
  }

  // Enumerate the registered files, never ask a group to pick another random sound.
  private static final class Session {
    final Sink sink;
    final Engine[] engines = new Engine[10];
    int tick;
    float cx, cy;
    final HashMap<String, Supplier<ByteBuffer>> clips = new HashMap<>();
    final HashSet<Path> roots = new HashSet<>();

    Session(Sink sink) {
      this.sink = sink;
      for (int i = 0; i < engines.length; i++) engines[i] = new Engine();
      roots.add(Path.of("").toAbsolutePath().normalize());
      var mods = Path.of(System.getProperty("com.fs.starfarer.settings.paths.mods", "../mods")).toAbsolutePath().normalize();
      for (var mod : ModManager.getInstance().getEnabledMods()) {
        var root = Path.of(mod.getPath()).toAbsolutePath().normalize();
        if (mods.equals(root.getParent())) roots.add(root);
      }
      try {
        var group = Class.forName("com.fs.starfarer.loading.specs.float");
        var files = group.getMethod("o00000");
        for (var entry : SpecStore.o00000(group)) {
          if (entry == null || entry.getClass() != group) continue;
          for (var item : (List<?>) files.invoke(entry)) {
            if (!(item instanceof whilesuper sound)) continue;
            var key = sound.String();
            if (key != null && FILE.matcher(key).matches()) clips.put(key, null);
          }
        }
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException("Cannot inspect the RC10 sound registry", e);
      }
    }

    // Match RC10's nearby loop grouping. Renew a voice only on the originating controller.
    int channel(Object source, String key, float x, float y, float pitch) {
      float dx = x - cx, dy = y - cy;
      if (dx * dx + dy * dy > 1800 * 1800) return -1;
      int slot = -1;
      for (int i = 0; i < engines.length; i++) {
        var e = engines[i];
        if (e.source == null) {
          // Prefer unused channels, then the oldest fade if all have been used.
          if (slot < 0 || e.last < engines[slot].last) slot = i;
        } else if (e.key.equals(key) && Math.abs(e.pitch - pitch) <= .2f && e.distance2(x, y) <= 1050 * 1050) {
          if (source != e.source || e.last == tick) return -1;
          slot = i;
          break;
        }
      }
      if (slot < 0) return -1;
      var e = engines[slot];
      e.source = source;
      e.key = key;
      e.last = tick;
      e.x = x;
      e.y = y;
      e.pitch = pitch;
      return slot + 1;
    }

    // Only the owner touches the file loader. Its file lookup leaves one-shot stream filters alone.
    Supplier<ByteBuffer> resolve(String key) {
      try {
        var file = C.Object().o00000(key, true, true);
        if (file == null) return MISSING;
        var path = file.toPath().toAbsolutePath().normalize();
        var root = path.getParent().getParent().getParent();
        if (!roots.contains(root) || !root.relativize(path).toString().replace('\\', '/').equalsIgnoreCase(key))
          return MISSING;
        return () -> decode(path);
      } catch (IOException | RuntimeException unavailable) {
        return MISSING;
      }
    }
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    if (!"com/fs/starfarer/String/oO0O".equals(name)) return null;
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    String spec = "(Lcom/fs/starfarer/loading/specs/whilesuper;";
    String shot = spec + "FFFFFF)Lsound/Sound;", loop = spec + "Ljava/lang/Object;FFFFFF)V";
    var targets = model.methods().stream().filter(m -> m.methodName().equalsString("o00000")
        && (m.methodType().equalsString(shot) || m.methodType().equalsString(loop))
        && m.flags().has(java.lang.reflect.AccessFlag.STATIC) && m.code().isPresent()).toList();
    if (targets.size() != 2) throw new IllegalStateException("Missing RC10 positional sound entries");
    var hook = MethodTypeDesc.ofDescriptor(spec + "Ljava/lang/Object;FFFF)V");
    var result = cf.transformClass(model, (builder, item) -> {
      if (item instanceof MethodModel m && targets.contains(m)) {
        boolean repeat = m.methodType().equalsString(loop);
        builder.transformMethod(m, MethodTransform.transformingCode(new CodeTransform() {
          public void accept(CodeBuilder b, CodeElement e) { b.with(e); }

          public void atStart(CodeBuilder b) {
            var skip = b.newLabel();
            if (repeat) b.aload(1).ifnull(skip);
            b.aload(0);
            if (repeat) b.aload(1);
            else b.aconst_null();
            int i = repeat ? 2 : 1;
            b.fload(i).fload(i + 1).fload(i + 2).fload(i + 3)
                .invokestatic(PilotSounds.class.describeConstable().orElseThrow(), "event", hook)
                .labelBinding(skip);
          }
        }));
      } else builder.with(item);
    });
    installed = true;
    return result;
  }

  public static void event(whilesuper spec, Object source, float pitch, float gain, float x, float y) {
    var session = listener.get();
    if (session == null || spec == null) return;
    var key = spec.String();
    if (!session.clips.containsKey(key) || source != null && !key.startsWith("sounds/sfx_engines/")) return;
    pitch *= spec.Ó00000();
    gain *= spec.Ò00000() * StarfarerSettings.öØ0000();
    if (pitch > 0 && gain > 0 && Float.isFinite(pitch) && Float.isFinite(gain)
        && Float.isFinite(x) && Float.isFinite(y)) {
      int channel = source == null ? 0 : session.channel(source, key, x, y, pitch);
      if (channel < 0) return;
      var pcm = session.clips.computeIfAbsent(key, session::resolve);
      if (pcm != MISSING) session.sink.effect(channel, key, pitch, gain, x, y, pcm);
    }
  }

  // On the sender, once per file. The staged sounds directory can itself be a junction.
  private static ByteBuffer decode(Path path) {
    try {
      var root = path.getParent().getParent();
      if (Files.isSymbolicLink(root) || Files.isSymbolicLink(root.getParent())) return null;
      var file = root.toRealPath().resolve(root.relativize(path));
      if (!file.toRealPath().equals(file) || !Files.isRegularFile(file) || Files.size(file) > 1 << 20) return null;
      var ogg = Class.forName("sound.oOoO");
      try (var source = Files.newInputStream(file);
          var in = (InputStream) ogg.getConstructor(InputStream.class, boolean.class).newInstance(source, false)) {
        int channels = (int) ogg.getMethod("Ó00000").invoke(in);
        int rate = (int) ogg.getMethod("new").invoke(in);
        if (rate < 8000 || rate > 96000 || channels != 1) return null;
        var pcm = new ByteArrayOutputStream();
        var block = new byte[16384];
        // RC10's InputStream ignores a nonzero offset.
        for (int n; (n = in.read(block)) != -1;) {
          if (n == 0 || pcm.size() + n > 1 << 20) return null;
          pcm.write(block, 0, n);
        }
        if (pcm.size() == 0 || (pcm.size() & 1) != 0) return null;
        return ByteBuffer.allocate(4 + pcm.size()).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(rate).put(pcm.toByteArray()).flip();
      }
    } catch (IOException | ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
      return null;
    }
  }
}
