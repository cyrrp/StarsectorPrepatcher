import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.ArrayList;
import java.util.List;

/** Each comparison keeps its own loader and static state. Inspect calls in bytecode order, including duplicates. */
abstract class WorldLoader extends ClassLoader {
  final byte[] bytes(String name) throws IOException {
    try (var file = getResourceAsStream(name + ".class")) {
      if (file == null) throw new AssertionError(name);
      return file.readAllBytes();
    }
  }

  final byte[] unchanged(String name) throws IOException {
    var source = bytes(name);
    if (CampaignRandomCalls.apply(this, name, source) != null) throw new AssertionError(name);
    return source;
  }

  final byte[] routed(String name) throws IOException {
    return routed(name, bytes(name));
  }

  final byte[] routed(String name, byte[] source) {
    var out = CampaignRandomCalls.apply(this, name, source);
    if (out == null || !ClassFile.of().verify(out).isEmpty() || CampaignRandomCalls.apply(this, name, out) != null)
      throw new AssertionError(name);
    return out;
  }

  final Class<?> define(byte[] code) {
    return defineClass(null, code, 0, code.length);
  }

  record Site(String method, String descriptor, String target) {
    String key() {
      return method + "/" + target;
    }
  }

  static List<Site> randomCalls(ClassModel model) {
    var sites = new ArrayList<Site>();
    for (var m : model.methods()) if (m.code().isPresent()) for (var op : m.code().get())
      if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom"))
        sites.add(new Site(m.methodName().stringValue(), m.methodType().stringValue(), i.name().stringValue()));
    return sites;
  }
}
