package com.starsector.prepatcher.headless.core;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.fs.starfarer.settings.StarfarerSettings;
import java.io.IOException;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.Map;
import org.lwjgl.BufferUtils;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.ALCdevice;
import org.lwjgl.openal.EFX10;

/** RC10 owns every voice, stream and music transition. The window clocks a device-free OpenAL context. */
public final class GameAudio {
  private static Thread pump;
  private static final String BOOT = "sound/new$1", PLAYER = "com/fs/starfarer/String/oO0O";
  private static final int RATE = 48000, FRAMES = RATE / 100;
  private static volatile boolean bootHook, windowHook;

  private GameAudio() {}

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    boolean boot = BOOT.equals(name);
    if (!boot && !PLAYER.equals(name)) return null;
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    String method = boot ? "run" : "o00000";
    String type = boot ? "()Ljava/lang/Object;" : "(FFFFFI)V";
    String owner = boot ? "org/lwjgl/openal/AL" : "org/lwjgl/opengl/Display";
    String operation = boot ? "create" : "isFullscreen";
    int[] count = {0};
    var result = cf.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString(method) && m.methodType().equalsString(type), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
              && i.owner().asInternalName().equals(owner) && i.name().equalsString(operation)
              && i.type().equalsString(boot ? "()V" : "()Z")) {
            ++count[0];
            if (boot) b.nop(); // LWJGL already has its context before RC10 creates sources.
            else b.iconst_0(); // The local client always runs in a window.
          } else b.with(e);
        }));
    if (count[0] != 1) throw new IllegalStateException("Expected one " + operation + " in " + name);
    if (boot) bootHook = true;
    else windowHook = true;
    return result;
  }

  static void start(SocketChannel channel) throws Exception {
    var request = ByteBuffer.allocate(1);
    if (channel.read(request) < 1 || request.get(0) == 0) return;
    var player = Class.forName(PLAYER.replace('/', '.'));
    Class.forName(BOOT.replace('/', '.'), false, player.getClassLoader());
    HeadlessAgent.checkTransformations();
    if (!bootHook || !windowHook) throw new IllegalStateException("Missing RC10 sound hooks");
    int effects = (int) StarfarerSettings.ö00000("maxFXSources");
    int ui = (int) StarfarerSettings.ö00000("maxUISources");
    Device device;
    try {
      device = Device.open(effects + ui);
    } catch (Exception | LinkageError unavailable) {
      System.err.println("OpenAL loopback unavailable, continuing without audio: " + unavailable);
      return;
    }
    StarfarerSettings.class.getMethod("while", boolean.class).invoke(null, true);
    player.getMethod("Object", boolean.class).invoke(null, true);
    var sound = Class.forName("sound.new");
    sound.getMethod("o00000", int.class, int.class, int.class, int.class)
        .invoke(sound.getMethod("ö00000").invoke(null), 200, player.getField("Ô00000").getInt(null), effects, ui);
    System.out.println("RC10 audio " + AL10.alGetString(AL10.AL_VERSION) + " sources=" + effects + "+" + ui);
    pump = Thread.ofPlatform().daemon().name("RC10 stereo").inheritInheritableThreadLocals(false)
        .start(() -> device.play(channel, request));
  }

  /** Called after closing the private channels, just before the owner exits. */
  public static void stop() throws Exception {
    if (pump == null) return;
    pump.join();
    // Stop automatic song selection and the worker feeding the stream before
    // LWJGL releases its native stubs. The game has one mixer per process.
    com.fs.starfarer.String.F.o00000(true);
    var type = Class.forName("sound.H");
    var player = type.getMethod("Ò00000").invoke(null);
    var music = (Thread) type.getMethod("Ö00000").invoke(player);
    music.interrupt();
    music.join();
    AL.destroy();
  }

  @SuppressWarnings("restricted")
  private record Device(MemorySegment handle, MethodHandle render) {
    // Bind LWJGL 2 and the Soft extension to the same absolute file. In particular,
    // a missing private Windows DLL must not select the system OpenAL implementation.
    static Device open(int sources) throws Exception {
      var file = Path.of(System.getProperty("headless.openal")).toRealPath();
      var lib = SymbolLookup.libraryLookup(file, Arena.global());
      var linker = Linker.nativeLinker();
      var open = linker.downcallHandle(lib.findOrThrow("alcLoopbackOpenDeviceSOFT"),
          FunctionDescriptor.of(ADDRESS, ADDRESS));
      var render = linker.downcallHandle(lib.findOrThrow("alcRenderSamplesSOFT"),
          FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, JAVA_INT));
      var create = AL.class.getDeclaredMethod("nCreate", String.class);
      create.setAccessible(true);
      // The Win32 LWJGL 2 loader takes ANSI. The FFM lookup already loaded
      // this exact DLL through the Unicode path, so reuse its ASCII module name.
      create.invoke(null, java.io.File.separatorChar == '\\' ? file.getFileName().toString() : file.toString());
      set("created", true);
      try {
        return attach(open, render, sources);
      } catch (Exception | LinkageError failure) {
        AL.destroy();
        throw failure;
      }
    }

    private static Device attach(MethodHandle open, MethodHandle render, int sources) throws Exception {
      var init = AL.class.getDeclaredMethod("init", String.class, int.class, int.class, boolean.class, boolean.class);
      init.setAccessible(true);
      init.invoke(null, null, RATE, 60, false, false);
      MemorySegment handle;
      try {
        handle = (MemorySegment) open.invokeExact(MemorySegment.NULL);
      } catch (Throwable failure) {
        throw new IllegalStateException("Cannot open OpenAL loopback", failure);
      }
      if (handle.equals(MemorySegment.NULL)) throw new IllegalStateException("No OpenAL loopback device");
      var constructor = ALCdevice.class.getDeclaredConstructor(long.class);
      constructor.setAccessible(true);
      var device = constructor.newInstance(handle.address());
      var devices = ALC10.class.getDeclaredField("devices");
      devices.setAccessible(true);
      @SuppressWarnings("unchecked")
      var known = (Map<Long, ALCdevice>) devices.get(null);
      known.put(handle.address(), device);
      set("device", device);
      // ALC_FORMAT_CHANNELS_SOFT / ALC_STEREO_SOFT, ALC_FORMAT_TYPE_SOFT / ALC_FLOAT_SOFT.
      var attributes = BufferUtils.createIntBuffer(11).put(new int[] {
          0x1990, 0x1501, 0x1991, 0x1406, ALC10.ALC_FREQUENCY, RATE, 0x1010, sources, 0x1011, 16, 0}).flip();
      var context = ALC10.alcCreateContext(device, attributes);
      set("context", context);
      if (context == null || ALC10.alcMakeContextCurrent(context) == 0)
        throw new IllegalStateException("Cannot activate OpenAL loopback");
      if (ALC10.alcIsExtensionPresent(device, "ALC_EXT_EFX")) {
        var stubs = EFX10.class.getDeclaredMethod("initNativeStubs");
        stubs.setAccessible(true);
        stubs.invoke(null);
      }
      return new Device(handle, render);
    }

    private static void set(String name, Object value) throws ReflectiveOperationException {
      var field = AL.class.getDeclaredField(name);
      field.setAccessible(true);
      field.set(null, value);
    }

    // One byte grants the next N blocks of 10 ms. Consumption by the real device
    // controls the clock even if simulation, saving or texture publication stalls.
    void play(SocketChannel channel, ByteBuffer request) {
      var pcm = ByteBuffer.allocateDirect(FRAMES * 2 * Float.BYTES);
      var block = MemorySegment.ofBuffer(pcm);
      try {
        do {
          int count = Byte.toUnsignedInt(request.get(0));
          for (int n = 0; n < count; ++n) {
            render.invokeExact(handle, block, FRAMES);
            pcm.clear();
            while (pcm.hasRemaining()) channel.write(pcm);
          }
        } while (channel.read(request.clear()) > 0);
      } catch (IOException closed) {
        // The window releases its audio connection when this owner exits.
      } catch (Throwable error) {
        System.err.println("RC10 audio stopped: " + error);
      }
    }
  }
}
