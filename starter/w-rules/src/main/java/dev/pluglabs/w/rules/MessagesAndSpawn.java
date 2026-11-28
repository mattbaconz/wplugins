package dev.pluglabs.w.rules;

import dev.pluglabs.w.api.RegionService;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Customizable MiniMessage join/quit messages plus built-in spawn radius protection. */
final class MessagesAndSpawn implements Listener {
  static final String SPAWN_BYPASS = "w.rules.spawn.bypass";

  private static final MiniMessage MM = MiniMessage.miniMessage();

  private final Supplier<RulesConfig> config;
  private final Supplier<RegionService> regions;

  MessagesAndSpawn(Supplier<RulesConfig> config, Supplier<RegionService> regions) {
    this.config = config;
    this.regions = regions;
  }

  @EventHandler(priority = EventPriority.HIGH)
  void onJoin(PlayerJoinEvent event) {
    RulesConfig.JoinMessages cfg = config.get().messages();
    if (!cfg.customEnabled()) return;
    Player player = event.getPlayer();
    String template = !player.hasPlayedBefore() && cfg.firstJoin() != null && !cfg.firstJoin().isBlank()
        ? cfg.firstJoin()
        : cfg.join();
    if (template == null || template.isBlank()) {
      event.joinMessage(null);
    } else {
      event.joinMessage(MM.deserialize(template, Placeholder.unparsed("player", player.getName())));
    }
  }

  @EventHandler(priority = EventPriority.HIGH)
  void onQuit(PlayerQuitEvent event) {
    RulesConfig.JoinMessages cfg = config.get().messages();
    if (!cfg.customEnabled()) return;
    String template = cfg.quit();
    if (template == null || template.isBlank()) {
      event.quitMessage(null);
    } else {
      event.quitMessage(MM.deserialize(template, Placeholder.unparsed("player", event.getPlayer().getName())));
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onBreak(BlockBreakEvent event) {
    if (inProtectedSpawn(event.getPlayer(), event.getBlock().getLocation())) {
      event.setCancelled(true);
      event.getPlayer().sendActionBar(Component.translatable("w-rules.spawn.protected"));
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onPlace(BlockPlaceEvent event) {
    if (inProtectedSpawn(event.getPlayer(), event.getBlock().getLocation())) {
      event.setCancelled(true);
      event.getPlayer().sendActionBar(Component.translatable("w-rules.spawn.protected"));
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onPvpInSpawn(EntityDamageByEntityEvent event) {
    if (!(event.getEntity() instanceof Player victim)) return;
    Player attacker = Pvp.responsible(event.getDamageSource().getCausingEntity(), event.getDamager());
    if (attacker == null || attacker.equals(victim)) return;
    if (inProtectedSpawn(attacker, victim.getLocation())) {
      event.setCancelled(true);
      attacker.sendActionBar(Component.translatable("w-rules.spawn.protected"));
    }
  }

  boolean inProtectedSpawn(Player actor, Location loc) {
    int radius = config.get().spawnProtection().radius();
    if (radius <= 0 || actor.hasPermission(SPAWN_BYPASS) || loc.getWorld() == null) {
      return false;
    }
    // If W Claims has a claim explicitly granting access here, respect W Claims.
    RegionService rs = regions.get();
    if (rs != null && rs.regionAt(loc).isPresent() && rs.allows(actor.getUniqueId(), loc, RegionService.Trust.BUILD)) {
      return false;
    }
    Location spawn = loc.getWorld().getSpawnLocation();
    return Math.abs(loc.getBlockX() - spawn.getBlockX()) <= radius
        && Math.abs(loc.getBlockZ() - spawn.getBlockZ()) <= radius;
  }
}
