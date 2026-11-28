package dev.pluglabs.w.api;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Location;

/**
 * Land claims, registered with Bukkit's ServicesManager by W Claims. A region is a rectangle of
 * blocks from the bottom of the world to the top, owned by a player or, for spawn and other shared
 * land, by the server ({@link Region#SERVER}). A claim may hold subclaims: smaller regions inside it,
 * with the same owner and trust of their own, such as a shop at spawn or a room in a base.
 *
 * <pre>{@code
 * RegionService regions = Bukkit.getServicesManager().load(RegionService.class);
 * if (regions != null && !regions.allows(player.getUniqueId(), block.getLocation(), Trust.BUILD)) {
 *   return; // someone else's claim
 * }
 * }</pre>
 *
 * <p>Calls are safe from any thread and never block: claims are kept in memory.
 */
public interface RegionService {

  /** The region covering the block at {@code location}: the subclaim when it is in one, else the claim; empty in the wild. */
  Optional<Region> regionAt(Location location);

  /** The region covering block column {@code x}, {@code z} of a world, as {@link #regionAt(Location)}. */
  Optional<Region> regionAt(UUID world, int x, int z);

  /**
   * Whether {@code player} may do what {@code level} covers at {@code location}. Always true in the
   * wild, and for an admin who turned on {@code /claim ignore}.
   */
  boolean allows(UUID player, Location location, Trust level);

  /**
   * What {@code player} may do in {@code region}: {@link Trust#MANAGE} for its owner, otherwise the
   * highest of their own trust, {@link Region#PUBLIC} trust and the trust of any of the owner's
   * groups they are in, or null for none. In a subclaim, trust in the claim around it counts too
   * unless the subclaim is {@link Region#restricted}. An online player with {@code w.claims.admin}
   * counts as the owner of a server region. {@code /claim ignore} is not counted.
   */
  Trust trustOf(UUID player, Region region);

  /** A player's claims, or the server's for {@link Region#SERVER}, oldest first. Subclaims are not listed. */
  List<Region> regionsOf(UUID owner);

  /** The subclaims inside a claim, oldest first. */
  List<Region> subclaimsOf(Region claim);

  /**
   * A claim. Corners are inclusive block coordinates.
   *
   * @param trust what others may do, by player UUID, by {@link GroupService.Group#id()} for one of
   *     the owner's groups, or by {@link #PUBLIC} for everyone. {@link RegionService#trustOf} reads it.
   * @param parent the id of the claim a subclaim is in, or 0 for a claim of its own
   * @param restricted for a subclaim, whether trust in the claim around it stops at its edge
   */
  record Region(long id, UUID world, UUID owner, int minX, int minZ, int maxX, int maxZ, Map<UUID, Trust> trust, long parent,
      boolean restricted) {

    /** In {@link #trust}, everyone on the server. */
    public static final UUID PUBLIC = new UUID(0, 0);

    /**
     * The {@link #owner} of a server region: it costs no claim blocks, never expires, and players with
     * {@code w.claims.admin} manage it.
     */
    public static final UUID SERVER = new UUID(0, 1);

    public Region {
      if (world == null || owner == null) {
        throw new IllegalArgumentException("a region needs a world and an owner");
      }
      if (minX > maxX || minZ > maxZ) {
        throw new IllegalArgumentException("region corners must be min then max, got " + minX + "," + minZ + " to " + maxX + "," + maxZ);
      }
      if (parent == 0 && restricted) {
        throw new IllegalArgumentException("only a subclaim can be restricted");
      }
      trust = Map.copyOf(trust);
    }

    /** A claim of its own. */
    public Region(long id, UUID world, UUID owner, int minX, int minZ, int maxX, int maxZ, Map<UUID, Trust> trust) {
      this(id, world, owner, minX, minZ, maxX, maxZ, trust, 0, false);
    }

    public boolean subclaim() {
      return parent != 0;
    }

    public Region withTrust(Map<UUID, Trust> trust) {
      return new Region(id, world, owner, minX, minZ, maxX, maxZ, trust, parent, restricted);
    }

    public Region withCorners(int minX, int minZ, int maxX, int maxZ) {
      return new Region(id, world, owner, minX, minZ, maxX, maxZ, trust, parent, restricted);
    }

    public Region withRestricted(boolean restricted) {
      return new Region(id, world, owner, minX, minZ, maxX, maxZ, trust, parent, restricted);
    }

    public int width() {
      return maxX - minX + 1;
    }

    public int length() {
      return maxZ - minZ + 1;
    }

    /** The claim blocks it costs: its width times its length. */
    public long area() {
      return (long) width() * length();
    }

    public boolean contains(int x, int z) {
      return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    /** Whether the rectangle from {@code minX, minZ} to {@code maxX, maxZ} is all inside it. */
    public boolean encloses(int minX, int minZ, int maxX, int maxZ) {
      return minX >= this.minX && maxX <= this.maxX && minZ >= this.minZ && maxZ <= this.maxZ;
    }

    /** Whether it shares a block column with the rectangle from {@code minX, minZ} to {@code maxX, maxZ}. */
    public boolean overlaps(int minX, int minZ, int maxX, int maxZ) {
      return this.minX <= maxX && minX <= this.maxX && this.minZ <= maxZ && minZ <= this.maxZ;
    }
  }

  /** What a trusted player may do in a claim. Each level includes the ones before it. */
  enum Trust {
    /** Doors, trapdoors, gates, buttons, levers, pressure plates, beds and trading. */
    ACCESS,
    /** Also chests and other containers, animals, villagers and vehicles' inventories. */
    CONTAINERS,
    /** Also breaking and placing blocks, buckets, item frames, armour stands and redstone. */
    BUILD,
    /** Also trusting and untrusting other players at up to {@link #BUILD}. */
    MANAGE;

    public boolean covers(Trust level) {
      return compareTo(level) >= 0;
    }
  }
}
