import com.starsector.prepatcher.headless.core.InputQueries;
import java.lang.reflect.Modifier;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.jar.JarFile;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import probe.Counts;
import probe.HeldInput;

/** Reproduce Backend's transformation without a game process or a native input implementation. */
final class PrepareInput {
  public static void main(String[] args) throws Exception {
    var loader = PrepareInput.class.getClassLoader();
    byte[] calls = Files.readAllBytes(Path.of("classes/InputCheck.class"));
    for (String mode : List.of("neutral", "scripted")) {
      var provider = mode.equals("scripted") ? java.lang.constant.ClassDesc.of("probe.HeldInput") : null;
      byte[] out = InputQueries.apply(loader, "InputCheck", calls, provider);
      Files.write(Files.createDirectory(Path.of(mode)).resolve("InputCheck.class"), out);
    }
    try (var jar = new JarFile(args[0])) {
      for (var name : List.of("org/lwjgl/input/Keyboard", "org/lwjgl/input/Mouse", "org/lwjgl/input/Cursor")) {
        var file = Path.of("stubs", name + ".class");
        try (var in = jar.getInputStream(jar.getJarEntry(name + ".class"))) {
          Files.write(file, StubSymbols.supplement(name, in.readAllBytes(), Files.readAllBytes(file)));
        }
      }
    }
  }
}

public final class InputCheck {
  private static void equal(Object expected, Object actual) {
    if (!Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
  }

  private static void checkKeyboard(Path jar) throws Exception {
    try (var isolated =
        new URLClassLoader(new java.net.URL[]{jar.toUri().toURL()}, ClassLoader.getPlatformClassLoader())) {
      var original = isolated.loadClass("org.lwjgl.input.Keyboard");
      var byCode = original.getMethod("getKeyName", int.class);
      var byName = original.getMethod("getKeyIndex", String.class);
      int constants = 0, aliases = 0;
      for (var field : original.getFields()) {
        String name = field.getName();
        if (!name.startsWith("KEY_") || !Modifier.isStatic(field.getModifiers())) continue;
        int code = field.getInt(null);
        equal(code, Keyboard.class.getField(name).getInt(null));
        String key = name.substring(4);
        equal(byName.invoke(null, key), Keyboard.getKeyIndex(key));
        if (name.endsWith("WIN")) {
          equal(0, Keyboard.getKeyIndex(key));
          aliases++;
        } else {
          equal(key, Keyboard.getKeyName(code));
          equal(code, Keyboard.getKeyIndex(key));
        }
        constants++;
      }
      equal(2, aliases);
      equal(original.getMethod("getKeyCount").invoke(null), Keyboard.getKeyCount());
      equal(constants - aliases, Keyboard.getKeyCount());
      for (int i = 0; i < Keyboard.KEYBOARD_SIZE; i++) equal(byCode.invoke(null, i), Keyboard.getKeyName(i));
      for (String invalid : new String[]{null, "", "space", "KEY_SPACE", "K23"})
        equal(byName.invoke(null, invalid), Keyboard.getKeyIndex(invalid));
      System.out.printf("Verified %d static KEY_ fields, %d names, %d codes%n", constants, Keyboard.getKeyCount(),
          Keyboard.KEYBOARD_SIZE);
    }
  }

  private static void poll(int x, int y, boolean space, boolean shift, boolean left, boolean right, boolean middle) {
    Keyboard.poll();
    Mouse.poll();
    equal(x, Mouse.getX());
    equal(y, Mouse.getY());
    equal(space, Keyboard.isKeyDown(Keyboard.KEY_SPACE));
    equal(shift, Keyboard.isKeyDown(Keyboard.KEY_LSHIFT));
    equal(false, Keyboard.isKeyDown(Keyboard.KEY_NONE));
    equal(false, Keyboard.isKeyDown(-1));
    equal(false, Keyboard.isKeyDown(256));
    equal(3, Mouse.getButtonCount());
    equal(left, Mouse.isButtonDown(0));
    equal(right, Mouse.isButtonDown(1));
    equal(middle, Mouse.isButtonDown(2));
    equal(false, Mouse.isButtonDown(3));
    equal(false, Mouse.isButtonDown(-1));
    equal(false, Keyboard.next());
    equal(false, Mouse.next());
    equal(0, Mouse.getDX());
    equal(0, Mouse.getDY());
    equal(0, Mouse.getDWheel());
    equal(true, Mouse.isCreated());
    equal(true, Keyboard.isCreated());
    equal(true, Mouse.isInsideWindow());
    equal(false, Mouse.isGrabbed());
    equal(true, Mouse.hasWheel());
    equal(null, Mouse.getNativeCursor());
    equal(512, Mouse.getEventX());
    equal(384, Mouse.getEventY());
    equal(-1, Mouse.getEventButton());
    equal(false, Mouse.getEventButtonState());
    equal(0, Mouse.getEventDX());
    equal(0, Mouse.getEventDY());
    equal(0, Mouse.getEventDWheel());
    equal(0L, Mouse.getEventNanoseconds());
    equal(false, Keyboard.getEventKeyState());
    equal(0, Keyboard.getEventKey());
    equal((char) 0, Keyboard.getEventCharacter());
    equal(0L, Keyboard.getEventNanoseconds());
    equal(false, Keyboard.isRepeatEvent());
    equal(false, Keyboard.areRepeatEventsEnabled());
  }

  private static void neutral() {
    poll(512, 384, false, false, false, false, false);
  }

  public static void main(String[] args) throws Exception {
    checkKeyboard(Path.of(args[0]));
    var path = Path.of(args.length == 1 ? "held.tsv" : args[1] + ".tsv");
    neutral();
    HeldInput.script(path, 1).advance(1);
    neutral();
    Files.writeString(path, "# held input\n\n2\t0\t767\tSPACE,LSHIFT\t0,2\n4\t1023\t0\tSPACE\t1\n5\t44\t22\t-\t-\n");
    var input = HeldInput.script(path, 5);
    if (args.length > 1 && args[1].equals("neutral")) {
      input.advance(1);
      input.advance(2);
      equal(true, HeldInput.keyDown(Keyboard.KEY_SPACE));
      neutral(); // Without a staged script the compiled call sites always use neutral values.
      return;
    }
    input.advance(1);
    neutral();
    for (int i = 2; i <= 3; i++) {
      input.advance(i);
      poll(0, 767, true, true, true, false, true);
    }
    input.advance(4);
    poll(1023, 0, true, false, false, true, false);
    input.advance(5);
    poll(44, 22, false, false, false, false, false);
    HeldInput.reset();
    neutral();
    for (String row : List.of("0 0 0 - -", "6 0 0 - -", "1 0 0 - -\n1 0 0 - -", "2 0 0 - -\n1 0 0 - -", "1 1024 0 - -",
        "1 0 768 - -", "1 -1 0 - -", "1 0 -1 - -", "1 0 0 NONE -", "1 0 0 LWIN -", "1 0 0 SPACE,SPACE -", "1 0 0 - 1,1",
        "1 0 0 - -1", "1 0 0 - 3", "1 0 0 -", "1 0 0 - 0,")) {
      Files.writeString(path, row.replace(' ', '\t'));
      try {
        HeldInput.script(path, 5);
        throw new AssertionError("Accepted " + row);
      } catch (IllegalArgumentException expected) {
        equal(true, expected.getMessage().contains(path.toString()));
      }
    }
    neutral();
    Counts.report();
    System.out.println("Polling, persistence, release, reset, invalid rows and empty event queues passed");
  }
}
