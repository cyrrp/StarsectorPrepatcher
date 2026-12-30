import com.starsector.prepatcher.headless.core.CpuTextureStore;
import com.starsector.prepatcher.headless.core.TextureExport;
import java.awt.image.BufferedImage;
import java.nio.channels.Channels;

/** Generate the entire atlas here. No files or game classes are needed. */
public final class TextureFixture {
  static void reject(int id, BufferedImage input) {
    try {
      TextureExport.rgba8(id, input);
      throw new AssertionError("Invalid backing accepted");
    } catch (IllegalArgumentException expected) {}
  }

  public static void main(String[] args) throws Exception {
    int id = CpuTextureStore.allocate();
    CpuTextureStore.bind(id);
    var image = new BufferedImage(6, 3, BufferedImage.TYPE_INT_ARGB_PRE);
    int[][] rows = {{0xffff00ff, 0xffff0000, 0xff00ff00, 0xff0000ff, 0xffff00ff, 0xffffffff},
        {0xffff00ff, 0xffffff00, 0x8000ffff, 0x00000000, 0xffff00ff, 0xff000000},
        {0xffff00ff, 0xffff00ff, 0xffff00ff, 0xffff00ff, 0xffff00ff, 0xffff00ff}};
    for (int y = 0; y < rows.length; y++) for (int x = 0; x < rows[y].length; x++) image.setRGB(x, y, rows[y][x]);
    reject(id, image);
    CpuTextureStore.define(0x8058, 8, 4, true);
    reject(id, image);
    CpuTextureStore.define(0x8058, 4, 4, false);
    reject(id, image);
    CpuTextureStore.define(0x8058, 8, 4, false);
    var data = TextureExport.rgba8(id, image);
    if (!data.isReadOnly() || !data.isDirect()) throw new AssertionError("Buffer contract");
    var storage = CpuTextureStore.image(id);
    CpuTextureStore.delete(id);
    if (!data.equals(TextureExport.rgba8(id, image, storage))) throw new AssertionError("Recorded texture");
    image.setRGB(1, 0, 0);
    reject(id, image);
    var output = Channels.newChannel(System.out);
    while (data.hasRemaining()) output.write(data);
  }
}
