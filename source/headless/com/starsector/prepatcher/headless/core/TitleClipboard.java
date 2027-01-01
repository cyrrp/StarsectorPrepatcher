package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.TextFieldAPI;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.StringSelection;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.function.Supplier;

/** Forward RC10's native paste request only during the gesture which triggered it. */
public final class TitleClipboard implements AutoCloseable {
  private static final int KEY_V = 47; // LWJGL 2 physical key code
  private static final ThreadLocal<TitleClipboard> current = new ThreadLocal<>();
  private final Supplier<String> read;
  private int remaining;

  public TitleClipboard(List<InputEventAPI> events, Supplier<String> read) {
    this.read = read;
    for (var event : events) {
      if (event.isLMBUpEvent()) remaining++;
      if (event.isKeyDownEvent() && event.getEventValue() == KEY_V && event.isCtrlDown()) {
        for (var owner : Global.getFocusManager().getFocusOwnerStack())
          if (owner instanceof TextFieldAPI field && field.hasFocus() && field.isHandleCtrlV()) {
            remaining++;
            break;
          }
      }
    }
    current.set(this);
  }

  // Keep the receiver of the original invokevirtual, and RC10's normal Transferable handling.
  public static Clipboard paste(Toolkit ignored) {
    var clipboard = new Clipboard("RC10");
    var context = current.get();
    if (context == null || context.remaining == 0 || !PilotControls.activeWindow()) return clipboard;
    context.remaining--;
    String data = context.read.get();
    if (data != null) clipboard.setContents(new StringSelection(data), null);
    return clipboard;
  }

  @Override
  public void close() {
    current.remove();
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    if (!"com/fs/starfarer/launcher/StarfarerLauncherUI".equals(name)) return null;
    var cf = ClassFile.of();
    var model = cf.parse(input);
    int[] bridged = {0};
    var result = cf.transformClass(model, ClassTransform.transformingMethods(
      m -> m.methodName().equalsString("return") && m.methodType().equalsString("()Ljava/lang/String;"),
      MethodTransform.transformingCode((b, e) -> {
        if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
            && i.owner().asInternalName().equals("java/awt/Toolkit")
            && i.name().equalsString("getSystemClipboard") && i.type().equalsString("()Ljava/awt/datatransfer/Clipboard;")) {
          bridged[0]++;
          b.invokestatic(TitleClipboard.class.describeConstable().orElseThrow(), "paste",
              MethodTypeDesc.ofDescriptor("(Ljava/awt/Toolkit;)Ljava/awt/datatransfer/Clipboard;"));
        } else b.with(e);
      })));
    if (bridged[0] != 1) throw new IllegalStateException("Expected one native RC10 paste operation");
    return result;
  }
}
