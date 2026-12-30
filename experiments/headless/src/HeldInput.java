package probe;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.lwjgl.input.Keyboard;

/** One local polling snapshot shared by mods on the current combat tick. No device events. */
public final class HeldInput {
  public static final int BUTTON_COUNT = 3;
  private static final int WIDTH = 1024, HEIGHT = 768;
  public static final int CENTER_X = WIDTH / 2, CENTER_Y = HEIGHT / 2;

  // StubSymbols copies constant fields from the actual Keyboard class before its first use.
  // Follow LWJGL 2's naming rule, including the META names for the WIN aliases.
  private static final class Keys {
    static final String[] names = new String[256];
    static final Map<String, Integer> codes = new HashMap<>();
    static {
      try {
        for (var field : Keyboard.class.getFields()) {
          String fieldName = field.getName();
          if (!fieldName.startsWith("KEY_") || fieldName.endsWith("WIN") || field.getType() != int.class
              || !Modifier.isStatic(field.getModifiers()) || !Modifier.isFinal(field.getModifiers()))
            continue;
          int code = field.getInt(null);
          String name = fieldName.substring(4);
          names[code] = name;
          codes.put(name, code);
        }
      } catch (IllegalAccessException e) {
        throw new ExceptionInInitializerError(e);
      }
    }
  }

  public static String keyName(int code) {
    return Keys.names[code];
  }
  public static int keyIndex(String name) {
    return Keys.codes.getOrDefault(name, 0);
  }
  public static int keyCount() {
    return Keys.codes.size();
  }

  private record State(int tick, int x, int y, BitSet keys, BitSet buttons) {
  }
  private static final State NEUTRAL = new State(0, CENTER_X, CENTER_Y, new BitSet(), new BitSet());
  private static volatile State current = NEUTRAL;

  public static void reset() {
    current = NEUTRAL;
  }
  public static boolean keyDown(int code) {
    return code >= 0 && current.keys.get(code);
  }
  public static boolean buttonDown(int button) {
    return button >= 0 && current.buttons.get(button);
  }
  public static int x() {
    return current.x;
  }
  public static int y() {
    return current.y;
  }

  private final List<State> rows;
  private int next;
  private int tick;

  private HeldInput(List<State> rows) {
    this.rows = rows;
  }

  public void advance(int step) {
    if (step != tick + 1) throw new IllegalArgumentException("Expected input tick " + (tick + 1));
    tick = step;
    if (next < rows.size() && rows.get(next).tick == step) current = rows.get(next++);
    else if (step == 1) reset();
  }

  /** Sparse TSV of full replacements. Each row remains held until the next row. */
  public static HeldInput script(Path path, int steps) throws IOException {
    List<State> rows = new ArrayList<>();
    int previous = 0, number = 0;
    if (Files.notExists(path)) return new HeldInput(rows);
    for (String line : Files.readAllLines(path)) {
      number++;
      if (line.isBlank() || line.startsWith("#")) continue;
      try {
        String[] fields = line.split("\t", -1);
        if (fields.length != 5) throw new IllegalArgumentException("Expected tick, x, y, keys, buttons");
        int step = Integer.parseInt(fields[0]);
        int x = Integer.parseInt(fields[1]), y = Integer.parseInt(fields[2]);
        if (step <= previous || step > steps) throw new IllegalArgumentException("Invalid input tick " + step);
        if (x < 0 || x >= WIDTH || y < 0 || y >= HEIGHT) throw new IllegalArgumentException("Pointer outside 1024x768");
        BitSet keys = new BitSet(), buttons = new BitSet();
        if (!fields[3].equals("-")) for (String name : fields[3].split(",", -1)) {
          int code = keyIndex(name);
          if (code == 0 || keys.get(code)) throw new IllegalArgumentException("Invalid or repeated key " + name);
          keys.set(code);
        }
        if (!fields[4].equals("-")) for (String token : fields[4].split(",", -1)) {
          int button = Integer.parseInt(token);
          if (button < 0 || button >= BUTTON_COUNT || buttons.get(button))
            throw new IllegalArgumentException("Invalid or repeated button " + token);
          buttons.set(button);
        }
        rows.add(new State(step, x, y, keys, buttons));
        previous = step;
      } catch (IllegalArgumentException ex) {
        throw new IllegalArgumentException(path + ":" + number + ": " + ex.getMessage(), ex);
      }
    }
    return new HeldInput(rows);
  }
}
