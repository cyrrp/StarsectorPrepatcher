package org.lwjgl.input;
import probe.HeldInput;
public final class Mouse {
  public static boolean isButtonDown(int key) {
    probe.Counts.hit("Mouse.isButtonDown");
    return HeldInput.buttonDown(key);
  }
  public static int getX() {
    probe.Counts.hit("Mouse.getX");
    return HeldInput.x();
  }
  public static int getY() {
    probe.Counts.hit("Mouse.getY");
    return HeldInput.y();
  }
  public static boolean next() {
    probe.Counts.hit("Mouse.next");
    return false;
  }
  public static void setCursorPosition(int x, int y) {
    probe.Counts.hit("Mouse.setCursorPosition");
  }
  public static void poll() {
    probe.Counts.hit("Mouse.poll");
  }
  public static int getDX() {
    probe.Counts.hit("Mouse.getDX");
    return 0;
  }
  public static int getDY() {
    probe.Counts.hit("Mouse.getDY");
    return 0;
  }
  public static int getDWheel() {
    probe.Counts.hit("Mouse.getDWheel");
    return 0;
  }
  public static boolean isCreated() {
    probe.Counts.hit("Mouse.isCreated");
    return true;
  }
  public static boolean isInsideWindow() {
    probe.Counts.hit("Mouse.isInsideWindow");
    return true;
  }
  public static boolean isGrabbed() {
    probe.Counts.hit("Mouse.isGrabbed");
    return false;
  }
  public static boolean hasWheel() {
    probe.Counts.hit("Mouse.hasWheel");
    return true;
  }
  public static Cursor setNativeCursor(Cursor c) {
    probe.Counts.hit("Mouse.setNativeCursor");
    return null;
  }
  public static Cursor getNativeCursor() {
    probe.Counts.hit("Mouse.getNativeCursor");
    return null;
  }
  public static int getEventX() {
    probe.Counts.hit("Mouse.getEventX");
    return HeldInput.CENTER_X;
  }
  public static int getEventY() {
    probe.Counts.hit("Mouse.getEventY");
    return HeldInput.CENTER_Y;
  }
  public static int getEventButton() {
    probe.Counts.hit("Mouse.getEventButton");
    return -1;
  }
  public static boolean getEventButtonState() {
    probe.Counts.hit("Mouse.getEventButtonState");
    return false;
  }
  public static int getEventDX() {
    probe.Counts.hit("Mouse.getEventDX");
    return 0;
  }
  public static int getEventDY() {
    probe.Counts.hit("Mouse.getEventDY");
    return 0;
  }
  public static int getEventDWheel() {
    probe.Counts.hit("Mouse.getEventDWheel");
    return 0;
  }
  public static long getEventNanoseconds() {
    probe.Counts.hit("Mouse.getEventNanoseconds");
    return 0L;
  }
  public static int getButtonCount() {
    probe.Counts.hit("Mouse.getButtonCount");
    return HeldInput.BUTTON_COUNT;
  }
  public static void setGrabbed(boolean b) {
    probe.Counts.hit("Mouse.setGrabbed");
  }
}
