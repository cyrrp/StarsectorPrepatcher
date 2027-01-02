package com.starsector.prepatcher.agent.economy;

import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.tree.MethodNode;

import static org.objectweb.asm.Opcodes.*;

/** Read the definitions supplied by RC10's in-memory compiler as well as classes from JARs. */
public final class SubmarketMethods implements ClassFileTransformer {
  private final Map<ClassLoader, Map<String, Boolean>> constants = new WeakHashMap<>();
  private final Map<Class<?>, Boolean> redefined = new WeakHashMap<>();
  private final Runnable invalidate;

  public SubmarketMethods(Runnable invalidate) {
    this.invalidate = invalidate;
  }

  public synchronized boolean changed(Class<?> type) { return redefined.containsKey(type); }

  public synchronized Boolean constant(Class<?> type, String method) {
    var values = constants.get(type.getClassLoader());
    return values == null ? null : values.get(type.getName() + "#" + method);
  }

  private synchronized void record(ClassLoader loader, String type, String method, boolean value) {
    constants.computeIfAbsent(loader, key -> new HashMap<>()).put(type.replace('/', '.') + "#" + method, value);
  }

  @Override public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain,
      byte[] bytes) {
    if (loader == null || !candidate(bytes)) return null;
    if (previous != null) {
      // The VM may still reject the definition. A callback can also be inherited from a non-plugin base.
      synchronized (this) { redefined.put(previous, true); }
      invalidate.run();
    } else {
      var reader = new ClassReader(bytes);
      reader.accept(new ClassVisitor(ASM9) {
        @Override public MethodVisitor visitMethod(int access, String method, String desc, String signature,
            String[] exceptions) {
          if (!desc.equals("()Z") || !(method.equals("isParticipatesInEconomy") || method.equals("isBlackMarket"))
              || (access & (ACC_SYNCHRONIZED | ACC_STATIC | ACC_ABSTRACT | ACC_NATIVE)) != 0) return null;
          return new MethodNode(ASM9, access, method, desc, signature, exceptions) {
            @Override public void visitEnd() {
              if (!tryCatchBlocks.isEmpty() || instructions.size() != 2 || instructions.getLast().getOpcode() != IRETURN)
                return;
              int value = instructions.getFirst().getOpcode();
              if (value == ICONST_0 || value == ICONST_1)
                record(loader, reader.getClassName(), method, value == ICONST_1);
            }
          };
        }
      }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }
    return null;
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
