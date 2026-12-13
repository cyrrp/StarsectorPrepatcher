package bench;

import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.TreeMap;

/** Diagnostic only. Sample outside the frame window because some game getters initialize state. */
final class Census {
  private record State(float x, float y, boolean discoverable, boolean visible, float sensor, float contact) {}
  private static final Map<SectorEntityToken, State> before = new IdentityHashMap<>();
  private static final StringBuilder data = new StringBuilder(
      "sample,type,range,count,in_view,scripts,profile,discoverable,visible,orbit,partial_fade,relay,"
      + "new,moved,visibility_changed,discovery_flag_cleared,fade_changed,removed,terrain_in_render_range\n");

  static void start(SectorAPI sector) {
    sample(sector, true);
  }

  static void finish(SectorAPI sector, Path dir) throws Exception {
    sample(sector, false);
    Files.writeString(dir.resolve("census.csv"), data);
    before.clear();
  }

  private static void sample(SectorAPI sector, boolean initial) {
    var player = sector.getPlayerFleet().getLocation();
    var viewport = sector.getViewport();
    var groups = new TreeMap<String, int[]>();
    for (var e : sector.getHyperspace().getAllEntities()) {
      var p = e.getLocation();
      float dx = player.x - p.x, dy = player.y - p.y;
      String range = dx*dx + dy*dy > 6000f*6000f ? "far" : "near";
      int[] n = groups.computeIfAbsent(e.getClass().getName() + "," + range, key -> new int[16]);
      var s = new State(p.x, p.y, e.isDiscoverable(), e.isVisibleToPlayerFleet(),
          e.getSensorFaderBrightness(), e.getSensorContactFaderBrightness());
      n[0]++;
      if (viewport.isNearViewport(p, e.getRadius())) n[1]++;
      // CampaignTerrain.render uses the plugin's range. The token can have zero radius.
      if (e instanceof CampaignTerrainAPI terrain) {
        var plugin = terrain.getPlugin();
        if (plugin != null && viewport.isNearViewport(p, plugin.getRenderRange())) n[15]++;
      }
      var scripts = e.getScripts();
      if (scripts != null && !scripts.isEmpty()) n[2]++;
      if (e.hasSensorProfile()) n[3]++;
      if (s.discoverable) n[4]++;
      if (s.visible) n[5]++;
      if (e.getOrbit() != null) n[6]++;
      if ((s.sensor > 0 && s.sensor < 1) || (s.contact > 0 && s.contact < 1)) n[7]++;
      if (e.hasTag("comm_relay")) n[8]++;
      if (initial) {
        before.put(e, s);
      } else {
        State old = before.remove(e);
        if (old == null) {
          n[9]++;
          continue;
        }
        if (s.x != old.x || s.y != old.y) n[10]++;
        if (s.visible != old.visible) n[11]++;
        if (old.discoverable && !s.discoverable) n[12]++;
        if (old.sensor != s.sensor || old.contact != s.contact) n[13]++;
      }
    }
    if (!initial) for (var e : before.keySet()) {
      groups.computeIfAbsent(e.getClass().getName() + ",removed", key -> new int[16])[14]++;
    }
    groups.forEach((key, counts) -> {
      data.append(initial ? "start," : "end,").append(key);
      for (int count : counts) data.append(',').append(count);
      data.append('\n');
    });
  }
}
