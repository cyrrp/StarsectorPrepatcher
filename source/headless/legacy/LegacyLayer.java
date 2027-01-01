import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * Single display thread. Open before binding LWJGL 2 with GLContext.useContext(token,false).
 * Unbind LWJGL in a finally block before leaving the try-with-resources scope.
 */
@SuppressWarnings("restricted") // LWJGL and this JNI adapter run in the display VM with native access enabled.
public final class LegacyLayer implements AutoCloseable {
    static { System.loadLibrary("legacy_layer"); }

    @FunctionalInterface
    public interface Callback {
        // The FBO contains the current scene. Packet is read-only, little endian, valid for this call only.
        long draw(long sequence, int width, int height, ByteBuffer packet) throws Exception;
    }

    private final Thread owner = Thread.currentThread();
    private final ByteBuffer input = ByteBuffer.allocateDirect(65536);
    private final int[] size = new int[2];
    private boolean started, running, closed;

    private LegacyLayer(int fd, int device) {
        open0(fd, device);
    }

    /** Takes ownership of a connected SOCK_SEQPACKET fd. Device is the EGL device index. */
    public static LegacyLayer open(int fd, int device) {
        return new LegacyLayer(fd, device);
    }

    /** One loop until the Vulkan client disconnects. Callback failures propagate to the host. */
    public void run(Callback callback) throws Exception {
        Objects.requireNonNull(callback);
        if (closed || started || Thread.currentThread() != owner)
            throw new IllegalStateException("Inactive legacy display");
        started = running = true;
        try {
            for (long sequence = 1; ; ++sequence) {
                // begin0 also accepts a replacement surface before this frame.
                int n = begin0(input, size);
                if (n < 0) break;
                var packet = input.slice(0, n).asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
                if (!end0(callback.draw(sequence, size[0], size[1], packet))) break;
            }
        } finally {
            running = false;
        }
    }

    @Override public void close() {
        if (closed) return;
        if (running || Thread.currentThread() != owner)
            throw new IllegalStateException("Close on display thread after run");
        close0();
        closed = true;
    }

    private static native void open0(int fd, int device);
    private static native int begin0(ByteBuffer input, int[] size);
    private static native boolean end0(long mask);
    private static native void close0();
}
