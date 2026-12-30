package org.lwjgl.input;
import probe.HeldInput;
public final class Keyboard {
  public static boolean isKeyDown(int key) {
    probe.Counts.hit("Keyboard.isKeyDown");
    return HeldInput.keyDown(key);
  }
  public static boolean next() {
    probe.Counts.hit("Keyboard.next");
    return false;
  }
  public static void poll() {
    probe.Counts.hit("Keyboard.poll");
  }
  public static boolean isCreated() {
    probe.Counts.hit("Keyboard.isCreated");
    return true;
  }
  public static String getKeyName(int k) {
    probe.Counts.hit("Keyboard.getKeyName");
    return HeldInput.keyName(k);
  }
  public static int getKeyCount() {
    probe.Counts.hit("Keyboard.getKeyCount");
    return HeldInput.keyCount();
  }
  public static int getEventKey() {
    probe.Counts.hit("Keyboard.getEventKey");
    return 0;
  }
  public static char getEventCharacter() {
    probe.Counts.hit("Keyboard.getEventCharacter");
    return 0;
  }
  public static boolean getEventKeyState() {
    probe.Counts.hit("Keyboard.getEventKeyState");
    return false;
  }
  public static boolean isRepeatEvent() {
    probe.Counts.hit("Keyboard.isRepeatEvent");
    return false;
  }
  public static long getEventNanoseconds() {
    probe.Counts.hit("Keyboard.getEventNanoseconds");
    return 0L;
  }
  public static boolean areRepeatEventsEnabled() {
    probe.Counts.hit("Keyboard.areRepeatEventsEnabled");
    return false;
  }
  public static int getKeyIndex(String name) {
    probe.Counts.hit("Keyboard.getKeyIndex");
    return HeldInput.keyIndex(name);
  }
  public static void enableRepeatEvents(boolean b) {
    probe.Counts.hit("Keyboard.enableRepeatEvents");
  }
}
