package com.starsector.prepatcher.agent;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.*;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import javax.imageio.ImageIO;

/** Real JNI encoder, synthetic renderer. All test images have three mip levels, including two sub-blocks. */
public final class Bc7EncoderTest {
  private static final AtomicInteger decodes = new AtomicInteger();
  private static Function<byte[], byte[]> lookup;
  private static Thread owner;
  private static boolean supported;

  public static boolean enable(Function<byte[], byte[]> reader, Path cache) {
    lookup = reader;
    return supported;
  }

  public static ByteBuffer pixels(BufferedImage image, int[] colors) {
    require(owner != Thread.currentThread(), "PNG decoded on traversal thread");
    decodes.incrementAndGet();
    colors[0] = 0xff223344;
    colors[1] = image.getRGB(1, 1);
    colors[2] = 0x7f113355;
    return ByteBuffer.allocateDirect(60).putInt(image.getRGB(1, 1)).rewind();
  }

  public static ByteBuffer mipmaps(ByteBuffer pixels, int width, int height) {
    require(owner == Thread.currentThread() && width == 3 && height == 5, "GL thread or dimensions");
    return ByteBuffer.allocateDirect(72).put(pixels).rewind();
  }

  private static byte[] png(int color) throws Exception {
    var image = new BufferedImage(3, 5, BufferedImage.TYPE_4BYTE_ABGR);
    image.setRGB(1, 1, color);
    var out = new ByteArrayOutputStream();
    ImageIO.write(image, "png", out);
    return out.toByteArray();
  }

  private static void require(boolean value, String test) {
    if (!value) throw new AssertionError(test);
  }

  private static void reject(ByteBuffer rgba, byte[] result, int offset) {
    byte[] before = result.clone();
    try {
      Bc7Encoder.encode(rgba, 3, 5, result, offset);
      throw new AssertionError("invalid JNI input accepted");
    } catch (IllegalArgumentException expected) {
      require(Arrays.equals(result, before), "partial output");
    }
  }

  public static void main(String[] args) throws Exception {
    owner = Thread.currentThread();
    ImageIO.setUseCache(false);
    Path temp = Files.createTempDirectory(Path.of(args[0]), "bc7-");
    Path dir = temp.resolve("bc7"), config = temp.resolve("agent.properties");
    require(PrepatcherConfig.load(Files.writeString(config, "")).graphicsLibNormalMapBC7, "default");
    for (String prop : List.of("graphicsLib.normalMapBC7=false", "patch.graphicsLibPerSpriteNormalCache=false"))
      require(!PrepatcherConfig.load(Files.writeString(config, prop)).graphicsLibNormalMapBC7, prop);
    Bc7Encoder.configure(Path.of(args[1]));
    require(Bc7Encoder.begin(Bc7EncoderTest.class, temp) == null, "absent FR");
    require(Bc7Encoder.open(Bc7EncoderTest.class, temp) == null && !Files.exists(dir), "no BPTC");
    supported = true;
    byte[] a = png(0xff001111), b = png(0xff229900);
    var sha = MessageDigest.getInstance("SHA-256");
    byte[] one = sha.digest(a), two = sha.digest(b);
    String id = HexFormat.of().formatHex(one);
    Path file = temp.resolve("first_normal.png"), dds = dir.resolve(id + ".dds"), next = dir.resolve(id + ".next");
    Files.write(file, a);
    Bc7Encoder.configure(temp.resolve("no-library"));
    var missing = Bc7Encoder.open(Bc7EncoderTest.class, temp);
    require(!missing.offer(file, one, 3, 5, null), "missing JNI must require a full recheck");
    require(lookup.apply(a) == null && !Files.exists(next), "missing JNI must leave the PNG in use");
    missing.finish();
    require(!Files.exists(dds) && decodes.get() == 0 && Arrays.equals(a, Files.readAllBytes(file)),
        "missing JNI modified the source");

    Bc7Encoder.configure(Path.of(args[1]));
    try (var interrupted = Bc7Encoder.open(Bc7EncoderTest.class, temp)) {
      interrupted.offer(file, one, 3, 5, null);
    }
    require(!Files.exists(dds), "aborted startup published an incomplete texture");
    decodes.set(0);
    for (byte[] edit : List.of(b, Arrays.copyOf(a, a.length - 1), Arrays.copyOf(a, a.length + 1))) {
      Files.write(file, edit);
      require(!Bc7Encoder.matches(file, ByteBuffer.wrap(a), new byte[7]), "mismatched PNG accepted");
    }
    var changed = Bc7Encoder.open(Bc7EncoderTest.class, temp);
    changed.offer(Files.write(file, b), one, 3, 5, ByteBuffer.wrap(a));
    changed.finish();
    require(!Files.exists(dds) && decodes.get() == 0, "queued stale PNG published under old hash");
    Files.write(file, a);
    require(Bc7Encoder.matches(file, ByteBuffer.wrap(a), new byte[7]), "exact PNG rejected");
    var batch = Bc7Encoder.open(Bc7EncoderTest.class, temp);
    var initial = ByteBuffer.wrap(a.clone());
    require(!batch.offer(file, one, 3, 5, initial), "new encoding must require a full recheck");
    Arrays.fill(initial.array(), (byte) 0);
    require(batch.offer(Files.write(temp.resolve("alias.png"), a), one, 3, 5, null), "repeated hash");
    require(lookup.apply(a) == null && !Files.exists(next), "cold read queued twice");
    batch.finish();
    byte[] good = Files.readAllBytes(dds);
    require(good.length == 148 + 64 && decodes.get() == 1 && Arrays.equals(good, lookup.apply(a)), "dedup");
    var header = ByteBuffer.wrap(good).order(ByteOrder.LITTLE_ENDIAN);
    require(header.getInt(64) == 0xff223344 && header.getInt(68) == 0xff001111
        && header.getInt(72) == 0x7f113355, "renderer colors");
    byte[] output = new byte[64];
    reject(ByteBuffer.allocateDirect(71), output, 0);
    reject(ByteBuffer.allocate(72), output, 0);
    reject(ByteBuffer.allocateDirect(72).position(1), output, 0);
    reject(ByteBuffer.allocateDirect(72), output, 1);
    reject(ByteBuffer.allocateDirect(72), output, Integer.MAX_VALUE);

    var old = Files.setLastModifiedTime(dds, FileTime.fromMillis(1577836800000L));
    var stamp = Files.getLastModifiedTime(old);
    Files.write(next, b);
    var truncated = Arrays.copyOf(a, 32);
    var damaged = Files.write(dir.resolve(HexFormat.of().formatHex(sha.digest(truncated)) + ".next"), truncated);
    Bc7Encoder.late(Files.write(file, b), two);
    require(lookup.apply(b) == null, "late call encoded on demand");
    var later = Bc7Encoder.open(Bc7EncoderTest.class, temp);
    require(later.offer(Files.write(file, a), one, 3, 5, null), "existing DDS");
    later.finish();
    require(!Files.exists(damaged), "malformed pending data was retained");
    var other = lookup.apply(b);
    require(other != null && !Files.exists(next) && Files.getLastModifiedTime(dds).equals(stamp)
        && decodes.get() == 2, "late, bad pending or warm hit");

    for (int position : new int[]{0, 12, 28, 32, 64, 75, 128, 148, good.length - 1, -1, -2, -3}) {
      byte[] altered = good.clone();
      if (position >= 0) altered[position] ^= 1;
      if (position == -1) altered = Arrays.copyOf(altered, altered.length - 1);
      if (position == -2) altered = other;
      if (position == -3) Files.delete(dds);
      else Files.setLastModifiedTime(Files.write(dds, altered), stamp);
      int before = decodes.get();
      require(lookup.apply(a) == null && decodes.get() == before && Files.exists(next), "reject " + position);
      require(Arrays.equals(other, lookup.apply(b)), "unrelated map changed");
      Bc7Encoder.open(Bc7EncoderTest.class, temp).finish();
      require(!Files.exists(next) && Arrays.equals(good, lookup.apply(a)) && decodes.get() == before + 1,
          "repair " + position);
    }
    Bc7Encoder.configure(temp.resolve("no-library"));
    var reader = Bc7Encoder.open(Bc7EncoderTest.class, temp);
    require(reader.offer(file, one, 3, 5, null), "warm DDS without JNI");
    reader.finish();
    require(Arrays.equals(good, lookup.apply(a)), "existing BC7 needs no encoder");
    Bc7Encoder.configure(null);
    require(!Bc7Encoder.enabled() && lookup.apply(a) == null && Arrays.equals(good, Files.readAllBytes(dds)),
        "opt out keeps DDS");
    System.out.println("BC7 verified startup, abort, deduplication, late maps, repair, absent JNI, bounds and opt out");
  }
}
