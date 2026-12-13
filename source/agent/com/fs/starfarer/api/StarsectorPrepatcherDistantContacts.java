package com.fs.starfarer.api;

import static com.fs.starfarer.api.StarsectorPrepatcherHooks.privateVarHandle;

import com.fs.graphics.util.Fader;
import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.JumpPoint;
import com.fs.starfarer.campaign.NascentGravityWell;
import com.fs.starfarer.campaign.SensorContactIndicatorManager;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Modifier;

/** No per-entity state. A skipped contact block still advances both ping clocks. */
public final class StarsectorPrepatcherDistantContacts {
  private StarsectorPrepatcherDistantContacts() {}

  private static final VarHandle OWNER, CONTACTS, LEVEL, NOTICED, LOST, SELECTION_FADE;
  private static final Class<?> SELECTION;

  static {
    try {
      var manager = SensorContactIndicatorManager.class;
      OWNER = privateVarHandle(manager, "entity");
      CONTACTS = privateVarHandle(manager, "sensorInds");
      LEVEL = privateVarHandle(manager, "prevLevel");
      NOTICED = privateVarHandle(manager, "sinceLastNoticedPing");
      LOST = privateVarHandle(manager, "sinceLastLostSightPing");
      SELECTION = BaseCampaignEntity.class.getDeclaredField("selectionIndicator").getType();
      // Both the selection class and its single Fader field have platform-specific names.
      VarHandle fade = null;
      for (var field : SELECTION.getDeclaredFields()) {
        if (field.getType() != Fader.class || Modifier.isStatic(field.getModifiers())) continue;
        if (fade != null) throw new IllegalStateException("Ambiguous selection fader");
        fade = privateVarHandle(SELECTION, field.getName());
      }
      if (fade == null) throw new IllegalStateException("Missing selection fader");
      SELECTION_FADE = fade;
    } catch (Exception e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  private static boolean settled(Fader fader) {
    return fader != null && fader.getClass() == Fader.class && fader.isFadedIn() && !fader.isBounceDown();
  }

  public static boolean advanceDistantContact(BaseCampaignEntity entity, float amount,
      SensorContactIndicatorManager manager, Fader sensor, Fader contact, Object selection) {
    if (entity.getClass() != JumpPoint.class && entity.getClass() != NascentGravityWell.class) return false;
    var where = entity.getContainingLocation();
    if (where == null || !CampaignEngine.hasInstance()) return false;
    var engine = CampaignEngine.getInstance();
    if (where != engine.getHyperspace()) return false;
    var player = engine.getPlayerFleet();
    if (player == null || player.getContainingLocation() != where) return false;
    var p = entity.getLocation();
    var f = player.getLocation();
    if (p == null || f == null) return false;
    double dx = (double) p.x - f.x, dy = (double) p.y - f.y;
    double distanceSq = dx * dx + dy * dy;
    if (!(distanceSq > 6000d * 6000d) || !Double.isFinite(distanceSq)
        || entity.hasSensorProfile() || entity.isDiscoverable()
        || manager == null || manager.getClass() != SensorContactIndicatorManager.class
        || !settled(sensor) || !settled(contact) || selection == null || selection.getClass() != SELECTION) return false;
    var fade = (Fader) SELECTION_FADE.get(selection);
    if (fade == null || fade.getClass() != Fader.class || !fade.isIdle()
        || OWNER.get(manager) != entity || CONTACTS.get(manager) != null || LEVEL.get(manager) != null) return false;
    NOTICED.set(manager, (float) NOTICED.get(manager) + amount);
    LOST.set(manager, (float) LOST.get(manager) + amount);
    return true;
  }
}
