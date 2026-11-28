package dev.pluglabs.w.essentials;

import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.WStorage;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;

/**
 * SQLite-backed store with in-memory concurrent read caches for homes, warps, and server spawn.
 * Worlds are stored by UUID and {@link NamespacedKey} so lookups never depend on mutable display names.
 */
final class EssentialsStore {

  static final List<String> MIGRATIONS = List.of("""
      CREATE TABLE w_essentials_homes (
        player_uuid TEXT NOT NULL,
        name TEXT NOT NULL,
        world_uuid TEXT NOT NULL,
        world_key TEXT NOT NULL,
        x REAL NOT NULL,
        y REAL NOT NULL,
        z REAL NOT NULL,
        yaw REAL NOT NULL,
        pitch REAL NOT NULL,
        PRIMARY KEY (player_uuid, name)) WITHOUT ROWID;
      CREATE TABLE w_essentials_warps (
        name TEXT PRIMARY KEY,
        world_uuid TEXT NOT NULL,
        world_key TEXT NOT NULL,
        x REAL NOT NULL,
        y REAL NOT NULL,
        z REAL NOT NULL,
        yaw REAL NOT NULL,
        pitch REAL NOT NULL) WITHOUT ROWID;
      CREATE TABLE w_essentials_spawns (
        id TEXT PRIMARY KEY,
        world_uuid TEXT NOT NULL,
        world_key TEXT NOT NULL,
        x REAL NOT NULL,
        y REAL NOT NULL,
        z REAL NOT NULL,
        yaw REAL NOT NULL,
        pitch REAL NOT NULL) WITHOUT ROWID;
      """);

  record SavedLoc(UUID worldUuid, String worldKey, double x, double y, double z, float yaw, float pitch) {
    static SavedLoc of(Location loc) {
      World w = loc.getWorld();
      return new SavedLoc(w.getUID(), w.getKey().asString(), loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
    }

    Optional<Location> resolve() {
      World w = worldUuid == null ? null : Bukkit.getWorld(worldUuid);
      if (w == null && worldKey != null) {
        NamespacedKey key = NamespacedKey.fromString(worldKey);
        if (key != null) {
          w = Bukkit.getWorld(key);
        }
      }
      return w == null ? Optional.empty() : Optional.of(new Location(w, x, y, z, yaw, pitch));
    }
  }

  private final WStorage storage;
  private final JournalService journal;
  private final Map<UUID, Map<String, SavedLoc>> homes = new ConcurrentHashMap<>();
  private final Map<String, SavedLoc> warps = new ConcurrentHashMap<>();
  private volatile SavedLoc spawn;
  private final CompletableFuture<Void> ready;

  EssentialsStore(WStorage storage, JournalService journal) {
    this.storage = storage;
    this.journal = journal;
    if (storage != null) {
      this.ready = storage.migrate(EssentialsModule.MODULE_NAME, MIGRATIONS)
          .thenCompose(v -> loadAll());
    } else {
      this.ready = CompletableFuture.completedFuture(null);
    }
  }

  CompletableFuture<Void> ready() {
    return ready;
  }

  private CompletableFuture<Void> loadAll() {
    return storage.read(c -> {
      try (PreparedStatement ps = c.prepareStatement(
          "SELECT player_uuid, name, world_uuid, world_key, x, y, z, yaw, pitch FROM w_essentials_homes");
           ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          UUID id = UUID.fromString(rs.getString(1));
          String name = rs.getString(2);
          SavedLoc loc = readLoc(rs, 3);
          homes.computeIfAbsent(id, k -> new ConcurrentHashMap<>()).put(name, loc);
        }
      }
      try (PreparedStatement ps = c.prepareStatement(
          "SELECT name, world_uuid, world_key, x, y, z, yaw, pitch FROM w_essentials_warps");
           ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          warps.put(rs.getString(1), readLoc(rs, 2));
        }
      }
      try (PreparedStatement ps = c.prepareStatement(
          "SELECT world_uuid, world_key, x, y, z, yaw, pitch FROM w_essentials_spawns WHERE id = 'default'");
           ResultSet rs = ps.executeQuery()) {
        if (rs.next()) {
          spawn = readLoc(rs, 1);
        }
      }
      return null;
    });
  }

  private static SavedLoc readLoc(ResultSet rs, int col) throws java.sql.SQLException {
    return new SavedLoc(
        UUID.fromString(rs.getString(col)),
        rs.getString(col + 1),
        rs.getDouble(col + 2),
        rs.getDouble(col + 3),
        rs.getDouble(col + 4),
        rs.getFloat(col + 5),
        rs.getFloat(col + 6));
  }

  static String norm(String name) {
    return name.trim().toLowerCase(Locale.ROOT);
  }

  static boolean validName(String name) {
    return name != null && name.matches("[A-Za-z0-9_-]{1,24}");
  }

  Map<String, SavedLoc> homesOf(UUID player) {
    return homes.getOrDefault(player, Map.of());
  }

  List<String> homeNames(UUID player) {
    List<String> list = new ArrayList<>(homesOf(player).keySet());
    list.sort(Comparator.naturalOrder());
    return list;
  }

  Optional<SavedLoc> home(UUID player, String name) {
    return Optional.ofNullable(homesOf(player).get(norm(name)));
  }

  CompletableFuture<Void> setHome(UUID player, String playerName, String name, SavedLoc loc, Actor actor, String cause) {
    String key = norm(name);
    homes.computeIfAbsent(player, k -> new ConcurrentHashMap<>()).put(key, loc);
    record("essentials.home.set", actor, new Actor(player, playerName), cause, "{\"home\":\"" + key + "\"}");
    if (storage == null) return CompletableFuture.completedFuture(null);
    return storage.write(c -> {
      try (PreparedStatement ps = c.prepareStatement("""
          INSERT INTO w_essentials_homes (player_uuid, name, world_uuid, world_key, x, y, z, yaw, pitch)
          VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
          ON CONFLICT (player_uuid, name) DO UPDATE SET
            world_uuid = excluded.world_uuid, world_key = excluded.world_key,
            x = excluded.x, y = excluded.y, z = excluded.z, yaw = excluded.yaw, pitch = excluded.pitch
          """)) {
        ps.setString(1, player.toString());
        ps.setString(2, key);
        bindLoc(ps, 3, loc);
        ps.executeUpdate();
        return null;
      }
    });
  }

  CompletableFuture<Boolean> deleteHome(UUID player, String playerName, String name, Actor actor) {
    String key = norm(name);
    Map<String, SavedLoc> map = homes.get(player);
    if (map == null || map.remove(key) == null) {
      return CompletableFuture.completedFuture(false);
    }
    record("essentials.home.delete", actor, new Actor(player, playerName), "/delhome " + key, "{\"home\":\"" + key + "\"}");
    if (storage == null) return CompletableFuture.completedFuture(true);
    return storage.write(c -> {
      try (PreparedStatement ps = c.prepareStatement(
          "DELETE FROM w_essentials_homes WHERE player_uuid = ? AND name = ?")) {
        ps.setString(1, player.toString());
        ps.setString(2, key);
        ps.executeUpdate();
        return true;
      }
    });
  }

  List<String> warpNames() {
    List<String> list = new ArrayList<>(warps.keySet());
    list.sort(Comparator.naturalOrder());
    return list;
  }

  Optional<SavedLoc> warp(String name) {
    return Optional.ofNullable(warps.get(norm(name)));
  }

  CompletableFuture<Void> setWarp(String name, SavedLoc loc, Actor actor, String cause) {
    String key = norm(name);
    warps.put(key, loc);
    record("essentials.warp.set", actor, null, cause, "{\"warp\":\"" + key + "\"}");
    if (storage == null) return CompletableFuture.completedFuture(null);
    return storage.write(c -> {
      try (PreparedStatement ps = c.prepareStatement("""
          INSERT INTO w_essentials_warps (name, world_uuid, world_key, x, y, z, yaw, pitch)
          VALUES (?, ?, ?, ?, ?, ?, ?, ?)
          ON CONFLICT (name) DO UPDATE SET
            world_uuid = excluded.world_uuid, world_key = excluded.world_key,
            x = excluded.x, y = excluded.y, z = excluded.z, yaw = excluded.yaw, pitch = excluded.pitch
          """)) {
        ps.setString(1, key);
        bindLoc(ps, 2, loc);
        ps.executeUpdate();
        return null;
      }
    });
  }

  CompletableFuture<Boolean> deleteWarp(String name, Actor actor) {
    String key = norm(name);
    if (warps.remove(key) == null) {
      return CompletableFuture.completedFuture(false);
    }
    record("essentials.warp.delete", actor, null, "/delwarp " + key, "{\"warp\":\"" + key + "\"}");
    if (storage == null) return CompletableFuture.completedFuture(true);
    return storage.write(c -> {
      try (PreparedStatement ps = c.prepareStatement("DELETE FROM w_essentials_warps WHERE name = ?")) {
        ps.setString(1, key);
        ps.executeUpdate();
        return true;
      }
    });
  }

  Optional<SavedLoc> spawn() {
    return Optional.ofNullable(spawn);
  }

  CompletableFuture<Void> setSpawn(SavedLoc loc, Actor actor) {
    spawn = loc;
    record("essentials.spawn.set", actor, null, "/setspawn", "{\"world\":\"" + loc.worldKey() + "\"}");
    if (storage == null) return CompletableFuture.completedFuture(null);
    return storage.write(c -> {
      try (PreparedStatement ps = c.prepareStatement("""
          INSERT INTO w_essentials_spawns (id, world_uuid, world_key, x, y, z, yaw, pitch)
          VALUES ('default', ?, ?, ?, ?, ?, ?, ?)
          ON CONFLICT (id) DO UPDATE SET
            world_uuid = excluded.world_uuid, world_key = excluded.world_key,
            x = excluded.x, y = excluded.y, z = excluded.z, yaw = excluded.yaw, pitch = excluded.pitch
          """)) {
        bindLoc(ps, 1, loc);
        ps.executeUpdate();
        return null;
      }
    });
  }

  private static void bindLoc(PreparedStatement ps, int col, SavedLoc loc) throws java.sql.SQLException {
    ps.setString(col, loc.worldUuid().toString());
    ps.setString(col + 1, loc.worldKey());
    ps.setDouble(col + 2, loc.x());
    ps.setDouble(col + 3, loc.y());
    ps.setDouble(col + 4, loc.z());
    ps.setFloat(col + 5, loc.yaw());
    ps.setFloat(col + 6, loc.pitch());
  }

  private void record(String type, Actor actor, Actor subject, String cause, String afterJson) {
    if (journal != null) {
      journal.record(EssentialsModule.MODULE_NAME, new JournalEvent(type, actor, subject, cause, null, afterJson));
    }
  }
}
