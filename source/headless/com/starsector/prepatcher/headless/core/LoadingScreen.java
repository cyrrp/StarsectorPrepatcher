package com.starsector.prepatcher.headless.core;

import com.fs.graphics.Sprite;
import com.fs.starfarer.loading.ResourceLoaderState;
import com.starsector.prepatcher.headless.CombatView.OverlaySprite;
import com.starsector.prepatcher.headless.CombatView.Surface;
import java.util.List;
import java.util.function.Consumer;

/** ResourceLoaderState draws three stock sprites before the GL panel process is ready. */
public final class LoadingScreen implements StartupDevice.Screen {
  private final TextureCapture.Transfer transfer;
  private final Consumer<List<OverlaySprite>> publish;
  private OverlaySprite title, track;
  private Sprite fill;

  public LoadingScreen(TextureCapture.Transfer transfer, Consumer<List<OverlaySprite>> publish) {
    this.transfer = transfer;
    this.publish = publish;
  }

  private static Sprite sprite(Object loader, String name) throws ReflectiveOperationException {
    var field = ResourceLoaderState.class.getDeclaredField(name);
    field.setAccessible(true);
    return (Sprite) field.get(loader);
  }

  private static OverlaySprite image(Sprite s, float y, float amount) {
    float w = s.getWidth() * amount, h = s.getHeight();
    var surface = new Surface(s.getTexture().getTextureID(), w, h, w / 2, h / 2,
        s.getTexX(), s.getTexY(), s.getTexWidth() * amount, s.getTexHeight());
    // renderRegionAtCenter anchors the crop at the left of the original sprite.
    return new OverlaySprite(s.getColor().getRGB(), false, (w - s.getWidth()) / 2, y, 0, surface);
  }

  @Override public void draw(Object loader, float fraction) throws Exception {
    if (title == null) {
      TextureCapture.stream(transfer);
      title = image(sprite(loader, "title"), 53f, 1f);
      track = image(sprite(loader, "barBg"), 0f, 1f);
      fill = sprite(loader, "bar");
    }
    publish.accept(fraction > 0 ? List.of(title, track, image(fill, 0f, fraction)) : List.of(title, track));
  }
}
