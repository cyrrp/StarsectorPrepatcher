package com.starsector.prepatcher.headless.client;

import com.starsector.prepatcher.headless.CombatFrame;
import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Lossless recording on a separate thread. A slow disk may throttle an explicit recording,
 * but the writer never asks the game to step, acquires live state or runs any display code.
 */
public final class FrameArchive implements AutoCloseable {
  public interface Sink extends AutoCloseable {
    void commit(CombatFrame frame) throws IOException;
    @Override
    void close() throws IOException;
  }

  private static final Object END = new Object();
  private final Thread owner = Thread.currentThread();
  private final ArrayBlockingQueue<Object> queue = new ArrayBlockingQueue<>(8);
  private final Thread worker;
  private volatile Throwable failure;
  private boolean closed;

  public FrameArchive(Sink sink) {
    worker =
        Thread.ofPlatform().name("Combat recording").inheritInheritableThreadLocals(false).start(() -> write(sink));
  }

  private void write(Sink sink) {
    try (sink) {
      for (;;) {
        Object frame = queue.take();
        if (frame == END) return;
        sink.commit((CombatFrame) frame);
      }
    } catch (Throwable problem) {
      failure = problem;
    }
  }

  private void check() throws IOException {
    if (owner != Thread.currentThread()) throw new IllegalStateException("Recording owner required");
    if (failure != null) throw new IOException("Combat recording failed", failure);
  }

  public void publish(CombatFrame frame) throws IOException {
    check();
    if (closed) throw new IllegalStateException("Recording closed");
    try {
      while (!queue.offer(frame, 50, TimeUnit.MILLISECONDS)) check();
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
      throw new IOException("Recording interrupted", stopped);
    }
  }

  @Override
  public void close() throws IOException {
    if (owner != Thread.currentThread()) throw new IllegalStateException("Recording owner required");
    if (closed) return;
    closed = true;
    boolean interrupted = Thread.interrupted();
    boolean sent = false;
    while (worker.isAlive()) {
      try {
        if (!sent) sent = queue.offer(END, 50, TimeUnit.MILLISECONDS);
        if (sent) worker.join();
      } catch (InterruptedException wait) {
        interrupted = true;
      }
    }
    queue.clear();
    if (interrupted) Thread.currentThread().interrupt();
    check();
    if (interrupted) throw new IOException("Interrupted while finishing the combat recording");
  }
}
