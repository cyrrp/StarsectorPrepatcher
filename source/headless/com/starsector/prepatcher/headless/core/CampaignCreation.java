package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;

/** RC10 sector creation. Without a save request, finish all callbacks and skip only the initial write. */
public class CampaignCreation implements ClassFileTransformer {
  private static final String SAVE = "(Lcom/fs/starfarer/campaign/CampaignEngine$o;JZ)Ljava/lang/String;";
  private static final String LOAD = "(Ljava/lang/String;Lcom/fs/starfarer/campaign/G;"
      + "Lcom/fs/starfarer/campaign/CampaignEngine$o;ZZ)Ljava/lang/String;";
  private static final String MANAGER = "com/fs/starfarer/campaign/save/CampaignGameManager";
  private static final String CREATE =
      "(Lcom/fs/starfarer/campaign/save/OOoO;" + "Lcom/fs/starfarer/campaign/CampaignState;)Ljava/lang/String;";
  private static final String API = "com/fs/starfarer/api/";
  private static final String PROC = API + "campaign/SectorProcGenPlugin";
  private static final String CC = "L" + API + "characters/CharacterCreationData;";
  private static volatile ClassLoader installed;
  private static volatile Throwable failure;

  private static volatile boolean checkpoints;
  private final boolean initialSave;
  private final boolean checkpoint;

  public CampaignCreation() {
    this(false);
  }

  public CampaignCreation(boolean checkpoint) {
    this(false, checkpoint);
  }

  protected CampaignCreation(boolean initialSave, boolean checkpoint) {
    this.initialSave = initialSave;
    this.checkpoint = checkpoint;
  }

  static boolean checkpoints() {
    return checkpoints;
  }

  protected void invoke(CodeBuilder b, InvokeInstruction site, String stage) {
    b.with(site);
  }

  protected byte[] saveHooks(byte[] current) {
    if (!checkpoint) return current;
    var observer = ClassDesc.of(CampaignCreation.class.getPackageName(), "CampaignCheckpoint");
    current = detachVsync(current, SAVE, HeadlessAgent.hasPilotInput() ? observer : null);
    return detachVsync(current, LOAD, observer, HeadlessAgent.hasPilotInput());
  }

  protected static byte[] saveHooks(byte[] current, boolean save, boolean load, ClassDesc observer) {
    if (save) current = detachVsync(current, SAVE, null);
    if (load) current = detachVsync(current, LOAD, observer);
    return current;
  }

  private static byte[] detachVsync(byte[] current, String descriptor, ClassDesc observer) {
    return detachVsync(current, descriptor, observer, false);
  }

  private static int compressionFlag(CodeModel body) {
    var ops = body.elementStream().filter(Instruction.class::isInstance).toList();
    int flag = -1;
    boolean bound = false;
    for (int i = 1; i < ops.size(); i++) {
      if (!(ops.get(i) instanceof InvokeInstruction call)) continue;
      if (call.opcode() == Opcode.INVOKESTATIC && call.type().equalsString("(Ljava/lang/String;)Z")
          && call.owner().asInternalName().equals("com/fs/starfarer/settings/StarfarerSettings")
          && ops.get(i - 1) instanceof ConstantInstruction k && "compressSaveGameData".equals(k.constantValue())
          && ops.get(i + 1) instanceof StoreInstruction store && store.typeKind() == TypeKind.INT) {
        if (flag >= 0) throw new IllegalStateException("Duplicate RC10 save format");
        flag = store.slot();
      }
      if (call.owner().asInternalName().equals("com/fs/starfarer/campaign/save/SaveGameData")
          && call.name().equalsString("setCompressed") && call.type().equalsString("(Z)V")) {
        if (bound || !(ops.get(i - 1) instanceof LoadInstruction load) || load.slot() != flag)
          throw new IllegalStateException("Unexpected RC10 descriptor format");
        bound = true;
      }
    }
    if (!bound) throw new IllegalStateException("Missing RC10 save format");
    return flag;
  }

  private static byte[] detachVsync(byte[] current, String descriptor, ClassDesc observer, boolean privateLoad) {
    // Keep RC10's OutputStream frame for local 21. Inferring BufferedOutputStream
    // here would invalidate the later PP saveOutputBufferDedup transformation.
    var cf = ClassFile.of(ClassFile.StackMapsOption.DROP_STACK_MAPS);
    var model = cf.parse(current);
    var method = model.methods().stream()
        .filter(m -> m.methodName().equalsString("o00000") && m.methodType().equalsString(descriptor)).findFirst()
        .orElseThrow();
    var body = method.code().orElseThrow();
    var frames = body.findAttribute(Attributes.stackMapTable()).orElseThrow();
    int compressed = observer != null && descriptor.equals(SAVE) ? compressionFlag(body) : -1;
    int[] calls = {0, 0, 0};
    boolean[] zero = {false};
    CodeTransform vsync = (b, e) -> {
      boolean callback = observer != null && descriptor.equals(LOAD) && e instanceof InvokeInstruction i
          && i.opcode() == Opcode.INVOKEINTERFACE && "onGameLoad".equals(stage(i));
      if (zero[0]) {
        zero[0] = false;
        if (callback) {
          // RC10 passes false to every onGameLoad. Use the same six bytes for
          // its backup and in-progress flags followed by the static dispatch.
          calls[1]++;
          b.iload(3).iload(4).invokestatic(observer, "onPlayerLoad",
              MethodTypeDesc.ofDescriptor("(Lcom/fs/starfarer/api/ModPlugin;ZZ)V"));
          return;
        }
        b.iconst_0();
      }
      if (privateLoad && e instanceof Instruction i && i.opcode() == Opcode.ICONST_0) {
        zero[0] = true;
      } else if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
          && i.owner().asInternalName().equals("org/lwjgl/opengl/Display") && i.name().equalsString("setVSyncEnabled")
          && i.type().equalsString("(Z)V")) {
        calls[0]++;
        b.pop().nop().nop(); // Same input, output and length as the original call.
      } else if (observer != null && descriptor.equals(SAVE) && e instanceof InvokeInstruction i
          && i.opcode() == Opcode.INVOKESTATIC && i.owner().asInternalName().equals(MANAGER)
          && i.name().equalsString("o00000") && i.type().equalsString("(J)V")) {
        // RC10 records the save time once, after all successful afterGameSave callbacks.
        calls[1]++;
        b.iload(compressed).invokestatic(observer, "saved", MethodTypeDesc.ofDescriptor("(JZ)V"));
      } else if (privateLoad && calls[2] == 0 && e instanceof InvokeInstruction i
          && i.opcode() == Opcode.INVOKEVIRTUAL
          && i.owner().asInternalName().equals("com/fs/starfarer/campaign/save/SaveGameData")
          && i.name().equalsString("isCompressed") && i.type().equalsString("()Z")) {
        // The first query after descriptor selection determines .zip vs .xml, even on a backup retry.
        calls[2]++;
        b.invokestatic(observer, "compressed",
            MethodTypeDesc.ofDescriptor("(Lcom/fs/starfarer/campaign/save/SaveGameData;)Z"));
      } else if (callback) {
        if (privateLoad) throw new IllegalStateException("Expected onGameLoad(false)");
        calls[1]++;
        b.invokestatic(observer, "onGameLoad", MethodTypeDesc.ofDescriptor("(Lcom/fs/starfarer/api/ModPlugin;Z)V"))
            .nop().nop();
      } else b.with(e);
    };
    byte[] result = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m == method,
        vsync.andThen(CodeTransform.endHandler(b -> b.with(frames)))));
    if (privateLoad && calls[2] == 0) throw new IllegalStateException("Missing RC10 campaign format");
    if (calls[0] != 2) throw new IllegalStateException("Unexpected RC10 VSync calls " + calls[0] + " in " + descriptor);
    if (calls[1] != (observer != null ? 1 : 0))
      throw new IllegalStateException("Unexpected RC10 checkpoint hooks " + calls[1] + " in " + descriptor);
    return result;
  }

  // A replayed New Game, or Save As after restoring the old streams, can repeat a
  // native filename. Retry only RC10's formatter with its original local Random.
  private static byte[] privateSlots(ClassFile cf, byte[] input) {
    var observer = ClassDesc.of(CampaignCreation.class.getPackageName(), "CampaignCheckpoint");
    var label = new Label[1];
    var sites = new ArrayList<String>();
    var plan = ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("o00000")
        && m.methodType().equalsString("(Ljava/lang/String;)Ljava/lang/String;"), (b, e) -> {
      if (e instanceof NewObjectInstruction n && n.className().asInternalName().equals("java/lang/StringBuilder")) {
        sites.add("format");
        label[0] = b.newBoundLabel();
      }
      b.with(e);
      if (!(e instanceof InvokeInstruction i) || i.opcode() != Opcode.INVOKEVIRTUAL) return;
      if (i.owner().asInternalName().equals("java/util/Random") && i.name().equalsString("nextLong")
          && i.type().equalsString("()J")) sites.add("id");
      if (i.owner().asInternalName().equals("java/lang/StringBuilder") && i.name().equalsString("toString")
          && i.type().equalsString("()Ljava/lang/String;")) {
        sites.add("name");
        b.dup().invokestatic(observer, "occupied", MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)Z"))
            .ifThen(hit -> hit.pop().goto_(label[0]));
      }
    });
    byte[] result = cf.transformClass(cf.parse(input), plan);
    if (!sites.equals(List.of("format", "id", "name")))
      throw new IllegalStateException("Unexpected RC10 slot formatter " + sites);
    return result;
  }

  public static void require(Class<?> manager) {
    if (failure != null || installed == null || installed != manager.getClassLoader()
        || !manager.getName().replace('.', '/').equals(MANAGER))
      throw new IllegalStateException("Missing campaign creation hook", failure);
  }

  protected static String stage(InvokeInstruction i) {
    String owner = i.owner().asInternalName();
    String method = i.name().stringValue();
    String desc = i.type().stringValue();
    if (owner.equals(PROC)) {
      if (method.equals("prepare") && desc.equals("(" + CC + ")V")) return "prepare";
      if (method.equals("generate") && desc.equals("(" + CC + "L" + API + "campaign/SectorGenProgress;)V"))
        return "procgen";
    }
    if (owner.equals(API + "campaign/SectorGeneratorPlugin") && method.equals("generate")
        && desc.equals("(L" + API + "campaign/SectorAPI;)V"))
      return "generate";
    if (owner.equals(API + "ModPlugin")) {
      if (method.equals("onGameLoad") && desc.equals("(Z)V")) return method;
      if (desc.equals("()V") && (method.equals("onNewGame") || method.equals("onNewGameAfterProcGen")
          || method.equals("onNewGameAfterEconomyLoad") || method.equals("onNewGameAfterTimePass")))
        return method;
    }
    return null;
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain pd, byte[] input) {
    if (!MANAGER.equals(name) || previous != null) return null;
    try {
      var cf =
          ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(loader)));
      var found = new ArrayList<String>();
      var plan = ClassTransform.transformingMethodBodies(
          m -> m.methodName().equalsString("o00000") && m.methodType().equalsString(CREATE), (b, e) -> {
            if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
                && i.owner().asInternalName().equals(MANAGER) && i.name().equalsString("o00000")
                && i.type().equalsString("(Lcom/fs/starfarer/campaign/CampaignEngine$o;)Ljava/lang/String;")) {
              // Finish the original post-load work and reset isGeneratingNewGame. Exiting
              // by exception from a ModPlugin.onGameLoad would bypass both.
              found.add("initialSave");
              if (initialSave) b.with(i);
              else b.pop().aconst_null();
              return;
            }
            if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE) {
              String stage = stage(i);
              if (stage != null) {
                found.add(stage);
                invoke(b, i, stage);
                return;
              }
            }
            b.with(e);
          });
      byte[] result = cf.transformClass(cf.parse(input), plan);
      if (!found.equals(List.of("prepare", "generate", "generate", "onNewGame", "procgen", "onNewGameAfterProcGen",
          "onNewGameAfterEconomyLoad", "onNewGameAfterTimePass", "onGameLoad", "initialSave")))
        throw new IllegalStateException("Unexpected RC10 generator callbacks " + found);
      if (checkpoint && HeadlessAgent.hasPilotInput()) result = privateSlots(cf, result);
      result = saveHooks(result);
      checkpoints = checkpoint;
      installed = loader;
      return result;
    } catch (RuntimeException | LinkageError error) {
      failure = error;
      return null;
    }
  }
}
