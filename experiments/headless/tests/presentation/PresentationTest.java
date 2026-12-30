import com.starsector.prepatcher.headless.compat.CockpitDrawing;
import com.starsector.prepatcher.headless.compat.ModCallbacks;
import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Offline check against pack jars. No game implementation or OpenGL library on the class path. */
public class PresentationTest {
  private static final String CHATTER = "org/histidine/chatter/combat/ChatterCombatDrawer";

  public static void main(String[] args) throws Exception {
    var transformer = new CombatAdapters();
    CombatAdapters.reportDrawing(); // A core-only worker need not encounter any of these classes.
    check(transformer.transform(null, "unrelated", null, null, null) == null, "unexpected transform");
    for (String name : List.of("data/plugins/qolp_shipDirection", "data/scripts/plugins/PTilt_shipDirection",
        "data/scripts/plugins/RS_VarIconRenderPlugin", CHATTER)) {
      byte[] input;
      try (var stream = ClassLoader.getSystemResourceAsStream(name + ".class")) {
        input = stream.readAllBytes();
      }
      byte[] output = transformer.transform(null, name, null, null, input);
      check(Arrays.equals(output, ModCallbacks.apply(name, input, true, null)), "Host changed " + name);
      var cf = ClassFile.of();
      var errors = cf.verify(output);
      check(errors.isEmpty(), errors.toString());
      var before = cf.parse(input).methods();
      var after = cf.parse(output).methods();
      check(before.size() == after.size(), name);
      int changed = 0;
      for (int i = 0; i < before.size(); i++) {
        MethodModel a = before.get(i), b = after.get(i);
        check(a.methodName().equalsString(b.methodName().stringValue())
            && a.methodTypeSymbol().equals(b.methodTypeSymbol()), name);
        if (Arrays.equals(bytes(a), bytes(b))) continue;
        changed++;
        if (name.equals(CHATTER)) {
          check(b.methodName().equalsString("drawMessages") || b.methodName().equalsString("drawIntro"), name);
        } else {
          check(b.methodName().equalsString("advance"), name);
          check(nonDrawingOperations(a).equals(nonDrawingOperations(b)), "lost state or input in " + name);
        }
        for (var e : b.code().orElseThrow()) {
          if (!(e instanceof InvokeInstruction call)) continue;
          check(
              !drawing(call) && !call.name().stringValue().contains("GL11ForText")
                  && !call.name().equalsString("drawMessage") && !call.name().equalsString("loadFont"),
              call.toString());
        }
      }
      check(changed == (name.equals(CHATTER) ? 2 : 1), name);
      if (name.equals(CHATTER)) {
        Path classFile = Path.of(args[0], name + ".class");
        Files.createDirectories(classFile.getParent());
        Files.write(classFile, output);
      }
      try {
        com.starsector.prepatcher.headless.compat.Presentation.apply(name, output);
        throw new AssertionError("Unexpected second rewrite of " + name);
      } catch (IllegalStateException expected) {
        // Altered drawing sites must be rejected.
      }
    }
    for (var name : List.of(CockpitDrawing.SYSTEM, CockpitDrawing.ARMOR, CockpitDrawing.RADAR,
        CockpitDrawing.ENGINE_REPAIR, CockpitDrawing.WEAPON_REPAIR, CockpitDrawing.TORPEDO))
      cockpit(name, Path.of(args[0]));
    CombatAdapters.reportDrawing();
  }

  static void cockpit(String name, Path classes) throws Exception {
    try (var stream = ClassLoader.getSystemResourceAsStream(name + ".class")) {
      byte[] before = stream.readAllBytes();
      byte[] output = new CombatAdapters().transform(null, name, null, null, before);
      check(Arrays.equals(output, ModCallbacks.apply(name, before, true, null)), "Host changed " + name);
      var cf = ClassFile.of();
      var errors = cf.verify(output);
      check(errors.isEmpty(), errors.toString());
      var original = cf.parse(before);
      var updated = cf.parse(output);
      check(original.methods().size() == updated.methods().size(), "Wrong cockpit method count");
      int pure = 0;
      for (int i = 0; i < original.methods().size(); i++) {
        var old = original.methods().get(i);
        var method = updated.methods().get(i);
        if (old.code().isEmpty()) continue;
        if (name.equals(CockpitDrawing.ENGINE_REPAIR) || name.equals(CockpitDrawing.WEAPON_REPAIR)
            || name.equals(CockpitDrawing.TORPEDO)) {
          for (var op : method.code().orElseThrow())
            if (op instanceof InvokeInstruction c) check(!drawing(c), "Residual marker drawing in " + name);
          if (!List.of("drawEngineRepair", "drawWeaponRepair", "drawTriangle").contains(old.methodName().stringValue()))
            check(Arrays.equals(bytes(old), bytes(method)), "Changed " + method.methodName() + " in " + name);
        }
        if (name.equals(CockpitDrawing.SYSTEM)
            && List.of("glIn", "glOut", "drawArc", "drawArcFacing").contains(old.methodName().stringValue())) {
          var ops = method.code().orElseThrow().elementStream()
              .filter(java.lang.classfile.Instruction.class::isInstance).toList();
          check(
              ops.size() == 1
                  && ((java.lang.classfile.Instruction) ops.getFirst()).opcode() == java.lang.classfile.Opcode.RETURN,
              "Expected an empty marker helper");
          pure++;
        } else {
          var expected = new ArrayList<>(nonDrawingOperations(old));
          expected.removeIf(s -> s.contains("MagicUI.openGLForMiscWithinViewport")
              || s.contains("MagicUI.closeGLForMiscWithinViewport") || s.contains("DrawableString.drawAtAngle"));
          check(nonDrawingOperations(method).equals(expected), "Changed state in " + name + " " + method.methodName());
        }
      }
      check(pure == (name.equals(CockpitDrawing.SYSTEM) ? 4 : 0), name);
      if (name.startsWith("System_Marker/")) {
        var target = classes.resolve(name + ".class");
        Files.createDirectories(target.getParent());
        Files.write(target, output);
      }
      try {
        com.starsector.prepatcher.headless.compat.Presentation.apply(name, output);
        throw new AssertionError("Unexpected second rewrite of " + name);
      } catch (IllegalStateException expected) {
        // All transformations require the precise original call sequence.
      }
    }
  }

  private static byte[] bytes(MethodModel method) {
    return ((CodeAttribute) method.code().orElseThrow()).codeArray();
  }

  private static List<String> nonDrawingOperations(MethodModel method) {
    var operations = new ArrayList<String>();
    for (var e : method.code().orElseThrow()) {
      if (e instanceof FieldInstruction f)
        operations.add(f.opcode() + " " + f.owner().asInternalName() + "." + f.name() + f.type());
      if (e instanceof InvokeInstruction c && !drawing(c))
        operations.add(c.opcode() + " " + c.owner().asInternalName() + "." + c.name() + c.type());
    }
    return operations;
  }

  private static boolean drawing(InvokeInstruction c) {
    return c.owner().asInternalName().startsWith("org/lwjgl/opengl/") || c.name().equalsString("renderAtCenter");
  }

  private static void check(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }
}
