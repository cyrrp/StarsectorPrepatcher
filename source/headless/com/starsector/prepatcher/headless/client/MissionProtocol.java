package com.starsector.prepatcher.headless.client;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Ordered messages between mission widgets and the local owner. No game classes on this boundary. */
public final class MissionProtocol {
  private MissionProtocol() {}

  // MSN1, including the accepted briefing in the pilot journal.
  public static final int SELECT = 1, DEPLOY = 2, ORDERS = 3, ASK_EXIT = 4, END = 5, CONTINUE = 6, DISMISS = 7;

  // MUI1 also carries a complete HUD1 update when a command changes the paused world.
  public static final int RESERVE = 1, RESULTS = 2, MENU = 3, EXIT_DIALOG = 4, CENTER_CURSOR = 5;

  public static ByteBuffer packet(int action, int bytes) {
    return ByteBuffer.allocate(4 + bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(action);
  }

  public static ByteBuffer signal(int action) { return packet(action, 0).flip(); }
}
