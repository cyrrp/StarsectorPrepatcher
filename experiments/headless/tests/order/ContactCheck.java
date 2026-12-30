import com.starsector.prepatcher.headless.core.CombatOrder;
import java.lang.reflect.Proxy;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Actual RC10 fast-time impulse response with two simultaneous contacts. */
final class ContactCheck {
  private static final class Body {
    final Vector2f position, velocity;
    final Object handle;
    float angle, spin;

    Body(Class<?> api, int key, float x, float y, float vx, float vy, float mass, float radius) {
      position = new Vector2f(x, y);
      velocity = new Vector2f(vx, vy);
      handle = Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api},
          (proxy, method, args) -> switch (method.getName()) {
            case "hashCode" -> key;
            case "equals" -> proxy == args[0];
            case "getMass" -> mass;
            case "getCollisionRadius" -> radius;
            case "getLocation" -> position;
            case "getVelocity" -> velocity;
            case "getFacing" -> angle;
            case "getAngularVelocity" -> spin;
            case "setFacing" -> angle = (Float) args[0];
            case "setAngularVelocity" -> spin = (Float) args[0];
            default -> throw new AssertionError(method);
          });
    }
  }

  private static List<Float> run(boolean ordered, boolean reverse) throws Exception {
    var api = Class.forName("com.fs.starfarer.combat.E.OoOO");
    var type = Class.forName(CombatOrder.CONTACTS.replace('/', '.'));
    var pair = Class.forName(type.getName() + "$o");
    var register = type.getDeclaredMethod("Ó00000", api, api, float.class);
    var point = pair.getField("return");
    var registry = type.getDeclaredField("class");
    register.setAccessible(true);
    point.setAccessible(true);
    registry.setAccessible(true);
    var handler = type.getConstructor().newInstance();
    if (!ordered) registry.set(handler, new HashMap<>());
    var map = (Map<?, ?>) registry.get(handler);
    var active = new Body(api, 0, -856.74f, -5751.15f, 6.05f, -139.44f, 20, 20.5f);
    var first = new Body(api, reverse ? 2 : 1, -832.95f, -5746.53f, -32.44f, -430.76f, 20, 20.5f);
    var second = new Body(api, reverse ? 1 : 2, -924.25f, -5751.70f, 0.33f, -50.22f, 10000, 325);
    var a = register.invoke(handler, active.handle, first.handle, 0.016f);
    var b = register.invoke(handler, active.handle, second.handle, 0.016f);
    point.set(a, new Vector2f(-843, -5752));
    point.set(b, new Vector2f(-869, -5752));
    if (register.invoke(handler, first.handle, active.handle, 0.016f) != a || map.size() != 2)
      throw new AssertionError("Lost reverse contact");
    if (ordered && !List.copyOf(map.keySet()).equals(List.of(a, b))) throw new AssertionError("Pair order");
    type.getMethod("Ó00000", api, float.class).invoke(handler, active.handle, 0.00103f);
    var advance = type.getMethod("super", float.class);
    advance.invoke(handler, 0.016f);
    if (map.size() != 2) throw new AssertionError("Lost active contact");
    advance.invoke(handler, 0.016f);
    if (!map.isEmpty()) throw new AssertionError("Retained expired contact");
    var result = new ArrayList<Float>();
    for (Body body : List.of(active, first, second))
      result.addAll(List.of(body.position.x, body.position.y, body.velocity.x, body.velocity.y, body.angle, body.spin));
    return result;
  }

  static void run() throws Exception {
    var expected = run(false, false);
    if (expected.equals(run(false, true))) throw new AssertionError("Control should diverge");
    if (!expected.equals(run(true, true)) || !expected.equals(run(true, false)))
      throw new AssertionError("Collision impulses lost registration order");
  }
}
