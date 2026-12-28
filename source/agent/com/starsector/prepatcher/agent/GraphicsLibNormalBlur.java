package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.GraphicsLibPerSpriteNormalCache.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceValue;

/** Recognizes GraphicsLib's complete RGBA-to-normal pipeline. A partial match never changes the arithmetic. */
final class GraphicsLibNormalBlur {
  private AbstractInsnNode at;
  private int width, height;

  private static final String IMAGE = "(IIIILjava/nio/ByteBuffer;[DLjava/lang/Class;Ljava/lang/Object;)Ljava/awt/image/BufferedImage;";
  private static final String VECTOR = "org/lwjgl/util/vector/Vector3f";
  private static final String IMAGE_TYPE = "java/awt/image/BufferedImage";

  record Raster(AbstractInsnNode first, AbstractInsnNode end, int result) {
    void install(MethodNode method, int state) {
      var slow = new LabelNode();
      var done = new LabelNode();
      var code = new InsnList();
      for (int v : new int[]{13, 14, 17, 18}) code.add(new VarInsnNode(ILOAD, v));
      code.add(new VarInsnNode(ALOAD, 16));
      code.add(new FieldInsnNode(GETSTATIC, TARGET, "BLUR_KERNEL", "[D"));
      code.add(new LdcInsnNode(org.objectweb.asm.Type.getObjectType(VECTOR)));
      code.add(new VarInsnNode(ALOAD, state));
      code.add(new MethodInsnNode(INVOKESTATIC, HOOK, "image", IMAGE));
      code.add(new InsnNode(DUP));
      code.add(new JumpInsnNode(IFNULL, slow));
      code.add(new VarInsnNode(ASTORE, result));
      code.add(new JumpInsnNode(GOTO, done));
      code.add(slow);
      code.add(new InsnNode(POP));
      method.instructions.insertBefore(first, code);
      method.instructions.insertBefore(end, done);
    }
  }

  Raster raster(ClassNode owner, MethodNode method, AbstractInsnNode pixels, boolean installed,
      Frame<SourceValue>[] frames, int state) {
    var sobel = requireMethod(owner, "heightMapToNormalMap", "([[D[B)V");
    if (sobel.access != (ACC_PRIVATE | ACC_STATIC) || !sobel.tryCatchBlocks.isEmpty())
      throw mismatch("unexpected normal conversion");
    reserve(sobel, 2);
    at = firstExecutable(sobel);
    slopes();
    reserve(method, 19);
    at = pixels;
    index(17);
    index(18);
    ops(IMUL, ICONST_4, IMUL);
    int size = fresh(ISTORE);
    var first = at;
    JumpInsnNode done = null;
    int fast = -1;
    if (installed) {
      for (int v : new int[]{13, 14, 17, 18}) index(v);
      ref(16);
      kernel();
      constant(org.objectweb.asm.Type.getObjectType(VECTOR));
      ref(state);
      call(HOOK, "image", IMAGE);
      ops(DUP);
      var absent = jump(IFNULL);
      fast = take(ASTORE);
      done = jump(GOTO);
      target(absent, at);
      ops(POP);
    }
    luminosity(size);
    levels();
    int temporary = matrix();
    pass(grid, temporary, true);
    pass(temporary, grid, false);
    ref(grid);
    ref(output);
    call(TARGET, "heightMapToNormalMap", "([[D[B)V");
    construct(IMAGE_TYPE, "(III)V");
    int result = fresh(ASTORE);
    ref(result);
    if (result != 37 || installed && result != fast) throw mismatch("wrong normal output slot");
    instance(IMAGE_TYPE, "getRaster", "()Ljava/awt/image/WritableRaster;");
    instance("java/awt/image/WritableRaster", "getDataBuffer", "()Ljava/awt/image/DataBuffer;");
    type(CHECKCAST, "java/awt/image/DataBufferByte");
    int buffer = fresh(ASTORE);
    ref(output);
    ops(ICONST_0);
    ref(buffer);
    instance("java/awt/image/DataBufferByte", "getData", "()[B");
    ops(ICONST_0);
    index(size);
    call("java/lang/System", "arraycopy", "(Ljava/lang/Object;ILjava/lang/Object;II)V");
    if (done != null) target(done, at);
    if (at == null || hasExternalControlFlowEntry(method, pixels, previousMeaningful(at)))
      throw mismatch("unexpected normal entry");
    int lo = method.instructions.indexOf(first), hi = method.instructions.indexOf(at);
    for (var t : method.tryCatchBlocks)
      if (method.instructions.indexOf(t.start) < hi && method.instructions.indexOf(t.end) > lo)
        throw mismatch("normal arithmetic inside catch");
    for (var n = at; n != null; n = n.getNext()) {
      int slot =
          n instanceof IincInsnNode i ? i.var : n instanceof VarInsnNode v && v.getOpcode() < ISTORE ? v.var : -1;
      if (slot < 0 || slot == result) continue;
      var frame = com.starsector.prepatcher.agent.bytecode.Flow.frameBefore(method, n, frames);
      for (var source : frame.getLocal(slot).insns) {
        int position = method.instructions.indexOf(source);
        if (position >= lo && position < hi) throw mismatch("escaped normal scratch local");
      }
    }
    return new Raster(first, at, result);
  }

  private java.util.BitSet live;
  private int limit, grid, pixel, output, mean, weight, yDiff, x, y;

  private void reserve(MethodNode method, int n) {
    limit = method.maxLocals;
    live = new java.util.BitSet();
    live.set(0, n);
  }
  private int fresh(int opcode) {
    int slot = take(opcode);
    int end = slot + (opcode == DSTORE ? 2 : 1);
    if (end > limit || live.nextSetBit(slot) >= 0 && live.nextSetBit(slot) < end)
      throw mismatch("shared normal temporary");
    live.set(slot, end);
    return slot;
  }

  private void luminosity(int size) {
    index(14);
    index(18);
    ops(ISUB);
    yDiff = fresh(ISTORE);
    ops(DCONST_0);
    mean = fresh(DSTORE);
    ops(DCONST_0);
    weight = fresh(DSTORE);
    ops(ICONST_4);
    pixel = bytes();
    index(size);
    output = bytes();
    width = 17;
    height = 18;
    grid = matrix();
    scan(13, 14, () -> {
      for (int c = 0; c < 4; c++) {
        ref(pixel);
        ops(ICONST_0 + c);
        ref(16);
        instance("java/nio/ByteBuffer", "get", "()B");
        ops(BASTORE);
      }
      index(x);
      index(width);
      var inside = jump(IF_ICMPLT);
      var skipX = jump(GOTO);
      target(inside, at);
      index(y);
      index(yDiff);
      var valid = jump(IF_ICMPGE);
      var skipY = jump(GOTO);
      target(valid, at);
      int pos = offset(true);
      ref(output);
      index(pos);
      component(pixel, 3);
      ops(BASTORE);
      unsigned(pixel, 3);
      int alpha = fresh(DSTORE);
      int[] channels = new int[3];
      for (int c = 0; c < 3; c++) {
        unsigned(pixel, c);
        number(alpha);
        ops(DMUL);
        channels[c] = fresh(DSTORE);
      }
      sourceCell();
      ops(DCONST_0, DCONST_1);
      double[] factors = {0.299, 0.587, 0.114};
      for (int c = 0; c < 3; c++) {
        constant(factors[c]);
        number(channels[c]);
        ops(DMUL);
        number(channels[c]);
        ops(DMUL);
        if (c != 0) ops(DADD);
      }
      math("sqrt");
      math("min");
      math("max");
      ops(DASTORE);
      number(mean);
      sourceCell();
      ops(DALOAD, DADD);
      store(mean);
      number(weight);
      number(alpha);
      ops(DADD);
      store(weight);
      target(skipX, at);
      target(skipY, at);
    });
  }

  private void levels() {
    average();
    ops(DCONST_1);
    int exponent = fresh(DSTORE);
    var dark = negligible(mean);
    constant(0.5);
    math("log");
    number(mean);
    math("log");
    ops(DDIV);
    store(exponent);
    target(dark, at);
    ops(DCONST_0);
    store(mean);
    scan(width, height, () -> {
      cell(grid, x, y);
      value();
      number(exponent);
      math("pow");
      ops(DASTORE);
      number(mean);
      value();
      ops(DADD);
      store(mean);
    });
    average();
    ops(DCONST_0);
    int rms = fresh(DSTORE);
    scan(width, height, () -> {
      int pos = offset(false);
      unsigned(output, pos);
      int alpha = fresh(DSTORE);
      value();
      number(mean);
      ops(DSUB);
      int diff = fresh(DSTORE);
      number(rms);
      number(diff);
      number(diff);
      ops(DMUL);
      number(alpha);
      ops(DMUL, DADD);
      store(rms);
    });
    ops(DCONST_1);
    int scale = fresh(DSTORE);
    var empty = negligible(weight);
    number(rms);
    number(weight);
    ops(DDIV);
    math("sqrt");
    store(rms);
    constant(3.0);
    math("sqrt");
    constant(6.0);
    ops(DDIV);
    number(rms);
    ops(DDIV);
    store(scale);
    target(empty, at);
    constant(0.5);
    number(mean);
    number(scale);
    ops(DMUL, DSUB);
    int bias = fresh(DSTORE);
    scan(width, height, () -> {
      int left = ratio(width, x), top = ratio(height, y);
      for (int coord : new int[]{left, top}) {
        ops(DCONST_1);
        if (coord == left) constant(1.75);
        number(coord);
        constant(0.5);
        ops(DSUB);
        math("abs");
        if (coord == left) ops(DMUL);
        ops(DSUB);
        math("sqrt");
      }
      ops(DMUL);
      int fade = fresh(DSTORE);
      cell(grid, x, y);
      value();
      number(scale);
      ops(DMUL);
      number(bias);
      ops(DADD);
      number(fade);
      ops(DMUL);
      number(fade);
      constant(0.25);
      ops(DSUB, DADD);
      constant(1.75);
      ops(DDIV, DASTORE);
    });
  }

  private void slopes() {
    ref(0);
    ops(ARRAYLENGTH);
    width = fresh(ISTORE);
    ref(0);
    ops(ICONST_0, AALOAD, ARRAYLENGTH);
    height = fresh(ISTORE);
    constant(0.133333);
    fresh(DSTORE);
    construct(VECTOR, "()V");
    int normal = fresh(ASTORE);
    scan(width, height, () -> {
      int pos = offset(false);
      int[] sample = new int[9];
      for (int i = 0; i < 9; i++) {
        if (i == 4) continue;
        ref(0);
        neighbor(x, width, i / 3 - 1);
        ops(AALOAD);
        neighbor(y, height, i % 3 - 1);
        ops(DALOAD);
        sample[i] = fresh(DSTORE);
      }
      int horizontal = derivative(sample[0], sample[1], sample[2], sample[6], sample[7], sample[8]);
      int vertical = derivative(sample[0], sample[3], sample[6], sample[2], sample[5], sample[8]);
      ref(normal);
      number(horizontal);
      ops(D2F);
      number(vertical);
      ops(D2F);
      constant(0.133333f);
      instance(VECTOR, "set", "(FFF)V");
      ref(normal);
      instance(VECTOR, "normalise", "()Lorg/lwjgl/util/vector/Vector;");
      ops(POP);
      for (int c = 0; c < 3; c++) {
        ref(1);
        index(pos);
        ops(ICONST_3 - c, IADD, ICONST_0);
        integer(255);
        constant(0.5f);
        constant(0.5f);
        ref(normal);
        if (!(at instanceof FieldInsnNode f) || f.getOpcode() != GETFIELD || !f.owner.equals(VECTOR)
            || !f.name.equals("xyz".substring(c, c + 1)) || !f.desc.equals("F"))
          throw mismatch("normal channel");
        at = nextMeaningful(at);
        ops(FMUL, FADD);
        constant(255f);
        ops(FMUL);
        call("java/lang/Math", "round", "(F)I");
        clamp("min");
        clamp("max");
        ops(I2B, BASTORE);
      }
    });
    ops(RETURN);
    if (at != null) throw mismatch("trailing normalizer");
  }

  private int derivative(int a, int b, int c, int d, int e, int f) {
    number(a);
    number(b);
    constant(2d);
    ops(DMUL, DADD);
    number(c);
    ops(DADD);
    number(d);
    ops(DSUB);
    number(e);
    constant(2d);
    ops(DMUL, DSUB);
    number(f);
    ops(DSUB);
    return fresh(DSTORE);
  }

  private void neighbor(int coord, int size, int offset) {
    if (offset == 0) {
      index(coord);
      return;
    }
    if (offset < 0) ops(ICONST_0);
    else {
      index(size);
      ops(ICONST_1, ISUB);
    }
    index(coord);
    ops(ICONST_1, offset < 0 ? ISUB : IADD);
    clamp(offset < 0 ? "max" : "min");
  }

  private void scan(int w, int h, Runnable body) {
    var scope = (java.util.BitSet) live.clone();
    index(h);
    ops(ICONST_1, ISUB);
    y = fresh(ISTORE);
    var row = at;
    index(y);
    var end = jump(IFLT);
    ops(ICONST_0);
    x = fresh(ISTORE);
    var col = at;
    index(x);
    index(w);
    var nextRow = jump(IF_ICMPGE);
    body.run();
    step(x, 1, col);
    target(nextRow, at);
    step(y, -1, row);
    target(end, at);
    live = scope;
  }

  private void component(int array, int offset) {
    ref(array);
    if (array == pixel) ops(ICONST_0 + offset);
    else index(offset);
    ops(BALOAD);
  }

  private void unsigned(int array, int channel) {
    component(array, channel);
    var positive = jump(IFGE);
    component(array, channel);
    integer(256);
    ops(IADD);
    var ready = jump(GOTO);
    target(positive, at);
    component(array, channel);
    target(ready, at);
    ops(I2D);
    constant(255d);
    ops(DDIV);
  }

  private void average() {
    var empty = negligible(weight);
    number(mean);
    number(weight);
    ops(DDIV);
    store(mean);
    target(empty, at);
  }
  private JumpInsnNode negligible(int value) {
    number(value);
    constant(1e-6);
    ops(DCMPL);
    return jump(IFLE);
  }
  private int ratio(int size, int coord) {
    index(size);
    ops(ICONST_1, ISUB);
    index(coord);
    ops(ISUB, I2D);
    index(size);
    ops(ICONST_1, ISUB, I2D, DDIV);
    return fresh(DSTORE);
  }
  private int offset(boolean padded) {
    index(x);
    index(y);
    if (padded) {
      index(yDiff);
      ops(ISUB);
    }
    index(width);
    ops(IMUL, IADD, ICONST_4, IMUL);
    return fresh(ISTORE);
  }
  private void sourceCell() {
    cell(grid, x, y);
    index(yDiff);
    ops(ISUB);
  }
  private void value() {
    cell(grid, x, y);
    ops(DALOAD);
  }
  private void ref(int slot) {
    local(ALOAD, slot);
  }
  private void number(int slot) {
    local(DLOAD, slot);
  }
  private void store(int slot) {
    local(DSTORE, slot);
  }
  private int bytes() {
    if (!(at instanceof IntInsnNode i) || i.getOpcode() != NEWARRAY || i.operand != T_BYTE)
      throw mismatch("expected byte array");
    at = nextMeaningful(at);
    return fresh(ASTORE);
  }
  private void constant(Object value) {
    if (!(at instanceof LdcInsnNode c) || !value.equals(c.cst)) throw mismatch("unexpected normal coefficient");
    at = nextMeaningful(at);
  }
  private void integer(int value) {
    if (!isIntegerLdc(at, value)) throw mismatch("wrong channel scale");
    at = nextMeaningful(at);
  }
  private void type(int opcode, String name) {
    if (!(at instanceof TypeInsnNode t) || t.getOpcode() != opcode || !t.desc.equals(name))
      throw mismatch("normal result type");
    at = nextMeaningful(at);
  }
  private void construct(String owner, String desc) {
    type(NEW, owner);
    ops(DUP);
    if (owner.equals(IMAGE_TYPE)) {
      index(17);
      index(18);
      integer(6);
    }
    invoke(INVOKESPECIAL, owner, "<init>", desc);
  }
  private void instance(String owner, String name, String desc) {
    invoke(INVOKEVIRTUAL, owner, name, desc);
  }
  private void invoke(int opcode, String owner, String name, String desc) {
    var m = asMethod(at, name);
    if (m.itf) throw mismatch("unexpected interface in normal generation");
    requireCall(m, opcode, owner, name, desc, name);
    at = nextMeaningful(at);
  }
  private void clamp(String method) {
    call("java/lang/Math", method, "(II)I");
  }
  private void math(String name) {
    call("java/lang/Math", name, switch (name) {
      case "min", "max", "pow" -> "(DD)D";
      default -> "(D)D";
    });
  }
  private void pass(int src, int dst, boolean horizontal) {
    var scope = (java.util.BitSet) live.clone();
    ops(ICONST_0);
    int x = fresh(ISTORE);
    var column = at;
    index(x);
    index(width);
    var done = jump(IF_ICMPGE);
    index(height);
    ops(ICONST_1, ISUB);
    int y = fresh(ISTORE);
    var row = at;
    index(y);
    var nextX = jump(IFLT);
    cell(dst, x, y);
    cell(src, x, y);
    ops(DALOAD);
    kernel();
    ops(ICONST_0, DALOAD, DMUL, DASTORE);
    ops(ICONST_1);
    int d = fresh(ISTORE);
    var offset = at;
    index(d);
    kernel();
    ops(ARRAYLENGTH);
    var nextY = jump(IF_ICMPGE);
    int axis = horizontal ? x : y, size = horizontal ? width : height;
    for (boolean low : new boolean[]{true, false}) {
      if (low) ops(ICONST_0);
      else {
        index(size);
        ops(ICONST_1, ISUB);
      }
      index(axis);
      index(d);
      ops(low ? ISUB : IADD);
      call("java/lang/Math", low ? "max" : "min", "(II)I");
      int neighbor = fresh(ISTORE);
      index(neighbor);
      if (!low) index(size);
      var skip = jump(low ? IFLT : IF_ICMPGE);
      cell(dst, x, y);
      ops(DUP2, DALOAD);
      cell(src, horizontal ? neighbor : x, horizontal ? y : neighbor);
      ops(DALOAD);
      kernel();
      index(d);
      ops(DALOAD, DMUL, DADD, DASTORE);
      target(skip, at);
    }
    step(d, 1, offset);
    target(nextY, at);
    step(y, -1, row);
    target(nextX, at);
    step(x, 1, column);
    target(done, at);
    live = scope;
  }

  private int matrix() {
    index(width);
    index(height);
    if (!(at instanceof MultiANewArrayInsnNode a) || !a.desc.equals("[[D") || a.dims != 2)
      throw mismatch("unexpected normal matrix");
    at = nextMeaningful(at);
    return fresh(ASTORE);
  }

  private void cell(int slot, int x, int y) {
    local(ALOAD, slot);
    index(x);
    ops(AALOAD);
    index(y);
  }
  private void index(int slot) {
    local(ILOAD, slot);
  }
  private int take(int op) {
    int slot = requireVar(at, op, "normal arithmetic").var;
    at = nextMeaningful(at);
    return slot;
  }
  private void local(int op, int slot) {
    if (take(op) != slot) throw mismatch("wrong normal arithmetic input");
  }
  private void call(String owner, String name, String desc) {
    invoke(INVOKESTATIC, owner, name, desc);
  }
  private void kernel() {
    if (!(at instanceof FieldInsnNode f) || f.getOpcode() != GETSTATIC || !TARGET.equals(f.owner)
        || !"BLUR_KERNEL".equals(f.name) || !"[D".equals(f.desc))
      throw mismatch("normal arithmetic coefficients");
    at = nextMeaningful(at);
  }
  private void ops(int... codes) {
    for (int code : codes) {
      if (at == null || at.getOpcode() != code) throw mismatch("changed normal arithmetic operation");
      at = nextMeaningful(at);
    }
  }
  private void step(int slot, int delta, AbstractInsnNode restart) {
    if (!(at instanceof IincInsnNode i) || i.var != slot || i.incr != delta) throw mismatch("changed normal direction");
    at = nextMeaningful(at);
    target(jump(GOTO), restart);
  }
  private JumpInsnNode jump(int opcode) {
    var j = requireJump(at, opcode, "normal arithmetic");
    at = nextMeaningful(at);
    return j;
  }
  private static void target(JumpInsnNode jump, AbstractInsnNode target) {
    if (nextMeaningful(jump.label) != target) throw mismatch("changed normal branch");
  }
}
