package com.fs.starfarer.api;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;

/** Stock UI economy objects without a running campaign or game constructors. */
final class UiEconomyFixtures {
  private UiEconomyFixtures() {}

  static <T> T instance(Class<T> type) throws Exception {
    Field f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
    f.setAccessible(true);
    return type.cast(f.getType().getMethod("allocateInstance", Class.class).invoke(f.get(null), type));
  }

  static void set(Object receiver, String name, Object value) throws Exception {
    Field f = receiver.getClass().getDeclaredField(name);
    f.setAccessible(true);
    f.set(receiver, value);
  }

  /**
   * The Industry API exposes MarketCMD.RaidDangerLevel in its method surface.
   * JDK dynamic-proxy generation resolves that type and initializes Misc, which
   * expects Global settings even though this fixture never calls a raid method.
   */
  static void installSettingsStub() {
    SettingsAPI settings = (SettingsAPI) Proxy.newProxyInstance(UiEconomyFixtures.class.getClassLoader(),
        new Class<?>[]{SettingsAPI.class}, (proxy, method, methodArgs) -> {
          return switch (method.getName()) {
            case "getFloat" -> 1f;
            case "getInt" -> 1;
            case "toString" -> "ui-economy-test-settings";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == methodArgs[0];
            default -> defaultValue(method.getReturnType());
          };
        });
    Global.setSettings(settings);
  }

  static Object defaultValue(Class<?> type) {
    if (!type.isPrimitive()) return null;
    if (type == boolean.class) return false;
    if (type == byte.class) return (byte) 0;
    if (type == short.class) return (short) 0;
    if (type == int.class) return 0;
    if (type == long.class) return 0L;
    if (type == float.class) return 0f;
    if (type == double.class) return 0d;
    if (type == char.class) return '\0';
    return null;
  }
}
