package dev.pluglabs.w.claims;

import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.RegionService.Trust;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Reads GriefPrevention's file storage in {@code plugins/GriefPreventionData}: one
 * {@code ClaimData/<id>.yml} per claim and one {@code PlayerData/<uuid>} per player's claim blocks.
 * Top-level claims become W claims with their trust, admin claims become server claims, and
 * subdivisions become subclaims of their claim, restricted when GriefPrevention's
 * {@code inheritNothing} is set.
 */
final class GriefPreventionImport {

  /** GriefPrevention's lists, in the order it loads them: a later list wins for a player in two. */
  private static final Map<String, Trust> LISTS = lists();

  private static Map<String, Trust> lists() {
    Map<String, Trust> lists = new LinkedHashMap<>();
    lists.put("Builders", Trust.BUILD);
    lists.put("Containers", Trust.CONTAINERS);
    lists.put("Accessors", Trust.ACCESS);
    // GriefPrevention keeps managers apart, and a manager may also build, which W's manage covers.
    lists.put("Managers", Trust.MANAGE);
    return lists;
  }

  /** A file or entry W skipped or changed, as a {@code w-claims.import.problem.*} key. */
  record Problem(String file, String key, String detail) {}

  /** A claim file read: its GriefPrevention id, and its parent's, or -1 for a top-level claim. */
  private record Parsed(long id, long parent, Claims.Adopted claim) {}

  /**
   * @param files how many claim files there are, subdivisions included
   * @param claims the top-level claims, each with its subdivisions
   * @param blocks each player's GriefPrevention claim blocks: accrued (which includes the starting blocks) plus bonus
   */
  record Read(int files, List<Claims.Adopted> claims, Map<UUID, Long> blocks, List<Problem> problems) {}

  /**
   * @param claims the claims to import
   * @param already claim files W already has, from an earlier import: claims with the same owner and
   *     corners, and their subdivisions
   */
  record Plan(List<Claims.Adopted> claims, int already, List<Problem> problems) {}

  private GriefPreventionImport() {}

  /** Whether GriefPrevention is set to keep its data in a database, which W can't read. */
  static boolean usesDatabase(Path data) {
    Path config = data.resolve("config.yml");
    if (!Files.isRegularFile(config)) {
      return false;
    }
    YamlConfiguration yaml = new YamlConfiguration();
    try {
      yaml.load(config.toFile());
    } catch (IOException | InvalidConfigurationException e) {
      return false;
    }
    return !yaml.getString("GriefPrevention.Database.URL", "").isBlank();
  }

  /**
   * Blocking file reads: call it off the tick threads.
   *
   * @param worlds the loaded worlds' UUIDs by lowercase name, as GriefPrevention matches them
   */
  static Read read(Path data, Map<String, UUID> worlds) throws IOException {
    List<Problem> problems = new ArrayList<>();
    List<Path> files;
    try (Stream<Path> list = Files.list(data.resolve("ClaimData"))) {
      // GriefPrevention's own files, such as _nextClaimID, start with an underscore.
      files = list.filter(f -> !f.getFileName().toString().startsWith("_")).sorted(Comparator.comparingLong(GriefPreventionImport::claimId)
          .thenComparing(f -> f.getFileName().toString())).toList();
    }
    List<Parsed> parsed = new ArrayList<>();
    for (Path path : files) {
      Parsed claim = claim(path, worlds, problems);
      if (claim != null) {
        parsed.add(claim);
      }
    }
    List<Claims.Adopted> claims = withSubdivisions(parsed, problems);
    // Subdivisions are checked once every claim is read; report them in file order all the same.
    Map<String, Integer> order = new HashMap<>();
    files.forEach(f -> order.put("ClaimData/" + f.getFileName(), order.size()));
    problems.sort(Comparator.comparingInt(p -> order.get(p.file())));
    Map<UUID, Long> blocks = new HashMap<>();
    Path players = data.resolve("PlayerData");
    if (Files.isDirectory(players)) {
      List<Path> playerFiles;
      try (Stream<Path> list = Files.list(players)) {
        playerFiles = list.filter(Files::isRegularFile).sorted().toList();
      }
      for (Path path : playerFiles) {
        blocks(path, blocks, problems);
      }
    }
    return new Read(files.size(), claims, blocks, problems);
  }

  /** The id in a claim file's name, or {@link Long#MAX_VALUE} so files that aren't claims sort last. */
  private static long claimId(Path file) {
    String name = file.getFileName().toString();
    return name.matches("\\d{1,18}\\.yml") ? Long.parseLong(name.substring(0, name.length() - 4)) : Long.MAX_VALUE;
  }

  /** The top-level claims, each with the subdivisions that fit inside it, in file order. */
  private static List<Claims.Adopted> withSubdivisions(List<Parsed> parsed, List<Problem> problems) {
    Map<Long, Claims.Adopted> top = new LinkedHashMap<>();
    parsed.stream().filter(p -> p.parent() == -1).forEach(p -> top.put(p.id(), p.claim()));
    Map<Long, List<Claims.Adopted>> subs = new HashMap<>();
    for (Parsed p : parsed) {
      if (p.parent() == -1) {
        continue;
      }
      Claims.Adopted claim = top.get(p.parent());
      Claims.Adopted sub = p.claim();
      if (claim == null) {
        problems.add(new Problem(sub.from(), "subclaim-orphan", Long.toString(p.parent())));
        continue;
      }
      if (!claim.world().equals(sub.world()) || sub.minX() < claim.minX() || sub.minZ() < claim.minZ() || sub.maxX() > claim.maxX()
          || sub.maxZ() > claim.maxZ()) {
        problems.add(new Problem(sub.from(), "subclaim-outside", claim.from()));
        continue;
      }
      List<Claims.Adopted> siblings = subs.computeIfAbsent(p.parent(), k -> new ArrayList<>());
      Claims.Adopted earlier = siblings.stream().filter(o -> o.minX() <= sub.maxX() && sub.minX() <= o.maxX() && o.minZ() <= sub.maxZ()
          && sub.minZ() <= o.maxZ()).findFirst().orElse(null);
      if (earlier != null) {
        problems.add(new Problem(sub.from(), "subclaim-overlaps", earlier.from()));
        continue;
      }
      // A subdivision is its claim's owner's; GriefPrevention writes no owner for it.
      Map<UUID, Trust> trust = new HashMap<>(sub.trust());
      trust.remove(claim.owner());
      siblings.add(new Claims.Adopted(sub.from(), sub.world(), claim.owner(), sub.minX(), sub.minZ(), sub.maxX(), sub.maxZ(), trust,
          sub.restricted(), List.of()));
    }
    List<Claims.Adopted> claims = new ArrayList<>();
    top.forEach((id, c) -> claims.add(new Claims.Adopted(c.from(), c.world(), c.owner(), c.minX(), c.minZ(), c.maxX(), c.maxZ(), c.trust(),
        false, subs.getOrDefault(id, List.of()))));
    return claims;
  }

  private static Parsed claim(Path path, Map<String, UUID> worlds, List<Problem> problems) throws IOException {
    String file = "ClaimData/" + path.getFileName();
    if (claimId(path) == Long.MAX_VALUE || !Files.isRegularFile(path)) {
      problems.add(new Problem(file, "not-a-claim", ""));
      return null;
    }
    YamlConfiguration yaml = new YamlConfiguration();
    try {
      yaml.load(path.toFile());
    } catch (InvalidConfigurationException e) {
      problems.add(new Problem(file, "bad-yaml", ""));
      return null;
    }
    String[] lesser = corner(yaml.getString("Lesser Boundary Corner"));
    String[] greater = corner(yaml.getString("Greater Boundary Corner"));
    if (lesser == null || greater == null || !lesser[0].equalsIgnoreCase(greater[0])) {
      problems.add(new Problem(file, "bad-corner", ""));
      return null;
    }
    long parent = yaml.getLong("Parent Claim ID", -1);
    // GriefPrevention treats a claim with no owner, or one it can't read, as an admin claim.
    UUID owner = uuid(yaml.getString("Owner", ""));
    if (owner == null) {
      owner = Region.SERVER;
    }
    UUID world = worlds.get(lesser[0].toLowerCase(Locale.ROOT));
    if (world == null) {
      problems.add(new Problem(file, "no-world", lesser[0]));
      return null;
    }
    UUID finalOwner = owner;
    Map<UUID, Trust> trust = new HashMap<>();
    LISTS.forEach((list, level) -> {
      for (String entry : yaml.getStringList(list)) {
        String id = entry.trim();
        UUID who = id.equalsIgnoreCase("public") ? Region.PUBLIC : uuid(id);
        if (who == null) {
          if (!id.isEmpty()) {
            problems.add(new Problem(file, "trust-skipped", id));
          }
        } else if (!who.equals(finalOwner)) {
          trust.put(who, level);
        }
      }
    });
    if (trust.get(Region.PUBLIC) == Trust.MANAGE) {
      trust.put(Region.PUBLIC, Trust.BUILD);
      problems.add(new Problem(file, "public-manage", ""));
    }
    int x1 = Integer.parseInt(lesser[1]);
    int z1 = Integer.parseInt(lesser[3]);
    int x2 = Integer.parseInt(greater[1]);
    int z2 = Integer.parseInt(greater[3]);
    boolean restricted = parent != -1 && yaml.getBoolean("inheritNothing", false);
    return new Parsed(claimId(path), parent, new Claims.Adopted(file, world, owner, Math.min(x1, x2), Math.min(z1, z2), Math.max(x1, x2),
        Math.max(z1, z2), trust, restricted, List.of()));
  }

  /** {@code world;x;y;z} split into its four parts, or null when x or z isn't a whole number. */
  private static String[] corner(String text) {
    String[] parts = text == null ? new String[0] : text.split(";");
    if (parts.length != 4 || parts[0].isBlank()) {
      return null;
    }
    try {
      Integer.parseInt(parts[1]);
      Integer.parseInt(parts[3]);
    } catch (NumberFormatException e) {
      return null;
    }
    return parts;
  }

  private static UUID uuid(String text) {
    try {
      return UUID.fromString(text);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /** Line 2 of a player file is the accrued claim blocks and line 3 the bonus blocks; line 1 is unused. */
  private static void blocks(Path path, Map<UUID, Long> blocks, List<Problem> problems) throws IOException {
    String name = path.getFileName().toString();
    String file = "PlayerData/" + name;
    if (name.startsWith("$")) {
      // Older GriefPrevention versions kept bonus blocks for permission groups here.
      problems.add(new Problem(file, "group-bonus", name.substring(1)));
      return;
    }
    UUID player = uuid(name);
    if (player == null) {
      problems.add(new Problem(file, "not-uuid", ""));
      return;
    }
    List<String> lines = Files.readAllLines(path);
    try {
      long total = Math.addExact(Long.parseLong(lines.get(1).trim()), Long.parseLong(lines.get(2).trim()));
      blocks.put(player, Math.max(0, total));
    } catch (IndexOutOfBoundsException | NumberFormatException | ArithmeticException e) {
      problems.add(new Problem(file, "bad-player", ""));
    }
  }

  // ponytail: compares every pair of GriefPrevention claims; index them by chunk past tens of thousands.
  /**
   * Picks the claims to import: each top-level claim that overlaps no W claim and no earlier
   * GriefPrevention claim, and isn't in W already.
   *
   * @param ownerName who owns a W claim, for the problem it causes
   */
  static Plan plan(Read read, Claims claims, Function<Region, String> ownerName) {
    List<Claims.Adopted> picked = new ArrayList<>();
    List<Problem> problems = new ArrayList<>();
    int already = 0;
    for (Claims.Adopted c : read.claims()) {
      Region there = claims.overlapping(c.world(), c.minX(), c.minZ(), c.maxX(), c.maxZ()).orElse(null);
      if (there != null) {
        if (there.owner().equals(c.owner()) && there.minX() == c.minX() && there.minZ() == c.minZ() && there.maxX() == c.maxX()
            && there.maxZ() == c.maxZ()) {
          already += 1 + c.subclaims().size();
        } else {
          problems.add(new Problem(c.from(), "overlaps", ownerName.apply(there)));
        }
        continue;
      }
      Claims.Adopted earlier = picked.stream().filter(p -> p.world().equals(c.world()) && p.minX() <= c.maxX() && c.minX() <= p.maxX()
          && p.minZ() <= c.maxZ() && c.minZ() <= p.maxZ()).findFirst().orElse(null);
      if (earlier != null) {
        problems.add(new Problem(c.from(), "overlaps-import", earlier.from()));
      } else {
        picked.add(c);
      }
    }
    return new Plan(picked, already, problems);
  }

  /** Every player the import may owe claim blocks: those with a player file and the owners of {@code claims}. */
  static Set<UUID> players(Read read, Collection<Claims.Adopted> claims) {
    Set<UUID> players = new HashSet<>(read.blocks().keySet());
    claims.forEach(c -> players.add(c.owner()));
    players.remove(Region.SERVER);
    return players;
  }

  /**
   * The bonus claim blocks each player needs so they have at least their GriefPrevention claim
   * blocks and enough for every claim they own in W. W's allowance already counts play time, so only
   * the difference is given.
   *
   * @param used the claim blocks the player's W claims use, counting any about to be imported
   * @param allowance the player's W claim blocks now
   */
  static Map<UUID, Long> topUps(Read read, Set<UUID> players, ToLongFunction<UUID> used, ToLongFunction<UUID> allowance) {
    Map<UUID, Long> topUps = new TreeMap<>();
    for (UUID player : players) {
      long need = Math.max(read.blocks().getOrDefault(player, 0L), used.applyAsLong(player));
      long add = need - allowance.applyAsLong(player);
      if (add > 0) {
        topUps.put(player, add);
      }
    }
    return topUps;
  }
}
