package com.starsector.prepatcher.headless.core;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL21.*;
import static org.lwjgl.opengl.GL30.*;

import java.nio.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * LWJGL names and values on the owner. Compilation belongs to the Vulkan consumer.
 * A packet defines the linked sources and initial uniform values on first use,
 * even when a previous packet was dropped or a program was linked during loading.
 */
public final class PanelPrograms {
  private static final AtomicInteger next = new AtomicInteger();
  private static final Map<Integer, Stage> stages = new ConcurrentHashMap<>();
  private static final Map<Integer, Program> programs = new ConcurrentHashMap<>();
  private static final class Stage {
    final int type;
    String source = "";
    boolean compiled;
    Stage(int type) { this.type = type; }
  }

  private static final class Program {
    final Map<Integer, Stage> attached = new LinkedHashMap<>();
    final Map<String, Integer> locations = new HashMap<>();
    final ArrayList<Slot> uniforms = new ArrayList<>();
    String vertex, fragment;
    byte[] vs, fs;
    boolean linked;

    void link() {
      var v = new StringBuilder();
      var f = new StringBuilder();
      linked = false;
      for (var stage : attached.values()) {
        if (!stage.compiled) return;
        if (stage.type == GL_VERTEX_SHADER) v.append(stage.source).append('\n');
        else if (stage.type == GL_FRAGMENT_SHADER) f.append(stage.source).append('\n');
        else return;
      }
      if (v.isEmpty() || f.isEmpty()) return;
      vertex = v.toString();
      fragment = f.toString();
      vs = vertex.getBytes(UTF_8);
      fs = fragment.getBytes(UTF_8);
      uniforms.clear();
      locations.clear();
      linked = true;
    }

    int location(String name) {
      if (!linked || name.isEmpty() || name.startsWith("gl_")) return -1;
      if (name.endsWith("[0]")) name = name.substring(0, name.length() - 3);
      var known = locations.get(name);
      if (known != null) return known;
      int end = 0;
      while (end < name.length() && Character.isJavaIdentifierPart(name.charAt(end))) ++end;
      var base = name.substring(0, end);
      if (base.isEmpty() || !vertex.contains(base) && !fragment.contains(base)) return -1;
      int i = uniforms.size();
      locations.put(name, i);
      uniforms.add(new Slot(name.getBytes(UTF_8)));
      return i;
    }
  }

  private static final class Slot {
    final byte[] name;
    int type;
    int[] bits;
    Slot(byte[] name) { this.name = name; }

    void write(PanelCommands panel) {
      var out = panel.reserve(13 + name.length + 4 * bits.length);
      out.put((byte) PanelOp.uniform.ordinal()).putInt(name.length).put(name).putInt(type).putInt(4 * bits.length);
      for (int v : bits) out.putInt(v);
    }
  }

  private final Map<Program, Integer> defined = new HashMap<>();
  private int count;
  private int binding;
  private Program active;

  static void clear() {
    stages.clear();
    programs.clear();
  }

  void reset() {
    defined.clear();
    count = binding = 0;
    active = null;
  }

  void prepend(PanelPrograms prefix) { count += prefix.count; }
  int binding() { return binding; }
  boolean blocked() {
    return binding != 0 && (active == null || !active.linked || !(DrawPass.current() instanceof PanelCommands));
  }

  public int glCreateShader(int type) {
    int id = next.incrementAndGet();
    stages.put(id, new Stage(type));
    return id;
  }
  public boolean glIsShader(int id) { return stages.containsKey(id); }
  public void glShaderSource(int id, CharSequence source) {
    var stage = stages.get(id);
    if (stage != null) {
      stage.source = source.toString();
      stage.compiled = false;
    }
  }
  public void glShaderSource(int id, CharSequence[] parts) { glShaderSource(id, String.join("", parts)); }
  public void glShaderSource(int id, ByteBuffer bytes) { glShaderSource(id, UTF_8.decode(bytes.duplicate())); }
  public void glCompileShader(int id) {
    var stage = stages.get(id);
    if (stage != null) {
      stage.compiled = (stage.type == GL_VERTEX_SHADER || stage.type == GL_FRAGMENT_SHADER)
          && !stage.source.isBlank();
      if (!stage.compiled) DrawPass.unsupported("empty or unsupported GLSL stage " + stage.type);
    }
  }
  public void glDeleteShader(int id) { stages.remove(id); }
  public int glCreateProgram() {
    int id = next.incrementAndGet();
    programs.put(id, new Program());
    return id;
  }
  public boolean glIsProgram(int id) { return programs.containsKey(id); }
  public void glAttachShader(int id, int shader) {
    var program = programs.get(id);
    var stage = stages.get(shader);
    if (program != null && stage != null) program.attached.put(shader, stage);
  }
  public void glDetachShader(int id, int shader) {
    var p = programs.get(id);
    if (p != null) p.attached.remove(shader);
  }
  public void glLinkProgram(int id) {
    var p = programs.get(id);
    if (p == null) return;
    p.link();
    defined.remove(p);
    if (binding == id) glUseProgram(id);
  }
  public void glValidateProgram(int id) {}
  public void glDeleteProgram(int id) { programs.remove(id); }
  public void glDeleteObject(int id) {
    glDeleteProgram(id);
    glDeleteShader(id);
  }

  public void glUseProgram(int id) {
    binding = id;
    active = programs.get(id);
    if (id != 0 && (active == null || !active.linked)) {
      DrawPass.unsupported("glUseProgram without a linked vertex/fragment pair");
      return;
    }
    if (!(DrawPass.current() instanceof PanelCommands panel)) return;
    if (active == null) {
      panel.reserve(5).put((byte) PanelOp.program.ordinal()).putInt(0);
      return;
    }
    Integer key = defined.get(active);
    if (key == null) {
      defined.put(active, ++count);
      var v = active.vs;
      var f = active.fs;
      panel.reserve(13 + v.length + f.length).put((byte) PanelOp.program.ordinal()).putInt(count)
          .putInt(v.length).put(v).putInt(f.length).put(f);
      for (var value : active.uniforms) if (value.bits != null) value.write(panel);
    } else panel.reserve(5).put((byte) PanelOp.program.ordinal()).putInt(key);
  }

  // The recorder can only report acceptance of source for deferred compilation.
  // The actual compiler log and failed draw stay on the client.
  public int glGetShaderi(int id, int key) {
    var s = stages.get(id);
    if (s == null) return 0;
    return switch (key) {
      case GL_SHADER_TYPE -> s.type;
      case GL_COMPILE_STATUS -> s.compiled ? GL_TRUE : GL_FALSE;
      case GL_SHADER_SOURCE_LENGTH -> s.source.getBytes(UTF_8).length + 1;
      default -> 0;
    };
  }
  public int glGetProgrami(int id, int key) {
    var p = programs.get(id);
    if (p == null) return 0;
    return switch (key) {
      case GL_LINK_STATUS, GL_VALIDATE_STATUS -> p.linked ? GL_TRUE : GL_FALSE;
      case GL_ATTACHED_SHADERS -> p.attached.size();
      default -> 0;
    };
  }
  public int glGetShader(int id, int key) { return glGetShaderi(id, key); }
  public int glGetProgram(int id, int key) { return glGetProgrami(id, key); }
  public int glGetObjectParameteri(int id, int key) {
    return glIsShader(id) ? glGetShaderi(id, key) : glGetProgrami(id, key);
  }
  public void glGetShader(int id, int key, IntBuffer out) { out.put(out.position(), glGetShaderi(id, key)); }
  public void glGetProgram(int id, int key, IntBuffer out) { out.put(out.position(), glGetProgrami(id, key)); }
  public void glGetObjectParameter(int id, int key, IntBuffer out) {
    out.put(out.position(), glGetObjectParameteri(id, key));
  }
  public String glGetShaderInfoLog(int id, int max) { return ""; }
  public String glGetProgramInfoLog(int id, int max) { return ""; }
  public String glGetInfoLog(int id, int max) { return ""; }
  public void glGetInfoLog(int id, IntBuffer length, ByteBuffer log) {
    if (length != null) length.put(length.position(), 0);
    if (log.hasRemaining()) log.put(log.position(), (byte) 0);
  }
  public void glGetProgramInfoLog(int id, IntBuffer n, ByteBuffer log) { glGetInfoLog(id, n, log); }
  public void glGetShaderInfoLog(int id, IntBuffer n, ByteBuffer log) { glGetInfoLog(id, n, log); }

  /** Retain pixel-valued scalar settings when the backing surface changes size. */
  public static void scale(int id, String name, float ratio) {
    var p = programs.get(id);
    if (p == null) return;
    var index = p.locations.get(name);
    if (index == null) return;
    var slot = p.uniforms.get(index);
    if (slot.type == GL_FLOAT && slot.bits != null && slot.bits.length == 1)
      slot.bits[0] = bits(Float.intBitsToFloat(slot.bits[0]) * ratio);
  }

  public int glGetUniformLocation(int id, CharSequence name) {
    var p = programs.get(id);
    return p == null ? -1 : p.location(name.toString());
  }
  public int glGetUniformLocation(int id, ByteBuffer bytes) {
    var name = bytes.duplicate();
    for (int i = name.position(); i < name.limit(); ++i)
      if (name.get(i) == 0) { name.limit(i); break; }
    return glGetUniformLocation(id, UTF_8.decode(name));
  }

  private void set(int location, int type, int... bits) {
    if (location < 0 || active == null || location >= active.uniforms.size() || bits.length == 0) return;
    var slot = active.uniforms.get(location);
    slot.type = type;
    slot.bits = bits;
    if (DrawPass.current() instanceof PanelCommands panel) slot.write(panel);
  }
  private static int bits(float x) { return Float.floatToRawIntBits(x); }
  // A bulk update and writes to individual elements alias. Keep one current value
  // per element so a new packet never replays stale elements in location order.
  private record Batch(int stride, int[] bits) {}
  private void set(int location, int type, Batch batch) {
    var bits = batch.bits;
    if (bits.length <= batch.stride) {
      set(location, type, bits);
      return;
    }
    if (location < 0 || active == null || location >= active.uniforms.size()) return;
    String base = new String(active.uniforms.get(location).name, UTF_8);
    int bracket = base.lastIndexOf('['), start = 0;
    if (bracket > 0 && base.endsWith("]")) {
      try { start = Integer.parseInt(base, bracket + 1, base.length() - 1, 10); }
      catch (NumberFormatException ignored) { return; }
      base = base.substring(0, bracket);
    }
    for (int i = 0; i < bits.length; i += batch.stride) {
      int slot = i == 0 ? location : active.location(base + "[" + (start + i / batch.stride) + "]");
      set(slot, type, Arrays.copyOfRange(bits, i, i + batch.stride));
    }
  }

  private static Batch values(Buffer data, int cols, int rows, boolean transpose) {
    int n = cols * rows;
    var out = new int[data.remaining() / n * n];
    for (int i = 0; i < out.length; i++) {
      int src = data.position() + (transpose ? i / n * n + i % rows * cols + i % n / rows : i);
      out[i] = data instanceof FloatBuffer f ? bits(f.get(src)) : ((IntBuffer) data).get(src);
    }
    return new Batch(n, out);
  }
  public void glUniform1f(int i, float x) { set(i, GL_FLOAT, bits(x)); }
  public void glUniform2f(int i, float x, float y) { set(i, GL_FLOAT_VEC2, bits(x), bits(y)); }
  public void glUniform3f(int i, float x, float y, float z) { set(i, GL_FLOAT_VEC3, bits(x), bits(y), bits(z)); }
  public void glUniform4f(int i, float x, float y, float z, float w) { set(i, GL_FLOAT_VEC4, bits(x), bits(y), bits(z), bits(w)); }
  public void glUniform1(int i, FloatBuffer v) { set(i, GL_FLOAT, values(v, 1, 1, false)); }
  public void glUniform2(int i, FloatBuffer v) { set(i, GL_FLOAT_VEC2, values(v, 1, 2, false)); }
  public void glUniform3(int i, FloatBuffer v) { set(i, GL_FLOAT_VEC3, values(v, 1, 3, false)); }
  public void glUniform4(int i, FloatBuffer v) { set(i, GL_FLOAT_VEC4, values(v, 1, 4, false)); }
  public void glUniform1i(int i, int x) { set(i, GL_INT, x); }
  public void glUniform2i(int i, int x, int y) { set(i, GL_INT_VEC2, x, y); }
  public void glUniform3i(int i, int x, int y, int z) { set(i, GL_INT_VEC3, x, y, z); }
  public void glUniform4i(int i, int x, int y, int z, int w) { set(i, GL_INT_VEC4, x, y, z, w); }
  public void glUniform1(int i, IntBuffer v) { set(i, GL_INT, values(v, 1, 1, false)); }
  public void glUniform2(int i, IntBuffer v) { set(i, GL_INT_VEC2, values(v, 1, 2, false)); }
  public void glUniform3(int i, IntBuffer v) { set(i, GL_INT_VEC3, values(v, 1, 3, false)); }
  public void glUniform4(int i, IntBuffer v) { set(i, GL_INT_VEC4, values(v, 1, 4, false)); }
  public void glUniform1ui(int i, int x) { set(i, GL_UNSIGNED_INT, x); }
  public void glUniform2ui(int i, int x, int y) { set(i, GL_UNSIGNED_INT_VEC2, x, y); }
  public void glUniform3ui(int i, int x, int y, int z) { set(i, GL_UNSIGNED_INT_VEC3, x, y, z); }
  public void glUniform4ui(int i, int x, int y, int z, int w) { set(i, GL_UNSIGNED_INT_VEC4, x, y, z, w); }
  public void glUniform1u(int i, IntBuffer v) { set(i, GL_UNSIGNED_INT, values(v, 1, 1, false)); }
  public void glUniform2u(int i, IntBuffer v) { set(i, GL_UNSIGNED_INT_VEC2, values(v, 1, 2, false)); }
  public void glUniform3u(int i, IntBuffer v) { set(i, GL_UNSIGNED_INT_VEC3, values(v, 1, 3, false)); }
  public void glUniform4u(int i, IntBuffer v) { set(i, GL_UNSIGNED_INT_VEC4, values(v, 1, 4, false)); }
  public void glUniformMatrix2(int i, boolean transpose, FloatBuffer v) {
    set(i, GL_FLOAT_MAT2, values(v, 2, 2, transpose));
  }
  public void glUniformMatrix2x3(int i, boolean transpose, FloatBuffer v) {
    set(i, GL_FLOAT_MAT2x3, values(v, 2, 3, transpose));
  }
  public void glUniformMatrix2x4(int i, boolean transpose, FloatBuffer v) {
    set(i, GL_FLOAT_MAT2x4, values(v, 2, 4, transpose));
  }
  public void glUniformMatrix3x2(int i, boolean transpose, FloatBuffer v) {
    set(i, GL_FLOAT_MAT3x2, values(v, 3, 2, transpose));
  }
  public void glUniformMatrix3(int i, boolean transpose, FloatBuffer v) {
    set(i, GL_FLOAT_MAT3, values(v, 3, 3, transpose));
  }
  public void glUniformMatrix3x4(int i, boolean transpose, FloatBuffer v) {
    set(i, GL_FLOAT_MAT3x4, values(v, 3, 4, transpose));
  }
  public void glUniformMatrix4x2(int i, boolean transpose, FloatBuffer v) {
    set(i, GL_FLOAT_MAT4x2, values(v, 4, 2, transpose));
  }
  public void glUniformMatrix4x3(int i, boolean transpose, FloatBuffer v) {
    set(i, GL_FLOAT_MAT4x3, values(v, 4, 3, transpose));
  }
  public void glUniformMatrix4(int i, boolean transpose, FloatBuffer v) {
    set(i, GL_FLOAT_MAT4, values(v, 4, 4, transpose));
  }
}
