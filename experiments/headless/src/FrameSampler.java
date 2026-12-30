import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.LatestFrames;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** Optional independent frame reader for measuring what remains available to a slow client.
 * This class has no game dependencies. It never schedules a tick or retains an engine. */
final class FrameSampler implements AutoCloseable {
  private final LatestFrames feed = new LatestFrames(8);
  private final Thread worker;
  private Throwable failure;
  private int count;
  private long events;

  FrameSampler(Path path, int intervalMs) {
    if (intervalMs < 1) throw new IllegalArgumentException("Positive sample interval required");
    worker = Thread.ofPlatform().name("Independent frame reader").inheritInheritableThreadLocals(false)
        .start(() -> read(path, TimeUnit.MILLISECONDS.toNanos(intervalMs)));
  }

  void publish(CombatFrame frame) {
    feed.publish(frame);
    count++;
    events += frame.events().size();
  }

  private void read(Path path, long interval) {
    // An encounter can end before its tick limit. Publish the completed index
    // only after the final live view is in place and all counters agree.
    var partial = path.resolveSibling(path.getFileName() + ".part");
    try {
      sample(partial, path.resolveSibling("view.hlv"), interval);
      Files.move(partial, path, StandardCopyOption.ATOMIC_MOVE);
    } catch (Throwable problem) {
      failure = problem;
    }
  }

  private void sample(Path path, Path latest, long interval) throws IOException {
    try (var out = Files.newBufferedWriter(path)) {
      var live = Boolean.getBoolean("liveView") ? new ViewPublisher(latest) : null;
      long received = 0, signals = 0, missed = 0, lost = 0, samples = 0;
      out.write("first\tlast\tlostTicks\tlostSignals\tsignals\tpreviousElapsed\telapsed\trng\n");
      while (!feed.finished()) {
        var batch = feed.poll();
        if (batch != null) {
          var first = batch.frames().getFirst().view();
          var last = batch.latest();
          if (live != null) live.publish(last);
          long n = 0;
          missed += batch.lostTicks();
          lost += batch.lostSignals();
          for (var frame : batch.frames()) {
            if (received + missed != frame.view().tick()) throw new IOException("Broken frame sequence");
            n += frame.events().size();
            received++;
          }
          samples++;
          signals += n;
          out.write(first.tick() + "\t" + last.view().tick() + "\t" + batch.lostTicks() + "\t" + batch.lostSignals()
              + "\t" + n + "\t" + batch.previousElapsed() + "\t" + last.view().elapsed() + "\t"
              + Long.toHexString(last.fingerprint()) + "\n");
        }
        if (!feed.finished()) LockSupport.parkNanos(interval);
      }
      // The producer closes the stream after writing its counters.
      if (received + missed != count || signals + lost != events)
        throw new IOException("Incomplete frame or signal accounting");
      System.out.printf("[Sampler] samples=%d received=%d missed=%d signals=%d lost=%d%n", samples, received, missed,
          signals, lost);
    }
  }

  @Override
  public void close() throws IOException {
    feed.close();
    boolean interrupted = Thread.interrupted();
    while (worker.isAlive()) {
      LockSupport.unpark(worker);
      try {
        worker.join();
      } catch (InterruptedException stopped) {
        interrupted = true;
      }
    }
    if (interrupted) Thread.currentThread().interrupt();
    if (failure != null) throw new IOException("Frame consumer failed", failure);
    if (interrupted) throw new IOException("Interrupted while finishing frame samples");
  }
}
