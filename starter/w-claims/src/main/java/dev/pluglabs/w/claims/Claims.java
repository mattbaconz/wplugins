package dev.pluglabs.w.claims;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.pluglabs.w.api.GroupService;
import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.RegionService;
import dev.pluglabs.w.api.WStorage;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.bukkit.Location;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Every claim and trust group, in memory, and the claim blocks players bought or were given.
 * Decisions are made under one lock and published as an immutable index, so lookups from any thread
 * never wait. Changes are written to {@code w.db} in the background, each with its journal event in
 * the same transaction.
 */
final class Claims implements RegionService, GroupService {

  static final List<String> MIGRATIONS = List.of("""
      CREATE TABLE claims_claims (
        id INTEGER PRIMARY KEY AUTOINCREMENT,
        world TEXT NOT NULL,
        owner TEXT NOT NULL,
        min_x INTEGER NOT NULL,
        min_z INTEGER NOT NULL,
        max_x INTEGER NOT NULL,
        max_z INTEGER NOT NULL,
        created_at INTEGER NOT NULL,
        CHECK (min_x <= max_x AND min_z <= max_z));
      CREATE INDEX claims_claims_owner ON claims_claims (owner);
      CREATE TABLE claims_trust (
        claim INTEGER NOT NULL,
        player TEXT NOT NULL,
        level TEXT NOT NULL CHECK (level IN ('access', 'containers', 'build', 'manage')),
        PRIMARY KEY (claim, player)) WITHOUT ROWID;
      CREATE TABLE claims_players (
        player TEXT PRIMARY KEY,
        bonus_blocks INTEGER NOT NULL CHECK (bonus_blocks >= 0)) WITHOUT ROWID;
      """, """
      CREATE TABLE claims_groups (
        id TEXT PRIMARY KEY,
        owner TEXT NOT NULL,
        name TEXT NOT NULL,
        created_at INTEGER NOT NULL) WITHOUT ROWID;
      CREATE UNIQUE INDEX claims_groups_name ON claims_groups (owner, name COLLATE NOCASE);
      CREATE TABLE claims_group_members (
        grp TEXT NOT NULL,
        player TEXT NOT NULL,
        PRIMARY KEY (grp, player)) WITHOUT ROWID;
      """, """
      ALTER TABLE claims_claims ADD COLUMN parent INTEGER NOT NULL DEFAULT 0;
      ALTER TABLE claims_claims ADD COLUMN restricted INTEGER NOT NULL DEFAULT 0;
      """, """
      ALTER TABLE claims_claims ADD COLUMN name TEXT;
      ALTER TABLE claims_claims ADD COLUMN flags TEXT NOT NULL DEFAULT '';
      """);

  /** What a group may be called. Letters, digits, {@code _} and {@code -} fit Brigadier's word argument. */
  static final Pattern GROUP_NAME = Pattern.compile("[A-Za-z0-9_-]{1,16}");
  /** What a claim may be called: up to 32 letters, digits, spaces and {@code _'&!.,-}, starting with a letter or digit. */
  static final Pattern CLAIM_NAME = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} _'&!.,-]{0,31}");
  static final int MAX_GROUPS = 20;
  static final int MAX_MEMBERS = 100;
  /** Subclaims a player's claim may hold. The server's claims have no limit. */
  static final int MAX_SUBCLAIMS = 100;

  /** Vanilla counts play time in ticks. */
  private static final long TICKS_PER_HOUR = 72_000;

  /** What an owner can turn on or off in a claim. Subclaims follow their claim. */
  enum Flag {
    PVP, MOBS, EXPLOSIONS, FIRE;

    String key() {
      return name().toLowerCase(Locale.ROOT);
    }

    ClaimsConfig.Rule rule(ClaimsConfig.Flags flags) {
      return switch (this) {
        case PVP -> flags.pvp();
        case MOBS -> flags.mobs();
        case EXPLOSIONS -> flags.explosions();
        case FIRE -> flags.fire();
      };
    }
  }

  enum Status {
    OK,
    /** Narrower than {@code min-width}. */
    TOO_NARROW,
    /** Smaller than {@code min-area}. */
    TOO_SMALL,
    /** It would share land with another claim: {@link Outcome#conflict()}. */
    OVERLAPS,
    /** The owner has fewer free claim blocks than it needs. */
    NOT_ENOUGH_BLOCKS,
    /** The claim was deleted first. */
    GONE,
    /** A subclaim would reach outside its claim, which is {@link Outcome#conflict()}. */
    OUTSIDE,
    /** The claim would no longer hold its subclaim {@link Outcome#conflict()}. */
    CUTS_SUBCLAIM,
    /** The claim already has {@link #MAX_SUBCLAIMS} subclaims. */
    LIMIT
  }

  /**
   * @param region the claim after the change
   * @param needed the claim blocks the change needed (negative when a resize freed some)
   * @param free the owner's free claim blocks afterwards, or before when refused
   */
  record Outcome(Status status, Region region, Region conflict, long needed, long free) {}

  enum GroupStatus {
    OK,
    /** The owner already has a group by that name. */
    TAKEN,
    /** The owner has {@link #MAX_GROUPS} groups, or the group has {@link #MAX_MEMBERS} members. */
    LIMIT,
    /** The player was already in the group, or already out of it. */
    UNCHANGED,
    /** The group was deleted first. */
    GONE
  }

  /** @param group the group afterwards, or as it was when refused; null when gone */
  record GroupChange(GroupStatus status, Group group) {}

  /**
   * A claim to {@link #adopt} as it was elsewhere.
   *
   * @param from where it was: a GriefPrevention file such as {@code ClaimData/12.yml}, or {@code claim:7}
   *     for W's claim 7 that was removed for inactivity. Never holds quotes or backslashes.
   * @param restricted for a subclaim, as {@link Region#restricted}
   * @param subclaims for a claim, its subclaims, each inside it and apart from the others
   */
  record Adopted(String from, UUID world, UUID owner, int minX, int minZ, int maxX, int maxZ, Map<UUID, Trust> trust, boolean restricted,
      List<Adopted> subclaims) {

    Adopted {
      subclaims = List.copyOf(subclaims);
    }

    /** A claim with no subclaims. */
    Adopted(String from, UUID world, UUID owner, int minX, int minZ, int maxX, int maxZ, Map<UUID, Trust> trust) {
      this(from, world, owner, minX, minZ, maxX, maxZ, trust, false, List.of());
    }

    long area() {
      return (long) (maxX - minX + 1) * (maxZ - minZ + 1);
    }
  }

  /**
   * @param restored claims brought back
   * @param already claims the owner has again, with the same corners
   * @param blocked claims that stay removed, with the claim on their land now
   */
  record Restore(int restored, int already, Map<Adopted, Region> blocked) {}

  private record Index(Map<UUID, Map<Long, Region[]>> chunks, Map<Long, Region> byId, Map<UUID, Group> groups) {}

  @FunctionalInterface
  private interface Change {
    void save(Connection c) throws SQLException;
  }

  private final Plugin host;
  private final String moduleName;
  private final WStorage storage;
  private final JournalService journal;
  private final Clock clock;
  private final Function<UUID, String> names;
  private final Logger log;
  private final Supplier<ClaimsConfig> config;

  private final Object lock = new Object();
  private volatile Index index = new Index(Map.of(), Map.of(), Map.of());
  private final Map<UUID, Long> bonus = new ConcurrentHashMap<>();
  /** When each claim came to W, in epoch ms. */
  private final Map<Long, Long> created = new ConcurrentHashMap<>();
  private final Set<UUID> ignoring = ConcurrentHashMap.newKeySet();
  /** Claim and subclaim names. Changed under the lock. */
  private final Map<Long, String> named = new ConcurrentHashMap<>();
  /** The flags each claim's owner changed; the rest follow the config. Each map is replaced, never changed. */
  private final Map<Long, Map<Flag, Boolean>> flagged = new ConcurrentHashMap<>();
  // Guarded by lock.
  private long nextId = 1;
  private List<Change> pending = new ArrayList<>();
  private boolean flushQueued;

  Claims(Plugin module, WStorage storage, JournalService journal, Clock clock, Function<UUID, String> names, Logger log,
      Supplier<ClaimsConfig> config) {
    this(module, module.getName(), storage, journal, clock, names, log, config);
  }

  Claims(Plugin host, String moduleName, WStorage storage, JournalService journal, Clock clock, Function<UUID, String> names, Logger log,
      Supplier<ClaimsConfig> config) {
    this.host = host;
    this.moduleName = moduleName;
    this.storage = storage;
    this.journal = journal;
    this.clock = clock;
    this.names = names;
    this.log = log;
    this.config = config;
  }

  /** Brings the tables up to date and reads every claim. */
  CompletableFuture<Void> load() {
    return storage.migrate(moduleName, MIGRATIONS).thenCompose(n -> storage.read(c -> {
      Map<Long, Map<UUID, Trust>> trust = new HashMap<>();
      try (PreparedStatement ps = c.prepareStatement("SELECT claim, player, level FROM claims_trust");
          ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          trust.computeIfAbsent(rs.getLong(1), k -> new HashMap<>())
              .put(UUID.fromString(rs.getString(2)), Trust.valueOf(rs.getString(3).toUpperCase(Locale.ROOT)));
        }
      }
      List<Region> regions = new ArrayList<>();
      Map<Long, Long> createdAt = new HashMap<>();
      Map<Long, String> claimNames = new HashMap<>();
      Map<Long, Map<Flag, Boolean>> flags = new HashMap<>();
      try (PreparedStatement ps = c.prepareStatement(
          "SELECT id, world, owner, min_x, min_z, max_x, max_z, created_at, parent, restricted, name, flags FROM claims_claims");
          ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          long id = rs.getLong(1);
          regions.add(new Region(id, UUID.fromString(rs.getString(2)), UUID.fromString(rs.getString(3)), rs.getInt(4), rs.getInt(5),
              rs.getInt(6), rs.getInt(7), trust.getOrDefault(id, Map.of()), rs.getLong(9), rs.getInt(10) != 0));
          createdAt.put(id, rs.getLong(8));
          if (rs.getString(11) != null) {
            claimNames.put(id, rs.getString(11));
          }
          Map<Flag, Boolean> set = flags(rs.getString(12));
          if (!set.isEmpty()) {
            flags.put(id, set);
          }
        }
      }
      // AUTOINCREMENT remembers the highest id ever used, so a deleted claim's id never comes back.
      long highest = 0;
      try (PreparedStatement ps = c.prepareStatement("SELECT seq FROM sqlite_sequence WHERE name = 'claims_claims'");
          ResultSet rs = ps.executeQuery()) {
        if (rs.next()) {
          highest = rs.getLong(1);
        }
      }
      Map<UUID, Set<UUID>> members = new HashMap<>();
      try (PreparedStatement ps = c.prepareStatement("SELECT grp, player FROM claims_group_members");
          ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          members.computeIfAbsent(UUID.fromString(rs.getString(1)), k -> new HashSet<>()).add(UUID.fromString(rs.getString(2)));
        }
      }
      Map<UUID, Group> groups = new HashMap<>();
      try (PreparedStatement ps = c.prepareStatement("SELECT id, owner, name FROM claims_groups");
          ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          UUID id = UUID.fromString(rs.getString(1));
          groups.put(id, new Group(id, UUID.fromString(rs.getString(2)), rs.getString(3), members.getOrDefault(id, Set.of())));
        }
      }
      Map<UUID, Long> bonuses = new HashMap<>();
      try (PreparedStatement ps = c.prepareStatement("SELECT player, bonus_blocks FROM claims_players");
          ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          bonuses.put(UUID.fromString(rs.getString(1)), rs.getLong(2));
        }
      }
      synchronized (lock) {
        nextId = Math.max(nextId, highest + 1);
        Map<UUID, Map<Long, Region[]>> chunks = new HashMap<>();
        Map<Long, Region> byId = new HashMap<>();
        for (Region r : regions) {
          byId.put(r.id(), r);
          add(chunks.computeIfAbsent(r.world(), w -> new HashMap<>()), r);
          nextId = Math.max(nextId, r.id() + 1);
        }
        index = new Index(chunks, byId, groups);
        bonus.putAll(bonuses);
        created.putAll(createdAt);
        named.putAll(claimNames);
        flagged.putAll(flags);
      }
      return null;
    }));
  }

  // RegionService

  @Override
  public Optional<Region> regionAt(Location location) {
    World world = location.getWorld();
    return world == null ? Optional.empty() : regionAt(world.getUID(), location.getBlockX(), location.getBlockZ());
  }

  @Override
  public Optional<Region> regionAt(UUID world, int x, int z) {
    Map<Long, Region[]> chunks = index.chunks().get(world);
    Region[] cell = chunks == null ? null : chunks.get(chunk(x >> 4, z >> 4));
    Region claim = null;
    if (cell != null) {
      for (Region r : cell) {
        if (r.contains(x, z)) {
          // Subclaims don't overlap each other, so at most one holds the spot.
          if (r.subclaim()) {
            return Optional.of(r);
          }
          claim = r;
        }
      }
    }
    return Optional.ofNullable(claim);
  }

  @Override
  public boolean allows(UUID player, Location location, Trust level) {
    if (ignoring.contains(player)) {
      return true;
    }
    Region region = regionAt(location).orElse(null);
    return region == null || allows(player, region, level);
  }

  /** Whether {@code player} may do what {@code level} covers in {@code region}, counting {@code /claim ignore}. */
  boolean allows(UUID player, Region region, Trust level) {
    Trust has = trustOf(player, region);
    return ignoring.contains(player) || has != null && has.covers(level);
  }

  @Override
  public Trust trustOf(UUID player, Region region) {
    if (region.owner().equals(player) || staff(player, region)) {
      return Trust.MANAGE;
    }
    Index i = index;
    Trust best = granted(player, region, i.groups());
    Region claim = region.subclaim() && !region.restricted() ? i.byId().get(region.parent()) : null;
    if (claim != null) {
      Trust inherited = granted(player, claim, i.groups());
      if (inherited != null && (best == null || inherited.covers(best))) {
        best = inherited;
      }
    }
    return best;
  }

  /** The highest trust {@code region}'s own list gives {@code player}, or null. */
  private static Trust granted(UUID player, Region region, Map<UUID, Group> groups) {
    Trust best = null;
    for (Map.Entry<UUID, Trust> e : region.trust().entrySet()) {
      UUID who = e.getKey();
      Group group = groups.get(who);
      // Only the owner's groups count, so another player can't grant trust here by adding members.
      boolean counts = who.equals(player) || who.equals(Region.PUBLIC)
          || group != null && group.owner().equals(region.owner()) && group.members().contains(player);
      if (counts && (best == null || e.getValue().covers(best))) {
        best = e.getValue();
      }
    }
    return best;
  }

  /** Whether {@code region} is the server's and {@code player} is online with {@code w.claims.admin}, so they manage it. */
  boolean staff(UUID player, Region region) {
    if (!region.owner().equals(Region.SERVER)) {
      return false;
    }
    Player online = host.getServer().getPlayer(player);
    return online != null && online.hasPermission("w.claims.admin");
  }

  // ponytail: scans every claim; keep a per-owner list if servers reach tens of thousands of claims.
  @Override
  public List<Region> regionsOf(UUID owner) {
    return index.byId().values().stream().filter(r -> !r.subclaim() && r.owner().equals(owner))
        .sorted(Comparator.comparingLong(Region::id)).toList();
  }

  // ponytail: scans every claim, like regionsOf.
  @Override
  public List<Region> subclaimsOf(Region claim) {
    return index.byId().values().stream().filter(r -> r.parent() == claim.id()).sorted(Comparator.comparingLong(Region::id)).toList();
  }

  Optional<Region> byId(long id) {
    return Optional.ofNullable(index.byId().get(id));
  }

  /** Every claim and subclaim, in no order. */
  List<Region> all() {
    return List.copyOf(index.byId().values());
  }

  /** A token that changes whenever a claim or subclaim does, for code that polls. Compare it with ==. */
  Object version() {
    return index.byId();
  }

  /** When the claim came to W, in epoch ms; now for one this instance doesn't know. */
  long createdAt(long id) {
    Long at = created.get(id);
    return at == null ? clock.millis() : at;
  }

  // GroupService

  @Override
  public Optional<Group> group(UUID id) {
    return Optional.ofNullable(index.groups().get(id));
  }

  @Override
  public Optional<Group> group(UUID owner, String name) {
    return index.groups().values().stream().filter(g -> g.owner().equals(owner) && g.name().equalsIgnoreCase(name)).findFirst();
  }

  // ponytail: scans every group, like regionsOf.
  @Override
  public List<Group> groupsOf(UUID owner) {
    return index.groups().values().stream().filter(g -> g.owner().equals(owner))
        .sorted(Comparator.comparing(Group::name, String.CASE_INSENSITIVE_ORDER)).toList();
  }

  /** Makes an empty group. {@code name} must match {@link #GROUP_NAME}. */
  GroupChange createGroup(UUID owner, String name, Actor actor, String cause) {
    if (!GROUP_NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("not a group name: " + name);
    }
    synchronized (lock) {
      Optional<Group> taken = group(owner, name);
      if (taken.isPresent()) {
        return new GroupChange(GroupStatus.TAKEN, taken.get());
      }
      if (groupsOf(owner).size() >= MAX_GROUPS) {
        return new GroupChange(GroupStatus.LIMIT, null);
      }
      Group group = new Group(UUID.randomUUID(), owner, name, Set.of());
      putGroup(group.id(), group);
      long at = clock.millis();
      queue(c -> {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO claims_groups VALUES (?, ?, ?, ?)")) {
          ps.setString(1, group.id().toString());
          ps.setString(2, owner.toString());
          ps.setString(3, name);
          ps.setLong(4, at);
          ps.executeUpdate();
        }
        journal.record(c, moduleName, new JournalEvent("group.create", actor, subject(owner), cause, null, groupJson(group, null)));
      });
      return new GroupChange(GroupStatus.OK, group);
    }
  }

  /**
   * Deletes a group and its trust in every claim.
   *
   * @return the deleted group, or empty when it was already gone
   */
  Optional<Group> deleteGroup(UUID id, Actor actor, String cause) {
    synchronized (lock) {
      Group old = index.groups().get(id);
      if (old == null) {
        return Optional.empty();
      }
      List<Long> trusting = new ArrayList<>();
      for (Region r : List.copyOf(index.byId().values())) {
        if (r.trust().containsKey(id)) {
          Map<UUID, Trust> trust = new HashMap<>(r.trust());
          trust.remove(id);
          put(r, r.withTrust(trust));
          trusting.add(r.id());
        }
      }
      putGroup(id, null);
      trusting.sort(null);
      queue(c -> {
        for (String sql : List.of("DELETE FROM claims_trust WHERE player = ?", "DELETE FROM claims_group_members WHERE grp = ?",
            "DELETE FROM claims_groups WHERE id = ?")) {
          try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id.toString());
            ps.executeUpdate();
          }
        }
        journal.record(c, moduleName, new JournalEvent("group.delete", actor, subject(old.owner()), cause, groupJson(old, trusting), null));
      });
      return Optional.of(old);
    }
  }

  /** Adds {@code player} to a group when {@code in} is true, or takes them out of it. */
  GroupChange member(UUID id, UUID player, boolean in, Actor actor, String cause) {
    synchronized (lock) {
      Group old = index.groups().get(id);
      if (old == null) {
        return new GroupChange(GroupStatus.GONE, null);
      }
      if (old.members().contains(player) == in) {
        return new GroupChange(GroupStatus.UNCHANGED, old);
      }
      if (in && old.members().size() >= MAX_MEMBERS) {
        return new GroupChange(GroupStatus.LIMIT, old);
      }
      Set<UUID> members = new HashSet<>(old.members());
      if (in) {
        members.add(player);
      } else {
        members.remove(player);
      }
      Group group = new Group(id, old.owner(), old.name(), members);
      putGroup(id, group);
      queue(c -> {
        try (PreparedStatement ps = c.prepareStatement(in ? "INSERT INTO claims_group_members VALUES (?, ?)"
            : "DELETE FROM claims_group_members WHERE grp = ? AND player = ?")) {
          ps.setString(1, id.toString());
          ps.setString(2, player.toString());
          ps.executeUpdate();
        }
        journal.record(c, moduleName, new JournalEvent("group.member", actor, subject(player), cause,
            memberJson(old, player, !in), memberJson(old, player, in)));
      });
      return new GroupChange(GroupStatus.OK, group);
    }
  }

  // Claim blocks

  long bonus(UUID player) {
    return bonus.getOrDefault(player, 0L);
  }

  /** Every claim block the player has: starting, earned by play time, and bonus. Read on the player's thread. */
  long allowance(Player player) {
    return allowance(player.getUniqueId(), player.getStatistic(Statistic.PLAY_ONE_MINUTE));
  }

  /** Every claim block a player with {@code playTicks} of vanilla play time has. */
  long allowance(UUID player, long playTicks) {
    ClaimsConfig c = config.get();
    long earned = Math.min(c.maxPlaytimeBlocks(), playTicks * c.blocksPerHour() / TICKS_PER_HOUR);
    return c.startingBlocks() + earned + bonus(player);
  }

  long used(UUID owner) {
    return regionsOf(owner).stream().mapToLong(Region::area).sum();
  }

  /**
   * Adds {@code delta} bonus blocks, which may be negative.
   *
   * @return the new bonus, or empty when it would go below 0
   */
  OptionalLong addBonus(UUID player, long delta, Actor actor, String cause) {
    synchronized (lock) {
      long before = bonus(player);
      long after;
      try {
        after = Math.addExact(before, delta);
      } catch (ArithmeticException e) {
        return OptionalLong.empty();
      }
      if (after < 0) {
        return OptionalLong.empty();
      }
      bonus.put(player, after);
      queue(c -> {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO claims_players VALUES (?, ?)"
            + " ON CONFLICT (player) DO UPDATE SET bonus_blocks = excluded.bonus_blocks")) {
          ps.setString(1, player.toString());
          ps.setLong(2, after);
          ps.executeUpdate();
        }
        journal.record(c, moduleName, new JournalEvent("claim.blocks", actor, subject(player), cause,
            "{\"bonus\":" + before + "}", "{\"bonus\":" + after + "}"));
      });
      return OptionalLong.of(after);
    }
  }

  // Admin bypass

  /** Turns {@code /claim ignore} on or off. @return whether it is now on */
  boolean toggleIgnore(UUID player) {
    if (ignoring.remove(player)) {
      return false;
    }
    ignoring.add(player);
    return true;
  }

  boolean ignoring(UUID player) {
    return ignoring.contains(player);
  }

  void forget(UUID player) {
    ignoring.remove(player);
  }

  // Changes

  /** Claims the rectangle between two corners, paid from {@code allowance} minus what the owner's other claims use. */
  Outcome create(UUID owner, UUID world, int x1, int z1, int x2, int z2, long allowance, Actor actor, String cause) {
    int minX = Math.min(x1, x2);
    int minZ = Math.min(z1, z2);
    int maxX = Math.max(x1, x2);
    int maxZ = Math.max(z1, z2);
    synchronized (lock) {
      long free = allowance - used(owner);
      Outcome refused = check(world, minX, minZ, maxX, maxZ, 0, free, 0);
      if (refused != null) {
        return refused;
      }
      Region region = new Region(nextId++, world, owner, minX, minZ, maxX, maxZ, Map.of());
      long at = clock.millis();
      created.put(region.id(), at);
      put(null, region);
      queue(c -> {
        insert(c, region, at);
        journal.record(c, moduleName, new JournalEvent("claim.create", actor, subject(owner), cause, null, json(region)));
      });
      return new Outcome(Status.OK, region, null, region.area(), free - region.area());
    }
  }

  /**
   * Makes a subclaim between two corners inside claim {@code claimId}. It has the claim's owner, no
   * trust of its own yet, and costs no claim blocks.
   */
  Outcome subdivide(long claimId, int x1, int z1, int x2, int z2, Actor actor, String cause) {
    int minX = Math.min(x1, x2);
    int minZ = Math.min(z1, z2);
    int maxX = Math.max(x1, x2);
    int maxZ = Math.max(z1, z2);
    synchronized (lock) {
      Region claim = index.byId().get(claimId);
      if (claim == null || claim.subclaim()) {
        return new Outcome(Status.GONE, null, null, 0, 0);
      }
      if (!claim.owner().equals(Region.SERVER) && subclaimsOf(claim).size() >= MAX_SUBCLAIMS) {
        return new Outcome(Status.LIMIT, null, null, MAX_SUBCLAIMS, 0);
      }
      Outcome refused = checkSubclaim(claim, minX, minZ, maxX, maxZ, 0);
      if (refused != null) {
        return refused;
      }
      Region region = new Region(nextId++, claim.world(), claim.owner(), minX, minZ, maxX, maxZ, Map.of(), claim.id(), false);
      long at = clock.millis();
      created.put(region.id(), at);
      put(null, region);
      queue(c -> {
        insert(c, region, at);
        journal.record(c, moduleName, new JournalEvent("claim.create", actor, subject(region.owner()), cause, null, json(region)));
      });
      return new Outcome(Status.OK, region, null, 0, 0);
    }
  }

  /**
   * Sets whether trust in the claim around a subclaim stops at its edge.
   *
   * @return the subclaim afterwards, or empty when it was deleted first
   */
  Optional<Region> restrict(long id, boolean restricted, Actor actor, String cause) {
    synchronized (lock) {
      Region old = index.byId().get(id);
      if (old == null || !old.subclaim()) {
        return Optional.empty();
      }
      if (old.restricted() == restricted) {
        return Optional.of(old);
      }
      Region region = old.withRestricted(restricted);
      put(old, region);
      queue(c -> {
        try (PreparedStatement ps = c.prepareStatement("UPDATE claims_claims SET restricted = ? WHERE id = ?")) {
          ps.setInt(1, restricted ? 1 : 0);
          ps.setLong(2, id);
          ps.executeUpdate();
        }
        journal.record(c, moduleName, new JournalEvent("claim.restrict", actor, subject(old.owner()), cause,
            "{\"claim\":" + id + ",\"restricted\":" + !restricted + "}", "{\"claim\":" + id + ",\"restricted\":" + restricted + "}"));
      });
      return Optional.of(region);
    }
  }

  /** The claim or subclaim's name, or null. */
  String claimName(long id) {
    return named.get(id);
  }

  /** Whether {@code flag} is on in {@code region}: its claim's own setting, or else the config's. */
  boolean flag(Region region, Flag flag) {
    Boolean set = flagSet(region.subclaim() ? region.parent() : region.id(), flag);
    return set != null ? set : flag.rule(config.get().flags()).enabled();
  }

  /** Whether {@code player} may change {@code flag} in claims they own: when the config lets owners, and always for admins. */
  boolean canChange(Player player, Flag flag) {
    return flag.rule(config.get().flags()).ownersCanChange() || player.hasPermission("w.claims.admin") || ignoring(player.getUniqueId());
  }

  /** The claim's own setting for {@code flag}, or null when it follows the config. */
  Boolean flagSet(long id, Flag flag) {
    Map<Flag, Boolean> set = flagged.get(id);
    return set == null ? null : set.get(flag);
  }

  /**
   * Names a claim or subclaim, or clears its name when {@code name} is null. A name must match {@link #CLAIM_NAME}.
   *
   * @return the claim, or empty when it was deleted first
   */
  Optional<Region> rename(long id, String name, Actor actor, String cause) {
    if (name != null && !CLAIM_NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("not a claim name: " + name);
    }
    synchronized (lock) {
      Region region = index.byId().get(id);
      if (region == null) {
        return Optional.empty();
      }
      String before = named.get(id);
      if (Objects.equals(before, name)) {
        return Optional.of(region);
      }
      if (name == null) {
        named.remove(id);
      } else {
        named.put(id, name);
      }
      // Republish the claim so version() changes and web maps redraw its label.
      put(region, region);
      queue(c -> {
        try (PreparedStatement ps = c.prepareStatement("UPDATE claims_claims SET name = ? WHERE id = ?")) {
          ps.setString(1, name);
          ps.setLong(2, id);
          ps.executeUpdate();
        }
        journal.record(c, moduleName, new JournalEvent("claim.name", actor, subject(region.owner()), cause, nameJson(id, before),
            nameJson(id, name)));
      });
      return Optional.of(region);
    }
  }

  /**
   * Turns a flag on or off in a claim, or back to the config's setting when {@code on} is null.
   *
   * @return the claim, or empty when it was deleted first or is a subclaim
   */
  Optional<Region> setFlag(long id, Flag flag, Boolean on, Actor actor, String cause) {
    synchronized (lock) {
      Region region = index.byId().get(id);
      if (region == null || region.subclaim()) {
        return Optional.empty();
      }
      Boolean before = flagSet(id, flag);
      if (Objects.equals(before, on)) {
        return Optional.of(region);
      }
      Map<Flag, Boolean> set = new EnumMap<>(Flag.class);
      set.putAll(flagged.getOrDefault(id, Map.of()));
      if (on == null) {
        set.remove(flag);
      } else {
        set.put(flag, on);
      }
      if (set.isEmpty()) {
        flagged.remove(id);
      } else {
        flagged.put(id, set);
      }
      String stored = flagsText(set);
      queue(c -> {
        try (PreparedStatement ps = c.prepareStatement("UPDATE claims_claims SET flags = ? WHERE id = ?")) {
          ps.setString(1, stored);
          ps.setLong(2, id);
          ps.executeUpdate();
        }
        journal.record(c, moduleName, new JournalEvent("claim.flag", actor, subject(region.owner()), cause,
            flagJson(id, flag, before), flagJson(id, flag, on)));
      });
      return Optional.of(region);
    }
  }

  /** Flags as stored: {@code pvp=off,fire=on}. */
  static String flagsText(Map<Flag, Boolean> flags) {
    return flags.entrySet().stream().map(e -> e.getKey().key() + "=" + (e.getValue() ? "on" : "off")).collect(Collectors.joining(","));
  }

  /** {@link #flagsText} read back. Flags this version doesn't know are skipped. */
  static Map<Flag, Boolean> flags(String text) {
    Map<Flag, Boolean> flags = new EnumMap<>(Flag.class);
    for (String pair : text == null ? new String[0] : text.split(",")) {
      String[] kv = pair.split("=", 2);
      Flag flag = kv.length < 2 ? null : Arrays.stream(Flag.values()).filter(f -> f.key().equals(kv[0])).findFirst().orElse(null);
      if (flag != null) {
        flags.put(flag, kv[1].equals("on"));
      }
    }
    return flags;
  }

  /**
   * Adds claims made by another plugin as they were there, with their trust, skipping the size and
   * claim-block checks. A claim that would overlap one already in W, or an earlier one in the list,
   * is refused. Each claim's subclaims come with it. The index is published once, so thousands of
   * claims cost one copy of it.
   *
   * @param type the journal event, such as {@code claim.import}
   * @return one outcome per claim, in order: {@link Status#OK} or {@link Status#OVERLAPS}
   */
  List<Outcome> adopt(List<Adopted> adopted, String type, Actor actor, String cause) {
    synchronized (lock) {
      Index i = index;
      Map<UUID, Map<Long, Region[]>> chunks = new HashMap<>(i.chunks());
      Set<UUID> copied = new HashSet<>();
      Map<Long, Region> byId = new HashMap<>(i.byId());
      List<Outcome> outcomes = new ArrayList<>();
      Map<Region, String> made = new LinkedHashMap<>();
      Map<Region, List<Region>> subclaims = new HashMap<>();
      for (Adopted c : adopted) {
        Region conflict = overlap(chunks, c.world(), c.minX(), c.minZ(), c.maxX(), c.maxZ(), 0, 0);
        if (conflict != null) {
          outcomes.add(new Outcome(Status.OVERLAPS, null, conflict, 0, 0));
          continue;
        }
        Region region = new Region(nextId++, c.world(), c.owner(), c.minX(), c.minZ(), c.maxX(), c.maxZ(), c.trust());
        List<Region> subs = new ArrayList<>();
        for (Adopted sub : c.subclaims()) {
          if (!region.encloses(sub.minX(), sub.minZ(), sub.maxX(), sub.maxZ())
              || subs.stream().anyMatch(o -> o.overlaps(sub.minX(), sub.minZ(), sub.maxX(), sub.maxZ()))) {
            throw new IllegalArgumentException(sub.from() + " is outside " + c.from() + " or overlaps another of its subclaims");
          }
          subs.add(new Region(nextId++, c.world(), c.owner(), sub.minX(), sub.minZ(), sub.maxX(), sub.maxZ(), sub.trust(), region.id(),
              sub.restricted()));
        }
        if (copied.add(c.world())) {
          chunks.put(c.world(), new HashMap<>(chunks.getOrDefault(c.world(), Map.of())));
        }
        for (Region r : concat(region, subs)) {
          add(chunks.get(c.world()), r);
          byId.put(r.id(), r);
        }
        made.put(region, c.from());
        subclaims.put(region, subs);
        outcomes.add(new Outcome(Status.OK, region, null, region.area(), 0));
      }
      if (made.isEmpty()) {
        return outcomes;
      }
      long at = clock.millis();
      made.keySet().forEach(r -> concat(r, subclaims.get(r)).forEach(x -> created.put(x.id(), at)));
      index = new Index(chunks, byId, i.groups());
      queue(conn -> {
        try (PreparedStatement trust = conn.prepareStatement("INSERT INTO claims_trust VALUES (?, ?, ?)")) {
          for (Map.Entry<Region, String> e : made.entrySet()) {
            Region region = e.getKey();
            for (Region r : concat(region, subclaims.get(region))) {
              insert(conn, r, at);
              for (Map.Entry<UUID, Trust> t : r.trust().entrySet()) {
                trust.setLong(1, r.id());
                trust.setString(2, t.getKey().toString());
                trust.setString(3, name(t.getValue()));
                trust.executeUpdate();
              }
            }
            journal.record(conn, moduleName, new JournalEvent(type, actor, subject(region.owner()), cause, null,
                adoptedJson(region, subclaims.get(region), e.getValue())));
          }
        }
      });
      return outcomes;
    }
  }

  /** A claim sharing land with the rectangle, if any. Read without the lock: it may be stale by the time it returns. */
  Optional<Region> overlapping(UUID world, int minX, int minZ, int maxX, int maxZ) {
    return Optional.ofNullable(overlap(world, minX, minZ, maxX, maxZ, 0, 0));
  }

  private static List<Region> concat(Region claim, List<Region> subclaims) {
    List<Region> all = new ArrayList<>(subclaims.size() + 1);
    all.add(claim);
    all.addAll(subclaims);
    return all;
  }

  private static void insert(Connection c, Region region, long at) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement("INSERT INTO claims_claims (id, world, owner, min_x, min_z, max_x, max_z, created_at,"
        + " parent, restricted) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
      ps.setLong(1, region.id());
      ps.setString(2, region.world().toString());
      ps.setString(3, region.owner().toString());
      ps.setInt(4, region.minX());
      ps.setInt(5, region.minZ());
      ps.setInt(6, region.maxX());
      ps.setInt(7, region.maxZ());
      ps.setLong(8, at);
      ps.setLong(9, region.parent());
      ps.setInt(10, region.restricted() ? 1 : 0);
      ps.executeUpdate();
    }
  }

  /**
   * Moves a claim's corners. Only growth is paid for; shrinking frees blocks. A claim must keep its
   * subclaims inside it, and a subclaim must stay inside its claim; subclaims cost nothing.
   */
  Outcome resize(long id, int x1, int z1, int x2, int z2, long allowance, Actor actor, String cause) {
    int minX = Math.min(x1, x2);
    int minZ = Math.min(z1, z2);
    int maxX = Math.max(x1, x2);
    int maxZ = Math.max(z1, z2);
    synchronized (lock) {
      Region old = index.byId().get(id);
      if (old == null) {
        return new Outcome(Status.GONE, null, null, 0, 0);
      }
      long free = old.subclaim() ? 0 : allowance - used(old.owner());
      Outcome refused;
      if (old.subclaim()) {
        Region claim = index.byId().get(old.parent());
        refused = claim == null ? new Outcome(Status.GONE, null, null, 0, 0) : checkSubclaim(claim, minX, minZ, maxX, maxZ, id);
      } else {
        refused = check(old.world(), minX, minZ, maxX, maxZ, id, free, old.area());
        Region moved = old.withCorners(minX, minZ, maxX, maxZ);
        Region cut = subclaimsOf(old).stream().filter(sub -> !moved.encloses(sub.minX(), sub.minZ(), sub.maxX(), sub.maxZ()))
            .findFirst().orElse(null);
        if (refused == null && cut != null) {
          refused = new Outcome(Status.CUTS_SUBCLAIM, null, cut, 0, free);
        }
      }
      if (refused != null) {
        return refused;
      }
      Region region = old.withCorners(minX, minZ, maxX, maxZ);
      put(old, region);
      queue(c -> {
        try (PreparedStatement ps = c.prepareStatement("UPDATE claims_claims SET min_x = ?, min_z = ?, max_x = ?, max_z = ? WHERE id = ?")) {
          ps.setInt(1, minX);
          ps.setInt(2, minZ);
          ps.setInt(3, maxX);
          ps.setInt(4, maxZ);
          ps.setLong(5, id);
          ps.executeUpdate();
        }
        journal.record(c, moduleName, new JournalEvent("claim.resize", actor, subject(old.owner()), cause, json(old), json(region)));
      });
      long needed = old.subclaim() ? 0 : region.area() - old.area();
      return new Outcome(Status.OK, region, null, needed, free - needed);
    }
  }

  /** Deletes a claim with its subclaims, or one subclaim. @return the deleted claim, or empty when it was already gone */
  Optional<Region> delete(long id, Actor actor, String cause) {
    return remove(id, "claim.delete", actor, cause);
  }

  /** Removes a claim for inactivity, which {@link #restore} can undo. @return the claim, or empty when it was already gone */
  Optional<Region> expire(long id, Actor actor, String cause) {
    return remove(id, "claim.expire", actor, cause);
  }

  /** Journals the claim with its trust and subclaims, so it can be brought back. */
  private Optional<Region> remove(long id, String type, Actor actor, String cause) {
    synchronized (lock) {
      Region old = index.byId().get(id);
      if (old == null) {
        return Optional.empty();
      }
      List<Region> subs = old.subclaim() ? List.of() : subclaimsOf(old);
      for (Region r : concat(old, subs)) {
        put(r, null);
        created.remove(r.id());
        named.remove(r.id());
        flagged.remove(r.id());
      }
      queue(c -> {
        for (String sql : List.of("DELETE FROM claims_trust WHERE claim = ? OR claim IN (SELECT id FROM claims_claims WHERE parent = ?)",
            "DELETE FROM claims_claims WHERE id = ? OR parent = ?")) {
          try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, id);
            ps.setLong(2, id);
            ps.executeUpdate();
          }
        }
        journal.record(c, moduleName, new JournalEvent(type, actor, subject(old.owner()), cause, removedJson(old, subs), null));
      });
      return Optional.of(old);
    }
  }

  // ponytail: brings back every removal the journal still has, so a claim the owner later abandoned can come back too;
  // skip removals older than their claim's newer events if admins hit that. Names and flags don't come back; journal them
  // in removedJson if owners miss them.
  /**
   * Brings back the owner's claims that were removed for inactivity, with their trust, for as long as
   * the journal keeps their removal. Each comes back with a new id and counts as new for inactivity.
   */
  CompletableFuture<Restore> restore(UUID owner, Actor actor, String cause) {
    return flush().thenCompose(v -> journal.recent("claim.expire", owner, 1_000)).thenApply(entries -> {
      // The newest removal of each piece of land: a claim restored and removed again is in the journal twice.
      Map<List<Object>, Adopted> removed = new LinkedHashMap<>();
      for (JournalService.Entry e : entries) {
        JournalEvent event = e.event();
        if (event.subject() != null && owner.equals(event.subject().uuid())) {
          Adopted a = removedClaim(owner, event.before());
          removed.putIfAbsent(List.of(a.world(), a.minX(), a.minZ(), a.maxX(), a.maxZ()), a);
        }
      }
      List<Region> has = regionsOf(owner);
      List<Adopted> missing = removed.values().stream().filter(a -> has.stream().noneMatch(r -> r.world().equals(a.world())
          && r.minX() == a.minX() && r.minZ() == a.minZ() && r.maxX() == a.maxX() && r.maxZ() == a.maxZ())).toList();
      List<Outcome> outcomes = adopt(missing, "claim.restore", actor, cause);
      Map<Adopted, Region> blocked = new LinkedHashMap<>();
      for (int i = 0; i < outcomes.size(); i++) {
        if (outcomes.get(i).status() != Status.OK) {
          blocked.put(missing.get(i), outcomes.get(i).conflict());
        }
      }
      return new Restore(missing.size() - blocked.size(), removed.size() - missing.size(), blocked);
    });
  }

  /** A claim as {@link #removedJson} journalled it. */
  private static Adopted removedClaim(UUID owner, String json) {
    return removedClaim(owner, JsonParser.parseString(json).getAsJsonObject());
  }

  private static Adopted removedClaim(UUID owner, JsonObject o) {
    Map<UUID, Trust> trust = new HashMap<>();
    for (Map.Entry<String, JsonElement> t : o.getAsJsonObject("trust").entrySet()) {
      trust.put(t.getKey().equals("public") ? Region.PUBLIC : UUID.fromString(t.getKey()),
          Trust.valueOf(t.getValue().getAsString().toUpperCase(Locale.ROOT)));
    }
    List<Adopted> subclaims = new ArrayList<>();
    if (o.has("subclaims")) {
      o.getAsJsonArray("subclaims").forEach(sub -> subclaims.add(removedClaim(owner, sub.getAsJsonObject())));
    }
    return new Adopted("claim:" + o.get("id").getAsLong(), UUID.fromString(o.get("world").getAsString()), owner,
        o.get("min_x").getAsInt(), o.get("min_z").getAsInt(), o.get("max_x").getAsInt(), o.get("max_z").getAsInt(), trust,
        o.has("restricted") && o.get("restricted").getAsBoolean(), subclaims);
  }

  /**
   * Sets what {@code player} (a player, a group id or {@link Region#PUBLIC}) may do in a claim, or
   * removes their trust when {@code level} is null.
   *
   * @return the claim afterwards, or empty when it was deleted first
   */
  Optional<Region> trust(long id, UUID player, Trust level, Actor actor, String cause) {
    synchronized (lock) {
      Region old = index.byId().get(id);
      if (old == null) {
        return Optional.empty();
      }
      Trust before = old.trust().get(player);
      if (before == level) {
        return Optional.of(old);
      }
      Map<UUID, Trust> trust = new HashMap<>(old.trust());
      if (level == null) {
        trust.remove(player);
      } else {
        trust.put(player, level);
      }
      Region region = old.withTrust(trust);
      put(old, region);
      boolean group = index.groups().containsKey(player);
      queue(c -> {
        if (level == null) {
          try (PreparedStatement ps = c.prepareStatement("DELETE FROM claims_trust WHERE claim = ? AND player = ?")) {
            ps.setLong(1, id);
            ps.setString(2, player.toString());
            ps.executeUpdate();
          }
        } else {
          try (PreparedStatement ps = c.prepareStatement("INSERT INTO claims_trust VALUES (?, ?, ?)"
              + " ON CONFLICT (claim, player) DO UPDATE SET level = excluded.level")) {
            ps.setLong(1, id);
            ps.setString(2, player.toString());
            ps.setString(3, name(level));
            ps.executeUpdate();
          }
        }
        String who = player.equals(Region.PUBLIC) ? "public" : group ? "group:" + player : player.toString();
        journal.record(c, moduleName, new JournalEvent("claim.trust", actor, player.equals(Region.PUBLIC) || group ? null : subject(player),
            cause, trustJson(id, who, before), trustJson(id, who, level)));
      });
      return Optional.of(region);
    }
  }

  /** Completes once every change made so far is in the database. */
  CompletableFuture<Void> flush() {
    return submitFlush();
  }

  // Internals

  /** The refusal for a rectangle, or null when it can be claimed. Call under the lock. */
  private Outcome check(UUID world, int minX, int minZ, int maxX, int maxZ, long ignoreId, long free, long oldArea) {
    ClaimsConfig c = config.get();
    long area = (long) (maxX - minX + 1) * (maxZ - minZ + 1);
    if (maxX - minX + 1 < c.minWidth() || maxZ - minZ + 1 < c.minWidth()) {
      return new Outcome(Status.TOO_NARROW, null, null, c.minWidth(), free);
    }
    if (area < c.minArea()) {
      return new Outcome(Status.TOO_SMALL, null, null, c.minArea(), free);
    }
    Region conflict = overlap(world, minX, minZ, maxX, maxZ, ignoreId, 0);
    if (conflict != null) {
      return new Outcome(Status.OVERLAPS, null, conflict, 0, free);
    }
    if (area - oldArea > free) {
      return new Outcome(Status.NOT_ENOUGH_BLOCKS, null, null, area - oldArea, free);
    }
    return null;
  }

  /** The refusal for a subclaim of {@code claim}, or null when it fits. Subclaims have no minimum size. Call under the lock. */
  private Outcome checkSubclaim(Region claim, int minX, int minZ, int maxX, int maxZ, long ignoreId) {
    if (!claim.encloses(minX, minZ, maxX, maxZ)) {
      return new Outcome(Status.OUTSIDE, null, claim, 0, 0);
    }
    Region conflict = overlap(claim.world(), minX, minZ, maxX, maxZ, ignoreId, claim.id());
    return conflict == null ? null : new Outcome(Status.OVERLAPS, null, conflict, 0, 0);
  }

  /** A region in {@code parent}, or a claim when it is 0, sharing land with the rectangle. */
  private Region overlap(UUID world, int minX, int minZ, int maxX, int maxZ, long ignoreId, long parent) {
    return overlap(index.chunks(), world, minX, minZ, maxX, maxZ, ignoreId, parent);
  }

  // A claim's subclaims are inside it, so claims only need checking against claims.
  private static Region overlap(Map<UUID, Map<Long, Region[]>> worlds, UUID world, int minX, int minZ, int maxX, int maxZ,
      long ignoreId, long parent) {
    Map<Long, Region[]> chunks = worlds.get(world);
    if (chunks == null) {
      return null;
    }
    for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
      for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
        Region[] cell = chunks.get(chunk(cx, cz));
        if (cell != null) {
          for (Region r : cell) {
            if (r.id() != ignoreId && r.parent() == parent && r.overlaps(minX, minZ, maxX, maxZ)) {
              return r;
            }
          }
        }
      }
    }
    return null;
  }

  // ponytail: copies the world's chunk map on every change; fine for thousands of claims, shard it past that.
  /** Replaces {@code old} with {@code now} (either may be null) and publishes a new index. Call under the lock. */
  private void put(Region old, Region now) {
    Index i = index;
    UUID world = (now != null ? now : old).world();
    Map<UUID, Map<Long, Region[]>> chunks = new HashMap<>(i.chunks());
    Map<Long, Region[]> cells = new HashMap<>(chunks.getOrDefault(world, Map.of()));
    Map<Long, Region> byId = new HashMap<>(i.byId());
    if (old != null) {
      byId.remove(old.id());
      forEachChunk(old, key -> {
        Region[] kept = Arrays.stream(cells.get(key)).filter(r -> r.id() != old.id()).toArray(Region[]::new);
        if (kept.length == 0) {
          cells.remove(key);
        } else {
          cells.put(key, kept);
        }
      });
    }
    if (now != null) {
      byId.put(now.id(), now);
      add(cells, now);
    }
    chunks.put(world, cells);
    index = new Index(chunks, byId, i.groups());
  }

  /** Replaces the group with {@code id} by {@code now}, or removes it when null. Call under the lock. */
  private void putGroup(UUID id, Group now) {
    Index i = index;
    Map<UUID, Group> groups = new HashMap<>(i.groups());
    if (now == null) {
      groups.remove(id);
    } else {
      groups.put(id, now);
    }
    index = new Index(i.chunks(), i.byId(), groups);
  }

  private static void add(Map<Long, Region[]> cells, Region r) {
    forEachChunk(r, key -> {
      Region[] cell = cells.get(key);
      Region[] grown = cell == null ? new Region[1] : Arrays.copyOf(cell, cell.length + 1);
      grown[grown.length - 1] = r;
      cells.put(key, grown);
    });
  }

  private static void forEachChunk(Region r, LongConsumer action) {
    for (int cx = r.minX() >> 4; cx <= r.maxX() >> 4; cx++) {
      for (int cz = r.minZ() >> 4; cz <= r.maxZ() >> 4; cz++) {
        action.accept(chunk(cx, cz));
      }
    }
  }

  private static long chunk(int cx, int cz) {
    return ((long) cx << 32) | (cz & 0xffffffffL);
  }

  private void queue(Change change) {
    pending.add(change);
    if (!flushQueued) {
      flushQueued = true;
      submitFlush();
    }
  }

  /**
   * Queues a write that takes every pending change when it runs. Writes run in submission order. A
   * failed write is rolled back and its changes go back to the front of the queue, still in order,
   * for the next change or shutdown.
   */
  private CompletableFuture<Void> submitFlush() {
    AtomicReference<List<Change>> taken = new AtomicReference<>(List.of());
    return storage.<Void>write(c -> {
      List<Change> batch;
      synchronized (lock) {
        batch = pending;
        pending = new ArrayList<>();
        flushQueued = false;
      }
      taken.set(batch);
      for (Change change : batch) {
        change.save(c);
      }
      return null;
    }).whenComplete((v, error) -> {
      List<Change> batch = taken.getAndSet(List.of());
      if (error != null) {
        synchronized (lock) {
          List<Change> retry = new ArrayList<>(batch);
          retry.addAll(pending);
          pending = retry;
          // A write that failed before it took the batch leaves it pending: let the next change queue a write.
          flushQueued = false;
        }
      }
      if (error != null && !batch.isEmpty()) {
        log.log(Level.SEVERE, batch.size() + " claim changes are not saved yet; they stay in memory and are retried with the"
            + " next change or shutdown", error);
      }
    });
  }

  private Actor subject(UUID player) {
    String name = names.apply(player);
    return new Actor(player, name == null ? player.toString() : name);
  }

  static String name(Trust level) {
    return level.name().toLowerCase(Locale.ROOT);
  }

  /** A subclaim also names its claim, and says when it is restricted. */
  private static String json(Region r) {
    return "{\"id\":%d,\"world\":\"%s\",\"min_x\":%d,\"min_z\":%d,\"max_x\":%d,\"max_z\":%d,\"area\":%d%s}"
        .formatted(r.id(), r.world(), r.minX(), r.minZ(), r.maxX(), r.maxZ(), r.area(),
            r.subclaim() ? ",\"parent\":" + r.parent() + (r.restricted() ? ",\"restricted\":true" : "") : "");
  }

  /** {@link #json} with who is trusted: players and groups by UUID, and {@code public}. */
  private static String trustedJson(Region r) {
    String trusted = r.trust().entrySet().stream()
        .map(e -> "\"" + (e.getKey().equals(Region.PUBLIC) ? "public" : e.getKey().toString()) + "\":\"" + name(e.getValue()) + "\"")
        .sorted().collect(Collectors.joining(","));
    String claim = json(r);
    return claim.substring(0, claim.length() - 1) + ",\"trust\":{" + trusted + "}}";
  }

  /** {@link #trustedJson} with its subclaims, if it has any. */
  private static String removedJson(Region r, List<Region> subclaims) {
    String claim = trustedJson(r);
    return subclaims.isEmpty() ? claim : claim.substring(0, claim.length() - 1) + ",\"subclaims\":["
        + subclaims.stream().map(Claims::trustedJson).collect(Collectors.joining(",")) + "]}";
  }

  /** {@code from} needs no escaping: see {@link Adopted#from}. */
  private static String adoptedJson(Region r, List<Region> subclaims, String from) {
    String claim = removedJson(r, subclaims);
    return claim.substring(0, claim.length() - 1) + ",\"from\":\"" + from + "\"}";
  }

  /** Names need no escaping: {@link #GROUP_NAME} allows no quotes or backslashes. */
  private static String groupJson(Group g, List<Long> claims) {
    String members = g.members().stream().map(UUID::toString).sorted().map(u -> "\"" + u + "\"").collect(Collectors.joining(","));
    return "{\"id\":\"%s\",\"name\":\"%s\",\"members\":[%s]%s}".formatted(g.id(), g.name(), members,
        claims == null ? "" : ",\"claims\":" + claims.toString().replace(" ", ""));
  }

  private static String memberJson(Group g, UUID player, boolean member) {
    return "{\"group\":\"%s\",\"name\":\"%s\",\"player\":\"%s\",\"member\":%s}".formatted(g.id(), g.name(), player, member);
  }

  /** Names need no escaping: {@link #CLAIM_NAME} allows no quotes or backslashes. */
  private static String nameJson(long claim, String name) {
    return "{\"claim\":%d,\"name\":%s}".formatted(claim, name == null ? "null" : "\"" + name + "\"");
  }

  private static String flagJson(long claim, Flag flag, Boolean on) {
    return "{\"claim\":%d,\"flag\":\"%s\",\"on\":%s}".formatted(claim, flag.key(), on);
  }

  private static String trustJson(long claim, String player, Trust level) {
    return "{\"claim\":%d,\"player\":\"%s\",\"level\":%s}".formatted(claim, player, level == null ? "null" : "\"" + name(level) + "\"");
  }
}
