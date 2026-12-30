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

/** Observe only RC10's already selected positional one-shots. OpenAL stays disabled. */
public final class PilotSounds {
  private static final Pattern FILE = Pattern.compile(
      "sounds/(?:sfx_(?:wpn_guns|wpn_energy|wpn_missiles|impacts|shields|systems)|guns)/"
          + "(?!.*(?:loop|ambien|music|background|theme|track))[a-z0-9_-]+[.]ogg", Pattern.CASE_INSENSITIVE);
  private static final ThreadLocal<Session> listener = new ThreadLocal<>();
  private static final Supplier<ByteBuffer> MISSING = () -> null;
  private static volatile boolean installed;

  @FunctionalInterface
  public interface Sink {
    void effect(String key, float pitch, float gain, float x, float y, Supplier<ByteBuffer> pcm);
  }

  public static void listen(Sink sink) {
    if (sink == null) listener.remove();
    else {
      if (!installed) throw new IllegalStateException("Missing pilot sound hook");
      listener.set(new Session(sink));
    }
  }

  // Enumerate the registered files, never ask a group to pick another random sound.
  private static final class Session {
    final Sink sink;
    final HashMap<String, Supplier<ByteBuffer>> clips = new HashMap<>();
    final HashSet<Path> roots = new HashSet<>();

    Session(Sink sink) {
      this.sink = sink;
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
    String type = "(Lcom/fs/starfarer/loading/specs/whilesuper;FFFFFF)Lsound/Sound;";
    var target = model.methods().stream().filter(m -> m.methodName().equalsString("o00000")
        && m.methodType().equalsString(type) && m.flags().has(java.lang.reflect.AccessFlag.STATIC)
        && m.code().isPresent()).findFirst().orElseThrow();
    var result = cf.transformClass(model, ClassTransform.transformingMethods(m -> m == target,
        MethodTransform.transformingCode(new CodeTransform() {
          public void accept(CodeBuilder b, CodeElement e) { b.with(e); }

          public void atStart(CodeBuilder b) {
            b.aload(0).fload(1).fload(2).fload(3).fload(4)
                .invokestatic(PilotSounds.class.describeConstable().orElseThrow(), "event",
                    MethodTypeDesc.ofDescriptor("(Lcom/fs/starfarer/loading/specs/whilesuper;FFFF)V"));
          }
        })));
    installed = true;
    return result;
  }

  public static void event(whilesuper spec, float pitch, float gain, float x, float y) {
    var session = listener.get();
    if (session == null || spec == null) return;
    var key = spec.String();
    if (!session.clips.containsKey(key)) return;
    pitch *= spec.Ó00000();
    gain *= spec.Ò00000() * StarfarerSettings.öØ0000();
    if (pitch > 0 && gain > 0 && Float.isFinite(pitch) && Float.isFinite(gain)
        && Float.isFinite(x) && Float.isFinite(y)) {
      var pcm = session.clips.computeIfAbsent(key, session::resolve);
      if (pcm != MISSING) session.sink.effect(key, pitch, gain, x, y, pcm);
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
