package com.starsector.prepatcher.headless.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Ordered messages between mission widgets and the local owner. No game classes on this boundary. */
public final class MissionProtocol {
  private MissionProtocol() {}

  // Keep the original mission journal tags for playback. Live orders now go through RC10 widgets.
  public static final int SELECT = 1, DEPLOY = 2, ORDERS = 3, ASK_EXIT = 4, END = 5, DISMISS = 7;
  // MSN1. PASTE is used for both the owner's request and the window's reply.
  public static final int CAMPAIGN_INPUT = 9, CAMPAIGN_FLIGHT = 10, WINDOW = 12, PASTE = 13, RESUME = 14,
      PANEL_INFO = 15;

  public static ByteBuffer window(int width, int height) {
    return packet(WINDOW, 8).putInt(width).putInt(height).flip();
  }

  public static final int COMBAT_PANEL = 0x31495543; // CUI1

  // RESULTS also identifies the mission report in the journal.
  public static final int RESULTS = 2, CENTER_CURSOR = 5, NEBULA = 7, RESTART = 8, LOAD_ERROR = 9;

  public static String text(ByteBuffer data) {
    int size = data.getInt();
    if (size < 0 || size > data.remaining()) throw new IllegalArgumentException("Invalid mission text");
    byte[] bytes = new byte[size];
    data.get(bytes);
    return new String(bytes, StandardCharsets.UTF_8);
  }

  public static ByteBuffer packet(int action, int bytes) {
    return ByteBuffer.allocate(4 + bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(action);
  }

  public static ByteBuffer signal(int action) { return packet(action, 0).flip(); }

  public static ByteBuffer text(int action, String value, int trailing) {
    var bytes = value.getBytes(StandardCharsets.UTF_8);
    return packet(action, 4 + bytes.length + trailing).putInt(bytes.length).put(bytes);
  }

  // Several display frames can arrive during a synchronous save. Retain every
  // event, the last polled pointer and the reset (if any) at the head of the batch.
  static ByteBuffer appendInput(ByteBuffer earlier, ByteBuffer next) {
    int action = earlier.getInt(0);
    if (action == WINDOW && next.getInt(0) == WINDOW) return next;
    if (action != CAMPAIGN_INPUT && action != CAMPAIGN_FLIGHT) return null;
    int header = action == CAMPAIGN_INPUT ? 16 : 28;
    if (earlier.limit() < header || next.limit() < header || next.getInt(0) != action || (next.getInt(4) & 16) != 0
        || ((earlier.getInt(4) ^ next.getInt(4)) & 128) != 0) return null;
    // R picks with its own frame's polled cursor and viewport. A later flight
    // packet may replace them only after camera or pointer motion alone.
    if (action == CAMPAIGN_FLIGHT)
      for (int p = header; p < earlier.limit(); p += 24)
        if (earlier.get(p) != 2) return null; // RC10 InputEventType.MOUSE_MOVE
    int size = earlier.limit() + next.limit() - header;
    if (size > 65536) return null;
    ByteBuffer result = earlier;
    if (size > earlier.capacity()) {
      result = ByteBuffer.allocate(Math.min(65536, 2 * size)).order(ByteOrder.LITTLE_ENDIAN);
      result.put(earlier).flip();
    }
    result.put(8, next, 8, header - 8);
    return result.position(result.limit()).limit(size).put(next.position(header)).flip();
  }
}
