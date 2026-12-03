package dev.pluglabs.w.essentials;

import dev.pluglabs.w.api.WStorage;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/** Per-player settings that survive a restart: nickname, social spy, vanish, mute and ignores. */
final class Profiles {

  /** {@code mutedUntil} is epoch millis; 0 means not muted and {@link Long#MAX_VALUE} means until unmuted. */
  record Profile(String nick, boolean socialSpy, boolean vanished, long mutedUntil, String muteReason) {
    static final Profile EMPTY = new Profile(null, false, false, 0, null);

    boolean muted(long nowMillis) {
      return mutedUntil > nowMillis;
    }

    Profile withNick(String n) { return new Profile(n, socialSpy, vanished, mutedUntil, muteReason); }
    Profile withSpy(boolean on) { return new Profile(nick, on, vanished, mutedUntil, muteReason); }
    Profile withVanished(boolean on) { return new Profile(nick, socialSpy, on, mutedUntil, muteReason); }
    Profile withMute(long until, String reason) { return new Profile(nick, socialSpy, vanished, until, reason); }
  }

  private final WStorage storage;
  private final Map<UUID, Profile> profiles = new ConcurrentHashMap<>();
  private final Map<UUID, Set<UUID>> ignores = new ConcurrentHashMap<>();
  private final CompletableFuture<Void> ready;

  Profiles(WStorage storage, CompletableFuture<Void> migrated) {
    this.storage = storage;
    this.ready = storage == null ? migrated : migrated.thenCompose(v -> load());
  }

  CompletableFuture<Void> ready() {
    return ready;
  }

  private CompletableFuture<Void> load() {
    return storage.read(c -> {
      try (PreparedStatement ps = c.prepareStatement(
          "SELECT player_uuid, nick, social_spy, vanished, muted_until, mute_reason FROM w_essentials_profiles");
           ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          profiles.put(UUID.fromString(rs.getString(1)),
              new Profile(rs.getString(2), rs.getInt(3) != 0, rs.getInt(4) != 0, rs.getLong(5), rs.getString(6)));
        }
      }
      try (PreparedStatement ps = c.prepareStatement("SELECT player_uuid, ignored_uuid FROM w_essentials_ignores");
           ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          ignores.computeIfAbsent(UUID.fromString(rs.getString(1)), k -> ConcurrentHashMap.newKeySet())
              .add(UUID.fromString(rs.getString(2)));
        }
      }
      return null;
    });
  }

  Profile get(UUID player) {
    return profiles.getOrDefault(player, Profile.EMPTY);
  }

  Map<UUID, Profile> all() {
    return profiles;
  }

  Profile update(UUID player, UnaryOperator<Profile> change) {
    Profile next = profiles.compute(player, (k, old) -> change.apply(old == null ? Profile.EMPTY : old));
    if (storage != null) {
      storage.write(c -> {
        try (PreparedStatement ps = c.prepareStatement("""
            INSERT INTO w_essentials_profiles (player_uuid, nick, social_spy, vanished, muted_until, mute_reason)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT (player_uuid) DO UPDATE SET nick = excluded.nick, social_spy = excluded.social_spy,
              vanished = excluded.vanished, muted_until = excluded.muted_until, mute_reason = excluded.mute_reason
            """)) {
          ps.setString(1, player.toString());
          ps.setString(2, next.nick());
          ps.setInt(3, next.socialSpy() ? 1 : 0);
          ps.setInt(4, next.vanished() ? 1 : 0);
          ps.setLong(5, next.mutedUntil());
          ps.setString(6, next.muteReason());
          ps.executeUpdate();
          return null;
        }
      });
    }
    return next;
  }

  boolean ignores(UUID who, UUID other) {
    Set<UUID> set = ignores.get(who);
    return set != null && set.contains(other);
  }

  Set<UUID> ignored(UUID who) {
    return ignores.getOrDefault(who, Set.of());
  }

  /** Flips whether {@code who} ignores {@code other}; returns true when they now ignore them. */
  boolean toggleIgnore(UUID who, UUID other) {
    Set<UUID> set = ignores.computeIfAbsent(who, k -> ConcurrentHashMap.newKeySet());
    boolean now = set.add(other);
    if (!now) set.remove(other);
    if (storage != null) {
      storage.write(c -> {
        try (PreparedStatement ps = c.prepareStatement(now
            ? "INSERT OR IGNORE INTO w_essentials_ignores (player_uuid, ignored_uuid) VALUES (?, ?)"
            : "DELETE FROM w_essentials_ignores WHERE player_uuid = ? AND ignored_uuid = ?")) {
          ps.setString(1, who.toString());
          ps.setString(2, other.toString());
          ps.executeUpdate();
          return null;
        }
      });
    }
    return now;
  }
}
