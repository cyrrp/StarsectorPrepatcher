import com.starsector.prepatcher.headless.compat.ModCallbacks;
import com.starsector.prepatcher.headless.compat.PackCompat;
import java.net.*;
import java.nio.file.Path;
import java.util.List;

// The stock controller catches missing AL. Count even swallowed attempts without loading AL or Sys.
final class AudioCheck extends URLClassLoader {
  private int probes;
  private final byte[] controller;

  private AudioCheck(URL jar, byte[] controller) {
    super(new URL[]{jar});
    this.controller = controller;
  }

  @Override
  protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
    if (name.equals("org.lwjgl.openal.AL")) {
      probes++;
      throw new ClassNotFoundException(name);
    }
    return super.loadClass(name, resolve);
  }

  private void check(boolean patched) throws Exception {
    var c = defineClass(null, controller, 0, controller.length);
    var query = c.getDeclaredMethod("isOpenAlContextActive");
    var volume = c.getDeclaredMethod("getMasterMusicVolumeSetting");
    var stream = c.getDeclaredMethod("createStandaloneStreamPlayer", List.class, String.class, boolean.class);
    var change = c.getDeclaredMethod("setNativeDynamicVolumeMultiplier", float.class);
    var stop = c.getDeclaredMethod("stopCurrentNativeMusic", int.class);
    for (var m : List.of(query, volume, stream, change, stop)) m.setAccessible(true);
    if ((boolean) query.invoke(null) || (float) volume.invoke(null) != 0.8f
        || stream.invoke(null, List.of(), "", false) != null)
      throw new AssertionError("Unexpected no-context behavior");
    change.invoke(null, 0.5f);
    stop.invoke(null, 0);
    if (patched != (probes == 0)) throw new AssertionError("Unexpected AL probes " + probes);
    System.out.println("patched=" + patched + " AL probes=" + probes + " volume=0.8 no stream");
  }

  public static void main(String[] args) throws Exception {
    var jar = Path.of(args[0]).toUri().toURL();
    byte[] original;
    try (var loader = new URLClassLoader(new URL[]{jar});
        var in = loader.getResourceAsStream(PackCompat.DIVISION + ".class")) {
      original = in.readAllBytes();
    }
    if (new CombatAdapters().transform(null, PackCompat.DIVISION, null, null, original) != null) throw new AssertionError("Changed control");
    try (var control = new AudioCheck(jar, original)) {
      control.check(false);
    }
    byte[] host = ModCallbacks.apply(PackCompat.DIVISION, original, true, null);
    System.setProperty("noStubs", "true");
    byte[] patched = new CombatAdapters().transform(null, PackCompat.DIVISION, null, null, original);
    if (!java.util.Arrays.equals(host, patched)) throw new AssertionError("CLI and standalone audio differ");
    try (var test = new AudioCheck(jar, patched)) {
      test.check(true);
    }
  }
}
