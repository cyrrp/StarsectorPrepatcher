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

  private static void run(ByteBuffer slot, String[] variants, boolean direct) throws Exception {
    try (var ui = new DisplayUI(variants, direct)) {
      var rgba = slot.slice(HEADER + MAX_MESSAGE, PIXELS);
      int completed = 0;
      WORD.setRelease(slot, 8, 1);
      System.out.println("Display ready " + org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER));
      while ((int) WORD.getAcquire(slot, 20) == 0) {
        int serial = (int) WORD.getAcquire(slot, 0);
        if (serial == completed) {
          LockSupport.parkNanos(500_000L);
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
        completed = serial;
        if (ui.done()) break;
      }
      System.out.println("Display frames=" + completed);
    } catch (Throwable failure) {
      WORD.setRelease(slot, 8, -1);
      throw failure;
    }
  }

  public static void main(String[] args) {
    try (var file = FileChannel.open(Path.of(args[0]), StandardOpenOption.READ, StandardOpenOption.WRITE)) {
      if (file.size() != HEADER + MAX_MESSAGE + PIXELS) throw new IllegalArgumentException("Invalid panel mapping");
      var slot = file.map(FileChannel.MapMode.READ_WRITE, 0, file.size()).order(ByteOrder.LITTLE_ENDIAN);
      run(slot, Arrays.copyOfRange(args, 2, args.length), args[1].equals("--hud"));
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
