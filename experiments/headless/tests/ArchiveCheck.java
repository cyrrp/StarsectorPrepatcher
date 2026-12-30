import com.starsector.prepatcher.headless.client.FrameArchive;
import com.starsector.prepatcher.headless.client.ScenePayload;
import com.starsector.prepatcher.headless.client.SceneWriter;
import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatEvent.*;
import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatView;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Can also run without the game, OpenGL, a device or any mod JAR on the class path. */
final class ArchiveCheck {
  private static void immutable(Class<?> type) {
    if (type.isPrimitive() || type == Integer.class || type == String.class) return;
    if (type.isSealed()) {
      for (var member : type.getPermittedSubclasses()) immutable(member);
    } else if (type.isRecord()) {
      for (var field : type.getRecordComponents()) immutable(field.getType());
    } else throw new AssertionError("Unexpected event reference " + type);
  }

  private static void payload(CombatEvent value, int source, int kind, String expected) {
    var signal = new CombatFrame.Signal(3, -17L, value);
    if (signal.source() != source || value.code() != kind || signal.payload() != value
        || !ScenePayload.format(value).equals(expected))
      throw new AssertionError(value);
  }

  private static void formats() {
    immutable(CombatFrame.Signal.class);
    for (int kind = 1; kind <= 3; kind++) {
      var name = List.of("", "TRAIL", "JET", "IMPACT").get(kind);
      payload(new Effect(kind, 8, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13), 8, kind,
          name + "\t1.0\t2.0\t3.0\t4.0\t5.0\t6.0\t7.0\t8.0\t9.0\t10.0\t11.0\t12.0\t13.0");
    }
    payload(new Debris.Hit(-0f, .25f, Float.MIN_VALUE, Float.MAX_VALUE, 45, 80, 10), 0, 4,
        "DEBRIS\t-0.0\t0.25\t1.4E-45\t3.4028235E38\t45.0\t80.0\t10.0");
    payload(new Debris.Burst(1, 2, 3, 4, "SMALL", 5, 6, 7, 8, 9, 10, null), 0, 5,
        "BURST\t1.0\t2.0\t3.0\t4.0\tSMALL\t5\t6.0\t7.0\t8.0\t9.0\t10.0\tnull");
    payload(new Splinter.Hit(9, 1, 2, 3, 4, 5, 6), 9, 6, "SPLINTER\t1.0\t2.0\t3.0\t4.0\t5.0\t6.0");
    payload(new Splinter.Drop(9), 9, 7, "DROP");
    payload(new Magic.Beam(1, 2, 3, 4, 5, 6, 7, -8, 9), 0, 8, "MAGIC\tBEAM\t1.0\t2.0\t3.0\t4.0\t5.0\t6.0\t7.0\t-8\t9");
    var image = new Magic.Image("a\t\n\r星", 1, 2, 3, 4, 5, -6, .7f, 8, 9, 10, 11, 12, 13);
    var noise = new Magic.Noise(28, 29, 30, 31, 32, 33, 34, true, 35, 36, 37, 38);
    payload(
        new Magic.Sprite("OBJECT", 17, "layer", "", image, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, true, false, 24, 25,
            26, 27, noise),
        17, 8,
        "MAGIC\tOBJECT\tlayer\t\ta\\t\\n\\r星\t1.0\t2.0\t3.0\t4.0\t5.0\t-6\t0.7\t8\t9\t10.0\t11.0\t12.0\t13.0"
            + "\t14.0\t15.0\t16.0\t17.0\t18.0\t19.0\t20.0\t21.0\t22.0\t23.0\t1\t0\t24.0\t25.0\t26.0\t27.0"
            + "\t28.0\t29.0\t30.0\t31.0\t32.0\t33.0\t34.0\t1\t35.0\t36.0\t37.0\t38.0");
    payload(new Arc(1, 2, 3, 4, 5, -6, 7, 8, 9, 10, 11), 0, 9,
        "ARC\t1.0\t2.0\t3.0\t4.0\t5\t-6\t7.0\t8.0\t9.0\t10.0\t11.0");
    payload(new Exhaust.Start(1, -2, 3, 4, 5, 6, 7, "WIDEN", "GLOW"), 0, 10,
        "EXHAUST\tSTART\t1\t-2\t3.0\t4.0\t5.0\t6.0\t7.0\tWIDEN\tGLOW");
    payload(new Exhaust.Point(1, 2, 3, 4, 5, 6), 0, 10, "EXHAUST\tPOINT\t1\t2.0\t3.0\t4.0\t5.0\t6.0");
    payload(new Exhaust.Break(1), 0, 10, "EXHAUST\tBREAK\t1");
    payload(new Exhaust.Stop(1), 0, 10, "EXHAUST\tSTOP\t1");
  }

  private static CombatFrame frame(int tick) {
    var signals = new ArrayList<CombatFrame.Signal>();
    signals.add(new CombatFrame.Signal(0, tick + 19L, new Splinter.Drop(7)));
    var result = new CombatFrame(new CombatView(tick, tick / 60f, List.of(), List.of(), List.of()), tick, signals);
    signals.clear();
    try {
      result.events().clear();
      throw new AssertionError("Mutable event list");
    } catch (UnsupportedOperationException ok) {}
    return result;
  }

  private static void waitFor(CountDownLatch latch) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("Recording stalled");
    } catch (InterruptedException stopped) {
      throw new AssertionError(stopped);
    }
  }

  private static void consume() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var calls = new ArrayList<Integer>();
    var owner = Thread.currentThread();
    var finished = new AtomicBoolean();
    try (var archive = new FrameArchive(new FrameArchive.Sink() {
      @Override
      public void commit(CombatFrame frame) {
        if (Thread.currentThread() == owner) throw new AssertionError("Writer on simulation thread");
        entered.countDown();
        waitFor(release);
        int n = calls.size();
        if (frame.view().tick() != n || frame.fingerprint() != n || frame.events().size() != 1
            || frame.events().getFirst().seed() != n + 19L)
          throw new AssertionError("Reordered frame " + n);
        calls.add(n);
      }

      @Override
      public void close() {
        if (!finished.compareAndSet(false, true)) throw new AssertionError("Writer closed twice");
      }
    })) {
      try {
        archive.publish(frame(0));
        waitFor(entered);
        for (int tick = 1; tick <= 8; tick++) archive.publish(frame(tick));
        if (!calls.isEmpty()) throw new AssertionError("Writer did not wait");
      } finally {
        release.countDown();
      }
      for (int tick = 9; tick <= 1000; tick++) archive.publish(frame(tick));
    }
    if (!finished.get() || calls.size() != 1001) throw new AssertionError("Incomplete recording");
  }

  private static void expectFailure(boolean onCommit) throws Exception {
    IOException original = new IOException("Storage unavailable");
    AtomicBoolean finished = new AtomicBoolean();
    try (var archive = new FrameArchive(new FrameArchive.Sink() {
      @Override
      public void commit(CombatFrame frame) throws IOException {
        if (onCommit && frame.view().tick() == 5) throw original;
      }

      @Override
      public void close() throws IOException {
        finished.set(true);
        if (!onCommit) throw original;
      }
    })) {
      for (int tick = 0; tick < 200; tick++) archive.publish(frame(tick));
    } catch (IOException expected) {
      if (expected.getCause() != original || !finished.get()) throw new AssertionError(expected);
      return;
    }
    throw new AssertionError("Writer failure was lost");
  }

  @SuppressWarnings("try") // Deliberately test a rejected close from another thread.
  private static void readBack() throws Exception {
    var path = Path.of("independent-scene.tsv");
    var asset = new CombatView.Asset("test\tfile", 15, 17, 7, 8);
    var first = new CombatView.Surface(44, 15, 17, 7, 8, .25f, .5f, .75f, .5f);
    var checked = new AtomicBoolean();
    try (var archive = new FrameArchive(new SceneWriter(path))) {
      var other = Thread.ofPlatform().start(() -> {
        try {
          archive.publish(frame(0));
          throw new AssertionError("Foreign producer");
        } catch (IllegalStateException expected) {
          try {
            archive.close();
            throw new AssertionError("Foreign close");
          } catch (IllegalStateException rejected) {
            checked.set(true);
          } catch (IOException e) {
            throw new AssertionError(e);
          }
        } catch (IOException e) {
          throw new AssertionError(e);
        }
      });
      other.join();
      if (!checked.get()) throw new AssertionError("Foreign writer was accepted");
      for (int tick = 0; tick < 3; tick++) {
        var ship = new CombatView.Ship(1, 0, "test", asset, tick < 2 ? first : CombatView.Surface.EMPTY, 1, 2, 0, 0, 90,
            2, 1, false, false, 0, 0, 0, List.of());
        var view = new CombatView(tick, tick * .5f, List.of(ship), List.of(), List.of());
        archive.publish(new CombatFrame(view, tick, frame(tick).events()));
      }
    }
    var lines = Files.readAllLines(path);
    var bindings = lines.stream().filter(s -> s.startsWith("SURFACE\t")).toList();
    if (lines.stream().filter(s -> s.startsWith("ASSET\t1\ttest\\tfile\t")).count() != 1
        || !lines.contains("EVENT\t2\t7\t0\t21\tDROP") || !lines.getLast().equals("END\t2\t1") || bindings.size() != 2
        || !bindings.get(0).startsWith("SURFACE\t1\t44\t") || !bindings.get(1).startsWith("SURFACE\t1\t0\t"))
      throw new AssertionError(lines);
  }

  public static void main(String[] args) throws Exception {
    formats();
    consume();
    readBack();
    expectFailure(true);
    expectFailure(false);
    var finished = new AtomicBoolean();
    var archive = new FrameArchive(new FrameArchive.Sink() {
      @Override
      public void commit(CombatFrame frame) {}
      @Override
      public void close() {
        finished.set(true);
      }
    });
    archive.publish(frame(0));
    Thread.currentThread().interrupt();
    try {
      archive.close();
      throw new AssertionError("Interruption lost");
    } catch (IOException expected) {
      if (!Thread.interrupted() || !finished.get()) throw new AssertionError(expected);
    }
    archive.close();
    try {
      archive.publish(frame(1));
      throw new AssertionError("Published a frame after shutdown");
    } catch (IllegalStateException expected) {}
    System.out.println("PASS asynchronous recording, immutable signals, 1001 frames, failure and interruption");
  }
}
