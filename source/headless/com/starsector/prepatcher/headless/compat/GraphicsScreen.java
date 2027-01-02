package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.GameResources;
import com.starsector.prepatcher.headless.core.PanelPrograms;
import com.starsector.prepatcher.headless.core.PanelTargets;
import java.lang.reflect.Field;
import java.util.List;

/** GraphicsLib fixes the screen quad, UVs and scratch surfaces at init. Update them
 * together on the WINDOW boundary without destroying active lights and distortions. */
final class GraphicsScreen {
  static void watch(ClassLoader loader) {
    GameResources.onResize((w, h) -> resize(loader.loadClass(ModDevices.SHADERS.replace('/', '.')), w, h));
  }

  private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
    var f = type.getDeclaredField(name);
    f.setAccessible(true);
    return f;
  }

  private static int id(Object shader, String name) throws ReflectiveOperationException {
    return field(shader.getClass(), name).getInt(shader);
  }

  private static int extent(int n) { return Integer.highestOneBit(Math.max(1024, n) - 1) << 1; }

  private static void resize(Class<?> lib, int w, int h) throws ReflectiveOperationException {
    if (!field(lib, "initialized").getBoolean(null)) return;
    int x = extent(w), y = extent(h);
    int priorHeight = field(lib, "RTTSizeY").getInt(null);
    field(lib, "displayWidth").setInt(null, w);
    field(lib, "displayHeight").setInt(null, h);
    field(lib, "RTTSizeX").setInt(null, x);
    field(lib, "RTTSizeY").setInt(null, y);
    field(lib, "texCXRatio").setDouble(null, (x - w) / (double) x);
    field(lib, "texCYRatio").setDouble(null, (y - h) / (double) y);
    field(lib, "squareTrans").setFloat(null, x / (float) y);
    for (var name : List.of("screenTex", "foregroundBufferTex", "auxiliaryBufferTex"))
      PanelTargets.resize(field(lib, name).getInt(null), x, y);

    var values = new PanelPrograms();
    float u = w / (float) x, v = h / (float) y;
    for (var s : (List<?>) field(lib, "shaders").get(null)) {
      switch (s.getClass().getName()) {
        case "org.dark.shaders.distortion.DistortionShader" -> {
          int program = id(s, "program");
          if (program == 0) continue;
          values.glUseProgram(program);
          values.glUniform4f(values.glGetUniformLocation(program, "screen"), x, y, u, v);
        }
        case "org.dark.shaders.light.LightShader", "org.dark.shaders.lens.LensShader" -> {
          int program = id(s, "program");
          if (program != 0) {
            values.glUseProgram(program);
            values.glUniform1f(values.glGetUniformLocation(program, "trans"), x / (float) y);
          }
          if (s.getClass().getName().equals("org.dark.shaders.lens.LensShader")) continue;
          PanelTargets.resize(id(s, "normalTex"), x, y);
          PanelTargets.resize(id(s, "hdrTex"), x, y);
          if (!field(s.getClass(), "bloomEnabled").getBoolean(s)) continue;
          var settings = lib.getClassLoader().loadClass("org.dark.shaders.util.GraphicsLibSettings");
          int mips = (int) settings.getMethod("bloomMips").invoke(null);
          int divisor = 1 << (mips - 1);
          PanelTargets.resize(id(s, "hdrTex2"), x / divisor, y / divisor);
          PanelTargets.resize(id(s, "hdrTex3"), x / divisor, y / divisor);
          int horizontal = id(s, "programBloom1"), vertical = id(s, "programBloom2");
          values.glUseProgram(horizontal);
          values.glUniform2f(values.glGetUniformLocation(horizontal, "screen"), x / divisor, u);
          values.glUseProgram(vertical);
          values.glUniform2f(values.glGetUniformLocation(vertical, "screen"), y / divisor, v);
        }
        case "org.dark.shaders.post.PostProcessShader" -> {
          for (int p : new int[]{id(s, "programPre"), id(s, "programPost")}) {
            PanelPrograms.scale(p, "scanint", priorHeight / (float) y);
            PanelPrograms.scale(p, "scanwidth", priorHeight / (float) y);
          }
        }
      }
    }
  }
}
