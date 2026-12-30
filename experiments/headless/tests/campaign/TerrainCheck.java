import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.procgen.NebulaEditor;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Proxy;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

final class TerrainCheck extends ClassLoader {
  private static final String CLOUD =
      "data/scripts/campaign/econ/conditions/terrain/hyperspace/niko_MPC_hyperspaceLinked";
  private static final String LAZY = "org/lazywizard/lazylib/MathUtils";

  private byte[] route(String name) throws Exception {
    byte[] source;
    try (var file = getResourceAsStream(name + ".class")) {
      source = file.readAllBytes();
    }
    var result = CampaignRandomCalls.apply(this, name, source);
    if (result == null || !ClassFile.of().verify(result).isEmpty()) throw new AssertionError(name);
    return result;
  }

  // Keep the entire Kotlin sampling loop after setArc, supplying the initial cloud
  // and radii directly. Each tile mutation runs through RC10's real coordinate logic.
  private void run() throws Exception {
    var math = route(LAZY);
    var type = defineClass(null, math, 0, math.length);
    var source = (Random) type.getMethod("getRandom").invoke(null);
    var cf = ClassFile.of(ClassFile.DebugElementsOption.DROP_DEBUG, ClassFile.LineNumbersOption.DROP_LINE_NUMBERS);
    var code = cf.parse(route(CLOUD)).methods().stream().filter(m -> m.methodName().equalsString("createArc"))
        .findFirst().orElseThrow().code().orElseThrow();
    var descriptor = MethodTypeDesc
        .ofDescriptor("(Lcom/fs/starfarer/api/impl/campaign/procgen/NebulaEditor;Lorg/lwjgl/util/vector/Vector2f;FF)V");
    var fixture = cf.build(ClassDesc.ofInternalName(CLOUD), c -> c.withMethod("createArc", descriptor,
        ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC, m -> m.transformCode(code, new CodeTransform() {
          boolean loop;
          @Override
          public void accept(CodeBuilder b, CodeElement e) {
            if (loop) b.with(e);
            else if (e instanceof InvokeInstruction i && i.name().equalsString("setArc$default")) {
              b.aload(0).astore(15).aload(1).astore(10).fload(2).fstore(12).fload(3).fstore(13);
              loop = true;
            }
          }
        })));
    var sample = defineClass(null, fixture, 0, fixture.length).getMethod("createArc", NebulaEditor.class,
        Vector2f.class, float.class, float.class);
    var center = new Vector2f(32.75f, -19.25f);
    var token = (SectorEntityToken) Proxy.newProxyInstance(this, new Class<?>[]{SectorEntityToken.class},
        (p, method, args) -> center);
    for (long seed : List.of(0L, 123456L, 123457L)) {
      long phase = SimulationRandomStream.mix(seed);
      source.setSeed(2311L);
      Random magnitudes = new Random(2311L), signs = magnitudes;
      if (seed != 0) {
        magnitudes = SimulationRandomStream.named(phase,
            LAZY + ".getRandomNumberInRange(FF)F/direct@" + CLOUD.replace('/', '.') + ".createArc");
        signs = SimulationRandomStream.named(phase, CLOUD + ".createArc()V/direct");
      }
      int[][] actual = new int[96][96], expected = new int[96][96];
      var editor = editor(token, actual);
      var reference = editor(token, expected);
      if (seed != 0) CampaignRandom.start(seed);
      try {
        sample.invoke(null, editor, center, 12f, 35f);
        for (int i = 0; i < 50 * 23; i++) {
          float x = 23f * magnitudes.nextFloat() * (signs.nextFloat() >= .5f ? -1 : 1);
          float y = 23f * magnitudes.nextFloat() * (signs.nextFloat() >= .5f ? -1 : 1);
          reference.setTileAt(center.x + x, center.y + y, -1, 0f, false);
        }
        if (!Arrays.deepEquals(actual, expected)
            || Arrays.stream(actual).flatMapToInt(Arrays::stream).noneMatch(tile -> tile == -1))
          throw new AssertionError("MPC tiles");
        if (source.nextLong() != (seed == 0 ? magnitudes : new Random(2311L)).nextLong())
          throw new AssertionError("LazyLib state");
      } finally {
        if (seed != 0) CampaignRandom.finish(null);
      }
    }
    System.out.println("PASS: MPC hyperspace cloud geometry and original LazyLib state, 1150 tile writes per case");
  }

  private static NebulaEditor editor(SectorEntityToken token, int[][] map) {
    StarSystemGenerator.random.setSeed(1534L);
    return new NebulaEditor(new HyperspaceTerrainPlugin() {
      @Override
      public int[][] getTiles() { return map; }
      @Override
      public float getTileSize() { return 1f; }
      @Override
      public SectorEntityToken getEntity() { return token; }
    });
  }

  static void check() throws Exception {
    new TerrainCheck().run();
  }
}
