package com.starsector.prepatcher.build;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

/** Build-time change to the bundled reader only. ASM still decides which major versions it understands. */
final class AsmPreview {
  private AsmPreview() {}

  private static AbstractInsnNode previous(AbstractInsnNode insn) {
    do {
      insn = insn.getPrevious();
    } while (insn != null && insn.getOpcode() < 0);
    return insn;
  }

  static void patch(Path file) throws IOException {
    ClassReader reader = new ClassReader(Files.readAllBytes(file));
    ClassNode node = new ClassNode();
    reader.accept(node, 0);
    int matches = 0;
    for (MethodNode method : node.methods) {
      if (!method.name.equals("<init>") || !method.desc.equals("([BIZ)V")) continue;
      for (AbstractInsnNode insn : method.instructions.toArray()) {
        // ASM checks the minor only at its upper major limit: readShort(offset + 4) == 0.
        if (!(insn instanceof JumpInsnNode zero) || zero.getOpcode() != Opcodes.IFEQ
            || !(previous(zero) instanceof MethodInsnNode read)
            || !read.owner.equals(node.name) || !read.name.equals("readShort") || !read.desc.equals("(I)S")
            || read.getOpcode() != Opcodes.INVOKEVIRTUAL) continue;
        var add = previous(read);
        if (add == null || add.getOpcode() != Opcodes.IADD) continue;
        var offset = previous(add);
        if (offset == null || offset.getOpcode() != Opcodes.ICONST_4) continue;

        int minor = method.maxLocals++;
        InsnList save = new InsnList();
        save.add(new InsnNode(Opcodes.DUP));
        save.add(new VarInsnNode(Opcodes.ISTORE, minor));
        method.instructions.insertBefore(zero, save);

        // readShort sign-extends the minor. Reuse ASM's success branch without rewriting the header.
        InsnList preview = new InsnList();
        preview.add(new VarInsnNode(Opcodes.ILOAD, minor));
        preview.add(new LdcInsnNode(Opcodes.V_PREVIEW >> 16));
        preview.add(new JumpInsnNode(Opcodes.IF_ICMPEQ, zero.label));
        method.instructions.insert(zero, preview);
        matches++;
      }
    }
    if (matches != 1) throw new IOException("Unexpected ASM ClassReader minor version check count: " + matches);
    ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
    node.accept(writer);
    Files.write(file, writer.toByteArray());
  }
}
