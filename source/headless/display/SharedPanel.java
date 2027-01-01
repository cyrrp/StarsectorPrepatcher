import static java.lang.foreign.ValueLayout.*;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL30.*;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;

/** A single WGL render target shared with Vulkan. Called only on the display thread. */
final class SharedPanel implements AutoCloseable {
  private static final int NUM_DEVICE_UUIDS = 0x9596, DEVICE_UUID = 0x9597;
  private static final int WIN32_KMT = 0x9588, DEDICATED = 0x9581;
  private static final int TEXTURE_TILING = 0x9580, OPTIMAL_TILING = 0x9584;
  private static final int COLOR_ATTACHMENT = 0x958e, SHADER_READ_ONLY = 0x9591;

  @SuppressWarnings("restricted") // Resolved only after the current WGL context advertises both extensions.
  private static final class Ext {
    private static final Linker LINKER = Linker.nativeLinker();
    private static final MethodHandle PROC = LINKER.downcallHandle(
        SymbolLookup.libraryLookup("opengl32.dll", Arena.global()).findOrThrow("wglGetProcAddress"),
        FunctionDescriptor.of(ADDRESS, ADDRESS));

    private static MethodHandle bind(String name, MemoryLayout... args) {
      try (var strings = Arena.ofConfined()) {
        var address = (MemorySegment) PROC.invokeExact(strings.allocateFrom(name));
        if (address.address() == -1 || Long.compareUnsigned(address.address(), 3) <= 0)
          throw new UnsatisfiedLinkError(name);
        return LINKER.downcallHandle(address, FunctionDescriptor.ofVoid(args));
      } catch (Throwable failure) {
        throw new IllegalStateException(name, failure);
      }
    }

    static final MethodHandle UUID = bind("glGetUnsignedBytei_vEXT", JAVA_INT, JAVA_INT, ADDRESS);
    static final MethodHandle CREATE = bind("glCreateMemoryObjectsEXT", JAVA_INT, ADDRESS);
    static final MethodHandle DELETE = bind("glDeleteMemoryObjectsEXT", JAVA_INT, ADDRESS);
    static final MethodHandle PARAMETER = bind("glMemoryObjectParameterivEXT", JAVA_INT, JAVA_INT, ADDRESS);
    static final MethodHandle IMPORT = bind("glImportMemoryWin32HandleEXT", JAVA_INT, JAVA_LONG, JAVA_INT, ADDRESS);
    static final MethodHandle STORAGE = bind("glTexStorageMem2DEXT",
        JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG);
    static final MethodHandle GENERATE = bind("glGenSemaphoresEXT", JAVA_INT, ADDRESS);
    static final MethodHandle RELEASE = bind("glDeleteSemaphoresEXT", JAVA_INT, ADDRESS);
    static final MethodHandle SEMAPHORE = bind("glImportSemaphoreWin32HandleEXT", JAVA_INT, JAVA_INT, ADDRESS);
    static final MethodHandle WAIT = bind("glWaitSemaphoreEXT", JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS);
    static final MethodHandle SIGNAL = bind("glSignalSemaphoreEXT", JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS);
  }

  private int generation, framebuffer, texture, ready, consumed;
  private Arena arena;
  private MemorySegment memory, semaphores, name, layout;

  private static void check(String operation) {
    int error = glGetError();
    if (error != GL_NO_ERROR) throw new IllegalStateException(operation + " GL error 0x" + Integer.toHexString(error));
  }

  private static void verifyDevice(ByteBuffer slot) throws Throwable {
    boolean memory = false, semaphore = false;
    int count = glGetInteger(GL_NUM_EXTENSIONS);
    for (int i = 0; i < count; i++) {
      switch (glGetStringi(GL_EXTENSIONS, i)) {
        case "GL_EXT_memory_object_win32" -> memory = true;
        case "GL_EXT_semaphore_win32" -> semaphore = true;
      }
    }
    if (!memory || !semaphore) throw new IllegalStateException("Missing Win32 external objects");
    try (var temp = Arena.ofConfined()) {
      var uuid = temp.allocate(16);
      // Vulkan uses one physical device. A linked GL device group would require the whole group.
      if (glGetInteger(NUM_DEVICE_UUIDS) == 1) {
        Ext.UUID.invokeExact(DEVICE_UUID, 0, uuid);
        check("Device UUID");
        if (uuid.asByteBuffer().mismatch(slot.slice(64, 16)) == -1) return;
      }
      throw new IllegalStateException("Different GL and Vulkan devices");
    }
  }

  private void open(ByteBuffer slot, int width, int height) throws Throwable {
    verifyDevice(slot);
    arena = Arena.ofConfined();
    memory = arena.allocate(JAVA_INT);
    semaphores = arena.allocate(JAVA_INT, 2);
    layout = arena.allocateFrom(JAVA_INT, GL_TRUE);
    Ext.CREATE.invokeExact(1, memory);
    int id = memory.get(JAVA_INT, 0);
    Ext.PARAMETER.invokeExact(id, DEDICATED, layout);
    Ext.IMPORT.invokeExact(id, slot.getLong(80), WIN32_KMT, MemorySegment.ofAddress(slot.getLong(88)));
    check("Memory import");

    Ext.GENERATE.invokeExact(2, semaphores);
    ready = semaphores.getAtIndex(JAVA_INT, 0);
    consumed = semaphores.getAtIndex(JAVA_INT, 1);
    Ext.SEMAPHORE.invokeExact(ready, WIN32_KMT, MemorySegment.ofAddress(slot.getLong(96)));
    Ext.SEMAPHORE.invokeExact(consumed, WIN32_KMT, MemorySegment.ofAddress(slot.getLong(104)));
    check("Semaphore import");

    int previousTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
    int previousDraw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
    try {
      texture = glGenTextures();
      name = arena.allocateFrom(JAVA_INT, texture);
      glBindTexture(GL_TEXTURE_2D, texture);
      glTexParameteri(GL_TEXTURE_2D, TEXTURE_TILING, OPTIMAL_TILING);
      Ext.STORAGE.invokeExact(GL_TEXTURE_2D, 1, GL_RGBA8, width, height, id, 0L);
      check("Texture storage");
      framebuffer = glGenFramebuffers();
      glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
      glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
      int status = glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER);
      check("Framebuffer attachment");
      if (status != GL_FRAMEBUFFER_COMPLETE)
        throw new IllegalStateException("Shared framebuffer status 0x" + Integer.toHexString(status));
    } finally {
      glBindFramebuffer(GL_DRAW_FRAMEBUFFER, previousDraw);
      glBindTexture(GL_TEXTURE_2D, previousTexture);
    }
  }

  int begin(ByteBuffer slot, int width, int height) throws Throwable {
    int next = slot.getInt(112);
    if (generation != next) {
      close();
      if (next == 0) return 0;
      clearPriorErrors();
      // Only a new image can fall back to a CPU upload. Once GL has
      // published it, Vulkan must wait for the corresponding semaphore.
      try {
        open(slot, width, height);
      } catch (Throwable failure) {
        close();
        if (failure instanceof VirtualMachineError) throw failure;
        System.err.println("Shared panel unavailable, using mapped RGBA. " + failure);
      }
      generation = next;
    } else if (framebuffer != 0) {
      clearPriorErrors();
      layout.set(JAVA_INT, 0, COLOR_ATTACHMENT);
      Ext.WAIT.invokeExact(consumed, 0, MemorySegment.NULL, 1, name, layout);
      check("Wait for Vulkan");
    }
    return framebuffer;
  }

  private boolean reported;

  // Isolate errors left by setup or a panel command from the next interop operation.
  private void clearPriorErrors() {
    for (int error; (error = glGetError()) != GL_NO_ERROR; ) {
      if (error == 0x0507) throw new IllegalStateException("Panel lost the GL context");
      if (!reported) System.err.println("Panel GL error 0x" + Integer.toHexString(error));
      reported = true;
    }
  }

  void publish() throws Throwable {
    clearPriorErrors();
    layout.set(JAVA_INT, 0, SHADER_READ_ONLY);
    Ext.SIGNAL.invokeExact(ready, 0, MemorySegment.NULL, 1, name, layout);
    glFlush();
    check("Signal Vulkan");
  }

  @Override public void close() {
    generation = 0;
    if (arena == null) return;
    try {
      if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
      if (texture != 0) glDeleteTextures(texture);
      // KMT handles belong to Vulkan. Only release the GL references here.
      Ext.RELEASE.invokeExact(2, semaphores);
      Ext.DELETE.invokeExact(1, memory);
    } catch (Throwable failure) {
      throw new IllegalStateException("Cannot release shared panel", failure);
    } finally {
      framebuffer = texture = 0;
      arena.close();
      arena = null;
    }
  }
}
