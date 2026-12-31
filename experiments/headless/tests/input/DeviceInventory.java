import com.starsector.prepatcher.headless.core.CampaignCreation;
import com.starsector.prepatcher.headless.core.CampaignDevice;
import com.starsector.prepatcher.headless.core.InputQueries;
import com.starsector.prepatcher.headless.core.PilotControls;
import com.starsector.prepatcher.headless.core.StartupDevice;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarFile;

/** Offline inventory of device sites, using the pilot and campaign/checkpoint transformations. */
public final class DeviceInventory {
  private static final Set<String> DEVICES = Set.of("org/lwjgl/input/Keyboard", "org/lwjgl/input/Mouse",
      "org/lwjgl/opengl/Display");

  public static void main(String[] args) throws Exception {
    var loader = DeviceInventory.class.getClassLoader();
    var pilot = PilotControls.class.describeConstable().orElseThrow();
    var checkpoints = new CampaignCreation(true);
    int classes = 0, calls = 0, centers = 0;
    var remaining = new TreeMap<String, Set<String>>();
    try (var jar = new JarFile(args[0])) {
      for (var entry : jar.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
        String name = entry.getName().substring(0, entry.getName().length() - 6);
        boolean campaign = name.startsWith("com/fs/starfarer/campaign/");
        if (!campaign && !name.startsWith("com/fs/starfarer/combat/")) continue;
        classes++;
        byte[] current;
        try (var in = jar.getInputStream(entry)) {
          current = in.readAllBytes();
        }
        if (campaign) {
          byte[] creation = checkpoints.transform(loader, name, null, null, current);
          if (creation != null) current = creation;
          byte[] state = CampaignDevice.apply(loader, name, current);
          if (state != null) current = state;
        } else if (name.equals(StartupDevice.GRID)) current = StartupDevice.apply(name, current);
        byte[] input = InputQueries.apply(loader, name, current, campaign ? null : pilot);
        for (var m : ClassFile.of().parse(input == null ? current : input).methods()) {
          if (m.code().isEmpty()) continue;
          for (var op : m.code().get()) {
            if (!(op instanceof InvokeInstruction i)) continue;
            if (i.owner().asSymbol().equals(pilot) && i.name().equalsString("centerCursor")) centers++;
            var owner = i.owner().asInternalName();
            if (!DEVICES.contains(owner)) continue;
            var site = name + "." + m.methodName().stringValue() + m.methodType().stringValue();
            remaining.computeIfAbsent(site, k -> new TreeSet<>())
                .add(owner.substring(owner.lastIndexOf('/') + 1) + "." + i.name().stringValue() + i.type().stringValue());
            calls++;
          }
        }
      }
    }
    remaining.forEach((site, targets) -> System.out.println("LWJGL " + site + " " + targets));
    if (centers != 1) throw new AssertionError("Expected one command transfer cursor request, got " + centers);
    System.out.printf("Device inventory classes=%d residual calls=%d methods=%d%n", classes, calls, remaining.size());
  }
}
