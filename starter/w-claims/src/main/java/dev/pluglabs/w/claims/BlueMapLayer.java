package dev.pluglabs.w.claims;

import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.markers.MarkerSet;
import de.bluecolored.bluemap.api.markers.ShapeMarker;
import de.bluecolored.bluemap.api.math.Color;
import de.bluecolored.bluemap.api.math.Shape;
import dev.pluglabs.w.claims.ClaimMaps.Area;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.World;

/** Claims on every BlueMap map, flat at sea level and drawn through the terrain. */
final class BlueMapLayer implements ClaimMaps.Layer {

  private volatile BlueMapAPI api;

  /** @param redraw called when BlueMap has loaded or reloaded, which clears every marker */
  BlueMapLayer(Runnable redraw) {
    BlueMapAPI.onEnable(api -> {
      this.api = api;
      redraw.run();
    });
    BlueMapAPI.onDisable(api -> this.api = null);
  }

  @Override
  public void show(List<Area> areas) {
    BlueMapAPI api = this.api;
    if (api == null) {
      return;
    }
    Map<UUID, List<Area>> byWorld = areas.stream().collect(Collectors.groupingBy(Area::world));
    String label = ClaimMaps.layerLabel();
    for (World world : Bukkit.getWorlds()) {
      List<Area> here = byWorld.getOrDefault(world.getUID(), List.of());
      api.getWorld(world).ifPresent(w -> {
        for (BlueMapMap map : w.getMaps()) {
          MarkerSet set = map.getMarkerSets().computeIfAbsent(ClaimMaps.ID, id -> MarkerSet.builder().label(label).toggleable(true).build());
          Set<String> ids = here.stream().map(Area::id).collect(Collectors.toSet());
          for (String id : List.copyOf(set.getMarkers().keySet())) {
            if (!ids.contains(id)) {
              set.remove(id);
            }
          }
          for (Area area : here) {
            set.put(area.id(), marker(area, world.getSeaLevel()));
          }
        }
      });
    }
  }

  private static ShapeMarker marker(Area area, int y) {
    int c = area.color();
    return ShapeMarker.builder()
        .label(area.label())
        // BlueMap shows the detail as HTML, and the label if there is none.
        .detail(ClaimMaps.html(area.label()))
        .shape(Shape.createRect(area.west(), area.north(), area.east(), area.south()), y)
        .centerPosition()
        .depthTestEnabled(false)
        .lineWidth(2)
        .lineColor(new Color(c >> 16 & 0xFF, c >> 8 & 0xFF, c & 0xFF, 1f))
        .fillColor(new Color(c >> 16 & 0xFF, c >> 8 & 0xFF, c & 0xFF, 0.25f))
        .build();
  }

  @Override
  public String toString() {
    return "BlueMap";
  }
}
