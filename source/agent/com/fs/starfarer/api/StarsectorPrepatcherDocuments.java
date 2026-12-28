package com.fs.starfarer.api;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** One startup's parsed source layers. The engine is still responsible for resolution and merging. */
public final class StarsectorPrepatcherDocuments {
  private record Session(ConcurrentHashMap<String, Fields> documents, StarsectorPrepatcherTextureSources sources) {
  }
  private static volatile Session active;

  private StarsectorPrepatcherDocuments() {}

  public static void begin(int mask) {
    active = new Session((mask & 1) == 0 ? null : new ConcurrentHashMap<>(),
        (mask & 2) == 0 ? null : new StarsectorPrepatcherTextureSources());
  }

  public static void end() {
    var session = active;
    active = null;
    if (session != null && session.sources != null) StarsectorPrepatcherNormalCache.release();
  }

  static StarsectorPrepatcherTextureSources sources() {
    var session = active;
    return session == null ? null : session.sources;
  }

  private static ConcurrentHashMap<String, Fields> documents() {
    var session = active;
    return session == null ? null : session.documents;
  }

  public static JSONObject lookup(String source) throws JSONException {
    var session = documents();
    if (session == null || source == null) return null;
    Fields root = session.get(source);
    return root == null ? null : root.create();
  }

  /** Called at the game's JSONObject(String) construction, after its comment and CR processing. */
  public static JSONObject parse(String source, String text) throws JSONException {
    var session = documents();
    if (session == null) return new JSONObject(text);
    Recorder tokens = new Recorder(text);
    JSONObject root = new JSONObject(tokens);
    session.putIfAbsent(source, tokens.fields(0));
    return root;
  }

  // A JSONObject's keys() exposes hash-table order. Reinserting in that order can change it
  // again, e.g. when a bucket treeifies. Record the original insertions, including nested keys.
  private static final class Recorder extends JSONTokener {
    private Object[] stack = new Object[32];
    private int size;

    Recorder(String text) {
      super(text);
    }

    Fields fields(int start) {
      return new Fields(Arrays.copyOfRange(stack, start, size));
    }

    @Override
    public Object nextValue() throws JSONException {
      int start = size;
      Object value = super.nextValue();
      Object stored = value;
      if (value instanceof JSONObject) {
        stored = fields(start);
      } else if (value instanceof JSONArray array) {
        // The game parser accepts omitted array elements. They consume no nextValue() call
        // and are Java null, whereas an explicit JSON null is JSONObject.NULL.
        Object[] items = new Object[array.length()];
        if (items.length == size - start) {
          System.arraycopy(stack, start, items, 0, items.length);
        } else {
          for (int i = 0, token = start; i < items.length; i++) {
            if (array.opt(i) != null) items[i] = stack[token++];
          }
        }
        stored = items;
      }
      if (start == stack.length) stack = Arrays.copyOf(stack, start * 2);
      stack[start] = stored;
      size = start + 1;
      return value;
    }
  }

  // Only immutable leaves are shared. Neither the parser's containers nor any copy made
  // for a caller can be reached from these private arrays.
  private record Fields(Object[] pairs) {
    JSONObject create() throws JSONException {
      JSONObject result = new JSONObject();
      for (int i = 0; i < pairs.length; i += 2) {
        result.putOnce(copy(pairs[i]).toString(), copy(pairs[i + 1]));
      }
      return result;
    }

    private static Object copy(Object value) throws JSONException {
      if (value instanceof Fields fields) return fields.create();
      if (value instanceof Object[] items) {
        JSONArray result = new JSONArray();
        for (Object item : items) result.put(copy(item));
        return result;
      }
      return value;
    }
  }
}
