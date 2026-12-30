import com.starsector.prepatcher.headless.compat.CpuTextureHydro;
import com.starsector.prepatcher.headless.compat.ModDevices;
import com.starsector.prepatcher.headless.core.CpuTextureStore;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;
import java.util.Set;
import java.awt.image.BufferedImage;
import java.nio.BufferOverflowException;

public final class HydroCheck {
  public static void main(String[] args) throws Exception {
    bindings();
    var store = CpuTextureStore.class.describeConstable().orElseThrow();
    var hydro = CpuTextureHydro.class.describeConstable().orElseThrow();
    for (String name : List.of(CpuTextureHydro.LOGIC, CpuTextureHydro.SETTINGS, CpuTextureHydro.ATLAS,
        CpuTextureHydro.CORVUS)) {
      try (var in = HydroCheck.class.getResourceAsStream("/" + name + ".class")) {
        byte[] raw = in.readAllBytes();
        byte[] out = ModDevices.apply(name, raw, true);
        new ClassLoader(HydroCheck.class.getClassLoader()) {
          void check() {
            Class<?> type = defineClass(name.replace('/', '.'), out, 0, out.length);
            resolveClass(type);
          }
        }.check();
        var cf = ClassFile.of();
        var model = cf.parse(out);
        int changed = 0;
        for (var method : model.methods()) {
          var targets = switch (name) {
            case CpuTextureHydro.ATLAS -> Set.of("<init>");
            case CpuTextureHydro.CORVUS -> Set.of("<clinit>");
            case CpuTextureHydro.SETTINGS -> Set.of("getSprite", "getTexture", "clear");
            default -> Set.of("buildAsteroidSwapMap", "unbuildAsteroidSwapMap");
          };
          if (!targets.contains(method.methodName().stringValue())) continue;
          boolean redirected = false;
          for (var e : method.code().orElseThrow()) {
            if (!(e instanceof InvokeInstruction call)) continue;
            String owner = call.owner().asInternalName();
            if (owner.startsWith("org/lwjgl/opengl/") || owner.equals("java/nio/ByteBuffer")) {
              throw new AssertionError(method.methodName() + " calls " + owner + "." + call.name());
            }
            if (call.owner().asSymbol().equals(hydro) || call.owner().asSymbol().equals(store)) redirected = true;
          }
          if (redirected) changed++;
        }
        if (changed != (name.equals(CpuTextureHydro.LOGIC) ? 2 : name.equals(CpuTextureHydro.SETTINGS) ? 3 : 1))
          throw new AssertionError(changed);
        System.out.println("Hydrofoil " + name + " methods=" + changed);
        var issues = cf.verify(out);
        if (!issues.isEmpty()) throw new AssertionError(issues.getFirst());
      }
    }
  }

  private static void bindings() {
    int initial = CpuTextureStore.allocate();
    CpuTextureStore.bind(3553, initial);
    CpuTextureStore.push(true);
    CpuTextureStore.select(2);
    int target = CpuTextureStore.allocate();
    CpuTextureStore.bind(3553, target);
    if (CpuTextureStore.dimension(3553, 0, 4096) != 0) throw new AssertionError();
    CpuTextureStore.define(6407, 64, 32, false);
    int width = CpuTextureStore.dimension(3553, 0, 4096);
    int height = CpuTextureStore.dimension(3553, 0, 4097);
    if (width != 64 || height != 32) throw new AssertionError();
    CpuTextureHydro.checkSize(width, height);
    CpuTextureStore.define(6408, width, height, false);
    CpuTextureStore.bind(3553, 0);
    CpuTextureStore.bind(3553, target);
    try {
      CpuTextureHydro.checkCapacity(width, height, new BufferedImage(65, 32, BufferedImage.TYPE_INT_ARGB));
      throw new AssertionError("Oversized replacement accepted");
    } catch (BufferOverflowException expected) {
      if (CpuTextureStore.bound() != target) throw new AssertionError();
    }
    var original = new BufferedImage(47, 21, BufferedImage.TYPE_INT_ARGB);
    CpuTextureHydro.checkCapacity(width, height, original);
    CpuTextureStore.define(6408, original.getWidth(), original.getHeight(), false);
    CpuTextureStore.bind(3553, 0);
    if (CpuTextureStore.bound() != 0 || !CpuTextureStore.pop() || CpuTextureStore.bound() != initial
        || !new CpuTextureStore.Image(47, 21, 6408, false).equals(CpuTextureStore.image(target))) {
      throw new AssertionError();
    }
  }
}
