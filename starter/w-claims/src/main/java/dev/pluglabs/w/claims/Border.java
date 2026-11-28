package dev.pluglabs.w.claims;

import dev.pluglabs.w.api.RegionService.Region;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Shows a claim's edges, and its subclaims' in white, to one player as particles at their eye height for 10 seconds. Only that
 * player sees them, and nothing in the world changes, so there is nothing to undo. Runs on the
 * player's own scheduler, so it never touches another region's thread on Folia.
 */
final class Border {

  static final Color MINE = Color.fromRGB(0xFFC83D);
  static final Color OTHERS = Color.fromRGB(0xE8483B);
  static final Color CONFLICT = Color.fromRGB(0xFF00FF);
  static final Color SUBCLAIM = Color.fromRGB(0xF2F2F2);
  /** How far from the player edges are drawn, in blocks. */
  static final int RADIUS = 24;
  private static final int RUNS = 20;
  private static final long PERIOD = 10;

  private final Plugin plugin;
  /** The border each player sees now; an older border's task stops itself on its next run. */
  private final Map<UUID, Object> showing = new ConcurrentHashMap<>();

  Border(Plugin plugin) {
    this.plugin = plugin;
  }

  void show(Player player, Region region, Color color) {
    show(player, region, color, List.of());
  }

  void show(Player player, Region region, Color color, List<Region> subclaims) {
    UUID id = player.getUniqueId();
    Object current = new Object();
    showing.put(id, current);
    Particle.DustOptions dust = new Particle.DustOptions(color, 1.5f);
    Particle.DustOptions white = new Particle.DustOptions(SUBCLAIM, 1.0f);
    int[] runs = {0};
    player.getScheduler().runAtFixedRate(plugin, t -> {
      if (showing.get(id) != current || ++runs[0] > RUNS || !player.isOnline()) {
        t.cancel();
        showing.remove(id, current);
        return;
      }
      Location at = player.getLocation();
      if (!at.getWorld().getUID().equals(region.world())) {
        return;
      }
      double y = at.getY() + 1.2;
      for (double[] p : points(region, at.getX(), at.getZ(), RADIUS)) {
        player.spawnParticle(Particle.DUST, p[0], y, p[1], 1, 0, 0, 0, 0, dust);
      }
      for (Region sub : subclaims) {
        for (double[] p : points(sub, at.getX(), at.getZ(), RADIUS)) {
          player.spawnParticle(Particle.DUST, p[0], y - 0.4, p[1], 1, 0, 0, 0, 0, white);
        }
      }
    }, null, 1L, PERIOD);
  }

  void hide(UUID player) {
    showing.remove(player);
  }

  /** One point a block along each edge within {@code radius} of {@code x, z}, as {x, z} pairs. */
  static List<double[]> points(Region r, double x, double z, int radius) {
    List<double[]> points = new ArrayList<>();
    double west = r.minX();
    double east = r.maxX() + 1;
    double north = r.minZ();
    double south = r.maxZ() + 1;
    for (int i = (int) Math.max(west, Math.floor(x) - radius); i <= Math.min(east, Math.floor(x) + radius); i++) {
      if (Math.abs(north - z) <= radius) {
        points.add(new double[] {i, north});
      }
      if (Math.abs(south - z) <= radius) {
        points.add(new double[] {i, south});
      }
    }
    for (int i = (int) Math.max(north + 1, Math.floor(z) - radius); i <= Math.min(south - 1, Math.floor(z) + radius); i++) {
      if (Math.abs(west - x) <= radius) {
        points.add(new double[] {west, i});
      }
      if (Math.abs(east - x) <= radius) {
        points.add(new double[] {east, i});
      }
    }
    return points;
  }
}
