package com.starsector.prepatcher.headless.core;

import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import org.json.*;

/** Call the original and transformed RC10 methods against the same ordered VFS. */
public final class SpreadsheetCheck extends ClassLoader {
  private static Method original, indexed;

  private Method merge(byte[] bytes) throws Exception {
    var type = defineClass(Spreadsheet.TARGET.replace('/', '.'), bytes, 0, bytes.length);
    return type.getMethod("Ò00000", String.class, String.class, String.class);
  }

  private static JSONArray run(Method method, String path, String mod) throws Exception {
    return (JSONArray) method.invoke(null, "id", path, mod);
  }

  private static JSONArray compare(String path, String mod) throws Exception {
    long start = System.nanoTime();
    JSONArray expected = run(original, path, mod);
    long middle = System.nanoTime();
    JSONArray actual = run(indexed, path, mod);
    long end = System.nanoTime();
    if (expected.length() != actual.length() || expected.length() == 0) throw new AssertionError(path);
    var sources = new HashSet<String>();
    for (int i = 0; i < actual.length(); i++) {
      var row = actual.getJSONObject(i);
      sources.add(row.getString("fs_rowSource"));
      if (!expected.getJSONObject(i).toString().equals(row.toString())) throw new AssertionError(path + " row " + i);
    }
    System.out.printf(Locale.ROOT, "%s mod=%s rows=%d sources=%d vanilla=%.3fs indexed=%.3fs%n", path, mod,
        actual.length(), sources.size(), (middle - start) / 1e9, (end - middle) / 1e9);
    return actual;
  }

  private static void fixture(Object fs, Method add) throws Exception {
    for (String folder : List.of("preferred", "preferredExtra", "last")) {
      Files.createDirectory(Path.of(folder));
      add.invoke(fs, folder, true, null);
    }
    Files.writeString(Path.of("preferredExtra/fixture.csv"), "id,v\na,first\na,second\nb,third\n");
    Files.writeString(Path.of("preferred/fixture.csv"), "id,v\na,replacement\nc,other\n");
    Files.writeString(Path.of("last/fixture.csv"), "id,v\nb,early\nd,early\n");
    var rows = compare("fixture.csv", "preferred");
    // The first path containing the substring is preferredExtra. Only the first a is replaced.
    if (rows.length() != 5 || !rows.getJSONObject(0).getString("v").equals("second")
        || !rows.getJSONObject(0).getString("fs_rowSource").equals("preferredExtra/fixture.csv"))
      throw new AssertionError(rows);
    compare("fixture.csv", "PREFERRED");
    compare("fixture.csv", "");
    compare("fixture.csv", "last");

    // A missing key after the first match must only fail when a later search reaches it.
    var index = new Spreadsheet.Index();
    var invalid = new JSONObject();
    var data = new ArrayList<>(List.of(new JSONObject().put("id", "a"), invalid));
    index.removeFirst(data, "id", "a");
    try {
      index.removeFirst(data, "id", "b");
      throw new AssertionError("Expected missing key");
    } catch (JSONException expected) {
      if (data.get(0) != null || data.get(1) != invalid) throw new AssertionError("Unexpected removal");
    }
  }

  public static void main(String[] args) throws Exception {
    try (var in = SpreadsheetCheck.class.getResourceAsStream("/" + Spreadsheet.TARGET + ".class")) {
      byte[] raw = in.readAllBytes();
      original = new SpreadsheetCheck().merge(raw);
      indexed = new SpreadsheetCheck().merge(Spreadsheet.apply(raw));
    }
    var cls = Class.forName("com.fs.util.C");
    var fs = cls.getMethod("Object").invoke(null);
    var add = cls.getMethod("o00000", String.class, boolean.class, Object.class);
    cls.getMethod("Õ00000").invoke(fs);
    fixture(fs, add);
    ((List<?>) cls.getMethod("Ô00000").invoke(fs)).subList(0, 3).clear();
    var folders = Files.readAllLines(Path.of("mods.txt"));
    for (var path : folders.reversed()) add.invoke(fs, path, true, null);
    System.out.println("Enabled mods " + folders.size());
    compare("data/hulls/wing_data.csv", "starsector-core");
    compare("data/strings/descriptions.csv", "roguelitesector");
    compare("data/weapons/weapon_data.csv", "WhichTMI");
    compare("data/weapons/weapon_data.csv", "starsector-core");
    compare("data/hulls/ship_data.csv", "starsector-core");
  }
}
