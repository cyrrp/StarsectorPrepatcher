package com.starsector.prepatcher.agent;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.StructuralMismatchException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Resolve the parallax renderer through its use in the campaign, without defining either class. */
final class StarfieldBinding {
  static final String BACKGROUND = "com/fs/starfarer/campaign/BackgroundAndStars";
  private static final String GROUPS = "()[Lcom/fs/graphics/particle/DynamicParticleGroup;";
  private static final int MAX_CLASS_BYTES = 1024 * 1024;

  private StarfieldBinding() {}

  static Match<String> resolve(ClassLoader loader) {
    return resolve(name -> {
      try (InputStream input = loader.getResourceAsStream(name + ".class")) {
        return input == null ? null : input.readNBytes(MAX_CLASS_BYTES + 1);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    });
  }

  /** The source resolves the effective classpath entry by internal name. Missing entries return null. */
  static Match<String> resolve(Function<String, byte[]> source) {
    try {
      ClassNode background = read(source, BACKGROUND, 0);
      var render =
          background.methods.stream().filter(m -> m.name.equals("renderStarfield") && m.desc.equals("(FF)V")).toList();
      if (render.isEmpty()) return Match.incompatible("NO_MATCH missing renderStarfield(FF)V");
      if (render.size() > 1) return Match.incompatible("AMBIGUOUS renderStarfield(FF)V");
      String owner = null;
      Set<String> getters = new HashSet<>();
      for (AbstractInsnNode insn : render.get(0).instructions) {
        if (!(insn instanceof MethodInsnNode call) || call.getOpcode() != Opcodes.INVOKEVIRTUAL
            || !GROUPS.equals(call.desc))
          continue;
        // The role belongs to the receiver type, independent of layer count and member spelling.
        if (!(previousMeaningful(call) instanceof FieldInsnNode field) || field.getOpcode() != Opcodes.GETFIELD
            || !BACKGROUND.equals(field.owner) || !field.desc.equals("L" + call.owner + ";")
            || !(previousMeaningful(field) instanceof VarInsnNode load) || load.getOpcode() != Opcodes.ALOAD
            || load.var != 0 || background.fields.stream().noneMatch(
                f -> f.name.equals(field.name) && f.desc.equals(field.desc) && (f.access & Opcodes.ACC_STATIC) == 0)) {
          return Match.incompatible("NO_MATCH unproven starfield receiver");
        }
        if (owner != null && !owner.equals(call.owner)) return Match.incompatible("AMBIGUOUS starfield receivers");
        owner = call.owner;
        getters.add(call.name);
      }
      if (owner == null) return Match.incompatible("NO_MATCH missing starfield receiver");
      // Only declarations identify this role. Cleanup is checked on the actual transformer input.
      ClassNode target = read(source, owner, ClassReader.SKIP_CODE);
      for (String name : getters) {
        var accessors = target.methods.stream().filter(m -> m.name.equals(name) && m.desc.equals(GROUPS)).toList();
        if (accessors.size() > 1) return Match.incompatible("AMBIGUOUS particle-group getter");
        if (accessors.isEmpty() || (accessors.get(0).access & Opcodes.ACC_STATIC) != 0)
          return Match.incompatible("NO_MATCH missing particle-group getter");
      }
      return Match.plan(target.name);
    } catch (StructuralMismatchException e) {
      return Match.incompatible("NO_MATCH " + e.getMessage());
    } catch (RuntimeException e) {
      return Match.incompatible("READ_ERROR " + e);
    }
  }

  private static AbstractInsnNode previousMeaningful(AbstractInsnNode insn) {
    do {
      insn = insn.getPrevious();
    } while (insn != null && insn.getOpcode() < 0);
    return insn;
  }

  private static ClassNode read(Function<String, byte[]> source, String name, int flags) {
    if (name.isEmpty() || name.startsWith("/") || name.contains(".") || name.contains("\\") || name.contains(":"))
      throw new StructuralMismatchException("invalid starfield class name");
    byte[] bytes = source.apply(name);
    if (bytes == null) throw new StructuralMismatchException("missing class " + name);
    if (bytes.length > MAX_CLASS_BYTES) throw new IllegalArgumentException("oversized class " + name);
    // ASM reads the version and constant pool but does not check the class-file magic.
    if (bytes.length < 10 || bytes[0] != (byte) 0xca || bytes[1] != (byte) 0xfe || bytes[2] != (byte) 0xba
        || bytes[3] != (byte) 0xbe)
      throw new IllegalArgumentException("invalid class header " + name);
    ClassNode node = new ClassNode();
    new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES | flags);
    if (!name.equals(node.name)) throw new StructuralMismatchException("wrong class for " + name);
    return node;
  }
}
