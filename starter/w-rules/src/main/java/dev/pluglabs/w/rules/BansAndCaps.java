package dev.pluglabs.w.rules;

import java.util.Arrays;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Item &amp; PvP-meta bans (mace, end crystals, respawn anchors, Nether/End elytra, End dimension,
 * netherite smithing) plus Folia-safe per-chunk entity &amp; villager farm caps.
 */
final class BansAndCaps implements Listener {
  static final String BYPASS_PERMISSION = "w.rules.bans.bypass";

  private final Supplier<RulesConfig> config;

  BansAndCaps(Supplier<RulesConfig> config) {
    this.config = config;
  }

  @EventHandler(priority = EventPriority.HIGH)
  void onPrepareCraft(PrepareItemCraftEvent event) {
    if (!config.get().bans().mace()) return;
    ItemStack result = event.getInventory().getResult();
    if (result != null && result.getType() == Material.MACE) {
      event.getInventory().setResult(null);
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onCraft(CraftItemEvent event) {
    if (!config.get().bans().mace()) return;
    ItemStack result = event.getRecipe().getResult();
    if (result.getType() == Material.MACE && !event.getWhoClicked().hasPermission(BYPASS_PERMISSION)) {
      event.setCancelled(true);
      event.getWhoClicked().sendMessage(Component.translatable("w-rules.bans.mace"));
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onDamageByEntity(EntityDamageByEntityEvent event) {
    RulesConfig.Bans bans = config.get().bans();
    if (bans.mace() && event.getDamager() instanceof Player attacker
        && attacker.getInventory().getItemInMainHand().getType() == Material.MACE
        && !attacker.hasPermission(BYPASS_PERMISSION)) {
      event.setCancelled(true);
      attacker.sendActionBar(Component.translatable("w-rules.bans.mace"));
      return;
    }
    if (bans.endCrystalPvp() && event.getEntity() instanceof Player
        && event.getDamager() instanceof EnderCrystal) {
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onDamageByBlock(EntityDamageByBlockEvent event) {
    if (!config.get().bans().respawnAnchorPvp()) return;
    if (event.getEntity() instanceof Player victim
        && event.getCause() == DamageCause.BLOCK_EXPLOSION
        && victim.getWorld().getEnvironment() != World.Environment.NETHER) {
      // Distinguish Respawn Anchors from Beds in The End so vanilla dragon bed-bombing still works.
      var blockState = event.getDamagerBlockState();
      if (blockState != null && blockState.getType() != Material.RESPAWN_ANCHOR) {
        return;
      }
      if (blockState == null && victim.getWorld().getEnvironment() == World.Environment.THE_END) {
        return;
      }
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onGlide(EntityToggleGlideEvent event) {
    if (!event.isGliding() || !(event.getEntity() instanceof Player player)
        || player.hasPermission(BYPASS_PERMISSION)) {
      return;
    }
    RulesConfig.Bans bans = config.get().bans();
    World.Environment env = player.getWorld().getEnvironment();
    if ((env == World.Environment.NETHER && bans.elytraInNether())
        || (env == World.Environment.THE_END && bans.elytraInEnd())) {
      event.setCancelled(true);
      player.sendActionBar(Component.translatable("w-rules.bans.elytra"));
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onPortal(PlayerPortalEvent event) {
    if (!config.get().bans().endDimension()) return;
    if (event.getTo() != null && event.getTo().getWorld() != null
        && event.getTo().getWorld().getEnvironment() == World.Environment.THE_END
        && !event.getPlayer().hasPermission(BYPASS_PERMISSION)) {
      event.setCancelled(true);
      event.getPlayer().sendMessage(Component.translatable("w-rules.bans.end"));
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onTeleport(PlayerTeleportEvent event) {
    if (!config.get().bans().endDimension()) return;
    if (event.getTo() != null && event.getTo().getWorld() != null
        && event.getTo().getWorld().getEnvironment() == World.Environment.THE_END
        && !event.getPlayer().hasPermission(BYPASS_PERMISSION)) {
      event.setCancelled(true);
      event.getPlayer().sendMessage(Component.translatable("w-rules.bans.end"));
    }
  }

  @EventHandler(priority = EventPriority.HIGH)
  void onSmithing(PrepareSmithingEvent event) {
    if (!config.get().bans().netheriteUpgrade()) return;
    ItemStack result = event.getResult();
    if (result != null && result.getType().name().startsWith("NETHERITE_")) {
      event.setResult(null);
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onSpawn(CreatureSpawnEvent event) {
    RulesConfig.Caps caps = config.get().caps();
    if (caps.maxEntitiesPerChunk() <= 0 && caps.maxVillagersPerChunk() <= 0) {
      return;
    }
    if (event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.CUSTOM
        || event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.COMMAND) {
      return;
    }
    Chunk chunk = event.getLocation().getChunk();
    Entity[] existing = chunk.getEntities();
    if (caps.maxVillagersPerChunk() > 0 && event.getEntityType() == EntityType.VILLAGER) {
      long villagers = Arrays.stream(existing).filter(e -> e.getType() == EntityType.VILLAGER).count();
      if (villagers >= caps.maxVillagersPerChunk()) {
        event.setCancelled(true);
        return;
      }
    }
    if (caps.maxEntitiesPerChunk() > 0) {
      long living = Arrays.stream(existing).filter(e -> e instanceof LivingEntity && !(e instanceof Player)).count();
      if (living >= caps.maxEntitiesPerChunk()) {
        event.setCancelled(true);
      }
    }
  }
}
