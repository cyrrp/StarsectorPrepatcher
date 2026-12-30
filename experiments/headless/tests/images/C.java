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
  private static final Thread owner = Thread.currentThread();
  private static final C vfs = new C();

  public static C Object() {
    return vfs;
  }

  public InputStream Ô00000(String path) throws FileNotFoundException {
    if (Thread.currentThread() != owner) throw new AssertionError("Off-thread VFS access");
    if (path.equals("abort.png")) throw aborted;
    reads.merge(path, 1, Integer::sum);
    var data = files.get(path);
    if (data == null) throw new FileNotFoundException(path);
    return new ByteArrayInputStream(data);
  }
}
