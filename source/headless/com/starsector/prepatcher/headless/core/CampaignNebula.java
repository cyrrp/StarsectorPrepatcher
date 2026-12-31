package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.campaign.CampaignEngineLayers;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.impl.campaign.terrain.BaseTiledTerrain;
import com.fs.starfarer.api.impl.campaign.terrain.NebulaTerrainPlugin;
import com.fs.starfarer.combat.CombatViewport;
import com.starsector.prepatcher.headless.CombatView.OverlaySprite;
import com.starsector.prepatcher.headless.CombatView.Surface;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Random;

/** BaseTiledTerrain.renderSubArea at one sample per cell, as used in flight. */
final class CampaignNebula {
  private static final VarHandle TEX = CampaignContacts.field(BaseTiledTerrain.class, "texture");

  static void sample(List<OverlaySprite> out, NebulaTerrainPlugin cloud, CampaignEngineLayers layer, CombatViewport camera) {
    var p = cloud.getEntity().getLocation();
    if (!camera.isNearViewport(p, cloud.getRenderRange())) return;
    float alpha = camera.getAlphaMult() * (layer == CampaignEngineLayers.TERRAIN_8 ? .2f : 1);
    int argb = CampaignContacts.tint(cloud.getRenderColor(), alpha);
    if ((argb >>> 24) == 0) return;
    var cells = cloud.getTiles();
    float step = cloud.getTileSize(), size = cloud.getTileRenderSize();
    float w = cells.length * step, h = cells[0].length * step;
    float x = p.x - w / 2, y = p.y - h / 2;
    float extra = (size - step) / 2 + 100;
    float left = camera.getLLX(), bottom = camera.getLLY();
    float right = left + camera.getVisibleWidth(), top = bottom + camera.getVisibleHeight();
    if (left > x + w + extra || bottom > y + h + extra || right + extra < x || top + extra < y) return;
    int x0 = Math.max(0, (int) ((left - x - extra) / step));
    int y0 = Math.max(0, (int) ((bottom - y - extra) / step));
    int x1 = Math.min(cells.length - 1, (int) ((right - x + extra) / step) + 1);
    int y1 = (int) ((top - y + extra) / step) + 1;
    // RC10 compares the last row with the column count before clipping to the actual grid.
    if (y1 >= cells.length) y1 = cells[0].length - 1;
    var texture = (SpriteAPI) TEX.get(cloud);
    int cols = cloud.getParams().tW;
    float range = size * .25f;
    var random = new Random(0);
    for (int i = x0; i <= x1; i++) {
      for (int j = y0; j <= y1 && j < cells[0].length; j++) {
        int index = cells[i][j];
        if (index < 0) continue;
        // RC10 seeds the local visual jitter by cell, independently of campaign RNG.
        random.setSeed((long) (i + j * (float) cells.length) * 1_000_000L);
        float angle = random.nextFloat() * 360;
        float dx = -range / 2 + range * random.nextFloat(), dy = -range / 2 + range * random.nextFloat();
        float cx = p.x + dx - w / 2 + i * step + step / 2;
        float cy = p.y + dy - h / 2 + j * step + step / 2;
        var tile = new Surface(texture.getTextureId(), size, size, size / 2, size / 2,
            (index % cols) * .25f, (index / cols) * .25f, .25f, .25f);
        out.add(new OverlaySprite(argb, false, cx, cy, angle, tile));
      }
    }
  }
}
