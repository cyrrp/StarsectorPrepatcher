package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.starsector.prepatcher.headless.CombatEvent;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Consumer;

/** Identity and exclusive access to one live combat. Optional rules share this lifetime. */
public class CombatRegistry implements AutoCloseable {
  private static volatile CombatRegistry active;
  // Only the active owner touches this list. Closing publishes it to the next owner through active.
  private static final ArrayList<WeakReference<CombatEngineAPI>> claimedEngines = new ArrayList<>();
  private final Thread owner = Thread.currentThread();
  private boolean claimed;
  Runnable stopRecording;
  private final IdentityHashMap<ShipAPI, Integer> ships = new IdentityHashMap<>();
  private final ArrayList<ShipAPI> registered = new ArrayList<>();

  protected CombatRegistry() {}

  public static CombatRegistry open() {
    return activate(new CombatRegistry());
  }

  /** Publish only after all subclass fields have been initialized. */
  protected static synchronized <T extends CombatRegistry> T activate(T ready) {
    if (active != null) throw new IllegalStateException("Another combat is active");
    active = ready;
    return ready;
  }

  protected static <T extends CombatRegistry> T current(Class<T> expected) {
    var battle = active;
    if (battle == null) throw new IllegalStateException("No active combat");
    battle.requireActive();
    if (!expected.isInstance(battle)) throw new IllegalStateException("Missing combat rules " + expected.getName());
    return expected.cast(battle);
  }

  protected void onRegistered(ShipAPI ship) {}
  protected void onObservation(Consumer<CombatEvent> sink) {}
  protected void beforeStep(CombatEngineAPI engine) throws ReflectiveOperationException {}
  protected void afterAdvance(CombatEngineAPI engine) throws ReflectiveOperationException {}
  protected void onClose() {}

  /** One authority for this battle, even if preparing it fails partway through. */
  void claim(CombatEngineAPI engine) {
    requireActive();
    if (claimed) throw new IllegalStateException("Combat session already claimed");
    claimedEngines.removeIf(ref -> ref.refersTo(null));
    for (var ref : claimedEngines) {
      if (ref.refersTo(engine)) throw new IllegalStateException("Combat engine already claimed");
    }
    claimedEngines.add(new WeakReference<>(engine));
    claimed = true;
  }

  /** Registration runs even in a battle with no observer. IDs never come from the client. */
  public final void register(List<ShipAPI> deployed) {
    requireActive();
    for (ShipAPI ship : deployed) registerShip(ship);
  }

  public static void added(ShipAPI ship) {
    var battle = active;
    if (battle == null) return;
    battle.requireActive();
    battle.registerShip(ship);
  }

  private int registerShip(ShipAPI ship) {
    if (ship == null) return 0;
    Integer value = ships.get(ship);
    if (value == null) {
      value = ships.size() + 1;
      ships.put(ship, value);
      registered.add(ship);
      onRegistered(ship);
    }
    return value;
  }

  ShipAPI ship(int id) {
    if (id <= 0 || id > registered.size()) throw new IllegalArgumentException("Unknown ship " + id);
    return registered.get(id - 1);
  }

  protected final void requireActive() {
    if (Thread.currentThread() != owner) throw new IllegalStateException("Combat thread required");
    if (active != this) throw new IllegalStateException("Inactive combat");
  }

  /** Snapshot readers may only look up identities assigned by the authority. */
  public final int id(ShipAPI ship) {
    requireActive();
    if (ship == null) return 0;
    var value = ships.get(ship);
    if (value == null) throw new IllegalStateException("Ship not registered by the simulation");
    return value;
  }

  /** A detached emitter may be obsolete or still pending deployment. Never assign an ID while observing. */
  public final int knownId(ShipAPI ship) {
    requireActive();
    return ships.getOrDefault(ship, 0);
  }

  static boolean onOwnerThread() {
    var battle = active;
    return battle != null && battle.owner == Thread.currentThread();
  }

  public static int registeredId(ShipAPI ship) {
    var battle = active;
    return battle == null ? 0 : battle.knownId(ship);
  }

  @Override
  public final void close() {
    requireActive();
    try {
      try {
        if (stopRecording != null) stopRecording.run();
      } finally {
        onClose();
      }
    } finally {
      ships.clear();
      registered.clear();
      active = null;
    }
  }
}
