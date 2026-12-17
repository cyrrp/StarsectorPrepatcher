package com.fs.starfarer.api;

import com.starsector.prepatcher.agent.PrepatcherLog;
import java.nio.file.Path;

/** LWJGL owns the context. Serialize reopen with the beginning of LWJGL teardown. */
public final class StarsectorPrepatcherAudio {
  private static Path directory;
  private static boolean prepared;
  private static Thread worker;

  private StarsectorPrepatcherAudio() {}

  static void configure(Path modRoot) {
    directory = modRoot.resolve("lib/windows").toAbsolutePath();
  }

  private static native boolean prepare();
  private static native boolean attach();
  private static native int update();
  private static native void detach();

  public static synchronized String[] prefer(String[] original) {
    if (directory == null || worker != null) return original;
    try {
      String library = "StarsectorPrepatcherOpenAL.dll";
      System.load(directory.resolve("FollowDefaultAudioDevice.dll").toString());
      System.load(directory.resolve(library).toString());
      prepared = prepare();
      if (prepared) {
        // The JVM already loaded this private module by absolute Unicode path.
        // LWJGL 2 can reuse its ASCII basename even under a non-ASCII game path.
        String[] paths = new String[original.length + 1];
        paths[0] = library;
        System.arraycopy(original, 0, paths, 1, original.length);
        return paths;
      }
      PrepatcherLog.warn("followDefaultAudioDevice: backend lacks device events, keeping original audio");
    } catch (LinkageError | RuntimeException failure) {
      PrepatcherLog.warn("followDefaultAudioDevice: keeping original audio: " + failure);
    }
    return original;
  }

  public static synchronized void start() {
    if (!prepared || worker != null) return;
    try {
      if (!attach()) {
        stop();
        PrepatcherLog.warn("followDefaultAudioDevice: no private OpenAL context, monitor disabled");
        return;
      }
      worker = new Thread(StarsectorPrepatcherAudio::monitor, "Prepatcher audio output");
      worker.setDaemon(true);
      worker.start();
      PrepatcherLog.info("followDefaultAudioDevice: watching Windows playback device");
    } catch (LinkageError | RuntimeException failure) {
      stop();
      PrepatcherLog.warn("followDefaultAudioDevice: cannot monitor output: " + failure);
    }
  }

  private static void monitor() {
    boolean waiting = false;
    try {
      while (true) {
        Thread.sleep(waiting ? 2000 : 500);
        synchronized (StarsectorPrepatcherAudio.class) {
          if (worker != Thread.currentThread()) return;
          int result = update();
          if (result > 0) PrepatcherLog.info("followDefaultAudioDevice: switched playback device");
          if (result < 0 && !waiting) PrepatcherLog.warn("followDefaultAudioDevice: waiting for playback device");
          waiting = result < 0;
        }
      }
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    }
  }

  public static synchronized void stop() {
    if (worker != null) {
      worker.interrupt();
      worker = null;
    }
    if (prepared) {
      prepared = false;
      detach();
    }
  }
}
