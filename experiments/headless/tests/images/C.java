package com.fs.util;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.lang.String;
import java.util.HashMap;
import java.util.Map;

/** Test-only VFS for the installed com.fs.graphics.L, including its private String decoder. */
public final class C {
  public static final AssertionError aborted = new AssertionError("Simulated VFS failure during startup");
  public static final Map<String, byte[]> files = new HashMap<>();
  public static final Map<String, Integer> reads = new HashMap<>();
  public static final java.util.Set<String> previews = new java.util.HashSet<>();
  public static Runnable onRead;
  private static final Thread owner = Thread.currentThread();
  private static final C vfs = new C();

  public static C Object() {
    return vfs;
  }

  public static final class Oo {}
  private final java.util.List<Oo> roots = java.util.List.of(new Oo());

  public java.util.List<Oo> Ô00000() {
    return roots;
  }

  public InputStream Ô00000(String path, Oo root) throws FileNotFoundException {
    previews.add(path);
    if (root != roots.getFirst()) throw new AssertionError("Wrong mount");
    return open(path);
  }

  public InputStream Ô00000(String path) throws FileNotFoundException {
    reads.merge(path, 1, Integer::sum);
    var file = open(path);
    if (onRead == null) return file;
    return new java.io.FilterInputStream(file) {
      @Override
      public int read(byte[] b, int off, int len) throws java.io.IOException {
        var callback = onRead;
        if (callback != null) {
          onRead = null;
          callback.run();
        }
        return super.read(b, off, len);
      }
    };
  }

  private InputStream open(String path) throws FileNotFoundException {
    if (Thread.currentThread() != owner) throw new AssertionError("Off-thread VFS access");
    if (path.equals("abort.png")) throw aborted;
    var data = files.get(path);
    if (data == null) throw new FileNotFoundException(path);
    return new ByteArrayInputStream(data);
  }
}
