package com.starsector.prepatcher.headless.core;

import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_int;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;

/** Keep the exact RC10 title class for mods that inspect the active screen's declared fields. */
final class TitleActions {
  private static final String TITLE = "com/fs/starfarer/title/TitleScreenState";
  private static final String ITEM = "(Lcom/fs/starfarer/title/ooOO$o$o;)V";
  private static final String DIALOG = "(Lcom/fs/starfarer/ui/oo0" + "O".repeat(253) + ";I)V";
  private static final ClassDesc OWNER = ClassDesc.of(TitleActions.class.getPackageName(), "TitleOwner");
  private static volatile boolean installed;

  static void require() {
    if (!installed) throw new IllegalStateException("Missing RC10 title handlers");
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    if (!TITLE.equals(name)) return null;
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var screen = model.thisClass().asSymbol();
    int[] count = {0, 0};
    var result = cf.transformClass(model, (b, element) -> {
      if (!(element instanceof MethodModel m)) {
        b.with(element);
        return;
      }
      var handler = m.methodName().stringValue();
      boolean dialog = handler.equals("dialogDismissed") && m.methodType().equalsString(DIALOG);
      if (!dialog && !(handler.equals("menuItemSelected") && m.methodType().equalsString(ITEM))) {
        b.with(m);
        return;
      }
      var type = dialog ? MethodTypeDesc.of(CD_boolean, screen, CD_Object, CD_int)
          : MethodTypeDesc.of(CD_boolean, screen, m.methodTypeSymbol().parameterType(0));
      b.transformMethod(m, MethodTransform.transformingCode(new CodeTransform() {
        public void atStart(CodeBuilder code) {
          code.aload(0).aload(1);
          if (dialog) code.iload(2);
          code.invokestatic(OWNER, handler, type).ifThen(CodeBuilder::return_);
          count[dialog ? 1 : 0]++;
        }

        public void accept(CodeBuilder code, CodeElement element) {
          code.with(element);
        }
      }));
    });
    if (count[0] != 1 || count[1] != 1) throw new IllegalStateException("Expected both RC10 title handlers");
    installed = true;
    return result;
  }
}
