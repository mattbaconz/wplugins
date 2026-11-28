package dev.pluglabs.w.rules;

import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.SoundService;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

/**
 * Folia-safe combat tagging.
 *
 * <p>Hardened against real-server edge cases:
 * <ul>
 *   <li>Never kills players during server shutdown ({@link #disable()} + {@link Bukkit#isStopping()}).</li>
 *   <li>Tracks {@link #lastAttacker(UUID)} so Lifesteal credits the killer on combat-log deaths.</li>
 *   <li>Counts down once a second on the player's own Folia {@code EntityScheduler}, in a boss bar
 *       and/or the action bar (zero global tick loop).</li>
 * </ul>
 */
final class CombatTag implements Listener {
  static final String BYPASS_PERMISSION = "w.rules.combat.bypass";

  private final Plugin host;
  private final Supplier<RulesConfig> config;
  private final JournalService journal;
  private final LongSupplier nanos;
  private final Map<UUID, Long> taggedUntil = new ConcurrentHashMap<>();
  private final Map<UUID, UUID> lastAttackers = new ConcurrentHashMap<>();
  private final Map<UUID, Display> displays = new ConcurrentHashMap<>();
  private final SoundService sounds;
  private volatile boolean shuttingDown;

  /** One fighter's countdown; compared by identity, so a stale step from an earlier fight stops. */
  private static final class Display {
    final Player player;
    volatile BossBar bar;

    Display(Player player) {
      this.player = player;
    }
  }

  CombatTag(Plugin host, Supplier<RulesConfig> config, JournalService journal, LongSupplier nanos, SoundService sounds) {
    this.sounds = sounds;
    this.host = host;
    this.config = config;
    this.journal = journal;
    this.nanos = nanos;
  }

  /** Clears all active tags before shutdown so restarting the server never kills fighting players. */
  void disable() {
    shuttingDown = true;
    taggedUntil.clear();
    lastAttackers.clear();
    displays.values().forEach(CombatTag::hide);
    displays.clear();
  }

  void tag(Player player, UUID opponent) {
    RulesConfig.CombatTag cfg = config.get().combatTag();
    if (!cfg.enabled() || shuttingDown || player.hasPermission(BYPASS_PERMISSION)) {
      return;
    }
    UUID id = player.getUniqueId();
    long now = nanos.getAsLong();
    boolean fresh = !inCombat(id);
    taggedUntil.put(id, now + TimeUnit.SECONDS.toNanos(cfg.durationSeconds()));
    if (opponent != null && !opponent.equals(id)) {
      lastAttackers.put(id, opponent);
    }
    if (fresh) {
      sounds.play(player, "combat-start");
    }
    if (cfg.bossBar() || cfg.actionBar()) {
      Display display = displays.get(id);
      boolean start = display == null;
      if (start) {
        display = new Display(player);
        displays.put(id, display);
      }
      show(display, cfg, cfg.durationSeconds());
      if (start) {
        step(id, display);
      }
    } else if (fresh) {
      player.sendMessage(Component.translatable("w-rules.combat.started", Argument.numeric("seconds", cfg.durationSeconds())));
    }
  }

  /** Shows {@code seconds} left in the bar and above the hotbar, as the config asks. */
  private static void show(Display display, RulesConfig.CombatTag cfg, long seconds) {
    Player player = display.player;
    if (cfg.bossBar()) {
      // Rendered here, so the bar is in the player's language whatever the server version does with boss bars.
      Component name = GlobalTranslator.render(
          Component.translatable("w-rules.combat.bar", Argument.numeric("seconds", seconds)), player.locale());
      float progress = Math.clamp(seconds / (float) cfg.durationSeconds(), 0f, 1f);
      BossBar bar = display.bar;
      if (bar == null) {
        display.bar = BossBar.bossBar(name, progress, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
        player.showBossBar(display.bar);
      } else {
        bar.name(name);
        bar.progress(progress);
      }
    } else {
      hide(display);
    }
    if (cfg.actionBar()) {
      player.sendActionBar(Component.translatable("w-rules.combat.tagged", Argument.numeric("seconds", seconds)));
    }
  }

  private static void hide(Display display) {
    BossBar bar = display.bar;
    if (bar != null) {
      display.bar = null;
      display.player.hideBossBar(bar);
    }
  }

  /** The next second of the countdown, on the player's own thread; the fight's end says so once. */
  private void step(UUID id, Display display) {
    if (host == null) {
      return;
    }
    try {
      display.player.getScheduler().runDelayed(host, t -> {
        if (displays.get(id) != display) {
          return;
        }
        long rem = remainingSeconds(id);
        RulesConfig.CombatTag cfg = config.get().combatTag();
        if (!display.player.isOnline() || shuttingDown || rem <= 0 || !(cfg.bossBar() || cfg.actionBar())) {
          displays.remove(id, display);
          hide(display);
          if (rem <= 0 && display.player.isOnline() && !shuttingDown) {
            display.player.sendActionBar(Component.translatable("w-rules.combat.safe"));
            sounds.play(display.player, "combat-end");
          }
          return;
        }
        show(display, cfg, rem);
        step(id, display);
      }, () -> displays.remove(id, display), 20L);
    } catch (RuntimeException ignored) {
      // A player who left between the hit and this call has no scheduler; their quit already untagged them.
      displays.remove(id, display);
    }
  }

  boolean inCombat(UUID id) {
    if (!config.get().combatTag().enabled() || shuttingDown) {
      return false;
    }
    Long until = taggedUntil.get(id);
    if (until == null) {
      return false;
    }
    if (nanos.getAsLong() >= until) {
      taggedUntil.remove(id, until);
      lastAttackers.remove(id);
      return false;
    }
    return true;
  }

  long remainingSeconds(UUID id) {
    if (!config.get().combatTag().enabled() || shuttingDown) {
      return 0;
    }
    Long until = taggedUntil.get(id);
    if (until == null) {
      return 0;
    }
    long rem = until - nanos.getAsLong();
    if (rem <= 0) {
      taggedUntil.remove(id, until);
      lastAttackers.remove(id);
      return 0;
    }
    return TimeUnit.NANOSECONDS.toSeconds(rem + TimeUnit.SECONDS.toNanos(1) - 1);
  }

  /** Returns the UUID of the player who last combat-tagged {@code victim}, if still in combat. */
  UUID lastAttacker(UUID victim) {
    return inCombat(victim) ? lastAttackers.get(victim) : null;
  }

  void untag(UUID id) {
    taggedUntil.remove(id);
    lastAttackers.remove(id);
    Display display = displays.remove(id);
    if (display != null) {
      hide(display);
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  void onPvpDamage(EntityDamageByEntityEvent event) {
    if (!config.get().combatTag().enabled() || shuttingDown) {
      return;
    }
    if (!(event.getEntity() instanceof Player victim)) {
      return;
    }
    Player attacker = Pvp.responsible(event.getDamageSource().getCausingEntity(), event.getDamager());
    if (attacker == null || attacker.equals(victim)) {
      return;
    }
    tag(attacker, victim.getUniqueId());
    tag(victim, attacker.getUniqueId());
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onCommand(PlayerCommandPreprocessEvent event) {
    RulesConfig.CombatTag cfg = config.get().combatTag();
    Player player = event.getPlayer();
    if (!cfg.enabled() || !inCombat(player.getUniqueId())) {
      return;
    }
    String raw = event.getMessage().trim();
    if (raw.startsWith("/")) {
      raw = raw.substring(1);
    }
    String label = raw.split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
    int colon = label.indexOf(':');
    if (colon >= 0) {
      label = label.substring(colon + 1);
    }
    for (String blocked : cfg.blockedCommands()) {
      if (label.equalsIgnoreCase(blocked)) {
        event.setCancelled(true);
        player.sendMessage(Component.translatable("w-rules.combat.command-blocked",
            Argument.numeric("seconds", remainingSeconds(player.getUniqueId()))));
        sounds.play(player, "error");
        return;
      }
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onPearl(ProjectileLaunchEvent event) {
    RulesConfig.CombatTag cfg = config.get().combatTag();
    if (!cfg.enabled() || !cfg.blockEnderPearls()) {
      return;
    }
    if (event.getEntity() instanceof EnderPearl && event.getEntity().getShooter() instanceof Player player
        && inCombat(player.getUniqueId())) {
      event.setCancelled(true);
      player.sendActionBar(Component.translatable("w-rules.combat.pearl-blocked",
          Argument.numeric("seconds", remainingSeconds(player.getUniqueId()))));
      sounds.play(player, "error");
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onElytra(EntityToggleGlideEvent event) {
    RulesConfig.CombatTag cfg = config.get().combatTag();
    if (!cfg.enabled() || !cfg.blockElytra() || !event.isGliding()) {
      return;
    }
    if (event.getEntity() instanceof Player player && inCombat(player.getUniqueId())) {
      event.setCancelled(true);
      player.sendActionBar(Component.translatable("w-rules.combat.elytra-blocked",
          Argument.numeric("seconds", remainingSeconds(player.getUniqueId()))));
      sounds.play(player, "error");
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onChorus(PlayerItemConsumeEvent event) {
    RulesConfig.CombatTag cfg = config.get().combatTag();
    if (!cfg.enabled() || !cfg.blockChorusFruit()) {
      return;
    }
    if (event.getItem().getType() == Material.CHORUS_FRUIT && inCombat(event.getPlayer().getUniqueId())) {
      event.setCancelled(true);
      event.getPlayer().sendActionBar(Component.translatable("w-rules.combat.chorus-blocked",
          Argument.numeric("seconds", remainingSeconds(event.getPlayer().getUniqueId()))));
      sounds.play(event.getPlayer(), "error");
    }
  }

  @EventHandler(priority = EventPriority.MONITOR)
  void onDeath(PlayerDeathEvent event) {
    untag(event.getPlayer().getUniqueId());
  }

  @EventHandler
  void onQuit(PlayerQuitEvent event) {
    Player player = event.getPlayer();
    UUID id = player.getUniqueId();
    // Never kill fighting players when the server is restarting or shutting down.
    if (shuttingDown || isServerStopping()) {
      untag(id);
      return;
    }
    RulesConfig.CombatTag cfg = config.get().combatTag();
    boolean tagged = inCombat(id);
    // Keep lastAttacker readable during the synchronous setHealth(0) -> PlayerDeathEvent firing, then clear.
    try {
      if (tagged && cfg.killOnLogout() && !player.isDead()) {
        player.setHealth(0.0);
        Bukkit.broadcast(Component.translatable("w-rules.combat.logged", Argument.string("player", player.getName())));
        if (journal != null) {
          journal.record(RulesModule.MODULE_NAME, new JournalEvent("rules.combat.logout",
              Actor.player(player), null, "combat-logged",
              null, "{\"killed\":true}"));
        }
      }
    } finally {
      untag(id);
    }
  }

  private static boolean isServerStopping() {
    try {
      return Bukkit.isStopping();
    } catch (RuntimeException ignored) {
      return false;
    }
  }
}
