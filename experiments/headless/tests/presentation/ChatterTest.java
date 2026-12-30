import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatUIAPI;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import org.histidine.chatter.combat.ChatterCombatDrawer;
import org.histidine.chatter.combat.ChatterCombatPlugin;

public class ChatterTest extends ChatterCombatPlugin {
  private boolean paused, command;
  private int sounds;

  public static void main(String[] args) {
    new ChatterTest().exercise();
    System.out.println("Presentation OK");
  }

  private void exercise() {
    var ui = proxy(CombatUIAPI.class, (p, method, args) -> {
      if (method.getName().equals("isShowingCommandUI")) return command;
      throw new AssertionError(method);
    });
    engine = proxy(CombatEngineAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getCombatUI" -> ui;
      case "isPaused" -> paused;
      case "isUIShowingHUD" -> true;
      case "isUIShowingDialog" -> false;
      default -> throw new AssertionError(method);
    });
    Global.setSoundPlayer(proxy(SoundPlayerAPI.class, (p, method, args) -> {
      if (!method.getName().equals("playUISound") || !"intro_sound".equals(args[0])) throw new AssertionError(method);
      sounds++;
      return null;
    }));
    drawer = new ChatterCombatDrawer(this);
    drawer.drawIntro(1f);
    var intro = new ChatterCombatDrawer.FleetIntro("Fleet", "unused", "intro_sound");
    intro.hasStatic = true;
    drawer.intro = intro;
    paused = true;
    drawer.drawIntro(1f);
    paused = false;
    command = true;
    drawer.drawIntro(1f);
    command = false;
    if (intro.elapsed != 0 || sounds != 0) throw new AssertionError("pause or command gate");
    drawer.drawIntro(0.25f);
    drawer.drawIntro(0.5f);
    if (intro.elapsed != 0.75f || sounds != 1 || intro.textHeight != null) throw new AssertionError("intro advance");
    drawer.drawIntro(4f);
    drawer.drawIntro(1f);
    if (drawer.intro != null || sounds != 1) throw new AssertionError("intro expiry");
  }

  private static <T> T proxy(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
  }
}
