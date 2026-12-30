import com.starsector.prepatcher.headless.CombatEvent.Magic;
import com.starsector.prepatcher.headless.CombatEvent.Magic.*;
import com.starsector.prepatcher.headless.compat.MagicMotion;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.util.IntervalUtil;
import java.awt.Color;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import org.lwjgl.util.vector.Vector2f;
import org.lwjgl.util.vector.Vector3f;

/** MagicLib 1.6.4. Snapshot inputs to the terminal visual queues on the simulation thread. */
public final class MagicEvents {
  private static volatile Consumer<Magic> listener;
  private static ToIntFunction<ShipAPI> identify;
  private static Method unwrap;

  static void register(Instrumentation inst) {
    inst.addTransformer(new MagicWeave());
  }
  static void report() {
    MagicWeave.report();
  }
  static void identifyWith(ToIntFunction<ShipAPI> lookup) {
    identify = lookup;
  }
  public static void observe(Consumer<Magic> observer) {
    listener = observer;
  }

  private static float x(Vector2f v) {
    return v == null ? 0f : v.x;
  }
  private static float y(Vector2f v) {
    return v == null ? 0f : v.y;
  }
  private static int argb(Color c) {
    return c == null ? 0 : c.getRGB();
  }

  private static Image image(SpriteAPI sprite) {
    String texture = "";
    String type = sprite.getClass().getName();
    if (type.equals("com.fs.starfarer.settings.new")) {
      // The RC10 wrapper and Sprite both expose plain field readers. Do not bind a texture,
      // request a GL name, inspect pixels, or use an absolute path in a scene.
      try {
        if (unwrap == null) unwrap = sprite.getClass().getMethod("getSprite");
        var actual = (com.fs.graphics.Sprite) unwrap.invoke(sprite);
        if (actual == null) return null;
        var backing = actual.getTexture();
        if (backing != null && backing.getResourceName() != null) {
          var path = backing.getResourceName().replace('\\', '/');
          if (!path.startsWith("/") && !path.contains(":") && !path.contains("../")) texture = path;
        }
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException("Cannot read RC10 sprite", e);
      }
    }
    // AshLib 2.3.1 getBlendDest() invokes tryFetchSprite() and may populate a lazy cache.
    // Report unavailable factors instead of letting an observer trigger a texture lookup.
    boolean lazy = type.equals("ashlib.shmo.api.general.SavableSprite");
    return new Image(texture, sprite.getWidth(), sprite.getHeight(), sprite.getCenterX(), sprite.getCenterY(),
        sprite.getAngle(), argb(sprite.getColor()), sprite.getAlphaMult(), lazy ? -1 : sprite.getBlendSrc(),
        lazy ? -1 : sprite.getBlendDest(), sprite.getTexX(), sprite.getTexY(), sprite.getTexWidth(),
        sprite.getTexHeight());
  }

  // The following entry points consume the original constructor arguments, including short
  // overload defaults. MagicLib's time argument starts at zero in every add method.
  public static void beam(float duration, float fade, float width, Vector2f from, float angle, float length, Color core,
      Color fringe) {
    var sink = listener;
    if (sink != null)
      sink.accept(new Beam(duration, fade, width, x(from), y(from), angle, length, argb(core), argb(fringe)));
  }

  public static void single(SpriteAPI sprite, Vector2f loc, CombatEngineLayers layer) {
    emit("SINGLE", sprite, null, null, loc, null, null, null, 0, 0, false, 0, 0, null, 0, 0, null, 0, 0, 0, false,
        layer);
  }

  public static void battle(SpriteAPI sprite, Vector2f loc, Vector2f vel, Vector2f growth, float spin, float range,
      float tilt, Vector3f jitter, float flicker, float median, IntervalUtil delay, float fadeIn, float full,
      float fadeOut, float time, CombatEngineLayers layer) {
    ShipAPI moving = null;
    if (layer == CombatEngineLayers.JUST_BELOW_WIDGETS && loc != null && vel != null && delay == null
        && (growth == null || growth.x >= 0 && growth.y >= 0))
      moving = MagicMotion.track(loc, vel, fadeOut);
    emit("BATTLE", sprite, moving, null, loc, null, vel, growth, 0, spin, false, range, tilt, jitter, flicker, median,
        delay, fadeIn, full, fadeOut, false, layer);
  }

  public static void object(SpriteAPI sprite, CombatEntityAPI anchor, Vector2f loc, Vector2f offset, Vector2f vel,
      Vector2f growth, float angle, float spin, boolean parent, float range, float tilt, Vector3f jitter, float flicker,
      float median, IntervalUtil delay, float fadeIn, float full, float fadeOut, boolean fade, float time,
      CombatEngineLayers layer) {
    emit("OBJECT", sprite, anchor, null, loc, offset, vel, growth, angle, spin, parent, range, tilt, jitter, flicker,
        median, delay, fadeIn, full, fadeOut, fade, layer);
  }

  public static void screen(SpriteAPI sprite, Enum<?> position, Vector2f loc, Vector2f vel, Vector2f ratio,
      Vector2f growth, float spin, float range, float tilt, Vector3f jitter, float flicker, float median,
      IntervalUtil delay, float fadeIn, float full, float fadeOut, float time, CombatEngineLayers layer) {
    emit("SCREEN", sprite, null, position, loc, ratio, vel, growth, 0, spin, false, range, tilt, jitter, flicker,
        median, delay, fadeIn, full, fadeOut, false, layer);
  }

  private static void emit(String kind, SpriteAPI sprite, CombatEntityAPI anchor, Enum<?> position, Vector2f loc,
      Vector2f aux, Vector2f vel, Vector2f growth, float angle, float spin, boolean parent, float range, float tilt,
      Vector3f jitter, float flicker, float median, IntervalUtil delay, float fadeIn, float full, float fadeOut,
      boolean fade, CombatEngineLayers layer) {
    var sink = listener;
    if (sink == null || sprite == null) return;
    Image appearance = image(sprite);
    if (appearance == null) return;
    int source = anchor instanceof ShipAPI ship && identify != null ? identify.applyAsInt(ship) : 0;
    var noise = new Noise(range, tilt, jitter == null ? 0 : jitter.x, jitter == null ? 0 : jitter.y,
        jitter == null ? 0 : jitter.z, flicker, median, delay != null, delay == null ? 0 : delay.getMinInterval(),
        delay == null ? 0 : delay.getMaxInterval(), delay == null ? 0 : delay.getIntervalDuration(),
        delay == null ? 0 : delay.getElapsed());
    sink.accept(new Sprite(kind, source, layer == null ? "" : layer.name(), position == null ? "" : position.name(),
        appearance, x(loc), y(loc), x(vel), y(vel), x(growth), y(growth), x(aux), y(aux), angle, spin, parent, fade,
        fadeIn, full, fadeOut, anchor == null ? 0 : anchor.getFacing(), noise));
  }
}
