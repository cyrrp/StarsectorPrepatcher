package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.graphics.SpriteAPI;
import com.starsector.prepatcher.headless.CombatView.OverlaySprite;
import com.starsector.prepatcher.headless.CombatView.Surface;
import java.util.ArrayList;
import java.util.List;

/** Optional, single-step HUD command capture on the combat owner thread. */
public final class HudCommands {
  public static final int MAX_RIPPLES = 40;
  /** World anchor, two pixel offsets (+Y up), pixel width and straight 0xRRGGBBAA. */
  public record Line(float x, float y, float dx1, float dy1, float dx2, float dy2, float width, int rgba) {}

  /** Initial world coordinates and linear rates per second. Arc angles are degrees. */
  public record Ripple(float x, float y, float vx, float vy, float size, float growth, float limit, float power,
      float slope, float frame, float rate, float arcStart, float arcEnd, float attenuation, boolean flipped) {}

  public record Frame(List<Line> lines, List<OverlaySprite> sprites, List<Ripple> ripples) {
    public static final Frame EMPTY = new Frame(List.of(), List.of(), List.of());
  }

  @FunctionalInterface
  public interface Step {
    void run() throws ReflectiveOperationException;
  }

  private static final ScopedValue<HudCommands> CURRENT = ScopedValue.newInstance();
  private List<Line> lines;
  private List<OverlaySprite> sprites;
  private List<Ripple> ripples;
  private float[] xs, ys;
  private float tx, ty, width;
  private int rgba, count;

  private final float left, bottom, unitsPerPixel;

  private HudCommands(float left, float bottom, float zoom) {
    this.left = left;
    this.bottom = bottom;
    unitsPerPixel = zoom == 0 ? 1f : zoom; // PIN2 uses the initial 1x viewport.
  }

  private static HudCommands current() {
    return CURRENT.isBound() ? CURRENT.get() : null;
  }

  /** Only the copies of submitted commands escape this step. */
  public static Frame capture(float left, float bottom, float zoom, Step step) throws ReflectiveOperationException {
    var frame = new HudCommands(left, bottom, zoom);
    return ScopedValue.where(CURRENT, frame).call(() -> {
      step.run();
      if (frame.lines == null && frame.sprites == null && frame.ripples == null) return Frame.EMPTY;
      return new Frame(frame.lines == null ? List.of() : List.copyOf(frame.lines),
          frame.sprites == null ? List.of() : List.copyOf(frame.sprites),
          frame.ripples == null ? List.of() : List.copyOf(frame.ripples));
    });
  }

  public static boolean acceptsRipple() {
    var frame = current();
    return frame != null && (frame.ripples == null || frame.ripples.size() < 40);
  }

  public static void ripple(Ripple ripple) {
    if (!acceptsRipple()) return;
    var frame = CURRENT.get();
    if (frame.ripples == null) frame.ripples = new ArrayList<>();
    frame.ripples.add(ripple);
  }

  /** Orthographic logical screen, bottom-left origin. Read only the stock RC10 wrapper. */
  public static void centered(SpriteAPI sprite, float x, float y) {
    var frame = current();
    if (frame == null || sprite == null || !sprite.getClass().getName().equals("com.fs.starfarer.settings.new")) return;
    int blend = sprite.getBlendDest();
    if (sprite.getBlendSrc() != 770 || (blend != 1 && blend != 771)) return;
    int id = sprite.getTextureId();
    float z = frame.unitsPerPixel;
    float w = sprite.getWidth() * z, h = sprite.getHeight() * z;
    var tint = sprite.getColor();
    if (id <= 0 || !(w > 0 && h > 0) || tint == null || tint.getClass() != java.awt.Color.class) return;
    int a = (int) (tint.getAlpha() * Math.clamp(sprite.getAlphaMult(), 0, 1));
    if (a == 0) return;
    var surface = new Surface(id, w, h, w * .5f, h * .5f,
        sprite.getTexX(), sprite.getTexY(), sprite.getTexWidth(), sprite.getTexHeight());
    if (frame.sprites == null) frame.sprites = new ArrayList<>();
    frame.sprites.add(new OverlaySprite(a << 24 | tint.getRGB() & 0xffffff, blend == 1,
        frame.left + x * z, frame.bottom + y * z, sprite.getAngle(), surface));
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
