import com.starsector.prepatcher.agent.RepairFixture;
import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.*;
import java.security.ProtectionDomain;
import static java.lang.constant.ConstantDescs.*;

/** Test-only constructors and straight-line slices. No changes to the RC10 movement module. */
public final class MovementFixture implements ClassFileTransformer {
  private static final String CAM = "com/fs/starfarer/campaign/";
  private static final String BASE = CAM + "BaseCampaignEntity";
  private static final String FLEET = CAM + "fleet/CampaignFleet";

  public static void premain(String args, Instrumentation inst) {
    inst.addTransformer(new MovementFixture());
  }

  private static void slice(CodeBuilder code, ClassModel model, int start, int end) {
    var methods = model.methods().stream()
        .filter(m -> m.methodName().equalsString("advance") && m.methodType().stringValue().startsWith("(F")).toList();
    if (methods.size() != 1) throw new AssertionError(model.thisClass());
    int pc = 0, bytes = 0;
    for (var element : methods.getFirst().code().orElseThrow()) if (element instanceof Instruction op) {
      if (pc >= start && pc < end) {
        code.with(op);
        bytes += op.sizeInBytes();
      }
      pc += op.sizeInBytes();
    }
    if (bytes != end - start) throw new AssertionError("RC10 movement boundaries changed");
  }

  private static byte[] fixture(ClassLoader loader, boolean base, byte[] input) throws Exception {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var parent = model.superclass().orElseThrow().asSymbol();
    var self = model.thisClass().asSymbol();
    var module = ClassDesc.of("com.fs.starfarer.campaign.fleet.SmoothMovementModule");
    var vector = ClassDesc.of("org.lwjgl.util.vector.Vector2f");
    var init = MethodTypeDesc.of(CD_void, module, vector);
    ClassModel location;
    try (var stream = loader.getResourceAsStream(CAM + "BaseLocation.class")) {
      location = cf.parse(stream.readAllBytes());
    }
    return cf.transformClass(model, ClassTransform.endHandler(b -> {
      b.withMethodBody("<init>", init, ClassFile.ACC_PUBLIC, code -> {
        if (base) {
          code.aload(0).invokespecial(parent, "<init>", MTD_void);
          for (String id : new String[]{"loc", "vel"})
            code.aload(0).new_(vector).dup().invokespecial(vector, "<init>", MTD_void).putfield(self, id, vector);
        } else {
          code.aload(0).aload(1).aload(2).invokespecial(parent, "<init>", init);
          code.aload(0).aload(1).putfield(self, "movementModule", module);
          code.aload(0).aload(2).putfield(self, "moveDestination", vector);
        }
        code.return_();
      });
      if (!base) b.withMethodBody("step", MethodTypeDesc.of(CD_void, CD_float), ClassFile.ACC_PUBLIC, code -> {
        slice(code, model, 1034, 1085); // CampaignFleet moves, then publishes location and velocity.
        code.aload(0).astore(5); // Current CampaignEntity in BaseLocation.advance.
        slice(code, location, 431, 483);
        code.return_();
      });
    }));
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (name == null || !name.startsWith("com/fs/")) return null;
    if (BASE.equals(name) || FLEET.equals(name)) {
      try {
        input = fixture(loader, BASE.equals(name), input);
      } catch (Exception e) {
        throw new IllegalStateException(name, e);
      }
    }
    return RepairFixture.apply(name, input);
  }
}
