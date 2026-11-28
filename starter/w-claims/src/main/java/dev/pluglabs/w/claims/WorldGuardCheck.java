package dev.pluglabs.w.claims;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.bukkit.WorldGuardPlugin;
import com.sk89q.worldguard.internal.platform.WorldGuardPlatform;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.managers.RegionManager;
import com.sk89q.worldguard.protection.regions.ProtectedCuboidRegion;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * Refuses a claim over a WorldGuard region where the player can't build, as GriefPrevention does. A
 * region counts when WorldGuard's build flag, with its priorities, members and parents, denies the
 * player there. Players WorldGuard lets bypass regions in the world are never refused.
 */
final class WorldGuardCheck implements ClaimTool.Guard {

  private final Logger log;
  private volatile boolean warned;

  WorldGuardCheck(Logger log) {
    this.log = log;
  }

  @Override
  public String blocked(Player player, UUID worldId, int minX, int minZ, int maxX, int maxZ) {
    World world = Bukkit.getWorld(worldId);
    if (world == null) {
      return null;
    }
    try {
      WorldGuardPlatform platform = WorldGuard.getInstance().getPlatform();
      LocalPlayer local = WorldGuardPlugin.inst().wrapPlayer(player);
      com.sk89q.worldedit.world.World weWorld = BukkitAdapter.adapt(world);
      if (platform.getSessionManager().hasBypass(local, weWorld)) {
        return null;
      }
      RegionManager regions = platform.getRegionContainer().get(weWorld);
      if (regions == null) {
        return null;
      }
      // Claims reach from bedrock to the sky.
      ProtectedRegion claim = new ProtectedCuboidRegion("w-claims-check", true,
          BlockVector3.at(minX, world.getMinHeight(), minZ), BlockVector3.at(maxX, world.getMaxHeight() - 1, maxZ));
      for (ProtectedRegion region : regions.getApplicableRegions(claim).getRegions()) {
        if (!regions.getApplicableRegions(region).testState(local, Flags.BUILD)) {
          return region.getId();
        }
      }
      return null;
    } catch (RuntimeException | LinkageError e) {
      // A WorldGuard this doesn't fit shouldn't stop claiming; WorldGuard still guards its own regions.
      if (!warned) {
        warned = true;
        log.log(Level.WARNING, "Could not check WorldGuard regions for a claim; claims are made without the check", e);
      }
      return null;
    }
  }
}
