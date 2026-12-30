package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.ModPlugin;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.state.AppDriver;
import com.starsector.prepatcher.headless.core.NewCampaign;
import java.util.List;

/** The desktop title screen initializes Codex categories and Nexerelin quest choices. */
public class NexCampaign extends NewCampaign {
  protected TitleScreenState title;

  @Override
  protected void initialize(List<ModPlugin> plugins) throws Exception {
    for (var plugin : plugins) {
      if (!plugin.getClass().getName().equals("exerelin.plugins.ExerelinModPlugin")) continue;
      title = new TitleScreenState();
      initializeTitle(plugin.getClass().getClassLoader());
      break;
    }
  }

  protected void initializeTitle(ClassLoader loader) throws Exception {
    title.init(AppDriver.getInstance().getSession());
    Class<?> q = Class.forName("exerelin.campaign.questskip.QuestChainSkipEntry", true, loader);
    if (q.getMethod("getEntries").invoke(null) == null) q.getMethod("initEntries").invoke(null);
  }
}
