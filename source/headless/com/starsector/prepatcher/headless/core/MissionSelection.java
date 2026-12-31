package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.mission.FleetSide;
import com.fs.starfarer.api.mission.MissionDefinitionAPI;
import com.fs.starfarer.campaign.fleet.CrewComposition;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.oOOO;
import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.title.C.N;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/** Values that survive the title screen boundary. RC10 owns the script, map, triggers and fleet rules. */
public record MissionSelection(String id, List<Member> player, List<Member> enemy) {
  public record Member(String variant, String name, boolean flagship, String refit) {}

  public MissionSelection {
    player = List.copyOf(player);
    enemy = List.copyOf(enemy);
  }

  private static List<FleetMember> members(MissionDefinitionAPI mission, FleetSide side)
      throws ReflectiveOperationException {
    var fleet = mission.getClass().getMethod("getFleet", FleetSide.class).invoke(mission, side);
    return ((oOOO) fleet).Ó00000();
  }

  public static MissionSelection preview(MissionDefinitionAPI mission) throws ReflectiveOperationException {
    var spec = (N) mission.getClass().getMethod("getSpec").invoke(mission);
    if (spec == null) throw new IllegalArgumentException("Expected a mission from the title screen");
    return new MissionSelection(spec.Õ00000(), roster(mission, FleetSide.PLAYER), roster(mission, FleetSide.ENEMY));
  }

  private static List<Member> roster(MissionDefinitionAPI mission, FleetSide side) throws ReflectiveOperationException {
    var result = new ArrayList<Member>();
    for (var member : members(mission, side)) {
      var variant = member.getVariant();
      String refit = "";
      if (variant.getSource() == VariantSource.MISSION_SAVE) {
        try {
          refit = variant.toJSONObject().toString();
        } catch (JSONException e) {
          throw new IllegalArgumentException("Cannot export mission refit", e);
        }
      }
      result.add(new Member(member.getSpecId(), member.getShipName(), member.isFlagship(), refit));
    }
    return result;
  }

  public ByteBuffer encode() throws IOException {
    var data = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(data)) {
      out.writeUTF(id);
      for (var fleet : List.of(player, enemy)) {
        out.writeShort(fleet.size());
        for (var m : fleet) {
          out.writeUTF(m.variant);
          out.writeUTF(m.name);
          out.writeBoolean(m.flagship);
          out.writeUTF(m.refit);
        }
      }
    }
    return ByteBuffer.wrap(data.toByteArray());
  }

  public static MissionSelection decode(ByteBuffer data) throws IOException {
    byte[] bytes = new byte[data.remaining()];
    data.duplicate().get(bytes);
    var in = new DataInputStream(new ByteArrayInputStream(bytes));
    var mission = new MissionSelection(in.readUTF(), read(in), read(in));
    if (in.available() != 0) throw new IOException("Trailing mission data");
    return mission;
  }

  private static List<Member> read(DataInputStream in) throws IOException {
    var result = new ArrayList<Member>();
    for (int n = in.readUnsignedShort(); n > 0; --n)
      result.add(new Member(in.readUTF(), in.readUTF(), in.readBoolean(), in.readUTF()));
    return result;
  }

  /** Construct the same mission type the installed detail panel uses, against this JVM's spec store. */
  public static MissionDefinitionAPI definition(String id) throws ReflectiveOperationException {
    var specs = (List<?>) SpecStore.class.getMethod("new").invoke(null);
    var spec = specs.stream().map(N.class::cast).filter(s -> s.Õ00000().equals(id)).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Unknown mission " + id));
    return (MissionDefinitionAPI) Class.forName("com.fs.starfarer.title.C.for").getConstructor(N.class).newInstance(spec);
  }

  CombatEngine load() throws ReflectiveOperationException {
    var mission = definition(id);
    apply(mission, FleetSide.PLAYER, player);
    apply(mission, FleetSide.ENEMY, enemy);
    mission.getClass().getMethod("finishRefitOnAllShips").invoke(mission);
    mission.getClass().getMethod("load").invoke(mission);
    var engine = CombatEngine.getInstance();
    engine.setMissionId(id);
    engine.getContext().setStandoffRange(0);
    return engine;
  }

  private static void apply(MissionDefinitionAPI mission, FleetSide side, List<Member> selected)
      throws ReflectiveOperationException {
    var fleet = members(mission, side);
    // Keep references held by mission plugins. A random battle can roll different ships
    // on a second definition, so its accepted slots and generated names come from the preview.
    var original = List.copyOf(fleet);
    fleet.clear();
    for (int i = 0; i < selected.size(); i++) {
      var entry = selected.get(i);
      var member = i < original.size() ? original.get(i) : null;
      if (!entry.refit.isEmpty()) {
        var spec = (N) mission.getClass().getMethod("getSpec").invoke(mission);
        if (side != FleetSide.PLAYER || !com.fs.starfarer.loading.B.o00000(spec, i).equals(entry.variant))
          throw new IllegalArgumentException("Invalid refit slot");
        var variant = loadRefit(spec, entry);
        if (member != null && member.getHullSpec().getHullId().equals(variant.getHullSpec().getHullId())) {
          member.setVariant(variant, false, true);
        } else {
          member = new FleetMember(0, variant, FleetMemberType.SHIP);
          var crew = new CrewComposition();
          crew.addCrew(member.getMinCrew());
          member.setCrewComposition(crew);
          member.getRepairTracker().setCR(FleetMember.getBaseCRForCrewXPLevel());
        }
      } else if (member == null || !entry.variant.equals(member.getSpecId())) {
        member = (FleetMember) mission.addToFleet(side, entry.variant, FleetMemberType.SHIP, entry.name, entry.flagship);
        if (!entry.variant.equals(member.getVariant().getHullVariantId()))
          throw new IllegalArgumentException("Unknown mission ship " + entry.variant);
        continue;
      }
      member.setShipName(entry.name);
      member.setFlagship(entry.flagship);
      fleet.add(member);
    }
  }

  // The title panel saves mission designs under a slot-specific ID. Use the game's mission
  // loader semantics without registering a design globally or writing the player's save tree.
  private static HullVariantSpec loadRefit(N spec, Member entry) {
    try {
      var json = new JSONObject(entry.refit);
      if (!entry.variant.equals(json.getString("variantId"))) throw new IllegalArgumentException("Wrong refit id");
      var variant = new HullVariantSpec(json);
      variant.setSource(VariantSource.MISSION_SAVE);
      variant.setSourceDetail(spec.Õ00000());
      return variant;
    } catch (JSONException e) {
      throw new IllegalArgumentException("Invalid mission variant", e);
    }
  }
}
