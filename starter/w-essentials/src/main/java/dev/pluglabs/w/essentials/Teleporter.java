package dev.pluglabs.w.essentials;

import dev.pluglabs.w.essentials.EssentialsStore.SavedLoc;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.Plugin;

/**
 * Folia-native teleport engine:
 * <ul>
 *   <li>Uses {@code Player#teleportAsync} and {@code World#getChunkAtAsync} + {@code RegionScheduler}.</li>
 *   <li>Supports stand-still teleport warmups (cancels on block move or damage).</li>
 *   <li>Handles Nether cave scanning (never teleports players onto the Y=127 Bedrock roof) and End void rejection.</li>
 *   <li>Charges RTP cooldown ONLY after a safe landing is found (with an in-flight guard against spam).</li>
 * </ul>
 */
final class Teleporter implements Listener {
  private static final MiniMessage MM = MiniMessage.miniMessage();

  /** A countdown in progress; compared by identity, so a replaced or cancelled one stops at its next step. */
  private static final class PendingWarmup {
    final int bx, by, bz;

    PendingWarmup(Location start) {
      bx = start.getBlockX();
      by = start.getBlockY();
      bz = start.getBlockZ();
    }
  }

  private final Plugin host;
  private final Supplier<EssentialsConfig> config;
  private final EssentialsStore store;
  private final LongSupplier nanos;
  private final Feedback say;
  private final Map<UUID, SavedLoc> backHistory = new ConcurrentHashMap<>();
  private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();
  private final Map<UUID, PendingWarmup> warmups = new ConcurrentHashMap<>();
  private final Set<UUID> rtpInFlight = ConcurrentHashMap.newKeySet();

  /** Package-private hook so MockBukkit tests can stub {@code teleportAsync} without changing production Folia calls. */
  BiFunction<Player, Location, CompletableFuture<Boolean>> teleportFn = Player::teleportAsync;

  Teleporter(Plugin host, Supplier<EssentialsConfig> config, EssentialsStore store, LongSupplier nanos, Feedback say) {
    this.host = host;
    this.config = config;
    this.store = store;
    this.nanos = nanos;
    this.say = say;
  }

  /** Checks remaining cooldown without charging it. */
  long remainingCooldown(Player player, String bucket, int seconds) {
    if (seconds <= 0 || player.hasPermission("w.essentials.admin")) {
      return 0;
    }
    Long until = cooldowns.get(player.getUniqueId() + ":" + bucket);
    if (until == null) return 0;
    long rem = until - nanos.getAsLong();
    return rem <= 0 ? 0 : TimeUnit.NANOSECONDS.toSeconds(rem + TimeUnit.SECONDS.toNanos(1) - 1);
  }

  void chargeCooldown(Player player, String bucket, int seconds) {
    if (seconds > 0 && !player.hasPermission("w.essentials.admin")) {
      cooldowns.put(player.getUniqueId() + ":" + bucket, nanos.getAsLong() + TimeUnit.SECONDS.toNanos(seconds));
    }
  }

  /** Checks and records cooldown; returns remaining seconds or 0 when allowed. */
  long checkCooldown(Player player, String bucket, int seconds) {
    long rem = remainingCooldown(player, bucket, seconds);
    if (rem > 0) return rem;
    chargeCooldown(player, bucket, seconds);
    return 0;
  }

  void rememberBack(Player player) {
    if (player.getWorld() != null) {
      backHistory.put(player.getUniqueId(), SavedLoc.of(player.getLocation()));
    }
  }

  Optional<SavedLoc> lastLocation(UUID player) {
    return Optional.ofNullable(backHistory.get(player));
  }

  CompletableFuture<Boolean> teleport(Player player, Location target) {
    rememberBack(player);
    return teleportFn.apply(player, target);
  }

  /**
   * Teleports {@code player} to {@code target}, waiting {@code warmupSeconds} if non-zero (unless
   * admin bypass), with a countdown above the hotbar. Moving to another block or taking damage
   * cancels the pending teleport.
   */
  void teleportWithWarmup(Player player, Location target, int warmupSeconds, Component onCompleteMsg) {
    UUID id = player.getUniqueId();
    cancelWarmup(id, false);
    if (warmupSeconds <= 0 || player.hasPermission("w.essentials.admin")) {
      arrive(player, target, onCompleteMsg);
      return;
    }
    PendingWarmup pending = new PendingWarmup(player.getLocation());
    warmups.put(id, pending);
    countdown(player, pending, warmupSeconds, target, onCompleteMsg);
  }

  /** One second of a warmup: shows {@code left} above the hotbar, then the next second runs on the player's scheduler. */
  private void countdown(Player player, PendingWarmup pending, int left, Location target, Component onCompleteMsg) {
    UUID id = player.getUniqueId();
    if (warmups.get(id) != pending) return;
    if (left == 0) {
      warmups.remove(id, pending);
      player.sendActionBar(Component.empty());
      arrive(player, target, onCompleteMsg);
      return;
    }
    player.sendActionBar(Component.translatable("w-essentials.warmup.countdown", Argument.numeric("seconds", left)));
    say.sounds().play(player, "countdown");
    player.getScheduler().runDelayed(host, t -> countdown(player, pending, left - 1, target, onCompleteMsg),
        () -> warmups.remove(id, pending), 20L);
  }

  /** Teleports now; the sound and {@code message} follow only once the teleport succeeded. */
  private void arrive(Player player, Location target, Component message) {
    teleport(player, target).thenAccept(ok -> {
      if (!Boolean.TRUE.equals(ok)) return;
      say.sounds().play(player, "teleport");
      if (message != null) player.sendMessage(message);
    });
  }

  boolean hasPendingWarmup(UUID playerId) {
    return warmups.containsKey(playerId);
  }

  void cancelWarmup(UUID playerId, boolean notify) {
    PendingWarmup pending = warmups.remove(playerId);
    if (pending != null) {
      if (notify) {
        Player p = host.getServer().getPlayer(playerId);
        if (p != null) {
          p.sendActionBar(Component.empty());
          say.send(p, Component.translatable("w-essentials.warmup.cancelled"), "cancel");
        }
      }
    }
  }

  /** Folia-safe async RTP: avoids Nether roof Bedrock, rejects End void, charges cooldown only on success. */
  void randomTeleport(Player player) {
    UUID id = player.getUniqueId();
    if (!rtpInFlight.add(id)) {
      say.no(player, Component.translatable("w-essentials.rtp.already-searching"));
      return;
    }
    EssentialsConfig.Rtp rtp = config.get().rtp();
    World world = player.getWorld();
    Location origin = world.getSpawnLocation();
    WorldBorder border = world.getWorldBorder();
    double maxHalf = Math.min(rtp.maxRadius(), Math.max(64.0, (border.getSize() / 2.0) - 32.0));
    double min = Math.min(rtp.minRadius(), Math.max(0.0, maxHalf - 16.0));
    player.sendMessage(Component.translatable("w-essentials.rtp.searching"));
    tryRtpAttempt(player, world, origin.getX(), origin.getZ(), min, maxHalf, rtp.maxAttempts());
  }

  private void tryRtpAttempt(Player player, World world, double ox, double oz, double minR, double maxR, int attemptsLeft) {
    UUID id = player.getUniqueId();
    if (!player.isOnline()) {
      rtpInFlight.remove(id);
      return;
    }
    if (attemptsLeft <= 0) {
      rtpInFlight.remove(id);
      say.no(player, Component.translatable("w-essentials.rtp.failed"));
      return;
    }
    ThreadLocalRandom rng = ThreadLocalRandom.current();
    double angle = rng.nextDouble(0, Math.PI * 2);
    double dist = Math.sqrt(rng.nextDouble(minR * minR, Math.max(minR * minR + 1.0, maxR * maxR)));
    int x = (int) Math.floor(ox + Math.cos(angle) * dist);
    int z = (int) Math.floor(oz + Math.sin(angle) * dist);
    int cx = x >> 4;
    int cz = z >> 4;

    world.getChunkAtAsync(cx, cz).whenComplete((chunk, err) -> {
      if (err != null || chunk == null || !player.isOnline()) {
        tryRtpAttempt(player, world, ox, oz, minR, maxR, attemptsLeft - 1);
        return;
      }
      Location probe = new Location(world, x + 0.5, world.getMinHeight(), z + 0.5);
      host.getServer().getRegionScheduler().run(host, probe, task -> {
        Integer safeY = findSafeY(world, x, z);
        if (safeY != null) {
          rtpInFlight.remove(id);
          EssentialsConfig.Rtp rtpCfg = config.get().rtp();
          chargeCooldown(player, "rtp", rtpCfg.cooldownSeconds());
          Location dest = new Location(world, x + 0.5, safeY + 1.0, z + 0.5, player.getLocation().getYaw(), 0f);
          teleportWithWarmup(player, dest, rtpCfg.warmupSeconds(),
              Component.translatable("w-essentials.rtp.done",
                  Argument.numeric("x", x), Argument.numeric("y", safeY + 1), Argument.numeric("z", z)));
        } else {
          tryRtpAttempt(player, world, ox, oz, minR, maxR, attemptsLeft - 1);
        }
      });
    });
  }

  /**
   * Finds a safe ground Y at {@code (x, z)} without ever landing on the Nether Bedrock roof
   * (Y >= 121) or above The End void.
   */
  static Integer findSafeY(World world, int x, int z) {
    if (world.getEnvironment() == World.Environment.NETHER) {
      // Scan downward inside the Nether cavern below the bedrock roof (Y=120 down to lava sea Y=32).
      for (int y = 120; y >= 32; y--) {
        if (isSafeLanding(world.getBlockAt(x, y, z), world.getBlockAt(x, y + 1, z), world.getBlockAt(x, y + 2, z))) {
          return y;
        }
      }
      return null;
    }
    int y = world.getHighestBlockYAt(x, z);
    if (world.getEnvironment() == World.Environment.THE_END && y <= world.getMinHeight() + 5) {
      return null;
    }
    return isSafeLanding(world.getBlockAt(x, y, z), world.getBlockAt(x, y + 1, z), world.getBlockAt(x, y + 2, z))
        ? y : null;
  }

  static boolean isSafeLanding(Block ground, Block feet, Block head) {
    Material g = ground.getType();
    if (!g.isSolid() || g == Material.BEDROCK) return false;
    if (g == Material.LAVA || g == Material.MAGMA_BLOCK || g == Material.CACTUS
        || g == Material.CAMPFIRE || g == Material.SOUL_CAMPFIRE || g == Material.SWEET_BERRY_BUSH
        || g == Material.POWDER_SNOW || g == Material.FIRE || g == Material.SOUL_FIRE) {
      return false;
    }
    return openSpace(feet) && openSpace(head);
  }

  private static boolean openSpace(Block b) {
    Material m = b.getType();
    return (m.isAir() || !m.isSolid()) && m != Material.WATER && m != Material.LAVA
        && m != Material.FIRE && m != Material.SOUL_FIRE;
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  void onMove(PlayerMoveEvent event) {
    UUID id = event.getPlayer().getUniqueId();
    PendingWarmup pending = warmups.get(id);
    if (pending == null || event.getTo() == null) return;
    if (event.getTo().getBlockX() != pending.bx
        || event.getTo().getBlockY() != pending.by
        || event.getTo().getBlockZ() != pending.bz) {
      cancelWarmup(id, true);
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  void onDamage(EntityDamageEvent event) {
    if (event.getEntity() instanceof Player p) {
      cancelWarmup(p.getUniqueId(), true);
    }
  }

  @EventHandler
  void onQuit(PlayerQuitEvent event) {
    UUID id = event.getPlayer().getUniqueId();
    cancelWarmup(id, false);
    rtpInFlight.remove(id);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  void onDeath(PlayerDeathEvent event) {
    cancelWarmup(event.getPlayer().getUniqueId(), false);
    if (config.get().back().enabled() && config.get().back().saveOnDeath()) {
      rememberBack(event.getPlayer());
    }
  }

  @EventHandler
  void onJoin(PlayerJoinEvent event) {
    EssentialsConfig.Spawn spawnCfg = config.get().spawn();
    if (!spawnCfg.enabled() || !spawnCfg.teleportOnFirstJoin() || event.getPlayer().hasPlayedBefore()) {
      return;
    }
    store.spawn().flatMap(SavedLoc::resolve).ifPresent(loc -> teleportFn.apply(event.getPlayer(), loc));
  }

  @EventHandler
  void onRespawn(PlayerRespawnEvent event) {
    EssentialsConfig.Spawn spawnCfg = config.get().spawn();
    if (!spawnCfg.enabled() || !spawnCfg.teleportOnRespawn() || event.isBedSpawn() || event.isAnchorSpawn()) {
      return;
    }
    store.spawn().flatMap(SavedLoc::resolve).ifPresent(event::setRespawnLocation);
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onChat(AsyncChatEvent event) {
    EssentialsConfig.Chat chatCfg = config.get().chat();
    if (!chatCfg.enabled()) {
      return;
    }
    event.renderer((source, sourceDisplayName, message, viewer) ->
        MM.deserialize(chatCfg.format(),
            Placeholder.component("player", sourceDisplayName),
            Placeholder.component("message", message)));
  }
}
