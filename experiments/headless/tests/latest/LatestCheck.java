import com.starsector.prepatcher.headless.client.FrameArchive;
import com.starsector.prepatcher.headless.CombatEvent.Splinter;
import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatView;
import com.starsector.prepatcher.headless.CombatView.*;
import com.starsector.prepatcher.headless.client.LatestFrames;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

public final class LatestCheck {
  private static void require(boolean value) {
    if (!value) throw new AssertionError();
  }

  private static void rejects(Class<? extends RuntimeException> expected, Runnable action) {
    try {
      action.run();
      throw new AssertionError("Unexpected success");
    } catch (RuntimeException e) {
      if (!expected.isInstance(e)) throw e;
    }
  }

  private static float elapsed(int tick) {
    return tick < 0 ? 0f : tick / 3 * .125f;
  }
  private static int count(int tick) {
    return (3 * tick + 1) % 5;
  }
  private static long signalsBefore(int tick) {
    long signals = 10L * (tick / 5);
    for (int i = 0; i < tick % 5; i++) signals += count(i);
    return signals;
  }

  private static CombatFrame frame(int tick) {
    var signals = new ArrayList<CombatFrame.Signal>();
    for (int i = 0; i < count(tick); i++) signals.add(new CombatFrame.Signal(i, 32L * tick + i, new Splinter.Drop(7)));
    var surface = switch (tick % 3) {
      case 0 -> (Surface) null;
      case 1 -> new Surface(tick, 50, 20, 10, 5, 0, 0, 1, 1);
      default -> Surface.EMPTY;
    };
    var ship = new Ship(7, 0, "test", new Asset("test.png", 50, 20, 10, 5), surface, tick, 20, 1, 0, 0, 500, 0, false,
        false, 0, 0, 0, List.of(new Mount("slot", "test", tick, 20, tick, 0, 0, 1, false)));
    var result =
        new CombatFrame(new CombatView(tick, elapsed(tick), List.of(ship), List.of(), List.of()), ~tick, signals);
    signals.clear();
    require(result.events().size() == count(tick));
    return result;
  }

  private static final class Reader {
    int next;
    long delivered, lost;

    void accept(LatestFrames.Batch batch, int capacity) {
      var frames = batch.frames();
      require(!frames.isEmpty() && frames.size() <= capacity && batch.latest() == frames.getLast());
      int start = frames.getFirst().view().tick();
      require(start >= next && batch.lostTicks() == start - next);
      require(batch.lostSignals() == signalsBefore(start) - signalsBefore(next));
      require(batch.previousElapsed() == elapsed(start - 1));
      lost += batch.lostSignals();
      next = start;
      for (var item : frames) {
        require(item.equals(frame(next++)));
        delivered += item.events().size();
      }
      require(delivered + lost == signalsBefore(next));
    }
  }

  private static void lifecycle() throws Exception {
    rejects(IllegalArgumentException.class, () -> new LatestFrames(0));
    var empty = new LatestFrames(1);
    require(empty.poll() == null && !empty.finished());
    empty.close();
    require(empty.finished() && empty.poll() == null);
    var stream = new LatestFrames(3);
    var reader = new Reader();
    rejects(IllegalArgumentException.class, () -> stream.publish(frame(1)));
    stream.publish(frame(0));
    rejects(IllegalArgumentException.class, () -> stream.publish(frame(0)));
    var initial = stream.poll();
    reader.accept(initial, 3);
    require(initial.lostTicks() == 0 && stream.poll() == null);
    rejects(UnsupportedOperationException.class, initial.frames()::clear);
    rejects(UnsupportedOperationException.class, initial.latest().events()::clear);
    var foreign = new FutureTask<Void>(() -> {
      rejects(IllegalStateException.class, stream::poll);
      rejects(IllegalStateException.class, stream::finished);
      rejects(IllegalStateException.class, stream::close);
      rejects(IllegalStateException.class, () -> stream.publish(frame(1)));
      return null;
    });
    Thread.ofPlatform().start(foreign);
    foreign.get();
    var archive = new ArrayList<CombatFrame>();
    try (var recording = new FrameArchive(new FrameArchive.Sink() {
      @Override
      public void commit(CombatFrame frame) {
        archive.add(frame);
      }
      @Override
      public void close() {}
    })) {
      for (int tick = 1; tick <= 9; tick++) {
        var one = frame(tick);
        stream.publish(one);
        recording.publish(one);
        if (tick == 3) {
          var all = stream.poll();
          reader.accept(all, 3);
          require(all.lostTicks() == 0 && all.frames().size() == 3);
        }
      }
    }
    stream.close();
    require(!stream.finished() && archive.size() == 9);
    var tail = stream.poll();
    reader.accept(tail, 3);
    require(tail.lostTicks() == 3 && tail.frames().getFirst() == archive.get(6));
    require(stream.finished() && stream.poll() == null && initial.latest().equals(frame(0)));
    rejects(IllegalStateException.class, () -> stream.publish(frame(10)));
  }

  private static void stalled() throws Exception {
    var ready = new CompletableFuture<LatestFrames>();
    var resume = new CountDownLatch(1);
    var producer = new FutureTask<Void>(() -> {
      try (var stream = new LatestFrames(4)) {
        stream.publish(frame(0));
        ready.complete(stream);
        resume.await();
        for (int i = 1; i <= 150_000; i++) stream.publish(frame(i));
      }
      return null;
    });
    Thread.ofPlatform().daemon().start(producer);
    var stream = ready.get(10, TimeUnit.SECONDS);
    var reader = new Reader();
    var first = stream.poll();
    reader.accept(first, 4);
    resume.countDown();
    // Keep a frame, stop consuming completely and require publication AND close to finish.
    producer.get(30, TimeUnit.SECONDS);
    var tail = stream.poll();
    reader.accept(tail, 4);
    require(tail.lostTicks() == 149_996 && stream.finished() && first.latest().equals(frame(0)));
  }

  private static void race(int capacity) throws Exception {
    var stream = new LatestFrames(capacity);
    var task = new FutureTask<Void>(() -> {
      var reader = new Reader();
      while (!stream.finished()) {
        var batch = stream.poll();
        if (batch != null) reader.accept(batch, capacity);
        else Thread.onSpinWait();
      }
      require(reader.next == 50_001 && stream.poll() == null);
      return null;
    });
    Thread.ofPlatform().daemon().start(task);
    for (int i = 0; i <= 50_000; i++) stream.publish(frame(i));
    stream.close();
    task.get(30, TimeUnit.SECONDS);
  }

  public static void main(String[] args) throws Exception {
    lifecycle();
    stalled();
    for (int capacity : new int[]{1, 2, 17, 128}) race(capacity);
    System.out.println("Latest frames passed, including overflow, exact signal counts and final delivery");
  }
}
