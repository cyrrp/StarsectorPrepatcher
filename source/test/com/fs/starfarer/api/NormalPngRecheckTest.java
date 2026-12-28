package com.fs.starfarer.api;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.*;
import javax.imageio.ImageIO;

/** Use the actual settings object and the actual mipmap set of each native game core. */
public final class NormalPngRecheckTest {
  private static Field field(Object ticket, String name) throws Exception {
    var type = ticket == null ? StarsectorPrepatcherNormalCache.class : ticket.getClass();
    var field = type.getDeclaredField(name);
    field.setAccessible(true);
    return field;
  }

  private static Object request(Path file) throws Exception {
    Object ticket = StarsectorPrepatcherNormalCache.ticket(true);
    field(ticket, "file").set(ticket, file);
    field(ticket, "key").set(ticket, "test");
    field(ticket, "input").set(ticket, new StarsectorPrepatcherTextureSources.Pixels(3, 5, new byte[32]));
    field(ticket, "recipe").set(ticket, new byte[32]);
    return ticket;
  }

  private static void require(boolean valid, String message) {
    if (!valid) throw new AssertionError(message);
  }

  public static void main(String[] args) throws Exception {
    var ctor = Class.forName("com.fs.starfarer.settings.StarfarerSettings$1").getDeclaredConstructor();
    ctor.setAccessible(true);
    var settings = (SettingsAPI) ctor.newInstance();
    Global.setSettings(settings);
    Path png = Files.createTempFile(Path.of(args[0]), "recheck", "_normal.png");
    ImageIO.write(new BufferedImage(3, 5, BufferedImage.TYPE_4BYTE_ABGR), "png", png.toFile());
    byte[] original = Files.readAllBytes(png), changed = original.clone();
    changed[changed.length - 1]++;
    var sha = MessageDigest.getInstance("SHA-256");
    byte[] hash = sha.digest(original);
    sha.update(new byte[64]);
    byte[] receipt = sha.digest(hash);
    StarsectorPrepatcherDocuments.begin(2);
    StarsectorPrepatcherNormalCache.begin();
    var mipmaps = (Field) field(null, "mipmapField").get(null);
    var stock = (Set<?>) mipmaps.get(null);
    try {
      field(null, "entries").set(null, Map.of("test", receipt));
      var hit = StarsectorPrepatcherNormalCache.class.getDeclaredMethod("hit", request(png).getClass());
      hit.setAccessible(true);
      for (String mode : List.of("steady", "touch", "change", "set", "nested", "delete")) {
        mipmaps.set(null, stock);
        Files.write(png, original);
        Files.setLastModifiedTime(png, FileTime.fromMillis(1577836800000L));
        var time = Files.getLastModifiedTime(png);
        Object call = request(png);
        require((boolean) hit.invoke(null, call) && field(call, "stamp").get(call) != null, "first " + mode);
        field(call, "receipt").set(call, receipt);
        settings.forceMipmapsFor(png.toString(), true);
        require(stock.contains(png.toString()), "unexpected mipmap destination");
        switch (mode) {
          case "touch" -> Files.setLastModifiedTime(png, FileTime.fromMillis(time.toMillis() + 60000));
          case "change" -> Files.write(png, changed);
          case "delete" -> Files.delete(png);
          case "set", "nested" -> {
            mipmaps.set(null, new LinkedHashSet<>());
            if (mode.equals("nested")) require((boolean) hit.invoke(null, request(png)), "nested read");
            Files.setLastModifiedTime(Files.write(png, changed), time);
          }
        }
        boolean same = mode.equals("steady") || mode.equals("touch");
        require((boolean) hit.invoke(null, call) == same, mode);
        Files.setLastModifiedTime(Files.write(png, changed), time);
        require(!(boolean) hit.invoke(null, request(png)), "stamp reused by a new request");
      }
      StarsectorPrepatcherNormalCache.finish();
      require(field(null, "buffer").get(null) == null && field(null, "mipmapField").get(null) == null, "retained data");
    } finally {
      mipmaps.set(null, stock);
      stock.remove(png.toString());
      StarsectorPrepatcherDocuments.end();
      Files.deleteIfExists(png);
    }
    System.out.println("OK native normal PNG recheck, mipmap owner, nested lookup and cleanup");
  }
}
