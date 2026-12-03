package dev.pluglabs.w.essentials;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.WScheduler;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** {@code /afk} with auto-AFK and an optional AFK kick, and {@code /seen}. */
final class Presence implements Listener {

  static final String KICK_EXEMPT = "w.essentials.afk.kick-exempt";

  private final Supplier<EssentialsConfig> config;
  private final Profiles profiles;
  private final WScheduler scheduler;
  private final LongSupplier clock;
  private final Feedback say;
  private final Map<UUID, Long> lastActive = new ConcurrentHashMap<>();
  /** AFK players and when they went AFK. */
  private final Map<UUID, Long> afkSince = new ConcurrentHashMap<>();
  private volatile boolean running;

  Presence(Supplier<EssentialsConfig> config, Profiles profiles, WScheduler scheduler, LongSupplier clockMillis, Feedback say) {
    this.config = config;
    this.profiles = profiles;
    this.scheduler = scheduler;
    this.clock = clockMillis;
    this.say = say;
  }

  void start() {
    running = true;
    long now = clock.getAsLong();
    for (Player p : Bukkit.getOnlinePlayers()) lastActive.put(p.getUniqueId(), now);
    loop();
  }

  void stop() {
    running = false;
  }

  private void loop() {
    scheduler.runGlobalLater(() -> {
      if (!running) return;
      tick();
      loop();
    }, 20);
  }

  boolean isAfk(UUID player) {
    return afkSince.containsKey(player);
  }

  /** One pass of auto-AFK and the AFK kick; runs once a second. */
  void tick() {
    EssentialsConfig.Afk cfg = config.get().afk();
    if (!cfg.enabled()) return;
    long now = clock.getAsLong();
    for (Player p : Bukkit.getOnlinePlayers()) {
      UUID id = p.getUniqueId();
      Long since = afkSince.get(id);
      if (since == null) {
        long idle = now - lastActive.getOrDefault(id, now);
        if (cfg.autoAfkSeconds() > 0 && idle >= cfg.autoAfkSeconds() * 1000L) setAfk(p, true);
      } else if (cfg.kickAfterSeconds() > 0 && now - since >= cfg.kickAfterSeconds() * 1000L
          && !p.hasPermission(KICK_EXEMPT)) {
        afkSince.remove(id);
        Threads.onThreadOf(scheduler, p, () -> p.kick(
            GlobalTranslator.render(Component.translatable("w-essentials.afk.kicked"), p.locale())));
      }
    }
  }

  private void setAfk(Player p, boolean afk) {
    UUID id = p.getUniqueId();
    if (afk) {
      if (afkSince.putIfAbsent(id, clock.getAsLong()) != null) return;
    } else if (afkSince.remove(id) == null) {
      return;
    }
    if (config.get().afk().broadcast() && !profiles.get(id).vanished()) {
      Component line = Component.translatable(afk ? "w-essentials.afk.on" : "w-essentials.afk.off",
          Argument.component("player", p.displayName()));
      Bukkit.getOnlinePlayers().forEach(online -> online.sendMessage(line));
      Bukkit.getConsoleSender().sendMessage(line);
    } else {
      p.sendMessage(Component.translatable(afk ? "w-essentials.afk.on-self" : "w-essentials.afk.off-self"));
    }
  }

  private void active(Player p) {
    lastActive.put(p.getUniqueId(), clock.getAsLong());
    if (afkSince.containsKey(p.getUniqueId())) setAfk(p, false);
  }

  List<LiteralCommandNode<CommandSourceStack>> nodes() {
    return List.of(
        Commands.literal("afk").requires(src -> src.getSender().hasPermission("w.essentials.afk"))
            .executes(ctx -> toggle(ctx.getSource().getSender()))
            .build(),
        Commands.literal("seen").requires(src -> src.getSender().hasPermission("w.essentials.seen"))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(Messaging.visiblePlayers(true))
                .executes(ctx -> seen(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"))))
            .build());
  }

  private int toggle(CommandSender sender) {
    if (!(sender instanceof Player p)) {
      say.no(sender, Component.translatable("w-essentials.players-only"));
      return Command.SINGLE_SUCCESS;
    }
    if (!config.get().afk().enabled()) {
      say.no(p, Component.translatable("w-essentials.disabled"));
      return Command.SINGLE_SUCCESS;
    }
    boolean now = !isAfk(p.getUniqueId());
    lastActive.put(p.getUniqueId(), clock.getAsLong());
    setAfk(p, now);
    return Command.SINGLE_SUCCESS;
  }

  private int seen(CommandSender sender, String name) {
    Player online = Messaging.visible(sender, name);
    if (online != null) {
      UUID id = online.getUniqueId();
      Long since = afkSince.get(id);
      sender.sendMessage(since == null
          ? Component.translatable("w-essentials.seen.online", Argument.component("player", online.displayName()))
          : Component.translatable("w-essentials.seen.online-afk", Argument.component("player", online.displayName()),
              Argument.string("time", Durations.format((clock.getAsLong() - since) / 1000))));
      return Command.SINGLE_SUCCESS;
    }
    OfflinePlayer other = Bukkit.getOfflinePlayerIfCached(name);
    if (other == null || !other.hasPlayedBefore() && !other.isOnline()) {
      say.no(sender, Component.translatable("w-essentials.player-unknown", Argument.string("player", name)));
      return Command.SINGLE_SUCCESS;
    }
    // A vanished player is "offline" to anyone who can't see them: show when they logged in.
    long last = other.isOnline() ? other.getLastLogin() : other.getLastSeen();
    String shown = other.getName() == null ? name : other.getName();
    sender.sendMessage(Component.translatable("w-essentials.seen.offline", Argument.string("player", shown),
        Argument.string("time", Durations.format((clock.getAsLong() - last) / 1000))));
    return Command.SINGLE_SUCCESS;
  }

  // Activity. ponytail: any movement counts, so AFK pools (water pushing a player) keep them active;
  // add an orientation-only option if owners ask.
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  void onMove(PlayerMoveEvent event) {
    if (event.hasChangedPosition() || event.hasChangedOrientation()) active(event.getPlayer());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  void onChat(AsyncChatEvent event) {
    active(event.getPlayer());
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  void onCommand(PlayerCommandPreprocessEvent event) {
    String msg = event.getMessage().toLowerCase(java.util.Locale.ROOT);
    if (msg.equals("/afk") || msg.startsWith("/afk ")) return;
    active(event.getPlayer());
  }

  @EventHandler(priority = EventPriority.MONITOR)
  void onInteract(PlayerInteractEvent event) {
    active(event.getPlayer());
  }

  @EventHandler
  void onJoin(PlayerJoinEvent event) {
    lastActive.put(event.getPlayer().getUniqueId(), clock.getAsLong());
  }

  @EventHandler
  void onQuit(PlayerQuitEvent event) {
    lastActive.remove(event.getPlayer().getUniqueId());
    afkSince.remove(event.getPlayer().getUniqueId());
  }
}
