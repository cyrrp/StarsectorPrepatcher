package com.starsector.prepatcher.headless.client;

import com.starsector.prepatcher.headless.CombatFrame;
import com.starsector.prepatcher.headless.CombatView;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** Optional independent frame reader for measuring what remains available to a slow client.
 * This class has no game dependencies. It never schedules a tick or retains an engine. */
public final class FrameSampler implements AutoCloseable {
  private final LatestFrames feed = new LatestFrames(8);
  private final Thread worker;
  private final Path index, partial;
  private Throwable failure;
  private int count;
  private long events;
  private boolean complete;

  /** Called on the sampler thread before a new view becomes visible. */
  @FunctionalInterface
  public interface Materials {
    void publish() throws IOException;
  }

  @FunctionalInterface
  public interface VisibleMaterials {
    void publish(CombatView view) throws IOException;
  }

  /** Record frames.tsv alone in a fresh battle directory. */
  public FrameSampler(Path directory, int intervalMs) {
    this(directory, intervalMs, null, false, null);
  }

  /** Also publish view.hlv with optional texture bindings and EMP events. */
  public static FrameSampler live(Path directory, int intervalMs, boolean bindings, boolean effects,
      Materials materials) {
    return new FrameSampler(directory, intervalMs, new ViewPublisher(directory.resolve("view.hlv"), bindings), effects,
        materials == null ? null : view -> materials.publish());
  }

  /** HLV5 adds MagicFakeBeam events and the selected MagicRender sprites with explicit materials. */
  public static FrameSampler liveMagic(Path directory, int intervalMs, Materials materials, Set<String> resources) {
    java.util.Objects.requireNonNull(materials);
    if (resources.isEmpty()) throw new IllegalArgumentException("Expected a sprite texture selection");
    return new FrameSampler(directory, intervalMs, new ViewPublisher(directory.resolve("view.hlv"), true, resources),
        true, view -> materials.publish());
  }

  /** HLV5 with self-contained exhaust samples. Ships alone need no explicit sprite selection. */
  public static FrameSampler liveTrails(Path directory, int intervalMs, VisibleMaterials materials,
      Set<String> resources) {
    java.util.Objects.requireNonNull(materials);
    return new FrameSampler(directory, intervalMs,
        new ViewPublisher(directory.resolve("view.hlv"), true, resources, true), true, materials);
  }

  /** Only request materials for the scene the reader actually publishes. */
  public static FrameSampler live(Path directory, int intervalMs, boolean effects, VisibleMaterials materials) {
    return new FrameSampler(directory, intervalMs, new ViewPublisher(directory.resolve("view.hlv"), true), effects,
        materials);
  }

  private FrameSampler(Path directory, int intervalMs, ViewPublisher live, boolean effects,
      VisibleMaterials materials) {
    if (intervalMs < 1) throw new IllegalArgumentException("Positive sample interval required");
    index = directory.resolve("frames.tsv");
    partial = directory.resolve("frames.tsv.part");
    worker = Thread.ofPlatform().name("Independent frame reader").inheritInheritableThreadLocals(false).start(() -> {
      try {
        sample(TimeUnit.MILLISECONDS.toNanos(intervalMs), live, effects, materials);
      } catch (Throwable problem) {
        failure = problem;
      }
    });
  }

  /** Publish each commit on the creating thread, starting at tick zero. */
  public void publish(CombatFrame frame) {
    if (complete) throw new IllegalStateException("Frame after final tick");
    feed.publish(frame);
    count++;
    events += frame.events().size();
  }

  /** Only mark successful battles complete. Close commits the index after the final snapshot. */
  public void complete(int lastTick) {
    if (complete || lastTick < 0 || count != lastTick + 1L)
      throw new IllegalStateException("Invalid final tick " + lastTick + " after " + count + " frames");
    complete = true;
  }

  private void sample(long interval, ViewPublisher live, boolean effects, VisibleMaterials materials)
      throws IOException {
    try (var out = Files.newBufferedWriter(partial)) {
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
          if (materials != null) materials.publish(last.view());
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
