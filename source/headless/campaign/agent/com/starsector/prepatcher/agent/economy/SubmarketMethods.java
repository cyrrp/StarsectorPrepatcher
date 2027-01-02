package com.starsector.prepatcher.agent.economy;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.Queries.callMatches;

import static org.objectweb.asm.Opcodes.*;

/** Read the definitions supplied by RC10's in-memory compiler as well as classes from JARs. */
public final class SubmarketMethods implements ClassFileTransformer {
  private final Map<ClassLoader, Map<String, Boolean>> known = new WeakHashMap<>();
  private final Runnable invalidate;

  public SubmarketMethods(Runnable invalidate) {
    this.invalidate = invalidate;
  }

  public synchronized Boolean participation(Class<?> type) {
    var values = known.get(type.getClassLoader());
    return values == null ? null : values.get(type.getName() + "#participates");
  }

  public synchronized boolean ordinaryTrade(Class<?> type) {
    var values = known.get(type.getClassLoader());
    return values != null && values.containsKey(type.getName() + "#trade");
  }

  // The VM may still reject a redefinition. Retire both observations, including inherited callbacks.
  private synchronized void forget(ClassLoader loader, Class<?> previous) {
    var values = known.get(loader);
    if (values == null) return;
    String key = previous.getName();
    boolean stale = values.remove(key + "#participates") != null;
    if (values.remove(key + "#trade") != null || stale) invalidate.run();
  }

  private synchronized void record(ClassLoader loader, String type, String key, boolean value) {
    known.computeIfAbsent(loader, ignored -> new HashMap<>()).put(type.replace('/', '.') + key, value);
  }

  @Override public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain,
      byte[] bytes) {
    if (loader == null || !candidate(bytes)) return null;
    if (previous != null) {
      forget(loader, previous);
      return null;
    }
    try {
      var reader = new ClassReader(bytes);
      reader.accept(new ClassVisitor(ASM9) {
        @Override public MethodVisitor visitMethod(int access, String method, String desc, String signature,
            String[] exceptions) {
          if (!desc.equals("()Z") || !(method.equals("isParticipatesInEconomy") || method.equals("isBlackMarket"))
              || (access & (ACC_SYNCHRONIZED | ACC_STATIC | ACC_ABSTRACT | ACC_NATIVE)) != 0) return null;
          return new MethodNode(ASM9, access, method, desc, signature, exceptions) {
            @Override public void visitEnd() {
              if (!tryCatchBlocks.isEmpty() || instructions.size() < 2 || instructions.getLast().getOpcode() != IRETURN)
                return;
              int value = instructions.getFirst().getOpcode();
              boolean constant = instructions.size() == 2 && (value == ICONST_0 || value == ICONST_1);
              if (method.equals("isParticipatesInEconomy")) {
                if (constant) record(loader, reader.getClassName(), "#participates", value == ICONST_1);
              } else if (constant || stockTrade(reader.getClassName(), instructions)) {
                record(loader, reader.getClassName(), "#trade", true);
              }
            }
          };
        }
      }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    } catch (RuntimeException unknown) {
      // Observation is optional. Leave an unfamiliar class to the original loader.
    }
    return null;
  }

  // BaseSubmarketPlugin compares the factions of the market and submarket. The sweep
  // checks that both reads and the two faction implementations are the stock ones.
  private static boolean stockTrade(String owner, InsnList code) {
    String api = "com/fs/starfarer/api/campaign/";
    if (!owner.equals("com/fs/starfarer/api/impl/campaign/submarkets/BaseSubmarketPlugin") || code.size() != 8) return false;
    String faction = api + "FactionAPI";
    for (int i : new int[]{0, 3}) {
      String key = i == 0 ? "market" : "submarket";
      String type = api + "econ/" + (i == 0 ? "MarketAPI" : "SubmarketAPI");
      if (!(code.get(i) instanceof VarInsnNode self) || self.getOpcode() != ALOAD || self.var != 0
          || !(code.get(i + 1) instanceof FieldInsnNode field) || field.getOpcode() != GETFIELD
          || !field.owner.equals(owner) || !field.name.equals(key) || !field.desc.equals("L" + type + ";")
          || !(code.get(i + 2) instanceof MethodInsnNode call)
          || !callMatches(call, INVOKEINTERFACE, type, "getFaction", "()L" + faction + ";")) return false;
    }
    return code.get(6) instanceof MethodInsnNode test
        && callMatches(test, INVOKEINTERFACE, faction, "isHostileTo", "(L" + faction + ";)Z");
  }

  // Cheap constant-pool prefilter before ASM visits any methods.
  private static boolean candidate(byte[] bytes) {
    for (int i = 13; i + 3 < bytes.length; i++) {
      if (bytes[i] != 'i' || bytes[i + 1] != 's' || bytes[i - 3] != 1 || bytes[i - 2] != 0) continue;
      if (bytes[i - 1] == "isParticipatesInEconomy".length() && bytes[i + 2] == 'P'
          || bytes[i - 1] == "isBlackMarket".length() && bytes[i + 2] == 'B') return true;
    }
    return false;
  }
}
