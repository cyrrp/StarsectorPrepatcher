import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.client.LatestFrames;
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
  private final Path index, partial;
  private Throwable failure;
  private int count;
  private long events;
  private boolean complete;

  interface Materials {
    void publish() throws IOException;
  }
  private final Materials materials;

  FrameSampler(Path path, int intervalMs) {
    this(path, intervalMs, null);
  }

  FrameSampler(Path path, int intervalMs, Materials materials) {
    this.materials = materials;
    if (intervalMs < 1) throw new IllegalArgumentException("Positive sample interval required");
    index = path;
    partial = path.resolveSibling(path.getFileName() + ".part");
    worker = Thread.ofPlatform().name("Independent frame reader").inheritInheritableThreadLocals(false)
        .start(() -> read(TimeUnit.MILLISECONDS.toNanos(intervalMs)));
  }

  void publish(CombatFrame frame) {
    if (complete) throw new IllegalStateException("Frame after final tick");
    feed.publish(frame);
    count++;
    events += frame.events().size();
  }

  // An encounter can end before its limit. Only its owner knows the actual final tick.
  void complete(int lastTick) {
    if (complete || lastTick < 0 || count != lastTick + 1L)
      throw new IllegalStateException("Invalid final tick " + lastTick + " after " + count + " frames");
    complete = true;
  }

  private void read(long interval) {
    try {
      sample(partial, index.resolveSibling("view.hlv"), interval);
    } catch (Throwable problem) {
      failure = problem;
    }
  }

  private void sample(Path path, Path latest, long interval) throws IOException {
    try (var out = Files.newBufferedWriter(path)) {
      var live = Boolean.getBoolean("liveView") ? new ViewPublisher(latest) : null;
      boolean effects = live != null && Boolean.getBoolean("liveEffects");
      long received = 0, signals = 0, missed = 0, lost = 0, samples = 0;
      out.write("first\tlast\tlostTicks\tlostSignals\tsignals\tpreviousElapsed\telapsed\trng\n");
      while (!feed.finished()) {
        var batch = feed.poll();
        if (batch != null) {
          var first = batch.frames().getFirst().view();
          var last = batch.latest();
          long n = 0;
          missed += batch.lostTicks();
          lost += batch.lostSignals();
          for (var frame : batch.frames()) {
            if (received + missed != frame.view().tick()) throw new IOException("Broken frame sequence");
            n += frame.events().size();
            received++;
          }
          if (live != null && materials != null) materials.publish();
          if (effects) live.publish(batch, signals + lost, signals + lost + n);
          else if (live != null) live.publish(last);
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
    // Closing on the producer's exceptional path still drains the worker. Never
    // turn the last available sample of an aborted battle into a success marker.
    if (complete) Files.move(partial, index, StandardCopyOption.ATOMIC_MOVE);
  }
}
