package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.ui.c;
import com.fs.starfarer.ui.o0O0;
import java.util.Map;

/** Dispatch the native RC10 button. The state owns the script and the pause transition. */
final class CampaignMessage {
  private CampaignMessage() {}

  // The obfuscated dialog class has the Java keyword "class" as its binary name.
  private static final String FORM = "com.fs.starfarer.ui.impl.class";

  private static c form(CampaignState state) throws ReflectiveOperationException {
    var screen = state.getScreenPanel();
    var forms = screen.getChildrenCopy2().stream().filter(o -> o.getClass().getName().equals(FORM)).toList();
    if (forms.size() != 1 || state.getCurrentInteractionDialog() != null
        || !"MESSAGE_WITH_ACTION".equals(String.valueOf(state.getDialogType())))
      throw new IllegalStateException("Expected one native confirmation dialog");
    var form = (c) forms.getFirst();
    var kind = form.getClass();
    if (kind.getMethod("getDialogParent").invoke(form) != screen || kind.getMethod("getDelegate").invoke(form) != state)
      throw new IllegalStateException("Unexpected confirmation dialog owner");
    return form;
  }

  private static Object callback(CampaignState state, boolean confirm) throws ReflectiveOperationException {
    var field = CampaignState.class.getDeclaredField(confirm ? "actionOk" : "actionCancel");
    field.setAccessible(true);
    return field.get(state);
  }

  static boolean notice(int options, boolean primaryEnabled, boolean hasCancel, Object accept, Object cancel) {
    return options == 1 && primaryEnabled && !hasCancel && accept == null && cancel == null;
  }

  static CampaignSession.Message read(CampaignState state) throws ReflectiveOperationException {
    var form = form(state);
    var kind = form.getClass();
    var options = (Map<?, ?>) kind.getMethod("getOptionMap").invoke(form);
    var button = kind.getMethod("getButton", int.class);
    var primary = (o0O0) button.invoke(form, 0);
    var secondary = (o0O0) button.invoke(form, 1);
    var label = kind.getMethod("getLabel").invoke(form);
    String text = label == null ? null : (String) label.getClass().getMethod("getText").invoke(label);
    boolean available = primary != null && primary.isEnabled() && primary.getListener() == form
        && Integer.valueOf(0).equals(options.get(primary));
    boolean inert = notice(options.size(), available, secondary != null, callback(state, true), callback(state, false));
    return new CampaignSession.Message(text, available ? primary.getText() : null,
        secondary != null && secondary.isEnabled() && secondary.getListener() == form
            && Integer.valueOf(1).equals(options.get(secondary)) ? secondary.getText() : null,
        inert);
  }

  static void choose(CampaignState state, boolean confirm) throws ReflectiveOperationException {
    var form = form(state);
    var screen = state.getScreenPanel();
    var kind = form.getClass();
    int index = confirm ? 0 : 1;
    var options = (Map<?, ?>) kind.getMethod("getOptionMap").invoke(form);
    var button = (o0O0) kind.getMethod("getButton", int.class).invoke(form, index);
    System.out.printf("[Campaign] MESSAGE_WITH_ACTION available=%s requested=%d enabled=%s listener=%s%n",
        options.values().stream().map(String::valueOf).sorted().toList(), index, button != null && button.isEnabled(),
        button != null && button.getListener() == form);
    if (button == null || !button.isEnabled() || button.getListener() != form
        || !Integer.valueOf(index).equals(options.get(button)))
      throw new IllegalStateException("Unavailable confirmation choice " + index);
    var script = callback(state, confirm);
    System.out.printf("[Campaign] MESSAGE_WITH_ACTION choice=%d callback=%s%n", index,
        script == null ? "none" : script.getClass().getName());
    var interceptor = (c) kind.getMethod("getInterceptor").invoke(form);
    kind.getMethod("actionPerformed", Object.class, Object.class).invoke(form, null, button);
    if (callback(state, confirm) != null) throw new IllegalStateException("Campaign state did not consume the action");
    // No subsequent draw will finish the standard fade-out.
    screen.remove(interceptor);
    screen.remove(form);
  }
}
