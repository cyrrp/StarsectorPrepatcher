import java.util.HashMap;
import java.util.Map;
import java.util.prefs.AbstractPreferences;
import java.util.prefs.Preferences;
import java.util.prefs.PreferencesFactory;

/** Private to one RC10 JVM. WindowsPreferences ignores java.util.prefs.userRoot and uses the registry. */
public final class SessionPreferences implements PreferencesFactory {
  private final Preferences user = new Node(null, ""), system = new Node(null, "");

  public Preferences userRoot() { return user; }
  public Preferences systemRoot() { return system; }

  private static final class Node extends AbstractPreferences {
    private final Map<String, String> values = new HashMap<>();

    Node(Node parent, String name) { super(parent, name); }
    protected void putSpi(String key, String value) { values.put(key, value); }
    protected String getSpi(String key) { return values.get(key); }
    protected void removeSpi(String key) { values.remove(key); }
    protected void removeNodeSpi() { values.clear(); }
    protected String[] keysSpi() { return values.keySet().toArray(String[]::new); }
    // AbstractPreferences keeps all created children in its cache. No backing store to query.
    protected String[] childrenNamesSpi() { return new String[0]; }
    protected AbstractPreferences childSpi(String name) { return new Node(this, name); }
    protected void syncSpi() {}
    protected void flushSpi() {}
  }
}
