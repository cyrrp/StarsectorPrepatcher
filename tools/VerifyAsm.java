import com.starsector.prepatcher.internal.asm.ClassReader;
import com.starsector.prepatcher.internal.asm.ClassWriter;
import com.starsector.prepatcher.internal.asm.Opcodes;

/** Run against the shipped agent, without any build dependencies on the classpath. */
class VerifyAsm {
    public static void main(String[] args) {
        roundTrip(Opcodes.V17);
        roundTrip(Opcodes.V28);
        roundTrip(Opcodes.V28 | Opcodes.V_PREVIEW);
        reject(Opcodes.V28 | (1 << 16));
        reject(Opcodes.V28 + 1);
        reject((Opcodes.V28 + 1) | Opcodes.V_PREVIEW);
        System.out.println("OK bundled ASM version checks and preview header round trip");
    }

    private static byte[] fixture(int version) {
        var writer = new ClassWriter(0);
        writer.visit(version, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, "Example", null, "java/lang/Object", null);
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static void roundTrip(int version) {
        byte[] bytes = fixture(version);
        var writer = new ClassWriter(0);
        new ClassReader(bytes).accept(writer, 0);
        if (new ClassReader(writer.toByteArray()).readInt(4) != version)
            throw new AssertionError("Class file version changed");
    }

    private static void reject(int version) {
        byte[] bytes = fixture(version);
        try {
            new ClassReader(bytes);
            throw new AssertionError("Accepted invalid or unsupported version " + version);
        } catch (IllegalArgumentException expected) {
            if (!expected.getMessage().contains("Unsupported class file version")) throw expected;
        }
    }
}
