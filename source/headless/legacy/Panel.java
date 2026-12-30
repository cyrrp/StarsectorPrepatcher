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
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/** LWJGL 2 owner of the display side of mapped_layer.hpp. Exactly one request may be outstanding. */
public final class Panel {
  private static final int HEADER = 64, MAX_MESSAGE = 65536, PIXELS = 1024 * 640 * 4;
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

  private static void run(ByteBuffer slot, String[] args) throws Throwable {
    boolean windows = java.io.File.separatorChar == '\\';
    long id = windows ? java.util.concurrent.ThreadLocalRandom.current().nextLong() : 0;
    try (var request = windows ? new WinEvent(id, "-request") : null;
         var reply = windows ? new WinEvent(id, "-reply") : null) {
      if (windows) slot.putLong(32, id);
      try {
        serve(slot, Arrays.copyOfRange(args, 2, args.length), args[1].equals("--hud"), request, reply);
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

  private static void serve(ByteBuffer slot, String[] variants, boolean direct,
      WinEvent request, WinEvent reply) throws Throwable {
    try (var ui = new DisplayUI(variants, direct)) {
      var rgba = slot.slice(HEADER + MAX_MESSAGE, PIXELS);
      int completed = 0;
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
        if (size < 40 || size > MAX_MESSAGE) throw new IllegalArgumentException("Invalid input packet");
        long mask = ui.draw(slot.slice(HEADER, size), rgba);
        var result = ui.reply();
        slot.putLong(24, mask);
        slot.putInt(16, result == null ? 0 : result.remaining());
        if (result != null) slot.slice(HEADER, MAX_MESSAGE).put(result);
        WORD.setRelease(slot, 4, serial);
        if (reply != null) reply.signal();
        completed = serial;
        if (ui.done()) break;
      }
      System.out.println("Display frames=" + completed);
    }
  }

  public static void main(String[] args) {
    try (var file = FileChannel.open(Path.of(args[0]), StandardOpenOption.READ, StandardOpenOption.WRITE)) {
      if (file.size() != HEADER + MAX_MESSAGE + PIXELS) throw new IllegalArgumentException("Invalid panel mapping");
      var slot = file.map(FileChannel.MapMode.READ_WRITE, 0, file.size()).order(ByteOrder.LITTLE_ENDIAN);
      run(slot, args);
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
