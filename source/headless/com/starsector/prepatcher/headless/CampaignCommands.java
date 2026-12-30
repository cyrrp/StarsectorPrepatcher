package com.starsector.prepatcher.headless;

import com.fs.starfarer.api.ui.ButtonAPI;
import com.fs.starfarer.api.campaign.CustomUIPanelPlugin;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.ui.TextFieldAPI;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.ui.marketinfo.W;
import com.fs.starfarer.ui.newui.Y;
import com.fs.starfarer.ui.newui.O;
import com.starsector.prepatcher.headless.CampaignSession.Action;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.Map;

/** Explicit commands consumed at campaign stops, between complete market groups. */
public final class CampaignCommands {
  private CampaignCommands() {}

  private record Trucking(InteractionDialogAPI dialog, CustomUIPanelPlugin plugin, ButtonAPI button) {
  }
  private static Trucking trucking;

  /** Called after Space Truckin has loaded the live sector settings and built its own controls. */
  public static void truckingForm(InteractionDialogAPI dialog, CustomUIPanelPlugin plugin, ButtonAPI apply) {
    if (!plugin.getClass().getName().equals("ConfigMenu.ConfigPlugin") || dialog == null || apply == null)
      throw new IllegalStateException("Missing Space Truckin settings");
    trucking = new Trucking(dialog, plugin, apply);
  }

  static void applyTrucking(InteractionDialogAPI active) {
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

  // RC10's plain confirmation callback passes the original text and data to the plugin.
  // A disabled, absent or story-point option must never be treated as an ordinary "yes".
  static O.Oo confirmable(Map<?, ?> options, String key) {
    O.Oo selected = null;
    for (var entry : options.entrySet()) {
      if (!(entry.getValue() instanceof O.Oo option) || !key.equals(option.Ò00000())) continue;
      if (selected != null || !(entry.getKey() instanceof ButtonAPI button) || !button.isEnabled()
          || option.ø00000 == null || option.Ò00000 != null || option.ö00000)
        throw new IllegalStateException("Unavailable confirmation " + key);
      selected = option;
    }
    if (selected == null) throw new IllegalStateException("Missing option " + key);
    return selected;
  }

  static void confirmRoguelite(InteractionDialogAPI dialog) throws ReflectiveOperationException {
    if (!(dialog.getOptionPanel() instanceof O options) || dialog.isBeingDismissed2()
        || options.getOptionBeingConfirmed() != null || !options.hasOption("leave"))
      throw new IllegalStateException("Roguelite start options are not ready");
    var index = O.class.getDeclaredField("õÕØO00");
    index.setAccessible(true);
    var choice = confirmable((Map<?, ?>) index.get(options), "leave");
    // Commit the current selection. The mod must revoke the temporary credits itself.
    dialog.getPlugin().optionSelected(choice.oO0000, choice.Ò00000());
  }

  // RC10 InteractionDialogAPI.dismiss() only sets a pending flag. Normally advanceImpl waits
  // for scrolling and the last paragraph's fade, then calls super.dismiss(code). Invoke that
  // same delegate path without advancing the UI or selecting a second dialog option.
  public static void finishDismissal(CampaignState state, InteractionDialogAPI dialog) throws Exception {
    if (!(dialog instanceof Y panel) || panel.getDelegate() != state || !dialog.isBeingDismissed2()
        || state.getCurrentInteractionDialog() != dialog || dialog.getClass().getSuperclass() != Y.class)
      throw new IllegalStateException("Unexpected pending interaction");
    var type = dialog.getClass();
    var access = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
    var code = access.findVarHandle(type, "Oôô000", int.class);
    var dismiss = access.findSpecial(Y.class, "dismiss", MethodType.methodType(void.class, int.class), type);
    try {
      dismiss.invoke(dialog, (int) code.get(dialog));
    } catch (Throwable failure) {
      throw new IllegalStateException("Campaign dismissal failed", failure);
    }
    var target = dialog.getInteractionTarget();
    if (target != null) target.setActivePerson(null);
    var parent = panel.getDialogParent();
    if (parent != null) {
      parent.remove(panel.getInterceptor());
      parent.remove(panel);
    }
    if (state.getCurrentInteractionDialog() == dialog)
      throw new IllegalStateException("Campaign dialog still active after dismissal");
  }

  static void apply(CampaignState state, CampaignEngine engine, Action command) throws Exception {
    long time = engine.getClock().getTimestamp();
    if (command == Action.RESUME) {
      if (!engine.isPaused() || state.isShowingDialog() || state.getCurrentInteractionDialog() != null
          || state.isShowingMenu())
        throw new IllegalStateException("Expected a plain campaign pause");
      engine.setPaused(false);
      if (engine.isPaused()) throw new IllegalStateException("Campaign did not resume");
    } else if (command == Action.APPLY_TRUCKING || command == Action.CONFIRM_ROGUELITE) {
      var dialog = state.getCurrentInteractionDialog();
      if (command == Action.APPLY_TRUCKING) applyTrucking(dialog);
      else confirmRoguelite(dialog);
      finishDismissal(state, dialog);
    } else if (command == Action.CONFIRM_MESSAGE || command == Action.CANCEL_MESSAGE) {
      CampaignMessage.choose(state, command == Action.CONFIRM_MESSAGE);
    } else {
      faction(state, command == Action.CONFIRM_FACTION);
    }
    if (engine.getClock().getTimestamp() != time) throw new IllegalStateException("Command advanced time");
  }

  static java.lang.reflect.Field factionButton(boolean confirm) throws NoSuchFieldException {
    // The JAVA27_STANDARD agent repairs the dot in the original Cancel field at load time.
    return W.class.getDeclaredField(confirm ? "ÖôÓ000" : "float_String$new");
  }

  private static void faction(CampaignState state, boolean confirm) throws Exception {
    var screen = state.getScreenPanel();
    var forms = screen.getChildrenCopy2().stream().filter(c -> c.getClass() == W.class).map(W.class::cast).toList();
    if (forms.size() != 1 || state.getCurrentInteractionDialog() != null)
      throw new IllegalStateException("Expected a single RC10 faction form");
    W form = forms.getFirst();
    if (form.getDialogParent() != screen || form.getDelegate() != state)
      throw new IllegalStateException("Unexpected faction dialog owner");
    // W.actionPerformed compares object identity. The rendered label can include the shortcut.
    var children = form.getInnerPanel().getChildrenCopy2();
    var selected = factionButton(confirm);
    selected.setAccessible(true);
    var button = (ButtonAPI) selected.get(form);
    var name = W.class.getDeclaredField("öôÓ000");
    name.setAccessible(true);
    var input = (TextFieldAPI) name.get(form);
    boolean blank = input == null || input.getText().trim().isEmpty();
    System.out.printf("[Campaign] FACTION_CONFIG nameBlank=%s selected=%s options=%s%n", blank,
        button == null ? null : button.getText(), children.stream().filter(ButtonAPI.class::isInstance)
            .map(ButtonAPI.class::cast).map(b -> b.getText() + (b.isEnabled() ? "" : " (disabled)")).toList());
    choice(children, button, confirm);
    if (!(button instanceof com.fs.starfarer.ui.o0O0 nativeButton) || nativeButton.getListener() != form)
      throw new IllegalStateException("Unexpected faction button listener");
    // Same validation as W.advanceImpl. No UI frame has run to disable an empty name.
    if (confirm && blank) throw new IllegalStateException("Cannot confirm an empty faction name");
    form.actionPerformed(null, button);
    if ("FACTION_CONFIG".equals(String.valueOf(state.getDialogType())))
      throw new IllegalStateException("Faction dialog did not close");
    // The native dismiss callback has run. Without a frame, its fade-out will never remove these two nodes.
    screen.remove(form.getInterceptor());
    screen.remove(form);
  }

  static void choice(List<?> children, ButtonAPI button, boolean confirm) {
    if (button == null || children.stream().filter(b -> b == button).count() != 1 || !button.isEnabled())
      throw new IllegalStateException("Unavailable faction action " + (confirm ? "Confirm" : "Cancel"));
  }
}
