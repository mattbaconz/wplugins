package dev.pluglabs.w.claims;

import dev.pluglabs.w.claims.ClaimMaps.Area;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.World;
import xyz.jpenilla.squaremap.api.BukkitAdapter;
import xyz.jpenilla.squaremap.api.Key;
import xyz.jpenilla.squaremap.api.MapWorld;
import xyz.jpenilla.squaremap.api.Point;
import xyz.jpenilla.squaremap.api.SimpleLayerProvider;
import xyz.jpenilla.squaremap.api.SquaremapProvider;
import xyz.jpenilla.squaremap.api.marker.Marker;
import xyz.jpenilla.squaremap.api.marker.MarkerOptions;

/** Claims on every squaremap world, as a layer players can hide. */
final class SquaremapLayer implements ClaimMaps.Layer {

  private static final Key LAYER = Key.of(ClaimMaps.ID);

  @Override
  public void show(List<Area> areas) {
    Map<UUID, List<Area>> byWorld = areas.stream().collect(Collectors.groupingBy(Area::world));
    for (World world : Bukkit.getWorlds()) {
      mapWorld(world).ifPresent(map -> {
        SimpleLayerProvider layer = map.layerRegistry().hasEntry(LAYER) && map.layerRegistry().get(LAYER) instanceof SimpleLayerProvider mine
            ? mine : register(map);
        List<Area> here = byWorld.getOrDefault(world.getUID(), List.of());
        Set<String> ids = here.stream().map(Area::id).collect(Collectors.toSet());
        for (Key key : List.copyOf(layer.registeredMarkers().keySet())) {
          if (!ids.contains(key.getKey())) {
            layer.removeMarker(key);
          }
        }
        for (Area area : here) {
          layer.addMarker(Key.of(area.id()), marker(area));
        }
      });
    }
  }

  @Override
  public boolean lost() {
    return Bukkit.getWorlds().stream().map(SquaremapLayer::mapWorld).flatMap(Optional::stream)
        .anyMatch(map -> !map.layerRegistry().hasEntry(LAYER));
  }

  private static Optional<MapWorld> mapWorld(World world) {
    return SquaremapProvider.get().getWorldIfEnabled(BukkitAdapter.worldIdentifier(world));
  }

  private static SimpleLayerProvider register(MapWorld map) {
    if (map.layerRegistry().hasEntry(LAYER)) {
      map.layerRegistry().unregister(LAYER);
    }
    SimpleLayerProvider layer = SimpleLayerProvider.builder(ClaimMaps.layerLabel()).showControls(true).build();
    map.layerRegistry().register(LAYER, layer);
    return layer;
  }

  private static Marker marker(Area area) {
    java.awt.Color color = new java.awt.Color(area.color());
    return Marker.rectangle(Point.of(area.west(), area.north()), Point.of(area.east(), area.south()))
        .markerOptions(MarkerOptions.builder()
            .strokeColor(color)
            .strokeWeight(2)
            .fillColor(color)
            .fillOpacity(0.25)
            .hoverTooltip(ClaimMaps.html(area.label())));
  }

  @Override
  public String toString() {
    return "squaremap";
  }
}
