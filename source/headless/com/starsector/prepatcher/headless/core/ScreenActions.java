package com.starsector.prepatcher.headless.core;

import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_boolean;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.util.List;

/** Keep the exact RC10 screen classes for mods that inspect the current state's declared fields. */
final class ScreenActions {
  private record Handler(String name, String descriptor) {}
  private static final Handler DIALOG =
      new Handler("dialogDismissed", "(Lcom/fs/starfarer/ui/oo0" + "O".repeat(253) + ";I)V");
  static final ScreenActions TITLE = new ScreenActions("com/fs/starfarer/title/TitleScreenState", "TitleOwner",
      new Handler("menuItemSelected", "(Lcom/fs/starfarer/title/ooOO$o$o;)V"), DIALOG);
  static final ScreenActions CAMPAIGN = new ScreenActions(CampaignDevice.STATE, "PlayerCampaign",
      new Handler("quickLoad", "()V"), DIALOG,
      new Handler("startBattle", "(Lcom/fs/starfarer/api/combat/BattleCreationContext;)V"));

  private final String state;
  private final ClassDesc owner;
  private final List<Handler> handlers;
  private volatile ClassLoader installed;

  private ScreenActions(String state, String owner, Handler... handlers) {
    this.state = state;
    this.owner = ClassDesc.of(ScreenActions.class.getPackageName(), owner);
    this.handlers = List.of(handlers);
  }

  void require(Class<?> screen) {
    if (installed == null || installed != screen.getClassLoader() || !state.equals(screen.getName().replace('.', '/')))
      throw new IllegalStateException("Missing RC10 handlers for " + state);
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    if (TITLE.state.equals(name)) return TITLE.install(loader, input);
    if (CAMPAIGN.state.equals(name)) return CAMPAIGN.install(loader, input);
    return null;
  }

  private byte[] install(ClassLoader loader, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    var screen = model.thisClass().asSymbol();
    var missing = new java.util.ArrayList<>(handlers);
    var result = cf.transformClass(model, (b, element) -> {
      if (!(element instanceof MethodModel m)
          || !missing.remove(new Handler(m.methodName().stringValue(), m.methodType().stringValue()))) {
        b.with(element);
        return;
      }
      var name = m.methodName().stringValue();
      var type = m.methodTypeSymbol().insertParameterTypes(0, screen).changeReturnType(CD_boolean);
      // Avoid spelling the 256-character dialog type in both owners.
      var call = name.equals(DIALOG.name()) ? type.changeParameterType(1, CD_Object) : type;
      b.transformMethod(m, MethodTransform.transformingCode(new CodeTransform() {
        public void atStart(CodeBuilder code) {
          code.aload(0);
          for (int i = 0; i < m.methodTypeSymbol().parameterCount(); i++)
            code.loadLocal(TypeKind.from(m.methodTypeSymbol().parameterType(i)), code.parameterSlot(i));
          code.invokestatic(owner, name, call).ifThen(CodeBuilder::return_);
        }

        public void accept(CodeBuilder code, CodeElement element) {
          code.with(element);
        }
      }));
    });
    if (!missing.isEmpty()) throw new IllegalStateException("Missing " + state + " handlers: " + missing);
    installed = loader;
    return result;
  }
}
