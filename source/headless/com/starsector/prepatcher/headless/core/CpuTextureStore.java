package com.starsector.prepatcher.headless.core;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Logical texture names and base-level metadata shared by the loader and
 * compatibility callers. No backing pixels, native contexts or render thread.
 * Storage dimensions can differ from the sprite's dimensions after a filter.
 */
public final class CpuTextureStore {
  private CpuTextureStore() {}

  public record Image(int width, int height, int format, boolean compressed) {
  }

  private static final Image UNDEFINED = new Image(0, 0, 0, false);
  private static final ConcurrentHashMap<Integer, Image> images = new ConcurrentHashMap<>();
  private static final AtomicInteger next = new AtomicInteger();

  // Slot 0 selects the unit, slots 1..32 hold the bound names.
  private static final ThreadLocal<int[]> bindings = ThreadLocal.withInitial(() -> new int[33]);
  private static final int[] UNCHANGED = new int[0];
  private static final ThreadLocal<ArrayDeque<int[]>> saved = ThreadLocal.withInitial(ArrayDeque::new);

  public static int allocate() {
    return next.incrementAndGet();
  }

  public static void select(int unit) {
    if (unit < 0 || unit >= 32) throw new UnsupportedOperationException("texture unit " + unit);
    bindings.get()[0] = unit;
  }

  public static int selected() {
    return bindings.get()[0];
  }

  public static int bound() {
    int[] slots = bindings.get();
    return slots[1 + slots[0]];
  }

  public static void bind(int target, int id) {
    if (target != 3553) throw new UnsupportedOperationException("texture target " + target);
    bind(id);
  }

  public static void bind(int id) {
    int[] slots = bindings.get();
    slots[1 + slots[0]] = id;
    if (id != 0) images.putIfAbsent(id, UNDEFINED);
  }

  public static int dimension(int target, int level, int parameter) {
    if (target != 3553 || level != 0 || (parameter != 4096 && parameter != 4097)) {
      throw new UnsupportedOperationException("RC10 texture query " + target + "/" + level + "/" + parameter);
    }
    var image = image(bound());
    if (image == null) return 0;
    return parameter == 4096 ? image.width() : image.height();
  }

  public static boolean exists(int id) {
    return id != 0 && images.containsKey(id);
  }

  // The standalone device only tracks storage. A live client can also consume the pixels.
  @FunctionalInterface
  interface Upload {
    void image(int format, int width, int height, int border, int channels, int type, ByteBuffer pixels);
  }

  @FunctionalInterface
  interface Parameter {
    void set(int id, int name, int value);
  }

  private static volatile Upload upload;
  private static volatile Parameter parameter;

  static void onUpload(Upload listener, Parameter sampler) {
    parameter = sampler;
    upload = listener;
  }

  public static void parameter(int target, int name, int value) {
    var sampler = parameter;
    if (sampler != null && target == 3553) sampler.set(bound(), name, value);
  }

  public static boolean streaming() { return upload != null; }

  public static void upload(int format, int width, int height, int border, int channels, int type, ByteBuffer pixels) {
    var listener = upload;
    if (listener == null) define(format, width, height, false);
    else listener.image(format, width, height, border, channels, type, pixels);
  }

  public static void define(int format, int width, int height, boolean compressed) {
    images.put(bound(), new Image(width, height, format, compressed));
  }

  static void resize(int id, int width, int height) {
    images.computeIfPresent(id, (key, old) -> new Image(width, height, old.format, old.compressed));
  }

  public static Image image(int id) {
    Image image = images.get(id);
    return image == UNDEFINED ? null : image;
  }

  public static void delete(int id) {
    if (id == 0) return;
    images.remove(id);
    int[] slots = bindings.get();
    for (int i = 1; i < slots.length; i++) {
      if (slots[i] == id) slots[i] = 0;
    }
  }

  public static void push(boolean saveBindings) {
    saved.get().push(saveBindings ? bindings.get().clone() : UNCHANGED);
  }

  public static boolean pop() {
    int[] previous = saved.get().poll();
    if (previous == null) return false;
    if (previous != UNCHANGED) bindings.set(previous);
    return true;
  }
}
