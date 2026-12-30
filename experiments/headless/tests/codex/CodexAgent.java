import com.starsector.prepatcher.headless.core.CodexLinks;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import com.starsector.prepatcher.agent.startup.BlueprintPackageFiltering;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.instrument.*;

public final class CodexAgent implements ClassFileTransformer {
  static boolean linked, pp, checked;
  static final boolean enabled = !"off".equals(System.getProperty("codexLinks"));
  static Throwable failure;
  public static void premain(String args, Instrumentation inst) {
    inst.addTransformer(new CodexAgent());
    // Check the final bytes at class definition, including the PP state when enabled.
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> type, java.security.ProtectionDomain pd,
          byte[] input) {
        if (BlueprintPackageFiltering.TARGET.equals(name)) try {
          var match = new BlueprintPackageFiltering().match(readClass(input));
          checked = Boolean.getBoolean("filter") ? match.alreadyApplied : match.plan != null;
        } catch (Throwable problem) {
          failure = problem;
        }
        return null;
      }
    });
  }
  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> type, java.security.ProtectionDomain pd,
      byte[] input) {
    if (name == null || !name.startsWith("com/fs/")) return null;
    try {
      var repaired = com.starsector.prepatcher.agent.RepairFixture.apply(name, input);
      if (repaired != null) input = repaired;
      if (name.equals(CodexLinks.TARGET) && enabled) {
        var out = "core".equals(System.getProperty("codexLinks"))
            ? CodexLinks.apply(input) : CodexLinks.apply(input, ClassDesc.of("CodexProbe"));
        verifyClass(out);
        linked = CodexLinks.installed();
        return out;
      }
      if (name.equals(BlueprintPackageFiltering.TARGET) && Boolean.getBoolean("filter")) {
        var node = readClass(input);
        var patch = new BlueprintPackageFiltering();
        var match = patch.match(node);
        if (match.plan == null) throw new AssertionError("Expected unmodified API");
        patch.mutate(match.plan);
        var out = writeClass(node);
        verifyClass(out);
        pp = patch.match(readClass(out)).alreadyApplied;
        return out;
      }
      if (name.equals("com/fs/starfarer/settings/StarfarerSettings$1")) {
        var cf = ClassFile.of();
        return cf.transformClass(cf.parse(input), ClassTransform.transformingMethods((mb, e) -> {
          if (e instanceof CodeModel body) {
            var m = body.parent().orElseThrow();
            var id = m.methodName().stringValue();
            if (id.equals("getSpecialItemSpec") || id.equals("getAllSpecialItemSpecs")
                || id.equals("getAllShipHullSpecs") || id.equals("getAllWeaponSpecs")
                || id.equals("getAllFighterWingSpecs")) {
              mb.withCode(b -> {
                if (id.equals("getSpecialItemSpec")) b.aload(1);
                b.invokestatic(ClassDesc.of("CodexCheck"), id, m.methodTypeSymbol()).areturn();
              });
              return;
            }
          }
          mb.with(e);
        }));
      }
      if (name.equals("com/fs/starfarer/loading/returnsuper")) {
        var cf = ClassFile.of();
        return cf.transformClass(cf.parse(input), ClassTransform
            .transformingMethodBodies(m -> m.methodName().equalsString("getNewPluginInstance"), (b, e) -> {
              if (e instanceof InvokeInstruction i
                  && i.owner().asInternalName().equals("com/fs/starfarer/loading/scripts/ScriptStore"))
                b.invokestatic(ClassDesc.of("CodexCheck"), "plugin", i.typeSymbol());
              else b.with(e);
            }));
      }
      return repaired;
    } catch (Throwable ex) {
      ex.printStackTrace();
      failure = ex;
      return null;
    }
  }
}
