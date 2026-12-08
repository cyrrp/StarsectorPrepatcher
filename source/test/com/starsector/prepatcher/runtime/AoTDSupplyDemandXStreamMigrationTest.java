package com.starsector.prepatcher.runtime;

import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;

/** Actual-fork/XStream 1.4.10 round-trip gate for AoTD 2.0.1-spp1 derived state. */
public final class AoTDSupplyDemandXStreamMigrationTest {
  private static final String DATA_CLASS = "data.kaysaar.aotd.tot.scripts.commoditydata.AoTDSupplyDemandData";

  private AoTDSupplyDemandXStreamMigrationTest() {}

  public static void main(String[] args) throws Exception {
    String xstreamVersion = XStream.class.getPackage().getImplementationVersion();
    require("1.4.10".equals(xstreamVersion), "round-trip gate requires XStream 1.4.10, found " + xstreamVersion);

    Class<?> dataType = Class.forName(DATA_CLASS);
    XStream xstream = xstream(dataType.getClassLoader());
    Object original = dataType.getConstructor(String.class).newInstance("fixture_commodity");
    field(dataType, "supply").setInt(original, 17);
    field(dataType, "demand").setInt(original, 9);
    field(dataType, "available").setInt(original, 6);

    MutableStatWithTempMods additionalProduction =
        (MutableStatWithTempMods) field(dataType, "additionalProduction").get(original);
    additionalProduction.addTemporaryModFlat(8f, "persistent-temp", "persistent temp", 5f);

    MutableStat sharedDerived = new MutableStat(1f);
    sharedDerived.modifyFlat("fresh-cache-mod", 7f, "must not be serialized");
    derivedMap(dataType, original, "demandUnitsFromIndustries").put("fresh_industry", sharedDerived);
    derivedMap(dataType, original, "supplyUnitsFromIndustries").put("fresh_industry", sharedDerived);

    String newXml = xstream.toXML(original);
    require(
        !newXml.contains("fresh_industry") && !newXml.contains("fresh-cache-mod")
            && !newXml.contains("must not be serialized"),
        "new save retained derived per-industry cache contents or references");
    require(newXml.contains("<supply>17</supply>") && newXml.contains("<demand>9</demand>")
        && newXml.contains("<available>6</available>"), "new save omitted persistent aggregates");
    require(newXml.contains("persistent-temp") && newXml.contains("<timeRemaining>8.0</timeRemaining>"),
        "new save omitted the persistent gameplay modifier");

    Object roundTripped = xstream.fromXML(newXml);
    require(dataType.isInstance(roundTripped), "round-trip XML did not load as the actual fork class");
    require("fixture_commodity".equals(field(dataType, "commodityID").get(roundTripped)),
        "commodity id changed during round trip");
    require(
        derivedMap(dataType, roundTripped, "demandUnitsFromIndustries").isEmpty()
            && derivedMap(dataType, roundTripped, "supplyUnitsFromIndustries").isEmpty(),
        "new-save round trip recreated derived cache contents");
    require(intField(dataType, roundTripped, "supply") == 17 && intField(dataType, roundTripped, "demand") == 9
        && intField(dataType, roundTripped, "available") == 6, "new-save round trip changed persistent aggregates");
    assertTemporaryModifier((MutableStatWithTempMods) field(dataType, "additionalProduction").get(roundTripped),
        "persistent-temp", 8f, "2.0.1-spp1 round trip");

    System.out.println("OK actual-fork AoTDSupplyDemandData XStream " + xstreamVersion
        + " 2.0.1-spp1-round-trip xmlBytes=" + newXml.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
  }

  private static XStream xstream(ClassLoader loader) {
    XStream xstream = new XStream(new DomDriver());
    XStream.setupDefaultSecurity(xstream);
    xstream.allowTypesByWildcard(new String[]{"com.fs.starfarer.api.combat.**", "com.starsector.prepatcher.runtime.**",
        "data.kaysaar.aotd.tot.scripts.commoditydata.**", "java.util.**"});
    xstream.setClassLoader(loader);
    return xstream;
  }

  @SuppressWarnings("unchecked")
  private static LinkedHashMap<String, MutableStat> derivedMap(Class<?> type, Object owner, String name)
      throws ReflectiveOperationException {
    return (LinkedHashMap<String, MutableStat>) field(type, name).get(owner);
  }

  private static int intField(Class<?> type, Object owner, String name) throws ReflectiveOperationException {
    return field(type, name).getInt(owner);
  }

  private static void assertTemporaryModifier(MutableStatWithTempMods stat, String id, float expectedRemaining,
      String label) throws ReflectiveOperationException {
    require(stat != null && stat.hasMod(id), label + " lost modifier " + id);
    Object temporary = rawTempMods(stat).get(id);
    require(temporary != null && Float.floatToIntBits(remaining(temporary)) == Float.floatToIntBits(expectedRemaining),
        label + " changed remaining modifier duration");
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> rawTempMods(MutableStatWithTempMods stat) throws ReflectiveOperationException {
    Field field = field(MutableStatWithTempMods.class, "tempMods");
    return (Map<String, Object>) field.get(stat);
  }

  private static float remaining(Object mod) throws ReflectiveOperationException {
    return field(mod.getClass(), "timeRemaining").getFloat(mod);
  }

  private static Field field(Class<?> type, String name) throws NoSuchFieldException {
    for (Class<?> current = type; current != null; current = current.getSuperclass()) {
      try {
        Field field = current.getDeclaredField(name);
        field.setAccessible(true);
        return field;
      } catch (NoSuchFieldException ignored) {
        // Continue through transformed or inherited implementations.
      }
    }
    throw new NoSuchFieldException(type.getName() + "." + name);
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new AssertionError(message);
  }
}
