package com.starsector.prepatcher.agent;

import static com.fs.starfarer.api.StarsectorPrepatcherNormalCache.*;
import com.fs.starfarer.api.*;
import com.fs.util.C;
import com.fs.util.container.Pair;
import java.awt.image.BufferedImage;
import java.awt.image.RenderedImage;
import java.io.*;
import java.lang.invoke.*;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;
import javax.imageio.ImageIO;

/** Exercise the real PNG writer and publication independently of the optional FR installation. */
public final class IssuedNormalSelectionTest {
  private static final String NAME = "cache/ship___SHIP_normal.png";
  private static final BufferedImage IMAGE = new BufferedImage(3, 5, BufferedImage.TYPE_4BYTE_ABGR);
  private static MethodHandle write, create, wrap;
  private static File out;
  private static C.Oo root;
  public static float normalFlatness() {
    return 1f;
  }
  public static boolean optimizeNormals() {
    return false;
  }
  public record Handle(File file, C.Oo location, String extension) {
  }
  public static InputStream open(Handle h) throws IOException {
    if (h.location != root || !h.file.equals(out) || !"png".equals(h.extension)) throw new AssertionError(h);
    return Files.newInputStream(h.file.toPath());
  }

  private static <T> T stub(Class<T> type, Function<String, Object> call) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
        (proxy, method, args) -> call.apply(method.getName())));
  }
  public List<Pair<C.Oo, InputStream>> loadInputStreams(String path) {
    return List.of();
  }
  private static Object start(boolean mapping) {
    var call = ticket(mapping);
    invalidate("source", NAME, StandardOpenOption.WRITE, 0, IssuedNormalSelectionTest.class, new double[]{1}, call);
    readback(ByteBuffer.allocateDirect(60), 3, 5, 3, 5, call);
    return call;
  }
  private static Object emit(boolean mapping) throws Throwable {
    Object call = start(mapping);
    if (!save(write, IMAGE, "png", out, call)) throw new AssertionError("PNG writer");
    return call;
  }
  private static void expect(Issued issued, String path, boolean visible) throws Throwable {
    var result = new ArrayList<Pair<C.Oo, InputStream>>();
    offer(result, issued, path, create, wrap);
    if (result.size() != (visible ? 1 : 0)) throw new AssertionError(path + " expected visible=" + visible);
    if (visible) {
      offer(result, issued, path, create, wrap);
      try (var in = result.get(0).two) {
        if (result.size() != 1 || result.get(0).one != root || ImageIO.read(in).getRGB(1, 1) != 0xfffedcba)
          throw new AssertionError("provider or pixels");
      }
    }
  }

  private static void directReceipts() throws Throwable {
    for (String mode : List.of("unchanged", "truncated", "replaced")) {
      Files.deleteIfExists(out.toPath());
      Object call = emit(false);
      if (mode.equals("truncated")) Files.write(out.toPath(), Arrays.copyOf(Files.readAllBytes(out.toPath()), 26));
      if (mode.equals("replaced")) ImageIO.write(new BufferedImage(3, 5, BufferedImage.TYPE_4BYTE_ABGR), "png", out);
      written(true, out, call);

      // Reopen the index as a later startup with no pre-captured source texture.
      StarsectorPrepatcherDocuments.begin(2);
      begin();
      try {
        Object next = ticket(false);
        if (!invalidate("source", NAME, StandardOpenOption.WRITE, 0, IssuedNormalSelectionTest.class, new double[]{1},
            next))
          throw new AssertionError("accepted absent source");
        boolean hit = readback(ByteBuffer.allocateDirect(60), 3, 5, 3, 5, next);
        if (hit != mode.equals("unchanged")) throw new AssertionError("direct PNG " + mode);
      } finally {
        StarsectorPrepatcherDocuments.end();
      }
    }
  }

  public static void main(String[] args) throws Throwable {
    var lookup = MethodHandles.lookup();
    write = lookup.findStatic(ImageIO.class, "write",
        MethodType.methodType(boolean.class, RenderedImage.class, String.class, File.class));
    create =
        lookup.findConstructor(Handle.class, MethodType.methodType(void.class, File.class, C.Oo.class, String.class));
    wrap = lookup.findStatic(IssuedNormalSelectionTest.class, "open",
        MethodType.methodType(InputStream.class, Handle.class));
    var dir = Files.createTempDirectory("issued").toAbsolutePath().normalize();
    Files.createDirectory(dir.resolve("cache"));
    out = dir.resolve(NAME).toFile();
    var spec = stub(ModSpecAPI.class, m -> m.equals("getPath") ? dir.toString() : "shaderLib");
    var mods = stub(ModManagerAPI.class, m -> m.equals("getModSpec") ? spec : List.of(spec));
    Global.setSettings(stub(SettingsAPI.class, m -> m.equals("getModManager") ? mods : "test"));
    IMAGE.setRGB(1, 1, 0xfffedcba);
    root = new C.Oo(C.o.valueOf("DIRECTORY"), dir.toString());
    var core = new C.Oo(C.o.valueOf("DIRECTORY"), dir.toString());
    root.Ô00000 = true;
    var current = StarsectorPrepatcherNormalCache.class.getDeclaredField("current");
    current.setAccessible(true);
    var absent = attach(List.of(root), new IssuedNormalSelectionTest());
    // The catalog always arrives before the session. GraphicsLib can be absent.
    StarsectorPrepatcherDocuments.begin(2);
    StarsectorPrepatcherDocuments.end();
    if (current.get(null) != null) throw new AssertionError("unreleased catalog without GraphicsLib");
    expect(absent, NAME, false);

    var partial = attach(List.of(core, root), new IssuedNormalSelectionTest());
    StarsectorPrepatcherDocuments.begin(2);
    begin();
    var pending = ticket(true);
    if (!invalidate("source", NAME, StandardOpenOption.WRITE, 0, IssuedNormalSelectionTest.class, null, pending)
        || readback(ByteBuffer.allocateDirect(60), 3, 5, 3, 5, pending))
      throw new AssertionError("unverified arithmetic accepted cached PNG");
    written(save(write, IMAGE, "png", out, pending), out, pending);
    finish();
    expect(partial, NAME, true);
    if (Files.exists(dir.resolve("cache/prepatcher-normal-content.bin")))
      throw new AssertionError("unverified arithmetic published an index");
    StarsectorPrepatcherDocuments.end();

    var issued = attach(List.of(core, root), new IssuedNormalSelectionTest());
    StarsectorPrepatcherDocuments.begin(2);
    begin();
    // Direct writes publish the same verified file, without qualifying for deferred upload.
    Object direct = emit(false);
    expect(issued, NAME, false);
    written(true, out, direct);
    expect(issued, NAME, true);
    if (size(direct) != 0) throw new AssertionError("deferred a direct result");
    direct = emit(false);
    Files.write(out.toPath(), Arrays.copyOf(Files.readAllBytes(out.toPath()), 26));
    written(true, out, direct);
    expect(issued, NAME, false);
    direct = emit(false);
    ImageIO.write(new BufferedImage(3, 5, BufferedImage.TYPE_4BYTE_ABGR), "png", out);
    written(true, out, direct);
    expect(issued, NAME, false);
    direct = emit(false);
    written(false, out, direct);
    expect(issued, NAME, false);
    var first = emit(true);
    expect(issued, NAME, false);
    written(true, out, first);
    expect(issued, NAME, true);
    for (String invalid : List.of("cache/../" + NAME, "cache\\ship___SHIP_normal.png", "CACHE/ship___SHIP_normal.png",
        "cache/unissued_normal.png", "cache/ship___SHIP_normal.png:png"))
      expect(issued, invalid, false);
    Object failed = start(true);
    if (save(write, IMAGE, "missing-format", out, failed)) throw new AssertionError("unexpected writer");
    expect(issued, NAME, false);
    written(false, out, failed);
    expect(issued, NAME, false);
    var replaced = emit(true);
    ImageIO.write(new BufferedImage(3, 5, BufferedImage.TYPE_4BYTE_ABGR), "png", out);
    written(true, out, replaced);
    expect(issued, NAME, false);
    written(true, out, emit(true));
    finish();
    expect(issued, NAME, true);
    for (boolean mapping : new boolean[]{true, false}) {
      var later = emit(mapping);
      expect(issued, NAME, false);
      written(true, out, later);
      expect(issued, NAME, true);
      if (size(later) != 0) throw new AssertionError("deferred outside traversal");
    }
    StarsectorPrepatcherDocuments.end();
    expect(issued, NAME, true);
    directReceipts();
    StarsectorPrepatcherDocuments.begin(2);
    begin();
    finish();
    var next = attach(List.of(root), new IssuedNormalSelectionTest());
    StarsectorPrepatcherDocuments.end();
    var ref = (java.lang.ref.Reference<?>) current.get(null);
    if (ref == null || ref.get() != next) throw new AssertionError("previous scope detached next catalog");
    expect(next, NAME, false);
    StarsectorPrepatcherDocuments.begin(2);
    StarsectorPrepatcherDocuments.end();
    if (current.get(null) != null) throw new AssertionError("next scope retained its catalog");
    Files.delete(out.toPath());
    expect(issued, NAME, false);
    System.out.println("OK issued PNG receipt, selection, failed writer, replacement, cleanup and loader isolation");
  }
}
