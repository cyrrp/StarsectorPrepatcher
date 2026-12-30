package com.starsector.prepatcher.headless.core;

import java.util.ArrayList;
import java.util.List;

/** Optional, single-step HUD command capture on the combat owner thread. */
public final class HudLines {
  /** World anchor, two pixel offsets (+Y up), pixel width and straight 0xRRGGBBAA. */
  public record Line(float x, float y, float dx1, float dy1, float dx2, float dy2, float width, int rgba) {}

  @FunctionalInterface
  public interface Step {
    void run() throws ReflectiveOperationException;
  }

  private static final ScopedValue<HudLines> CURRENT = ScopedValue.newInstance();
  private List<Line> lines;
  private float[] xs, ys;
  private float tx, ty, width;
  private int rgba, count;

  private final float unitsPerPixel;

  private HudLines(float zoom) {
    unitsPerPixel = zoom == 0 ? 1f : zoom; // PIN2 uses the initial 1x viewport.
  }

  private static HudLines current() {
    return CURRENT.isBound() ? CURRENT.get() : null;
  }

  /** Wrap one advance. A tick without lines does not allocate vertex storage. */
  public static List<Line> capture(float zoom, Step step) throws ReflectiveOperationException {
    var frame = new HudLines(zoom);
    return ScopedValue.where(CURRENT, frame).call(() -> {
      step.run();
      return frame.lines == null ? List.of() : List.copyOf(frame.lines);
    });
  }

  public static void translate(float x, float y, float z) {
    var frame = current();
    if (frame == null) return;
    frame.tx = x;
    frame.ty = y;
  }

  public static void width(float pixels) {
    var frame = current();
    if (frame != null) frame.width = pixels;
  }

  public static void color(byte r, byte g, byte b, byte a) {
    var frame = current();
    if (frame != null) frame.rgba = (r << 24) | ((g & 255) << 16) | ((b & 255) << 8) | (a & 255);
  }

  public static void vertex(float x, float y) {
    var frame = current();
    if (frame == null) return;
    if (frame.lines == null) {
      frame.lines = new ArrayList<>(4);
      frame.xs = new float[4];
      frame.ys = new float[4];
    }
    frame.xs[frame.count] = x;
    frame.ys[frame.count++] = y;
  }

  public static void closeLoop() {
    var frame = current();
    if (frame != null) frame.emit();
  }

  private void emit() {
    if (count != 4) throw new IllegalStateException("Expected a four-vertex HUD loop");
    // Preserve the submitted edges, including any autoscaling by the plugin.
    float x = (xs[0] + xs[2]) * .5f, y = (ys[0] + ys[2]) * .5f;
    for (int i = 0; i < count; i++) {
      int j = (i + 1) % count;
      lines.add(new Line(x + tx, y + ty, (xs[i] - x) / unitsPerPixel, (ys[i] - y) / unitsPerPixel,
          (xs[j] - x) / unitsPerPixel, (ys[j] - y) / unitsPerPixel, width, rgba));
    }
    count = 0;
  }
}
