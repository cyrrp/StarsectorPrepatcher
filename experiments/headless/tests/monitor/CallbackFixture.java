import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.campaign.CampaignEngineLayers;

public class CallbackFixture {
  public int n;
  public void renderInWorldCoords(ViewportAPI view) {
    n += 3;
  }
  public void renderInUICoords(ViewportAPI view) {
    n += 5;
  }
  public void renderInUICoordsBelowUI(ViewportAPI view) {
    n += 13;
  }
  public void renderInUICoordsAboveUIBelowTooltips(ViewportAPI view) {
    n += 17;
  }
  public void renderInUICoordsAboveUIAndTooltips(ViewportAPI view) {
    n += 19;
  }
  public void render(CombatEngineLayers layer, ViewportAPI view) {
    n += 7;
  }
  public void render(CampaignEngineLayers layer, ViewportAPI view) {
    n += 11;
  }
  public void simulation(ViewportAPI view) {
    n++;
  }
  public void renderInWorldCoords(Object value) {
    n++;
  }
  public void renderInUICoordsBelowUI(float alpha) {
    n++;
  }

  public void run() {
    simulation(null);
    renderInWorldCoords((Object) null);
    renderInUICoordsBelowUI(1f);
    // A caught exception must still invalidate the run before any gameplay mutation.
    try {
      renderInWorldCoords(null);
    } catch (IllegalStateException expected) {
      n++;
    }
    try {
      renderInUICoords(null);
    } catch (IllegalStateException expected) {
      n++;
    }
    try {
      renderInUICoordsBelowUI(null);
    } catch (IllegalStateException expected) {
      n++;
    }
    try {
      renderInUICoordsAboveUIBelowTooltips(null);
    } catch (IllegalStateException expected) {
      n++;
    }
    try {
      renderInUICoordsAboveUIAndTooltips(null);
    } catch (IllegalStateException expected) {
      n++;
    }
    try {
      render((CombatEngineLayers) null, null);
    } catch (IllegalStateException expected) {
      n++;
    }
    try {
      render((CampaignEngineLayers) null, null);
    } catch (IllegalStateException expected) {
      n++;
    }
  }
}
