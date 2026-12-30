package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import java.util.ArrayList;
import java.util.List;

/**
 * Read-only strategic map at a committed boundary. All data is owned by the caller.
 * This is the authority's view, including hidden markets. It is not a player's intel feed.
 */
public record CampaignView(CampaignSession.Snapshot state, Fleet player, List<SystemView> systems,
    List<Market> markets) {
  public record SystemView(String name, boolean generated, float x, float y) {
  }
  /** Empty values mean the engine has not materialized this member's data. */
  public record Member(String id, String spec, String variant, Float baseCR, Float firstHullFraction, String hull,
      List<String> permanentMods) {
    public Member {
      permanentMods = List.copyOf(permanentMods);
    }
  }
  public record Fleet(String system, float x, float y, float vx, float vy, float facing, float credits, int crew,
      List<Member> members) {
    public Fleet {
      members = List.copyOf(members);
    }
  }
  public record Market(String id, String name, String system, String faction, int size, boolean playerOwned,
      boolean hidden) {
  }

  public CampaignView {
    systems = List.copyOf(systems);
    markets = List.copyOf(markets);
  }

  // Labels are descriptive. A location outside a star system has no star-system label.
  private static String label(LocationAPI location) {
    return location instanceof StarSystemAPI system ? system.getBaseName() : null;
  }

  static CampaignView read(CampaignSession.Snapshot snapshot, SectorAPI sector) {
    if (snapshot.stop() == CampaignSession.Stop.TRANSITION)
      return new CampaignView(snapshot, null, List.of(), List.of());
    var systems = new ArrayList<SystemView>();
    for (var system : sector.getStarSystems()) {
      var p = system.getLocation();
      systems.add(new SystemView(system.getBaseName(), system.isProcgen(), p.x, p.y));
    }
    var markets = new ArrayList<Market>();
    for (var m : sector.getEconomy().getMarketsCopy()) markets.add(new Market(m.getId(), m.getName(),
        label(m.getContainingLocation()), m.getFactionId(), m.getSize(), m.isPlayerOwned(), m.isHidden()));
    var player = sector.getPlayerFleet();
    Fleet fleet = null;
    if (player != null) {
      var p = player.getLocation();
      var v = player.getVelocity();
      var data = (com.fs.starfarer.campaign.fleet.FleetData) player.getFleetData();
      fleet = new Fleet(label(player.getContainingLocation()), p.x, p.y, v.x, v.y, player.getFacing(),
          CampaignRoster.credits(data).get(), CampaignRoster.crew(data),
          CampaignRoster.members(data).map(CampaignRoster::read).toList());
    }
    return new CampaignView(snapshot, fleet, systems, markets);
  }
}
