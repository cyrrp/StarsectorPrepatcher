package com.starsector.prepatcher.headless.core;

import java.io.*;
import java.lang.instrument.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class TextCheck extends ClassLoader {
  private static Method original, pooled;
  private static final String NAME = "com/fs/starfarer/loading/LoadingUtils";

  private Method reader(byte[] bytes) throws Exception {
    return defineClass(null, bytes, 0, bytes.length).getMethod("super", InputStream.class);
  }

  private static String read(Method target, InputStream input) throws Exception {
    try {
      return (String) target.invoke(null, input);
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof IOException io) throw io;
      throw e;
    }
  }

  static final class Source extends ByteArrayInputStream {
    byte[] destination;
    int closes;
    boolean badRead, badClose;
    Runnable nested;

    Source(byte[] bytes) {
      super(bytes);
    }

    @Override
    public int read(byte[] b, int start, int count) {
      destination = b;
      if (count != 1 << 20) throw new AssertionError("Reader chunk size changed");
      if (badRead) throw new IllegalStateException("read");
      int n = super.read(b, start, count);
      if (nested != null) {
        nested.run();
        nested = null;
      }
      return n;
    }

    @Override
    public void close() throws IOException {
      closes++;
      super.close();
      if (badClose) throw new IOException("close");
    }
  }

  private static byte[] compare(String content) throws Exception {
    byte[] data = content.getBytes(StandardCharsets.UTF_8);
    var before = new Source(data);
    var after = new Source(data);
    var expected = read(original, new BufferedInputStream(before));
    var result = read(pooled, new BufferedInputStream(after));
    if (!expected.equals(result) || before.closes != 1 || after.closes != 1) throw new AssertionError();
    return after.destination;
  }

  public static void main(String[] args) throws Exception {
    boolean control = Boolean.getBoolean("controlScratch");
    try (var in = TextCheck.class.getResourceAsStream("/" + NAME + ".class")) {
      var bytes = in.readAllBytes();
      original = new TextCheck().reader(bytes);
      boolean literal = Boolean.getBoolean("literalCR");
      var chain = new ArrayList<ClassFileTransformer>();
      var loader = TextCheck.class.getClassLoader();
      var inst = (Instrumentation) Proxy.newProxyInstance(loader, new Class<?>[]{Instrumentation.class}, (p, m, a) -> {
        if (!m.getName().equals("addTransformer") || a.length != 1) throw new AssertionError(m);
        chain.add((ClassFileTransformer) a[0]);
        return null;
      });
      Spreadsheet.register(inst, control, literal, true);
      boolean originalText = control && !literal;
      if (chain.size() != (originalText ? 1 : 2) || !(chain.getFirst() instanceof Spreadsheet))
        throw new AssertionError("Unexpected LoadingUtils order");
      var merged = chain.getFirst().transform(loader, NAME, null, null, bytes);
      try {
        Spreadsheet.requirePreserved(java.lang.classfile.ClassFile.of().parse(bytes));
        throw new AssertionError("Original spreadsheet method accepted as indexed");
      } catch (IllegalStateException expected) {
        if (!expected.getMessage().contains("CSV index")) throw expected;
      }
      byte[] transformed = merged;
      if (!originalText) {
        try {
          Spreadsheet.requireInstalled();
          throw new AssertionError("Missing text adapter accepted");
        } catch (IllegalStateException expected) {
          if (!expected.getMessage().contains("scratch")) throw expected;
        }
        transformed = chain.getLast().transform(loader, NAME, null, null, merged);
      }
      Spreadsheet.requireInstalled();
      Spreadsheet.requirePreserved(java.lang.classfile.ClassFile.of().parse(transformed));
      pooled = new TextCheck().reader(transformed);
    }
    byte[] cached = compare("\uFEFFПривет\r\n\uFEFF\r");
    for (String value : List.of("", "x".repeat((1 << 20) - 1) + "ж", "中".repeat(900000), "short"))
      if ((compare(value) == cached) == control) throw new AssertionError("Unexpected reuse");
    for (String value : List.of("\r", "\r\r\n\r", "\r\uFEFF\uFEFF\r", "\\r\r\n\\r", "\r".repeat(8192), "🛰\r𐐷\n\r",
        "x".repeat((1 << 20) - 1) + "\r\n\r\uFEFF"))
      compare(value);
    var thread = new java.util.concurrent.FutureTask<>(() -> compare("another thread"));
    Thread.ofPlatform().start(thread);
    if (thread.get() == cached) throw new AssertionError("Shared buffer between threads");
    var inner = new Source("inner".getBytes(StandardCharsets.UTF_8));
    var outer = new Source("outer".getBytes(StandardCharsets.UTF_8));
    outer.nested = () -> {
      try {
        if (!read(pooled, new BufferedInputStream(inner)).equals("inner")) throw new AssertionError();
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
    };
    if (!read(pooled, new BufferedInputStream(outer)).equals("outer") || inner.destination == outer.destination)
      throw new AssertionError("Reentrant read overwrote active bytes");
    var custom = new Source(new byte[0]);
    read(pooled, custom);
    if (custom.destination == cached || (compare("another") == cached) == control)
      throw new AssertionError("Custom stream pooled");
    var broken = new Source(new byte[0]);
    broken.badRead = true;
    try {
      read(pooled, new BufferedInputStream(broken));
      throw new AssertionError("Read error ignored");
    } catch (InvocationTargetException expected) {
      if (broken.closes != 1 || !"read".equals(expected.getCause().getMessage())
          || compare("next") == broken.destination)
        throw new AssertionError();
    }
    var bad = new Source(new byte[0]);
    bad.badClose = true;
    try {
      read(pooled, new BufferedInputStream(bad));
      throw new AssertionError("Close error ignored");
    } catch (IOException expected) {
      if (bad.closes != 1 || !expected.getMessage().equals("close") || compare("next") == bad.destination)
        throw new AssertionError();
    }
    System.out.println("Text scratch OK, original chunks, BOM, CR, nested, threads, custom, read and close failures");
  }
}
