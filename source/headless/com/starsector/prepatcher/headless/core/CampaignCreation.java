package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;

/** RC10 sector creation. Without a save request, finish all callbacks and skip only the initial write. */
public class CampaignCreation implements ClassFileTransformer {
  private static final String MANAGER = "com/fs/starfarer/campaign/save/CampaignGameManager";
  private static final String CREATE =
      "(Lcom/fs/starfarer/campaign/save/OOoO;" + "Lcom/fs/starfarer/campaign/CampaignState;)Ljava/lang/String;";
  private static final String API = "com/fs/starfarer/api/";
  private static final String PROC = API + "campaign/SectorProcGenPlugin";
  private static final String CC = "L" + API + "characters/CharacterCreationData;";
  private static volatile ClassLoader installed;
  private static volatile Throwable failure;

  private final boolean initialSave;

  public CampaignCreation() {
    this(false);
  }

  protected CampaignCreation(boolean initialSave) {
    this.initialSave = initialSave;
  }

  protected void invoke(CodeBuilder b, InvokeInstruction site, String stage) {
    b.with(site);
  }

  protected byte[] saveHooks(byte[] current) {
    return current;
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
      result = saveHooks(result);
      installed = loader;
      return result;
    } catch (RuntimeException | LinkageError error) {
      failure = error;
      return null;
    }
  }
}
