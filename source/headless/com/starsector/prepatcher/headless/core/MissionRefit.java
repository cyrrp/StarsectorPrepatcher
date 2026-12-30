package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.plugins.impl.CoreAutofitPlugin;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** A single RC10 refit, local to an undeployed member. Never add it to the variant catalog. */
final class MissionRefit {
  private MissionRefit() {}

  static void apply(FleetMemberAPI member, String stockId, ByteBuffer bytes) {
    if (!bytes.hasRemaining() || bytes.remaining() > 65536) throw new IllegalArgumentException("Invalid refit length");
    ShipVariantAPI variant;
    try {
      var text = StandardCharsets.UTF_8.newDecoder().decode(bytes.duplicate()).toString();
      var tokens = new JSONTokener(text);
      var json = new JSONObject(tokens);
      if (text.indexOf(0) >= 0 || tokens.nextClean() != 0 || !stockId.equals(json.get("variantId"))
          || !stockId.equals(member.getSpecId())) throw new IllegalArgumentException("Invalid refit identity");
      variant = parse(stockId, json);
    } catch (CharacterCodingException | JSONException | RuntimeException e) {
      throw new IllegalArgumentException("Invalid refit for " + stockId, e);
    }
    // This is the initial loadout. Update stats, without charging field-refit CR.
    member.setVariant(variant, false, true);
  }

  private static ShipVariantAPI parse(String stockId, JSONObject json) throws JSONException {
    var settings = Global.getSettings();
    var stock = settings.getVariant(stockId);
    var hull = stock.getHullSpec();
    if (!stockId.equals(stock.getHullVariantId()) || !hull.getHullId().equals(json.get("hullId"))
        || !stock.getStationModules().isEmpty() || json.has("modules"))
      throw new IllegalArgumentException("Wrong hull or modular variant");
    int max = CoreAutofitPlugin.getBaseMax(hull.getHullSize());
    for (var key : new String[]{"fluxCapacitors", "fluxVents"}) {
      if (!(json.get(key) instanceof Integer n) || n < 0 || n > max) throw new IllegalArgumentException(key);
    }
    var mods = json.getJSONArray("hullMods");
    var seen = new HashSet<String>();
    for (int i = 0; i < mods.length(); i++) {
      String id = mods.getString(i);
      var spec = settings.getHullModSpec(id);
      if (spec == null || !seen.add(id) || !id.equals(spec.getId()))
        throw new IllegalArgumentException("Invalid hullmod " + id);
    }
    // RC10 resolves the declared weapon and fighter wing specs while reading their groups and bays.
    ShipVariantAPI result = new HullVariantSpec(json);
    if (!result.getPermaMods().equals(stock.getPermaMods()) || !result.getSMods().equals(stock.getSMods())
        || !result.getSModdedBuiltIns().equals(stock.getSModdedBuiltIns())
        || !result.getSuppressedMods().equals(stock.getSuppressedMods())
        || !Set.copyOf(result.getTags()).equals(Set.copyOf(stock.getTags())))
      throw new IllegalArgumentException("Changed permanent modifications or tags");
    var groups = json.getJSONArray("weaponGroups");
    if (groups.length() != result.getWeaponGroups().size())
      throw new IllegalArgumentException("Invalid weapon groups");
    var slots = new HashSet<String>();
    for (int i = 0; i < groups.length(); i++) {
      var group = result.getWeaponGroups().get(i);
      var input = groups.getJSONObject(i);
      if (!group.getType().name().equals(input.get("mode")) || !input.get("autofire").equals(group.isAutofireOnByDefault()))
        throw new IllegalArgumentException("Invalid group " + i);
      var weapons = input.getJSONObject("weapons");
      for (var key : group.getSlots()) {
        var slot = hull.getWeaponSlotAPI(key);
        if (slot == null || !slots.add(key) || !weapons.get(key).equals(result.getWeaponId(key))
            || !(hull.isBuiltIn(key) || slot.weaponFits(result.getWeaponSpec(key))))
          throw new IllegalArgumentException("Invalid weapon slot " + key);
      }
    }
    result.setSource(VariantSource.REFIT);
    result.setOriginalVariant(stockId);
    if (!result.getWings().isEmpty() && result.getWings().size() > settings.computeNumFighterBays(result))
      throw new IllegalArgumentException("Exceeded fighter bays");
    if (result.computeOPCost(null) > hull.getOrdnancePoints(null))
      throw new IllegalArgumentException("Exceeded ordnance points");
    return result;
  }
}
