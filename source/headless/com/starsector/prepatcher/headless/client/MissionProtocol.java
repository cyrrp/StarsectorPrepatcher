package com.starsector.prepatcher.headless.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Ordered messages between mission widgets and the local owner. No game classes on this boundary. */
public final class MissionProtocol {
  private MissionProtocol() {}

  // MSN1, including the accepted briefing in the pilot journal.
  public static final int SELECT = 1, DEPLOY = 2, ORDERS = 3, ASK_EXIT = 4, END = 5, CONTINUE = 6, DISMISS = 7,
      NEW_GAME = 8, CAMPAIGN_INPUT = 9;

  // MUI1. Ordered notifications and dialog responses from the mission owner.
  public static final int RESERVE = 1, RESULTS = 2, MENU = 3, EXIT_DIALOG = 4, CENTER_CURSOR = 5, MESSAGES = 6,
      NEBULA = 7;

  public enum Part { TEXT, COLOR, MEMBER, UNIT, OBJECTIVE }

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
}
