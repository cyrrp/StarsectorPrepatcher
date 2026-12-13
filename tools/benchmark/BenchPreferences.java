package bench;

import java.util.HashMap;
import java.util.Map;
import java.util.prefs.AbstractPreferences;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/** Keep the player's settings, but confine writes (including Continue) to the benchmark JVM. */
public final class BenchPreferences {
  static volatile boolean installed;

  public static Preferences overlay(Preferences source) {
    if (!source.absolutePath().equals("/com/fs/starfarer")) throw new IllegalStateException(source.absolutePath());
    var prefs = new Overlay(null, "", source);
    prefs.put("continue", System.getProperty("bench.save"));
    installed = true;
    return prefs;
  }

  private static final class Overlay extends AbstractPreferences {
    private final Map<String, String> changes = new HashMap<>();
    private final Preferences source;

    Overlay(Overlay parent, String name, Preferences source) {
      super(parent, name);
      this.source = source;
    }

    protected void putSpi(String key, String value) {
      changes.put(key, value);
    }
    protected String getSpi(String key) {
      return changes.containsKey(key) ? changes.get(key) : source.get(key, null);
    }
    protected void removeSpi(String key) {
      changes.put(key, null);
    }
    protected String[] keysSpi() throws BackingStoreException {
      var keys = new java.util.HashSet<>(java.util.List.of(source.keys()));
      changes.forEach((key, value) -> {
        if (value == null) keys.remove(key);
        else keys.add(key);
      });
      return keys.toArray(String[]::new);
    }
    protected String[] childrenNamesSpi() throws BackingStoreException {
      return source.childrenNames();
    }
    protected AbstractPreferences childSpi(String name) {
      return new Overlay(this, name, source.node(name));
    }
    protected void removeNodeSpi() {
      throw new UnsupportedOperationException();
    }
    protected void syncSpi() {}
    protected void flushSpi() {}
  }
}
