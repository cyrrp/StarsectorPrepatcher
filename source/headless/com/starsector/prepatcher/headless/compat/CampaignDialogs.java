package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.campaign.CustomUIPanelPlugin;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.ui.ButtonAPI;
import com.starsector.prepatcher.headless.core.CampaignCommands;
import com.starsector.prepatcher.headless.core.CampaignSession.Action;
import com.starsector.prepatcher.headless.core.CampaignSession.Command;
import com.starsector.prepatcher.headless.core.CampaignSession.Interaction;

/** Decisions for the two startup dialogs in the RC10 pack. */
public final class CampaignDialogs {
  private CampaignDialogs() {}

  public static final Interaction APPLY_TRUCKING =
      new Interaction("apply-trucking", "ConfigMenu.ConfigIDP", CampaignDialogs::applyTrucking);
  public static final Interaction CONFIRM_ROGUELITE = new Interaction("confirm-roguelite-start",
      "data.campaign.interactions.RLS_StartupInteraction", CampaignDialogs::confirmRoguelite);

  public static Command parse(String id) {
    if (APPLY_TRUCKING.id().equals(id)) return APPLY_TRUCKING;
    if (CONFIRM_ROGUELITE.id().equals(id)) return CONFIRM_ROGUELITE;
    return Action.parse(id);
  }

  private record Trucking(InteractionDialogAPI dialog, CustomUIPanelPlugin plugin, ButtonAPI button) {
  }
  private static Trucking trucking;

  /** Called after Space Truckin has loaded the live sector settings and built its own controls. */
  public static void truckingForm(InteractionDialogAPI dialog, CustomUIPanelPlugin plugin, ButtonAPI apply) {
    if (!plugin.getClass().getName().equals("ConfigMenu.ConfigPlugin") || dialog == null || apply == null)
      throw new IllegalStateException("Missing Space Truckin settings");
    trucking = new Trucking(dialog, plugin, apply);
  }

  private static void applyTrucking(InteractionDialogAPI active) {
    Trucking form = trucking;
    if (form == null || form.dialog != active || active.isBeingDismissed2() || !form.button.isEnabled()
        || form.button.isChecked())
      throw new IllegalStateException("Unusable Space Truckin settings form");
    trucking = null;
    // The plugin handles Apply first. This commits to sector memory and invokes both dismissal
    // callbacks. The separate save-to-file control is never selected.
    form.button.setChecked(true);
    form.plugin.advance(0f);
    if (form.button.isChecked() || !active.isBeingDismissed2()) throw new IllegalStateException("Apply not consumed");
  }

  private static void confirmRoguelite(InteractionDialogAPI dialog) throws ReflectiveOperationException {
    // The mod revokes the temporary credits when the player confirms the current selection.
    if (!CampaignCommands.confirmOption(dialog, "leave"))
      throw new IllegalStateException("Roguelite start options are not ready");
  }
}
