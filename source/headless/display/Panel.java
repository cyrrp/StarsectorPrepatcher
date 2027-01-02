import static java.lang.foreign.ValueLayout.*;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.locks.LockSupport;

/** LWJGL 2 owner of the display side of mapped_layer.hpp. Exactly one request may be outstanding. */
public final class Panel {
  private static final int HEADER = 128, CHUNK = 4 << 20;
  private static final String GRAPHICS = System.getProperty("headless.graphics");
  private static final VarHandle WORD = MethodHandles.byteBufferViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);

  @SuppressWarnings("restricted") // Only loaded by the Win64 display JVM.
  private static final class WinEvent implements AutoCloseable {
    private static final SymbolLookup KERNEL = SymbolLookup.libraryLookup("kernel32.dll", Arena.global());
    private static MethodHandle bind(String name, FunctionDescriptor signature) {
      return Linker.nativeLinker().downcallHandle(KERNEL.findOrThrow(name), signature);
    }
    private static final MethodHandle CREATE = bind("CreateEventA",
        FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS));
    private static final MethodHandle SET = bind("SetEvent", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private static final MethodHandle WAIT = bind("WaitForSingleObject",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
    private static final MethodHandle CLOSE = bind("CloseHandle", FunctionDescriptor.of(JAVA_INT, ADDRESS));
    private final MemorySegment handle;

    WinEvent(long id, String suffix) throws Throwable {
      try (var strings = Arena.ofConfined()) {
        var name = strings.allocateFrom("Local\\SSP-panel-" + Long.toUnsignedString(id) + suffix);
        handle = (MemorySegment) CREATE.invokeExact(MemorySegment.NULL, 0, 0, name);
        if (handle.address() == 0) throw new IllegalStateException("Cannot create panel event");
      }
    }

    boolean await(ByteBuffer slot) throws Throwable {
      int status = (int) WAIT.invokeExact(handle, 1000);
      if (status == 0) return true;
      if (status != 0x102) throw new IllegalStateException("Panel event wait failed");
      // WAIT_TIMEOUT. A hard-killed renderer cannot publish the normal close flag.
      long pid = Integer.toUnsignedLong((int) WORD.getAcquire(slot, 40));
      return pid == 0 || ProcessHandle.of(pid).isPresent();
    }

    void signal() throws Throwable {
      if ((int) SET.invokeExact(handle) == 0) throw new IllegalStateException("Panel signal failed");
    }

    @Override public void close() {
      try { CLOSE.invoke(handle); }
      catch (Throwable failure) { throw new IllegalStateException(failure); }
    }
  }

  private static void run(ByteBuffer slot, FileChannel file, String[] args) throws Throwable {
    boolean windows = java.io.File.separatorChar == '\\';
    long id = windows ? java.util.concurrent.ThreadLocalRandom.current().nextLong() : 0;
    try (var request = windows ? new WinEvent(id, "-request") : null;
         var reply = windows ? new WinEvent(id, "-reply") : null;
         var output = windows ? FileChannel.open(Path.of(args[0] + ".rgba"), StandardOpenOption.CREATE_NEW,
             StandardOpenOption.READ, StandardOpenOption.WRITE) : null;
         var pixels = new Pixels(windows ? output : file, windows ? 0 : HEADER + CHUNK)) {
      if (windows) slot.putLong(32, id);
      try {
        // The window supplies its actual client area before RC10 builds the first screen.
        while ((int) WORD.getAcquire(slot, 12) == 0) {
          if ((int) WORD.getAcquire(slot, 20) != 0) return;
          LockSupport.parkNanos(1_000_000L);
        }
        serve(slot, pixels, request, reply);
      } finally {
        if (reply != null) {
          WORD.setRelease(slot, 8, -1);
          reply.signal();
        }
      }
    } catch (Throwable failure) {
      WORD.setRelease(slot, 8, -1);
      throw failure;
    }
  }

  // Only flight commands can be followed by RPL1.
  private static float distortion(RippleField shader, ByteBuffer input, ByteBuffer field) {
    if ((input.getInt(32) & 512) == 0) return 0;
    int size = DisplayUI.payload(input);
    input.position(size + 4 + input.getInt(size));
    if (!input.hasRemaining()) return 0;
    if (input.getInt() != 0x314c5052 || input.getInt() != input.remaining())
      throw new IllegalArgumentException("Invalid RPL1 packet");
    return shader.draw(input.getFloat(8), input.getFloat(12), input.getFloat(16), input.getFloat(20), input, field);
  }

  // The slot belongs to this process between the request and its reply.
  // Both views of the old pixel range must be gone before Windows can extend the file.
  private static final class Pixels implements AutoCloseable {
    private final FileChannel file;
    private final long offset;
    private Arena arena;
    private int width, height;
    private ByteBuffer rgba, field;

    Pixels(FileChannel file, long offset) {
      this.file = file;
      this.offset = offset;
    }

    void resize(int w, int h, RippleField shader) throws java.io.IOException {
      if (w == width && h == height) return;
      close();
      int bytes = Math.multiplyExact(Math.multiplyExact(w, h), 4);
      arena = Arena.ofConfined();
      var data = file.map(FileChannel.MapMode.READ_WRITE, offset, shader == null ? bytes : 2L * bytes, arena);
      rgba = data.asSlice(0, bytes).asByteBuffer();
      if (shader != null) {
        field = data.asSlice(bytes, bytes).asByteBuffer();
        shader.resize(w, h);
      }
      width = w;
      height = h;
    }

    @Override public void close() {
      if (arena != null) arena.close();
      arena = null;
    }
  }

  private static void serve(ByteBuffer slot, Pixels pixels,
      WinEvent request, WinEvent reply) throws Throwable {
    try (var ui = new DisplayUI(slot.getInt(HEADER + 40), slot.getInt(HEADER + 44));
         var shared = new SharedPanel();
         var shader = GRAPHICS == null ? null : new RippleField(Path.of(GRAPHICS))) {
      int completed = 0, distorted = 0;
      ByteBuffer joined = null;
      int remaining = 0;
      slot.putInt(48, org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL13.GL_MAX_TEXTURE_UNITS));
      slot.putInt(52, ui.attributeLimit());
      WORD.setRelease(slot, 8, 1);
      System.out.println("Display ready " + org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER));
      while ((int) WORD.getAcquire(slot, 20) == 0) {
        int serial = (int) WORD.getAcquire(slot, 0);
        if (serial == completed) {
          if (request == null) LockSupport.parkNanos(500_000L);
          else if (!request.await(slot)) break;
          continue;
        }
        int size = slot.getInt(12);
        if (remaining == 0 ? size < DisplayUI.EVENTS : size != remaining)
          throw new IllegalArgumentException("Invalid input packet");
        var input = slot.slice(HEADER, Math.min(size, CHUNK)).order(ByteOrder.LITTLE_ENDIAN);
        // Long panels use the same mapping. Acknowledge each piece but draw and poll input only once.
        if (size > CHUNK || remaining != 0) {
          if (remaining == 0) {
            if (joined == null || joined.capacity() < size) {
              int capacity = size > (1 << 30) ? size : Integer.highestOneBit(size - 1) << 1;
              joined = ByteBuffer.allocateDirect(capacity).order(ByteOrder.LITTLE_ENDIAN);
            }
            joined.clear().limit(size);
          }
          joined.put(input);
          remaining = joined.remaining();
          if (remaining > 0) {
            WORD.setRelease(slot, 4, completed = serial);
            if (reply != null) reply.signal();
            continue;
          }
          input = joined.flip();
        }
        int width = input.getInt(40), height = input.getInt(44);
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("Invalid window dimensions");
        ByteBuffer result;
        if (input.remaining() == DisplayUI.payload(input)) {
          // Resize and Close can both leave input for an image we will never draw.
          result = ui.events(input, width, height);
        } else {
          ui.resize(width, height);
          int fbo = shared.begin(slot, width, height);
          if (fbo == 0) pixels.resize(width, height, shader);
          result = ui.draw(input, pixels.rgba, fbo);
          if (fbo != 0) shared.publish();
          slot.putInt(116, fbo == 0 ? 0 : 1);
          if (shader != null) {
            float scale = distortion(shader, input, pixels.field);
            slot.putFloat(44, scale);
            if (scale > 0) distorted++;
          }
        }
        slot.putInt(16, result == null ? 0 : result.remaining());
        if (result != null) slot.slice(HEADER, 65536).put(result);
        WORD.setRelease(slot, 4, serial);
        if (reply != null) reply.signal();
        completed = serial;
      }
      System.out.println("Display frames=" + completed + (shader == null ? "" : " distorted=" + distorted));
    }
  }

  public static void main(String[] args) {
    try (var file = FileChannel.open(Path.of(args[0]), StandardOpenOption.READ, StandardOpenOption.WRITE)) {
      if (file.size() != HEADER + CHUNK)
        throw new IllegalArgumentException("Invalid panel mapping");
      var slot = file.map(FileChannel.MapMode.READ_WRITE, 0, file.size()).order(ByteOrder.LITTLE_ENDIAN);
      if ((slot.getInt(60) != 0) != (GRAPHICS != null)) throw new IllegalArgumentException("Inconsistent ripple field");
      run(slot, file, args);
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
