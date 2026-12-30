import com.starsector.prepatcher.headless.compat.MagicEvents;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import com.starsector.prepatcher.headless.client.ScenePayload;
import com.starsector.prepatcher.headless.CombatEvent.Magic;
import com.fs.graphics.Texture;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.util.IntervalUtil;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;
import org.lwjgl.util.vector.Vector3f;
import org.magiclib.plugins.MagicRenderPlugin;
import org.magiclib.util.MagicFakeBeam;
import org.magiclib.util.MagicRender;

public class MagicCheck {
  private static float hp = 100;
  private static final List<Float> particles = new ArrayList<>();
  private static final List<Magic> events = new ArrayList<>();
  private static final CombatAsteroidAPI rock = mock(CombatAsteroidAPI.class);
  private static final CollisionGridAPI grid = mock(CollisionGridAPI.class);
  private static final ShipAPI ship = mock(ShipAPI.class);
  private static final CombatEngineAPI engine = mock(CombatEngineAPI.class);
  private static final CombatEngineLayers layer = CombatEngineLayers.BELOW_PLANETS;
  private static boolean observed, original;

  private static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  private static <T> T mock(Class<T> type) {
    return type
        .cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p, m, args) -> switch (m.getName()) {
          case "getShips", "getProjectiles" -> List.of();
          case "getAsteroidGrid" -> grid;
          case "getCheckIterator" -> List.of(rock).iterator();
          case "getLocation" -> new Vector2f(100, 0);
          case "getCollisionRadius" -> 20f;
          case "getCollisionClass" -> CollisionClass.SHIP;
          case "getFacing" -> 44f;
          case "applyDamage" -> {
            check(args[0] == rock && (float) args[2] == 17 && args[3] == DamageType.ENERGY && (float) args[4] == 3
                && args[7] == ship && events.isEmpty());
            hp -= (float) args[2];
            yield null;
          }
          case "addHitParticle" -> {
            particles.add((Float) args[2]);
            yield null;
          }
          default -> throw new AssertionError(m);
        }));
  }

  // Exercise the real RC10 adapter. No graphics context or sprite data is required.
  private static SpriteAPI sprite() throws Exception {
    Texture texture = new Texture(3553, -1, "graphics/probe.png") {
      @Override
      public int getTextureID() {
        throw new AssertionError("GL name requested");
      }
    };
    var sprite = new com.fs.graphics.Sprite(texture);
    var wrapper = Class.forName("com.fs.starfarer.settings.new");
    return (SpriteAPI) wrapper.getConstructor(com.fs.graphics.Sprite.class).newInstance(sprite);
  }

  private static void hit() {
    Global.setCombatEngine(engine);
    var from = new Vector2f();
    MagicFakeBeam.spawnFakeBeam(engine, from, 200f, 0, 5, 1, 2, 4, Color.BLUE, Color.RED, 17, DamageType.ENERGY, 3,
        ship);
    check(hp == 83 && particles.size() == 2 && MagicProbe.draws == 2);
    from.set(60, 90);
    if (observed) {
      var b = (Magic.Beam) events.getFirst();
      check(b.x() == 0 && b.y() == 0 && b.coreARGB() == Color.BLUE.getRGB() && b.length() == 90);
    }
  }

  private static void legacy(SpriteAPI sprite) {
    var loc = new Vector2f(5, 6);
    var tint = new Color(90, 80, 70, 60);
    MagicRender.battlespace(sprite, loc, new Vector2f(2, 3), new Vector2f(30, 40), new Vector2f(-2, -3), 75, 12, tint,
        true, 5, 6, 0.1f, 0.9f, .5f, 1, 2, 3, layer);
    check(sprite.getAngle() == 75 && sprite.getColor().equals(tint) && sprite.getWidth() == 30
        && sprite.getHeight() == 40 && MagicProbe.draws == 3);
    System.out.println("state hp=" + hp + " particles=" + particles + " draws=" + MagicProbe.draws + " sprite="
        + sprite.getWidth() + "," + sprite.getHeight() + "," + sprite.getAngle() + "," + sprite.getColor().getRGB()
        + "," + sprite.getBlendSrc() + "," + sprite.getBlendDest());
    loc.set(88, 99);
    sprite.setAngle(0);
    sprite.setColor(Color.BLACK);
    if (observed) {
      var s = (Magic.Sprite) events.getLast();
      check(s.kind().equals("BATTLE") && s.x() == 5 && s.y() == 6 && s.vx() == 2 && s.gy() == -3 && s.fadeIn() == 1
          && s.full() == 3 && s.fadeOut() == 6 && s.spin() == 12);
      check(s.image().texture().equals("graphics/probe.png") && s.image().angle() == 75
          && s.image().argb() == tint.getRGB() && s.noise().hasDelay());
    }
  }

  // Both namespaces have the same terminal methods except for the screen positioning enum.
  private static void queues(String namespace, SpriteAPI sprite) throws Exception {
    Class<?> plugin = Class.forName(namespace + ".plugins.MagicRenderPlugin");
    Class<?> beam = Class.forName(namespace + ".plugins.MagicFakeBeamPlugin");
    var renderer = (EveryFrameCombatPlugin) plugin.getConstructor().newInstance();
    int seen = 0;
    var delay = new IntervalUtil(.1f, .5f);
    delay.forceCurrInterval(.3f);
    delay.setElapsed(.2f);
    for (Class<?> type : List.of(plugin, beam)) {
      for (var method : type.getDeclaredMethods()) {
        if (!method.getName().startsWith("add")) continue;
        seen++;
        var params = method.getParameterTypes();
        var args = new Object[params.length];
        for (int i = 0; i < params.length; i++) {
          if (params[i] == float.class) args[i] = i + .5f;
          else if (params[i] == boolean.class) args[i] = true;
          else if (params[i] == SpriteAPI.class) args[i] = sprite;
          else if (params[i] == Vector2f.class) args[i] = new Vector2f(i, -i);
          else if (params[i] == Vector3f.class) args[i] = new Vector3f(4, 5, 6);
          else if (params[i] == Color.class) args[i] = Color.GREEN;
          else if (params[i] == CombatEngineLayers.class) args[i] = layer;
          else if (params[i] == CombatEntityAPI.class) args[i] = ship;
          else if (params[i] == IntervalUtil.class) args[i] = delay;
          else if (params[i].isEnum()) args[i] = params[i].getEnumConstants()[0];
          else throw new AssertionError(params[i]);
        }
        int before = events.size();
        method.invoke(null, args);
        check(events.size() == before + (observed ? 1 : 0));
        for (int i = 0; i < params.length; i++) {
          if (args[i] instanceof Vector2f v) {
            check(v.x == i && v.y == -i);
            v.set(100, 100);
          }
          if (args[i] instanceof Vector3f v) v.set(100, 100, 100);
        }
        check(delay.getElapsed() == .2f && delay.getIntervalDuration() == .3f);
        if (!observed) continue;
        if (type == beam) {
          var b = (Magic.Beam) events.getLast();
          check(b.width() == 2.5f && b.length() == 5.5f && b.x() == 3 && b.y() == -3);
          continue;
        }
        var s = (Magic.Sprite) events.getLast();
        check(s.layer().equals(layer.name()));
        if (List.of(params).contains(IntervalUtil.class)) {
          check(s.noise().hasDelay() && s.noise().delayInterval() == .3f && s.noise().delayElapsed() == .2f);
          check(s.noise().jitterX() == 4 && s.noise().jitterZ() == 6);
        } else check(!s.noise().hasDelay());
        switch (method.getName()) {
          case "addSingleframe" -> check(s.kind().equals("SINGLE") && s.x() == 1 && s.y() == -1);
          case "addBattlespace" -> check(s.kind().equals("BATTLE") && s.vx() == 2 && s.gy() == -3);
          case "addScreenspace" -> check(
              s.kind().equals("SCREEN") && s.position().equals("CENTER") && s.vx() == 3 && s.ax() == 4 && s.gy() == -5);
          case "addObjectspace" -> check(s.kind().equals("OBJECT") && s.parent() && s.fadeOnDeath() && s.source() == 1
              && s.anchorFacing() == 44 && s.ax() == 3 && s.vx() == 4 && s.gy() == -5);
          default -> throw new AssertionError(method);
        }
      }
    }
    check(seen == 8);
    int initial = namespace.equals("org.magiclib") ? 1 : 0;
    for (int tick = 0; tick < 3600; tick++) {
      if (tick < 1800 && initial != 0) {
        MagicRenderPlugin.addSingleframe(sprite, new Vector2f(), layer);
        MagicRenderPlugin.addBattlespace(sprite, new Vector2f(), null, null, 0, .01f, .03f, .05f, layer);
      }
      renderer.advance(1f / 60, List.of());
    }
    check(size(plugin, "SINGLEFRAME") == (original ? 1 + initial * 1800 : 0));
    check(size(plugin, "BATTLESPACE") == (original ? 2 + initial * 1801 : 0));
    check(size(plugin, "OBJECTSPACE") == (original ? 2 : 0));
    check(size(plugin, "SCREENSPACE") == (original ? 2 : 0));
    check(size(beam, "BEAMS") == (original ? 1 + initial : 0));
  }

  private static int size(Class<?> c, String name) throws Exception {
    var f = c.getDeclaredField(name);
    f.setAccessible(true);
    return ((List<?>) f.get(null)).size();
  }

  private static void lazySprite() throws Exception {
    var type = Class.forName("ashlib.shmo.api.general.SavableSprite");
    var sprite = (SpriteAPI) type.getConstructor().newInstance();
    var key = type.getDeclaredField("spriteName");
    key.setAccessible(true);
    key.set(sprite, "graphics/unloaded.png");
    // Settings is deliberately absent. AshLib's lazy getBlendDest would try to fetch the asset.
    MagicRenderPlugin.addSingleframe(sprite, new Vector2f(), layer);
    if (observed) {
      var image = ((Magic.Sprite) events.getLast()).image();
      check(image.src() == -1 && image.dst() == -1);
    }
  }

  public static void main(String[] args) throws Exception {
    observed = args[0].equals("on");
    original = args[0].equals("original");
    if (observed) MagicEvents.observe(e -> {
      check(hp == 83 && particles.size() == 2);
      check(ScenePayload.format(e).split("\t", -1).length == (e instanceof Magic.Beam ? 11 : 46));
      events.add(e);
    });
    hit();
    var sprite = sprite();
    legacy(sprite);
    try (var registry = CombatRegistry.open()) {
      registry.register(List.of(ship));
      queues("org.magiclib", sprite);
      queues("data.scripts", sprite);
    }
    lazySprite();
    check(events.size() == (observed ? 3619 : 0));
    MagicEvents.observe(null);
    // A subscriber-free submission must not call a single SpriteAPI method.
    MagicRenderPlugin.addSingleframe(mock(SpriteAPI.class), null, layer);
    check(MagicProbe.draws == 5 && MagicProbe.failure == null);
    System.out.println("state final draws=" + MagicProbe.draws + " next=" + MagicProbe.draw());
    System.out.println("MagicLib " + args[0] + " events=" + events.size());
  }
}
