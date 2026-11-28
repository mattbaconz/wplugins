package dev.pluglabs.w.rules;

import dev.pluglabs.w.rules.RulesConfig.PvpMode;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionEffectTypeCategory;
import org.bukkit.potion.PotionType;

/**
 * The PvP rule. In choice mode each player's choice lives in their player file, so it moves with the world folder, and
 * in memory while they are online, so a hit on any region thread can read it.
 */
final class Pvp implements Listener {

  /** How long an attacker waits before being told again why their hit didn't land. */
  private static final long TELL_EVERY = TimeUnit.SECONDS.toNanos(3);

  private final Supplier<RulesConfig> config;
  private final NamespacedKey key;
  private final LongSupplier nanos;
  private final Map<UUID, Boolean> choices = new ConcurrentHashMap<>();
  private final Map<UUID, Long> switched = new ConcurrentHashMap<>();
  private final Map<UUID, Long> told = new ConcurrentHashMap<>();
  /** Which effects count as an attack. A field so tests can replace it. */
  Predicate<PotionEffectType> harmfulType = type -> type.getCategory() == PotionEffectTypeCategory.HARMFUL;

  Pvp(Supplier<RulesConfig> config, NamespacedKey key, LongSupplier nanos) {
    this.config = config;
    this.key = key;
    this.nanos = nanos;
  }

  /** Whether PvP is on for the player under the current rule. */
  boolean on(Player player) {
    RulesConfig.Pvp rule = config.get().pvp();
    return switch (rule.mode()) {
      case ON -> true;
      case OFF -> false;
      case CHOICE -> choices.computeIfAbsent(player.getUniqueId(), u -> read(player)).booleanValue();
    };
  }

  /** Whether {@code attacker} may hurt {@code victim}. Hurting yourself is always allowed. */
  boolean allowed(Player attacker, Player victim) {
    return attacker.equals(victim) || on(attacker) && on(victim);
  }

  /** Sets the player's own choice. Returns the seconds left to wait, or 0 when it was set. */
  long choose(Player player, boolean on) {
    long now = nanos.getAsLong();
    Long last = switched.get(player.getUniqueId());
    long wait = TimeUnit.SECONDS.toNanos(config.get().pvp().cooldownSeconds());
    if (last != null && now - last < wait && on != on(player)) {
      return TimeUnit.NANOSECONDS.toSeconds(wait - (now - last) + TimeUnit.SECONDS.toNanos(1) - 1);
    }
    if (on != on(player)) {
      switched.put(player.getUniqueId(), now);
    }
    choices.put(player.getUniqueId(), on);
    player.getPersistentDataContainer().set(key, PersistentDataType.BOOLEAN, on);
    return 0;
  }

  private Boolean read(Player player) {
    Boolean saved = player.getPersistentDataContainer().get(key, PersistentDataType.BOOLEAN);
    return saved != null ? saved : config.get().pvp().onByDefault();
  }

  @EventHandler
  void onJoin(PlayerJoinEvent event) {
    choices.put(event.getPlayer().getUniqueId(), read(event.getPlayer()));
  }

  @EventHandler
  void onQuit(PlayerQuitEvent event) {
    UUID id = event.getPlayer().getUniqueId();
    choices.remove(id);
    told.remove(id);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onDamage(EntityDamageByEntityEvent event) {
    if (!(event.getEntity() instanceof Player victim)) {
      return;
    }
    Player attacker = responsible(event.getDamageSource().getCausingEntity(), event.getDamager());
    if (attacker != null && !allowed(attacker, victim)) {
      event.setCancelled(true);
      tell(attacker, victim);
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onSplash(PotionSplashEvent event) {
    if (!(event.getPotion().getShooter() instanceof Player thrower) || !harmful(event.getPotion().getEffects())) {
      return;
    }
    for (LivingEntity hit : event.getAffectedEntities()) {
      if (hit instanceof Player victim && !allowed(thrower, victim)) {
        event.setIntensity(victim, 0);
        tell(thrower, victim);
      }
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onCloud(AreaEffectCloudApplyEvent event) {
    AreaEffectCloud cloud = event.getEntity();
    if (!(cloud.getSource() instanceof Player thrower)) {
      return;
    }
    PotionType base = cloud.getBasePotionType();
    if (!harmful(cloud.getCustomEffects()) && (base == null || !harmful(base.getPotionEffects()))) {
      return;
    }
    event.getAffectedEntities().removeIf(hit -> hit instanceof Player victim && !allowed(thrower, victim));
  }

  /** The player behind a hit: the shooter, the one who lit the TNT, or a pet's owner. */
  static Player responsible(Entity causing, Entity direct) {
    for (Entity e : new Entity[] {causing, direct}) {
      if (e instanceof Player p) {
        return p;
      }
      if (e instanceof Tameable pet && pet.getOwnerUniqueId() != null) {
        Player owner = Bukkit.getPlayer(pet.getOwnerUniqueId());
        if (owner != null) {
          return owner;
        }
      }
    }
    return null;
  }

  private boolean harmful(Iterable<PotionEffect> effects) {
    for (PotionEffect effect : effects) {
      if (harmfulType.test(effect.getType())) {
        return true;
      }
    }
    return false;
  }

  private void tell(Player attacker, Player victim) {
    long now = nanos.getAsLong();
    Long last = told.get(attacker.getUniqueId());
    if (last != null && now - last < TELL_EVERY) {
      return;
    }
    told.put(attacker.getUniqueId(), now);
    PvpMode mode = config.get().pvp().mode();
    if (mode == PvpMode.OFF) {
      attacker.sendActionBar(Component.translatable("w-rules.pvp.blocked.off"));
    } else if (!on(attacker)) {
      attacker.sendActionBar(Component.translatable("w-rules.pvp.blocked.yours"));
    } else {
      attacker.sendActionBar(Component.translatable("w-rules.pvp.blocked.theirs", Argument.string("player", victim.getName())));
    }
  }
}
