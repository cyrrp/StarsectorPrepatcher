import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import data.world.LoA_AnarakaadConstellation.LoA_SystemLoc;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ArkgneisisCheck extends ClassLoader {
  // Extract the real callback from its map allocation up to the call to constellation.generate.
  // Replace only the creation of StarSystemAPI objects. Preserve each SystemLoc and map insertion.
  private Class<?> extract(byte[] plugin) {
    var cf = ClassFile.of(ClassFile.DebugElementsOption.DROP_DEBUG, ClassFile.LineNumbersOption.DROP_LINE_NUMBERS);
    var body = cf.parse(plugin).methods().stream().filter(m -> m.methodName().equalsString("onNewGame")).findFirst()
        .orElseThrow().code().orElseThrow();
    var sector = SectorAPI.class.describeConstable().orElseThrow();
    var system = StarSystemAPI.class.describeConstable().orElseThrow();
    byte[] code = cf.build(ClassDesc.of("Placement"),
        c -> c.withMethod("make", MethodTypeDesc.of(ClassDesc.of("java.util.Map"), sector),
            ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, m -> m.transformCode(body, new CodeTransform() {
              int stores;
              @Override
              public void accept(CodeBuilder b, CodeElement e) {
                if (stores != 2) {
                  if (e instanceof InvokeInstruction i && i.name().equalsString("set") && ++stores == 2)
                    b.aload(0).astore(1);
                } else if (e instanceof InvokeInstruction i && i.name().equalsString("generate")) {
                  String owner = i.owner().asInternalName();
                  if (owner.equals("data/world/LoA_AnarakaadConstellation")) {
                    b.swap().pop().areturn();
                    stores++;
                  } else {
                    b.ldc(owner).invokeinterface(sector, "createStarSystem",
                        MethodTypeDesc.of(system, ClassDesc.of("java.lang.String")));
                  }
                } else b.with(e);
              }
            })));
    return defineClass("Placement", code, 0, code.length);
  }

  private static List<String> run(Class<?> fixture, boolean reversed, boolean active) throws Exception {
    var created = new ArrayList<String>();
    SectorAPI sector = (SectorAPI) Proxy.newProxyInstance(fixture.getClassLoader(), new Class<?>[]{SectorAPI.class},
        (p, method, args) -> {
          String name = (String) args[0];
          int index = created.size();
          created.add(name);
          return Proxy.newProxyInstance(fixture.getClassLoader(), new Class<?>[]{StarSystemAPI.class},
              (s, call, params) -> switch (call.getName()) {
                case "getId" -> name;
                case "hashCode" -> reversed ? 3 - index : index;
                default -> throw new AssertionError(call);
              });
        });
    StarSystemGenerator.random.setSeed(123456L);
    @SuppressWarnings("unchecked")
    var map = (Map<StarSystemAPI, LoA_SystemLoc>) fixture.getMethod("make", SectorAPI.class).invoke(null, sector);
    if (map.getClass() != (active ? LinkedHashMap.class : HashMap.class)) throw new AssertionError(map.getClass());
    var order = map.keySet().stream().map(StarSystemAPI::getId).toList();
    if (created.size() != 4 || !order.equals(!active && reversed ? created.reversed() : created))
      throw new AssertionError(order);
    int[] center = {1234, 5678};
    return map.entrySet().stream()
        .map(e -> e.getKey().getId() + " " + e.getValue().getX(center) + " " + e.getValue().getY(center)).sorted()
        .toList();
  }

  static void check() throws Exception {
    var loader = new ArkgneisisCheck();
    String plugin = "data/scripts/al_ArkgneisisModPlugin";
    byte[] source;
    try (var file = loader.getResourceAsStream(plugin + ".class")) {
      source = file.readAllBytes();
    }
    var out = CampaignRandomCalls.apply(loader, plugin, source);
    if (out == null || !ClassFile.of().verify(out).isEmpty()) throw new AssertionError(plugin);
    var type = loader.defineClass(plugin.replace('/', '.'), out, 0, out.length);
    var transformer = new CampaignRandomCalls();
    if (!Arrays.equals(out, transformer.transform(loader, plugin, type, null, source))
        || transformer.transform(loader, plugin, type, null, out) != null)
      throw new AssertionError(plugin);
    var fixture = loader.extract(out);
    var reference = run(new ArkgneisisCheck().extract(source), true, false);
    if (!reference.equals(run(fixture, true, false))) throw new AssertionError("inactive");
    CampaignRandom.start(123456L);
    try {
      for (boolean reversed : List.of(true, false))
        if (!reference.equals(run(fixture, reversed, true))) throw new AssertionError("system locations");
    } finally {
      CampaignRandom.finish(null);
    }
    System.out.println("PASS: Arkgneisis creation order independent of system hash codes, unchanged locations");
  }
}
