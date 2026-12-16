package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.WStorage;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;

/**
 * Keys, crate history, placed crates and undelivered opens.
 *
 * <p>Everything is decided in memory, under the player's {@link PlayerData} lock, and each decision
 * is written as one transaction. Transactions add to what is stored instead of replacing it, so one
 * that fails takes nothing from the others.
 */
final class RewardsStore {

  static final List<String> MIGRATIONS = List.of("""
      CREATE TABLE w_rewards_keys (
        player_uuid TEXT NOT NULL,
        crate TEXT NOT NULL,
        amount INTEGER NOT NULL CHECK (amount >= 0),
        PRIMARY KEY (player_uuid, crate)) WITHOUT ROWID;
      CREATE TABLE w_rewards_opens (
        player_uuid TEXT NOT NULL,
        crate TEXT NOT NULL,
        opens INTEGER NOT NULL,
        misses INTEGER NOT NULL,
        last_at INTEGER NOT NULL,
        PRIMARY KEY (player_uuid, crate)) WITHOUT ROWID;
      CREATE TABLE w_rewards_wins (
        player_uuid TEXT NOT NULL,
        crate TEXT NOT NULL,
        reward TEXT NOT NULL,
        wins INTEGER NOT NULL,
        PRIMARY KEY (player_uuid, crate, reward)) WITHOUT ROWID;
      CREATE TABLE w_rewards_grants (
        id TEXT PRIMARY KEY,
        player_uuid TEXT NOT NULL,
        crate TEXT NOT NULL,
        keys_taken INTEGER NOT NULL,
        items BLOB,
        money INTEGER NOT NULL,
        currency TEXT NOT NULL,
        reward_keys TEXT NOT NULL,
        commands TEXT NOT NULL,
        state INTEGER NOT NULL,
        created_at INTEGER NOT NULL) WITHOUT ROWID;
      CREATE TABLE w_rewards_blocks (
        world_uuid TEXT NOT NULL,
        world_key TEXT NOT NULL,
        x INTEGER NOT NULL,
        y INTEGER NOT NULL,
        z INTEGER NOT NULL,
        crate TEXT NOT NULL,
        PRIMARY KEY (world_uuid, x, y, z)) WITHOUT ROWID;
      """);

  /** A block, by world UUID. */
  record Spot(UUID world, int x, int y, int z) {
    static Spot of(Block block) {
      return new Spot(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    /** The middle of the block's floor, or null while its world isn't loaded. */
    Location location() {
      World w = Bukkit.getWorld(world);
      return w == null ? null : new Location(w, x + 0.5, y, z + 0.5);
    }
  }

  /** Database work that returns nothing. */
  @FunctionalInterface
  interface Work {
    void run(Connection c) throws SQLException;
  }

  private final WStorage storage;
  private final JournalService journal;
  private final Logger log;
  // ponytail: everyone who ever had a key stays in memory, as homes and kits do (about 1 KB each); load on join if a server outgrows it
  private final Map<UUID, PlayerData> players = new ConcurrentHashMap<>();
  private final Map<Spot, String> blocks = new ConcurrentHashMap<>();
  private final CompletableFuture<Void> loaded;

  RewardsStore(WStorage storage, JournalService journal, Logger log) {
    this.storage = storage;
    this.journal = journal;
    this.log = log;
    this.loaded = storage.migrate(RewardsModule.MODULE_NAME, MIGRATIONS)
        .thenCompose(n -> storage.read(this::load))
        .thenCompose(v -> settleMoney());
    loaded.whenComplete((v, e) -> {
      if (e != null) log.log(Level.SEVERE, "Crates stay closed: their data in the W database could not be read", e);
    });
  }

  /** Completes when the data is in memory. Until then, and if it fails, no crate opens. */
  CompletableFuture<Void> loaded() {
    return loaded;
  }

  boolean ready() {
    return loaded.isDone() && !loaded.isCompletedExceptionally();
  }

  PlayerData player(UUID id) {
    return players.computeIfAbsent(id, k -> new PlayerData());
  }

  Collection<PlayerData> players() {
    return players.values();
  }

  Map<Spot, String> blocks() {
    return blocks;
  }

  // ---- loading

  private Void load(Connection c) throws SQLException {
    each(c, "SELECT player_uuid, crate, amount FROM w_rewards_keys WHERE amount > 0",
        rs -> player(uuid(rs, 1)).keys.put(rs.getString(2), rs.getInt(3)));
    each(c, "SELECT player_uuid, crate, opens, misses, last_at FROM w_rewards_opens", rs -> {
      PlayerData.Opens opens = player(uuid(rs, 1)).opens(rs.getString(2));
      opens.count = rs.getInt(3);
      opens.misses = rs.getInt(4);
      opens.lastAt = rs.getLong(5);
    });
    each(c, "SELECT player_uuid, crate, reward, wins FROM w_rewards_wins WHERE wins > 0",
        rs -> player(uuid(rs, 1)).opens(rs.getString(2)).wins.put(rs.getString(3), rs.getInt(4)));
    each(c, "SELECT id, player_uuid, crate, keys_taken, items, money, currency, reward_keys, commands, state"
        + " FROM w_rewards_grants ORDER BY created_at", rs -> {
      String commands = rs.getString(9);
      Grant grant = new Grant(rs.getString(1), uuid(rs, 2), rs.getString(3), rs.getInt(4), items(rs.getString(1), rs.getBytes(5)),
          rs.getLong(6), rs.getString(7), keys(rs.getString(8)), commands.isEmpty() ? List.of() : List.of(commands.split("\n")),
          rs.getInt(10), CompletableFuture.completedFuture(null));
      player(grant.player).grants.put(grant.id, grant);
    });
    each(c, "SELECT world_uuid, world_key, x, y, z, crate FROM w_rewards_blocks", rs -> {
      UUID world = uuid(rs, 1);
      NamespacedKey key = NamespacedKey.fromString(rs.getString(2));
      // A world folder restored without its uid.dat comes back under a new UUID, so fall back to its name.
      World byName = Bukkit.getWorld(world) == null && key != null ? Bukkit.getWorld(key) : null;
      blocks.put(new Spot(byName == null ? world : byName.getUID(), rs.getInt(3), rs.getInt(4), rs.getInt(5)), rs.getString(6));
    });
    return null;
  }

  private List<ItemStack> items(String grant, byte[] bytes) {
    if (bytes == null) return List.of();
    try {
      return List.of(ItemStack.deserializeItemsFromBytes(bytes));
    } catch (RuntimeException e) {
      log.log(Level.SEVERE, "The items of crate open " + grant
          + " can't be read, so they stay in the database. A datapack or plugin they need may be missing", e);
      return null;
    }
  }

  /**
   * Finds out whether money that was on its way when the server died has arrived. The economy writes
   * each payment and its journal event together, and the event names the open it is for.
   */
  private CompletableFuture<Void> settleMoney() {
    List<CompletableFuture<?>> checks = new ArrayList<>();
    for (PlayerData data : players.values()) {
      for (Grant grant : data.grants.values()) {
        if (!grant.has(Grant.MONEY_STARTED) || grant.has(Grant.MONEY)) continue;
        checks.add(journal.recent("economy.transfer", grant.player, 1000).thenAccept(events -> {
          boolean paid = events.stream().anyMatch(e -> e.event().cause().contains(grant.id));
          synchronized (data) {
            grant.state = paid ? grant.state | Grant.MONEY : grant.state & ~Grant.MONEY_STARTED;
          }
          saveState(grant, paid ? Grant.MONEY : 0, paid ? 0 : Grant.MONEY_STARTED);
        }));
      }
    }
    return CompletableFuture.allOf(checks.toArray(CompletableFuture[]::new));
  }

  private static UUID uuid(ResultSet rs, int column) throws SQLException {
    return UUID.fromString(rs.getString(column));
  }

  /** {@code vote:2,treasure:1}, as {@link #addGrant} writes it. */
  private static Map<String, Integer> keys(String text) {
    Map<String, Integer> out = new LinkedHashMap<>();
    if (text.isEmpty()) return out;
    for (String entry : text.split(",")) {
      int colon = entry.indexOf(':');
      out.put(entry.substring(0, colon), Integer.parseInt(entry.substring(colon + 1)));
    }
    return out;
  }

  @FunctionalInterface
  private interface Row {
    void read(ResultSet rs) throws SQLException;
  }

  private static void each(Connection c, String sql, Row row) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
      while (rs.next()) row.read(rs);
    }
  }

  // ---- writing

  /** Writes {@code work} as one transaction, after the ones before it. A failure is logged. */
  CompletableFuture<Void> write(String what, Work work) {
    return storage.<Void>write(c -> {
      work.run(c);
      return null;
    }).whenComplete((v, e) -> {
      if (e != null) log.log(Level.SEVERE, "Could not save " + what + " to the W database", e);
    });
  }

  void journal(Connection c, JournalEvent event) throws SQLException {
    journal.record(c, RewardsModule.MODULE_NAME, event);
  }

  void journal(String type, Actor actor, Actor subject, String cause, String after) {
    journal.record(RewardsModule.MODULE_NAME, new JournalEvent(type, actor, subject, cause, null, after));
  }

  private static void run(Connection c, String sql, Object... args) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
      ps.executeUpdate();
    }
  }

  static void addKeys(Connection c, UUID player, String crate, int amount) throws SQLException {
    if (amount < 0) {
      run(c, "UPDATE w_rewards_keys SET amount = amount + ? WHERE player_uuid = ? AND crate = ?", amount, player.toString(), crate);
    } else if (amount > 0) {
      run(c, """
          INSERT INTO w_rewards_keys (player_uuid, crate, amount) VALUES (?, ?, ?)
          ON CONFLICT (player_uuid, crate) DO UPDATE SET amount = amount + excluded.amount
          """, player.toString(), crate, amount);
    }
  }

  static void addOpens(Connection c, Grant g, int count, int misses, long at, Map<String, Integer> wins) throws SQLException {
    run(c, """
        INSERT INTO w_rewards_opens (player_uuid, crate, opens, misses, last_at) VALUES (?, ?, ?, ?, ?)
        ON CONFLICT (player_uuid, crate) DO UPDATE SET
          opens = opens + excluded.opens, misses = excluded.misses, last_at = excluded.last_at
        """, g.player.toString(), g.crate, count, misses, at);
    for (Map.Entry<String, Integer> win : wins.entrySet()) {
      run(c, """
          INSERT INTO w_rewards_wins (player_uuid, crate, reward, wins) VALUES (?, ?, ?, ?)
          ON CONFLICT (player_uuid, crate, reward) DO UPDATE SET wins = wins + excluded.wins
          """, g.player.toString(), g.crate, win.getKey(), win.getValue());
    }
  }

  static void addGrant(Connection c, Grant g, long at) throws SQLException {
    String keys = g.keys.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue()).collect(Collectors.joining(","));
    run(c, """
        INSERT INTO w_rewards_grants
          (id, player_uuid, crate, keys_taken, items, money, currency, reward_keys, commands, state, created_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """, g.id, g.player.toString(), g.crate, g.keysTaken, g.items.isEmpty() ? null : ItemStack.serializeItemsAsBytes(g.items),
        g.money, g.currency, keys, String.join("\n", g.commands), g.state, at);
  }

  static void setState(Connection c, String grant, int add, int remove) throws SQLException {
    run(c, "UPDATE w_rewards_grants SET state = (state | ?) & ~? WHERE id = ?", add, remove, grant);
  }

  CompletableFuture<Void> saveState(Grant grant, int add, int remove) {
    return write("a crate reward", c -> setState(c, grant.id, add, remove));
  }

  /** Keeps the row, without its items, until the player's saved data no longer mentions the open. */
  static void close(Connection c, String grant) throws SQLException {
    run(c, "UPDATE w_rewards_grants SET state = state | ?, items = NULL WHERE id = ?", Grant.CLOSED, grant);
  }

  static void delete(Connection c, String grant) throws SQLException {
    run(c, "DELETE FROM w_rewards_grants WHERE id = ?", grant);
  }

  void saveBlock(Spot spot, String worldKey, String crate) {
    blocks.put(spot, crate);
    write("a placed crate", c -> run(c, """
        INSERT INTO w_rewards_blocks (world_uuid, world_key, x, y, z, crate) VALUES (?, ?, ?, ?, ?, ?)
        ON CONFLICT (world_uuid, x, y, z) DO UPDATE SET crate = excluded.crate, world_key = excluded.world_key
        """, spot.world().toString(), worldKey, spot.x(), spot.y(), spot.z(), crate));
  }

  void deleteBlock(Spot spot) {
    blocks.remove(spot);
    write("a removed crate", c -> run(c, "DELETE FROM w_rewards_blocks WHERE world_uuid = ? AND x = ? AND y = ? AND z = ?",
        spot.world().toString(), spot.x(), spot.y(), spot.z()));
  }
}
