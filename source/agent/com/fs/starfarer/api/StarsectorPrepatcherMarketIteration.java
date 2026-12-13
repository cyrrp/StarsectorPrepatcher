package com.fs.starfarer.api;

import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketConditionAPI;
import com.fs.starfarer.campaign.econ.Submarket;
import com.fs.starfarer.rpg.Person;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class StarsectorPrepatcherMarketIteration {
  private StarsectorPrepatcherMarketIteration() {}

  // A nested advance can publish a new snapshot. Finish the one borrowed by this invocation.
  public static void conditions(ArrayList<?> snapshot, float amount) {
    for (int i = 0, size = snapshot.size(); i < size; i++) {
      ((MarketConditionAPI) snapshot.get(i)).getPlugin().advance(amount);
    }
  }

  public static void industries(ArrayList<?> snapshot, float amount) {
    for (int i = 0, size = snapshot.size(); i < size; i++) {
      ((Industry) snapshot.get(i)).advance(amount);
    }
  }

  // Keep each live iterator in its own small hot method. Only the collection can decide
  // whether a callback's mutation should end the walk, throw on next(), or remain visible.
  public static void submarkets(List<?> submarkets, float amount) {
    for (Object submarket : submarkets) ((Submarket) submarket).getPlugin().advance(amount);
  }

  public static void people(Set<?> people, float amount) {
    for (Object person : people) ((Person) person).advance(amount);
  }
}
