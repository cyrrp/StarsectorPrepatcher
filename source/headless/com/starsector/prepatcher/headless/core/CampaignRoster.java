package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.campaign.fleet.CargoData;
import com.fs.starfarer.campaign.fleet.FleetData;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.campaign.fleet.FleetMemberStatus;
import com.fs.starfarer.campaign.ui.trade.CargoItemStack;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.stream.Stream;

/** Owner-thread reads of RC10 fleet data without syncing members or creating missing cargo and status. */
public final class CampaignRoster {
  private CampaignRoster() {}

  private static VarHandle field(Class<?> owner, String name, Class<?> type) {
    try {
      return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findVarHandle(owner, name, type);
    } catch (ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static final VarHandle CARGO = field(FleetData.class, "cargo", CargoData.class);
  private static final VarHandle SIZE = field(CargoItemStack.class, "size", float.class);
  private static final VarHandle STATUS = field(FleetMember.class, "status", FleetMemberStatus.class);
  private static final VarHandle VARIANT = field(FleetMember.class, "variant", HullVariantSpec.class);
  private static final VarHandle FLAGSHIP = field(FleetMember.class, "isFlagship", boolean.class);
  private static final VarHandle CAPTAIN = field(FleetMember.class, "captain", com.fs.starfarer.rpg.Person.class);

  // getMembersListCopy/getCargo can commit pending changes and call hullmod hooks.
  // Match FleetData.syncMemberLists' order and null-slot filter directly on its source.
  public static Stream<FleetMember> members(FleetData data) {
    return data.getMembersNoSync().stream().filter(member -> !member.isNull());
  }

  public static int memberCount(CampaignFleetAPI fleet) {
    return Math.toIntExact(members((FleetData) fleet.getFleetData()).count());
  }

  public static boolean references(FleetMember member, HullVariantSpec template) {
    return template != null && (VARIANT.get(member) == template || member.getSavedVariant() == template);
  }

  // Same priority as CampaignFleet.getFlagship over the pre-deployment membership.
  // FleetMember.isFlagship() can instantiate a captain merely to compare identities.
  public static FleetMemberAPI flagship(List<? extends FleetMemberAPI> members) {
    FleetMember first = null;
    FleetMember firstWing = null;
    for (var entry : members) {
      var member = (FleetMember) entry;
      if (member.isNull()) continue;
      if (member.isFighterWing()) {
        if (firstWing == null) firstWing = member;
        continue;
      }
      if (first == null) first = member;
      if ((boolean) FLAGSHIP.get(member)) return member;
      var data = member.getFleetData();
      var captain = CAPTAIN.get(member);
      if (captain != null && data != null && data.getCommander() == captain) return member;
    }
    return first != null ? first : firstWing;
  }

  public static MutableValue credits(FleetData data) {
    // Even getCargoNoSync creates a cargo object on demand.
    var cargo = (CargoData) CARGO.get(data);
    if (cargo == null) throw new IllegalStateException("Missing player cargo");
    return cargo.getCredits();
  }

  public static Integer crew(FleetData data) {
    var cargo = (CargoData) CARGO.get(data);
    if (cargo == null) return null;
    // CargoData.getCrew accumulates floats in list order before the cast. The
    // public size getter also repairs NaN in place, which a read must never do.
    float total = 0;
    for (var stack : cargo.getStacks()) {
      if (stack.getType() == CargoAPI.CargoItemType.RESOURCES && "crew".equals(stack.getData())) {
        float amount = (float) SIZE.get(stack);
        total += Float.isNaN(amount) ? 0f : amount;
      }
    }
    return (int) total;
  }

  public static CampaignView.Member read(FleetMember member) {
    var variant = (HullVariantSpec) VARIANT.get(member);
    if (variant == null) variant = member.getSavedVariant();
    var hull = variant == null ? null : variant.getHullSpec();
    var permanent = variant == null ? null : variant.getPermaMods();
    var tracker = member.getRepairTracker();
    var status = (FleetMemberStatus) STATUS.get(member);
    return new CampaignView.Member(member.getId(), member.getSpecId(),
        variant == null ? null : variant.getHullVariantId(), tracker == null ? null : tracker.getBaseCR(),
        status == null ? null : status.getHullFraction(0), hull == null ? null : hull.getHullId(),
        permanent == null ? List.of() : List.copyOf(permanent));
  }
}
