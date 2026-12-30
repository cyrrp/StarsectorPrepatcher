package org.lwjgl.opengl;
public final class Display {
  public static void setVSyncEnabled(boolean v) {
    probe.Counts.hit("Display.setVSyncEnabled");
  }
  public static boolean isCloseRequested() {
    probe.Counts.hit("Display.isCloseRequested");
    return false;
  }
  public static int getWidth() {
    probe.Counts.hit("Display.getWidth");
    return 1024;
  }
  public static int getHeight() {
    probe.Counts.hit("Display.getHeight");
    return 768;
  }
  public static float getPixelScaleFactor() {
    probe.Counts.hit("Display.getPixelScaleFactor");
    return 1f;
  }
  public static void update() {
    probe.Counts.hit("Display.update");
  }
  public static void makeCurrent() {
    probe.Counts.hit("Display.makeCurrent");
  }
  public static boolean isCurrent() {
    probe.Counts.hit("Display.isCurrent");
    return false;
  }
  public static Drawable getDrawable() {
    probe.Counts.hit("Display.getDrawable");
    return null;
  }
  public static void destroy() {
    probe.Counts.hit("Display.destroy");
  }
  public static void update(boolean process) {
    probe.Counts.hit("Display.update");
  }
  public static boolean isCreated() {
    probe.Counts.hit("Display.isCreated");
    return false;
  }
  public static boolean isActive() {
    probe.Counts.hit("Display.isActive");
    return true;
  }
  public static boolean isVisible() {
    probe.Counts.hit("Display.isVisible");
    return true;
  }
  public static boolean isFullscreen() {
    probe.Counts.hit("Display.isFullscreen");
    return false;
  }
  public static void processMessages() {
    probe.Counts.hit("Display.processMessages");
  }
  public static int getX() {
    probe.Counts.hit("Display.getX");
    return 0;
  }
  public static int getY() {
    probe.Counts.hit("Display.getY");
    return 0;
  }
}
