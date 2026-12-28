package com.fs.starfarer.api;

import static com.fs.starfarer.api.StarsectorPrepatcherDocuments.sources;
import com.fs.graphics.Texture;
import com.starsector.prepatcher.agent.NormalTextureCapture;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.*;

/** One startup. Never resolve a deferred sprite or use a GL id as an identity. */
public final class StarsectorPrepatcherTextureSources {
  private final Map<Object, Pixels> inputs = Collections.synchronizedMap(new IdentityHashMap<>());
  private final Map<Object, Deferred> deferred = Collections.synchronizedMap(new IdentityHashMap<>());
  private Method lookup;
  private boolean triedLookup, triedBridge;
  private volatile boolean sealed;
  private Bridge bridge;

  // Discover the optional API only after the game has passed us a live FR data object.
  private record Bridge(Method capture, Method matches, Method pending, Method content, Method observe, Method uploaded,
      Method decoder) {
    Bridge(Class<?> type) throws ReflectiveOperationException {
      this(type.getMethod("capture", Object.class, int.class),
          type.getMethod("matches", int.class, int.class, int.class, int.class, int.class), type.getMethod("pending"),
          type.getMethod("content", byte[].class), type.getMethod("observe"), type.getMethod("uploaded"),
          type.getMethod("decoder"));
      if (capture.getReturnType() != type || matches.getReturnType() != boolean.class
          || pending.getReturnType() != boolean.class || content.getReturnType() != byte[].class
          || observe.getReturnType() != void.class || uploaded.getReturnType() != byte[].class
          || decoder.getReturnType() != String.class)
        throw new NoSuchMethodException("FR deferred texture API");
    }
  }

  private synchronized Bridge bridge(Object carrier) throws ReflectiveOperationException {
    if (!triedBridge) {
      triedBridge = true;
      if (!carrier.getClass().getName().equals("com.genir.renderer.overrides.loading.textures.TextureData"))
        return null;
      try {
        Class<?> type =
            Class.forName("com.genir.renderer.bridge.context.DeferredDDS", false, carrier.getClass().getClassLoader());
        if (type.getClassLoader() == carrier.getClass().getClassLoader()) bridge = new Bridge(type);
      } catch (ClassNotFoundException older) {
        // Unmodified FR has no access to the pending callback.
      }
    }
    return bridge;
  }

  record Deferred(Texture texture, Object upload, Bridge bridge) {
    boolean matches(Texture t) throws Exception {
      if (t != texture || t.isDeferred()) return false;
      int w = t.getImageWidth(), h = t.getImageHeight();
      return (Boolean) bridge.matches.invoke(upload, t.getTextureID(), w, h, Math.round(w / t.getWidth()),
          Math.round(h / t.getHeight()));
    }
    boolean pending() throws Exception {
      return (Boolean) bridge.pending.invoke(upload);
    }
    void observe() throws Exception {
      bridge.observe.invoke(upload);
    }
    byte[] content(byte[] buffer) throws Exception {
      return (byte[]) bridge.content.invoke(upload, buffer);
    }
    byte[] uploaded() throws Exception {
      return (byte[]) bridge.uploaded.invoke(upload);
    }
    String decoder() throws Exception {
      return (String) bridge.decoder.invoke(null);
    }
  }

  Deferred deferred(Texture t) throws Exception {
    var dds = deferred.get(t);
    return dds != null && dds.matches(t) ? dds : null;
  }

  // Images loaded by GraphicsLib itself must not extend the snapshot.
  void seal() {
    sealed = true;
  }

  record Pixels(int width, int height, byte[] hash) {
  }

  // GraphicsLib walks the first h rows and the first w samples in each row.
  static Pixels pixels(ByteBuffer bytes, int w, int h, int tw, int th, int channels) throws NoSuchAlgorithmException {
    if (w < 1 || h < 1 || tw < w || th < h || channels < 3 || channels > 4
        || Math.multiplyExact(Math.multiplyExact(tw, th), channels) != bytes.remaining())
      return null;
    var hash = MessageDigest.getInstance("SHA-256");
    hash.update(ByteBuffer.allocate(8).putInt(w).putInt(h).array());
    var data = bytes.duplicate();
    if (channels == 4 && w == tw) {
      data.limit(data.position() + h * w * 4);
      hash.update(data);
    } else {
      var row = new byte[4 * w];
      int offset = data.position();
      for (int y = 0; y < h; y++, offset += tw * channels) {
        data.position(offset);
        if (channels == 4) data.get(row);
        else for (int i = 0; i < row.length; i += 4) {
          data.get(row, i, 3);
          row[i + 3] = -1;
        }
        hash.update(row);
      }
    }
    return new Pixels(w, h, hash.digest());
  }

  public static void decoded(Object carrier, ByteBuffer buffer, int w, int h, boolean alpha) {
    var session = sources();
    if (session == null || session.sealed) return;
    try {
      session.inputs.put(carrier, pixels(buffer, w, h, w, h, alpha ? 4 : 3));
    } catch (Exception | LinkageError failure) {
      session.inputs.remove(carrier);
      StarsectorPrepatcherNormalCache.warn(failure);
    }
  }

  public static void commit(Object texture, Object carrier) {
    var session = sources();
    if (session == null) return;
    session.deferred.remove(texture);
    var pixels = session.inputs.remove(carrier);
    if (!session.sealed && pixels != null) session.inputs.put(texture, pixels);
    else {
      session.inputs.remove(texture);
      if (!session.sealed && texture instanceof Texture t && !t.isDeferred()) try {
        var bridge = session.bridge(carrier);
        if (bridge == null) return;
        var upload = bridge.capture.invoke(null, carrier, t.getTextureID());
        if (upload != null) session.deferred.put(texture, new Deferred(t, upload, bridge));
      } catch (Exception | LinkageError failure) {
        StarsectorPrepatcherNormalCache.warn(failure);
      }
    }
  }

  public static void capture(Object value, ByteBuffer buffer) {
    var session = sources();
    if (session == null) return;
    session.inputs.remove(value);
    session.deferred.remove(value);
    if (session.sealed) return;
    try {
      var t = (Texture) value;
      int w = t.getImageWidth(), h = t.getImageHeight();
      int tw = Math.round(w / t.getWidth()), th = Math.round(h / t.getHeight());
      int channels = buffer.remaining() / Math.multiplyExact(tw, th);
      session.inputs.put(t, pixels(buffer, w, h, tw, th, channels));
    } catch (Exception | LinkageError failure) {
      StarsectorPrepatcherNormalCache.warn(failure);
    }
  }

  Texture find(String path) throws Exception {
    if (!triedLookup) {
      triedLookup = true;
      lookup = NormalTextureCapture.lookup(Global.class.getClassLoader());
    }
    return lookup == null ? null : (Texture) lookup.invoke(null, path);
  }

  Pixels snapshot(Texture t) {
    var pixels = inputs.get(t);
    if (pixels == null || t.isDeferred() || pixels.width != t.getImageWidth() || pixels.height != t.getImageHeight())
      return null;
    return pixels;
  }
}
