package dev.pluglabs.w.claims;

import dev.pluglabs.w.claims.ClaimMaps.Area;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.dynmap.DynmapCommonAPI;
import org.dynmap.DynmapCommonAPIListener;
import org.dynmap.markers.AreaMarker;
import org.dynmap.markers.MarkerAPI;
import org.dynmap.markers.MarkerSet;

/** Claims on Dynmap, as a marker set it doesn't save: W Claims draws them again each time Dynmap starts. */
final class DynmapLayer extends DynmapCommonAPIListener implements ClaimMaps.Layer {

  private final Runnable redraw;
  private volatile MarkerAPI markers;

  /** @param redraw called when Dynmap has started, which clears unsaved markers */
  DynmapLayer(Runnable redraw) {
    this.redraw = redraw;
    register(this);
  }

  @Override
  public void apiEnabled(DynmapCommonAPI api) {
    markers = api.getMarkerAPI();
    redraw.run();
  }

  @Override
  public void apiDisabled(DynmapCommonAPI api) {
    markers = null;
  }

  @Override
  public void show(List<Area> areas) {
    MarkerAPI api = markers;
    if (api == null) {
      return;
    }
    MarkerSet set = api.getMarkerSet(ClaimMaps.ID);
    if (set == null) {
      set = api.createMarkerSet(ClaimMaps.ID, ClaimMaps.layerLabel(), null, false);
      if (set == null) {
        return;
      }
    }
    Set<String> ids = areas.stream().map(Area::id).collect(Collectors.toSet());
    for (AreaMarker marker : Set.copyOf(set.getAreaMarkers())) {
      if (!ids.contains(marker.getMarkerID())) {
        marker.deleteMarker();
      }
    }
    for (Area area : areas) {
      World world = Bukkit.getWorld(area.world());
      if (world == null) {
        continue;
      }
      // Two corners make a rectangle.
      double[] x = {area.west(), area.east()};
      double[] z = {area.north(), area.south()};
      AreaMarker marker = set.findAreaMarker(area.id());
      if (marker == null) {
        marker = set.createAreaMarker(area.id(), area.label(), false, world.getName(), x, z, false);
        if (marker == null) {
          continue;
        }
      } else {
        marker.setCornerLocations(x, z);
        marker.setLabel(area.label(), false);
      }
      marker.setLineStyle(2, 0.9, area.color());
      marker.setFillStyle(0.25, area.color());
    }
  }

  @Override
  public String toString() {
    return "Dynmap";
  }
}
