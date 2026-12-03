package dev.pluglabs.w.essentials;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.WScheduler;
import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.ban.BanListType;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.BanEntry;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.OfflinePlayer;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectTypeCategory;

/** Staff tools: fly, heal, feed, gamemode, vanish, invsee, mute, kick and bans. Every action is journaled. */
final class Staff implements Listener {

  static final String VANISH_SEE = "w.essentials.vanish.see";
  static final String INVSEE_MODIFY = "w.essentials.invsee.modify";
  static final String EXEMPT = "w.essentials.staff.exempt";
  static final String NOTIFY = "w.essentials.staff.notify";
  /** Chat commands a muted player can't use, with or without the {@code minecraft:} prefix. */
  private static final Set<String> MUTED_BLOCKS = Set.of("me", "say", "teammsg", "tm", "msg", "tell", "w", "whisper", "m", "pm", "r", "reply");

  private final Plugin host;
  private final Supplier<EssentialsConfig> config;
  private final Profiles profiles;
  private final EssentialsStore store;
  private final WScheduler scheduler;
  private final LongSupplier clock;
  private final Feedback say;
  private final Set<UUID> readOnlyViewers = ConcurrentHashMap.newKeySet();

  Staff(Plugin host, Supplier<EssentialsConfig> config, Profiles profiles, EssentialsStore store, WScheduler scheduler,
      LongSupplier clockMillis, Feedback say) {
    this.host = host;
    this.config = config;
    this.profiles = profiles;
    this.store = store;
    this.scheduler = scheduler;
    this.clock = clockMillis;
    this.say = say;
  }

  /** Tells a muted player they're muted; returns true when they are. */
  boolean mutedNotice(Player p) {
    Profiles.Profile pr = profiles.get(p.getUniqueId());
    long now = clock.getAsLong();
    if (!pr.muted(now)) return false;
    say.no(p, Component.translatable("w-essentials.mute.notice", until(pr.mutedUntil(), now), reason(pr.muteReason())));
    return true;
  }

  boolean vanished(UUID player) {
    return profiles.get(player).vanished();
  }

  private static net.kyori.adventure.text.ComponentLike until(long untilMillis, long now) {
    return Argument.component("time", untilMillis == Long.MAX_VALUE
        ? Component.translatable("w-essentials.staff.forever")
        : Component.translatable("w-essentials.staff.for", Argument.string("time", Durations.format((untilMillis - now + 999) / 1000))));
  }

  private static net.kyori.adventure.text.ComponentLike reason(String reason) {
    return Argument.component("reason", reason == null || reason.isBlank()
        ? Component.translatable("w-essentials.staff.no-reason") : Component.text(reason));
  }

  // ---- commands ----

  List<LiteralCommandNode<CommandSourceStack>> nodes() {
    return List.of(
        selfOrOther("fly", "w.essentials.fly", this::fly),
        selfOrOther("heal", "w.essentials.heal", this::heal),
        selfOrOther("feed", "w.essentials.feed", this::feed),
        selfOrOther("vanish", "w.essentials.vanish", this::vanish),
        Commands.literal("gm").requires(perm("w.essentials.gamemode"))
            .then(Commands.argument("mode", StringArgumentType.word())
                .suggests((ctx, b) -> { for (String m : List.of("survival", "creative", "adventure", "spectator")) b.suggest(m); return b.buildFuture(); })
                .executes(ctx -> gamemodeSelf(ctx, StringArgumentType.getString(ctx, "mode")))
                .then(Commands.argument("player", StringArgumentType.word()).requires(perm("w.essentials.gamemode.others"))
                    .suggests(Messaging.visiblePlayers(true))
                    .executes(ctx -> gamemodeOther(ctx, StringArgumentType.getString(ctx, "mode")))))
            .build(),
        gmShortcut("gmc", "creative"),
        gmShortcut("gms", "survival"),
        gmShortcut("gma", "adventure"),
        gmShortcut("gmsp", "spectator"),
        Commands.literal("invsee").requires(perm("w.essentials.invsee"))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(Messaging.visiblePlayers(false))
                .executes(ctx -> invsee(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"), false))
                .then(Commands.literal("ender")
                    .executes(ctx -> invsee(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"), true))))
            .build(),
        Commands.literal("mute").requires(perm("w.essentials.mute"))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(Messaging.visiblePlayers(false))
                .executes(ctx -> mute(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"), ""))
                .then(Commands.argument("duration and reason", StringArgumentType.greedyString())
                    .executes(ctx -> mute(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"),
                        StringArgumentType.getString(ctx, "duration and reason")))))
            .build(),
        Commands.literal("unmute").requires(perm("w.essentials.mute"))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(mutedPlayers())
                .executes(ctx -> unmute(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"))))
            .build(),
        Commands.literal("kick").requires(perm("w.essentials.kick"))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(Messaging.visiblePlayers(false))
                .executes(ctx -> kick(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"), null))
                .then(Commands.argument("reason", StringArgumentType.greedyString())
                    .executes(ctx -> kick(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"),
                        StringArgumentType.getString(ctx, "reason")))))
            .build(),
        Commands.literal("ban").requires(perm("w.essentials.ban"))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(Messaging.visiblePlayers(false))
                .executes(ctx -> ban(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"), 0, null))
                .then(Commands.argument("reason", StringArgumentType.greedyString())
                    .executes(ctx -> ban(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"), 0,
                        StringArgumentType.getString(ctx, "reason")))))
            .build(),
        Commands.literal("tempban").requires(perm("w.essentials.ban"))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(Messaging.visiblePlayers(false))
                .then(Commands.argument("duration", StringArgumentType.word())
                    .suggests((ctx, b) -> { for (String d : List.of("1h", "1d", "7d", "30d")) b.suggest(d); return b.buildFuture(); })
                    .executes(ctx -> tempban(ctx, null))
                    .then(Commands.argument("reason", StringArgumentType.greedyString())
                        .executes(ctx -> tempban(ctx, StringArgumentType.getString(ctx, "reason"))))))
            .build(),
        Commands.literal("unban").requires(perm("w.essentials.ban"))
            .then(Commands.argument("player", StringArgumentType.word())
                .executes(ctx -> unban(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"))))
            .build());
  }

  private static java.util.function.Predicate<CommandSourceStack> perm(String node) {
    return src -> src.getSender().hasPermission(node);
  }

  /** {@code /<literal>} acts on the sender; {@code /<literal> <player>} needs {@code <perm>.others}. */
  private LiteralCommandNode<CommandSourceStack> selfOrOther(String literal, String perm,
      BiFunction<CommandSender, Player, Integer> action) {
    return Commands.literal(literal).requires(perm(perm))
        .executes(ctx -> {
          CommandSender sender = ctx.getSource().getSender();
          if (off(sender)) return Command.SINGLE_SUCCESS;
          if (sender instanceof Player p) return action.apply(sender, p);
          say.no(sender, Component.translatable("w-essentials.players-only"));
          return Command.SINGLE_SUCCESS;
        })
        .then(Commands.argument("player", StringArgumentType.word()).requires(perm(perm + ".others"))
            .suggests(Messaging.visiblePlayers(true))
            .executes(ctx -> {
              CommandSender sender = ctx.getSource().getSender();
              if (off(sender)) return Command.SINGLE_SUCCESS;
              Player target = online(sender, StringArgumentType.getString(ctx, "player"));
              return target == null ? Command.SINGLE_SUCCESS : action.apply(sender, target);
            }))
        .build();
  }

  private LiteralCommandNode<CommandSourceStack> gmShortcut(String literal, String mode) {
    LiteralArgumentBuilder<CommandSourceStack> b = Commands.literal(literal).requires(perm("w.essentials.gamemode"))
        .executes(ctx -> gamemodeSelf(ctx, mode));
    b.then(Commands.argument("player", StringArgumentType.word()).requires(perm("w.essentials.gamemode.others"))
        .suggests(Messaging.visiblePlayers(true))
        .executes(ctx -> gamemodeOther(ctx, mode)));
    return b.build();
  }

  private com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> mutedPlayers() {
    return (ctx, builder) -> {
      long now = clock.getAsLong();
      String rem = builder.getRemainingLowerCase();
      profiles.all().forEach((id, pr) -> {
        if (!pr.muted(now)) return;
        String name = Bukkit.getOfflinePlayer(id).getName();
        if (name != null && name.toLowerCase(Locale.ROOT).startsWith(rem)) builder.suggest(name);
      });
      return builder.buildFuture();
    };
  }

  private boolean off(CommandSender sender) {
    if (config.get().staff().enabled()) return false;
    say.no(sender, Component.translatable("w-essentials.disabled"));
    return true;
  }

  private Player online(CommandSender sender, String name) {
    Player target = Messaging.visible(sender, name);
    if (target == null) say.no(sender, Component.translatable("w-essentials.player-offline", Argument.string("player", name)));
    return target;
  }

  private OfflinePlayer known(CommandSender sender, String name) {
    Player online = Messaging.visible(sender, name);
    if (online != null) return online;
    OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
    if (cached == null) say.no(sender, Component.translatable("w-essentials.player-unknown", Argument.string("player", name)));
    return cached;
  }

  private static String name(OfflinePlayer p) {
    return p.getName() == null ? p.getUniqueId().toString() : p.getName();
  }

  /** Staff can't punish themselves, and players can't punish an exempt online player. The console always can. */
  private boolean refused(CommandSender sender, OfflinePlayer target) {
    if (sender instanceof Player p && p.getUniqueId().equals(target.getUniqueId())) {
      say.no(sender, Component.translatable("w-essentials.staff.self"));
      return true;
    }
    Player online = target.getPlayer();
    if (sender instanceof Player && online != null && online.hasPermission(EXEMPT)) {
      say.no(sender, Component.translatable("w-essentials.staff.exempt", Argument.string("player", name(target))));
      return true;
    }
    return false;
  }

  /** Tells the actor, and every other online player with {@link #NOTIFY} plus the console. */
  private void notifyStaff(CommandSender actor, Component message) {
    say.ok(actor, message);
    for (Player p : Bukkit.getOnlinePlayers()) {
      if (!p.equals(actor) && p.hasPermission(NOTIFY)) p.sendMessage(message);
    }
    if (actor instanceof Player) Bukkit.getConsoleSender().sendMessage(message);
  }

  private void journal(String action, CommandSender sender, OfflinePlayer target, String cause, String before, String after) {
    store.record("essentials.staff." + action, Actor.sender(sender), target == null ? null : Actor.player(target), cause, before, after);
  }

  /** {@code toSender} to the sender and {@code toTarget} to the target; only {@code toTarget} when they're the same player. */
  private void tell(CommandSender sender, Player target, Component toSender, Component toTarget) {
    if (target.equals(sender)) {
      say.ok(sender, toTarget);
      return;
    }
    say.ok(sender, toSender);
    say.ok(target, toTarget);
  }

  // ---- fly, heal, feed, gamemode ----

  private int fly(CommandSender sender, Player target) {
    Threads.onThreadOf(scheduler, target, () -> {
      boolean on = !target.getAllowFlight();
      target.setAllowFlight(on);
      if (!on) target.setFlying(false);
      String state = on ? "on" : "off";
      tell(sender, target,
          Component.translatable("w-essentials.fly." + state, Argument.string("player", target.getName())),
          Component.translatable("w-essentials.fly." + state + "-self"));
      journal("fly", sender, target, "/fly " + target.getName(), null, EssentialsStore.json("fly", Boolean.toString(on)));
    });
    return Command.SINGLE_SUCCESS;
  }

  private int heal(CommandSender sender, Player target) {
    Threads.onThreadOf(scheduler, target, () -> {
      AttributeInstance max = target.getAttribute(Attribute.MAX_HEALTH);
      target.setHealth(max == null ? 20 : max.getValue());
      target.setFoodLevel(20);
      target.setSaturation(10f);
      target.setExhaustion(0f);
      target.setFireTicks(0);
      for (PotionEffect effect : target.getActivePotionEffects()) {
        if (effect.getType().getCategory() == PotionEffectTypeCategory.HARMFUL) target.removePotionEffect(effect.getType());
      }
      tell(sender, target, Component.translatable("w-essentials.heal.done", Argument.string("player", target.getName())),
          Component.translatable("w-essentials.heal.self"));
      journal("heal", sender, target, "/heal " + target.getName(), null, null);
    });
    return Command.SINGLE_SUCCESS;
  }

  private int feed(CommandSender sender, Player target) {
    Threads.onThreadOf(scheduler, target, () -> {
      target.setFoodLevel(20);
      target.setSaturation(10f);
      target.setExhaustion(0f);
      tell(sender, target, Component.translatable("w-essentials.feed.done", Argument.string("player", target.getName())),
          Component.translatable("w-essentials.feed.self"));
      journal("feed", sender, target, "/feed " + target.getName(), null, null);
    });
    return Command.SINGLE_SUCCESS;
  }

  static GameMode parseMode(String text) {
    return switch (text.toLowerCase(Locale.ROOT)) {
      case "0", "s", "survival" -> GameMode.SURVIVAL;
      case "1", "c", "creative" -> GameMode.CREATIVE;
      case "2", "a", "adventure" -> GameMode.ADVENTURE;
      case "3", "sp", "spectator" -> GameMode.SPECTATOR;
      default -> null;
    };
  }

  private int gamemodeSelf(CommandContext<CommandSourceStack> ctx, String modeText) {
    CommandSender sender = ctx.getSource().getSender();
    if (off(sender)) return Command.SINGLE_SUCCESS;
    if (!(sender instanceof Player p)) {
      say.no(sender, Component.translatable("w-essentials.players-only"));
      return Command.SINGLE_SUCCESS;
    }
    return gamemode(sender, p, modeText);
  }

  private int gamemodeOther(CommandContext<CommandSourceStack> ctx, String modeText) {
    CommandSender sender = ctx.getSource().getSender();
    if (off(sender)) return Command.SINGLE_SUCCESS;
    Player target = online(sender, StringArgumentType.getString(ctx, "player"));
    return target == null ? Command.SINGLE_SUCCESS : gamemode(sender, target, modeText);
  }

  private int gamemode(CommandSender sender, Player target, String modeText) {
    GameMode mode = parseMode(modeText);
    if (mode == null) {
      say.no(sender, Component.translatable("w-essentials.gamemode.unknown", Argument.string("mode", modeText)));
      return Command.SINGLE_SUCCESS;
    }
    Threads.onThreadOf(scheduler, target, () -> {
      GameMode before = target.getGameMode();
      target.setGameMode(mode);
      Component modeName = Component.translatable(mode.translationKey());
      tell(sender, target,
          Component.translatable("w-essentials.gamemode.set", Argument.string("player", target.getName()), Argument.component("mode", modeName)),
          Component.translatable("w-essentials.gamemode.self", Argument.component("mode", modeName)));
      journal("gamemode", sender, target, "/gm " + mode.name().toLowerCase(Locale.ROOT) + " " + target.getName(),
          EssentialsStore.json("gamemode", before.name()), EssentialsStore.json("gamemode", mode.name()));
    });
    return Command.SINGLE_SUCCESS;
  }

  // ---- vanish ----

  private int vanish(CommandSender sender, Player target) {
    boolean on = profiles.update(target.getUniqueId(), pr -> pr.withVanished(!pr.vanished())).vanished();
    applyVanish(target, on);
    String state = on ? "on" : "off";
    tell(sender, target, Component.translatable("w-essentials.vanish." + state, Argument.string("player", target.getName())),
        Component.translatable("w-essentials.vanish." + state + "-self"));
    journal("vanish", sender, target, "/vanish " + target.getName(), null, EssentialsStore.json("vanished", Boolean.toString(on)));
    return Command.SINGLE_SUCCESS;
  }

  /** Hides {@code target} from everyone without {@link #VANISH_SEE}, or shows them again. */
  private void applyVanish(Player target, boolean on) {
    for (Player viewer : Bukkit.getOnlinePlayers()) {
      if (viewer.equals(target)) continue;
      if (on && !viewer.hasPermission(VANISH_SEE)) {
        Threads.onThreadOf(scheduler, viewer, () -> viewer.hidePlayer(host, target));
      } else if (!on) {
        Threads.onThreadOf(scheduler, viewer, () -> viewer.showPlayer(host, target));
      }
    }
    Threads.onThreadOf(scheduler, target, () -> {
      target.setSleepingIgnored(on);
      target.setAffectsSpawning(!on);
    });
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  void onJoin(PlayerJoinEvent event) {
    Player joiner = event.getPlayer();
    if (vanished(joiner.getUniqueId())) {
      event.joinMessage(null);
      applyVanish(joiner, true);
      joiner.sendMessage(Component.translatable("w-essentials.vanish.still"));
    }
    if (joiner.hasPermission(VANISH_SEE)) return;
    for (Player other : Bukkit.getOnlinePlayers()) {
      if (!other.equals(joiner) && vanished(other.getUniqueId())) joiner.hidePlayer(host, other);
    }
  }

  @EventHandler(priority = EventPriority.HIGHEST)
  void onQuit(PlayerQuitEvent event) {
    readOnlyViewers.remove(event.getPlayer().getUniqueId());
    if (vanished(event.getPlayer().getUniqueId())) event.quitMessage(null);
  }

  /** Mobs ignore vanished staff. */
  @EventHandler(ignoreCancelled = true)
  void onTarget(EntityTargetLivingEntityEvent event) {
    if (event.getTarget() instanceof Player p && vanished(p.getUniqueId())) event.setCancelled(true);
  }

  // ---- invsee ----

  private int invsee(CommandSender sender, String name, boolean ender) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    if (!(sender instanceof Player viewer)) {
      say.no(sender, Component.translatable("w-essentials.players-only"));
      return Command.SINGLE_SUCCESS;
    }
    Player target = online(sender, name);
    if (target == null) return Command.SINGLE_SUCCESS;
    if (target.equals(viewer)) {
      say.no(viewer, Component.translatable("w-essentials.staff.self"));
      return Command.SINGLE_SUCCESS;
    }
    boolean readOnly = !viewer.hasPermission(INVSEE_MODIFY);
    // ponytail: opens the live inventory and cancels clicks for read-only viewers. On Folia the
    // target may tick on another region; a snapshot copy is the upgrade if that ever races.
    InventoryView view = viewer.openInventory(ender ? target.getEnderChest() : target.getInventory());
    title(view, viewer, ender ? "w-essentials.invsee.ender-title" : "w-essentials.invsee.title", target.getName());
    if (readOnly) readOnlyViewers.add(viewer.getUniqueId());
    say.send(viewer, Component.translatable(readOnly ? "w-essentials.invsee.read-only" : "w-essentials.invsee.open",
        Argument.string("player", target.getName())), "success");
    journal("invsee", sender, target, "/invsee " + target.getName() + (ender ? " ender" : ""), null,
        EssentialsStore.json("ender", Boolean.toString(ender), "modify", Boolean.toString(!readOnly)));
    return Command.SINGLE_SUCCESS;
  }

  /** Names the window after whose items it shows; vanilla just says "Player". */
  @SuppressWarnings("deprecation") // Paper has no Component title setter for an open view
  private static void title(InventoryView view, Player viewer, String key, String player) {
    if (view != null) {
      view.setTitle(PlainTextComponentSerializer.plainText().serialize(
          GlobalTranslator.render(Component.translatable(key, Argument.string("player", player)), viewer.locale())));
    }
  }

  @EventHandler(priority = EventPriority.LOWEST)
  void onInvClick(InventoryClickEvent event) {
    if (readOnlyViewers.contains(event.getWhoClicked().getUniqueId())) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.LOWEST)
  void onInvDrag(InventoryDragEvent event) {
    if (readOnlyViewers.contains(event.getWhoClicked().getUniqueId())) event.setCancelled(true);
  }

  @EventHandler
  void onInvClose(InventoryCloseEvent event) {
    readOnlyViewers.remove(event.getPlayer().getUniqueId());
  }

  // ---- mute ----

  private int mute(CommandSender sender, String name, String args) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    OfflinePlayer target = known(sender, name);
    if (target == null || refused(sender, target)) return Command.SINGLE_SUCCESS;
    String rest = args.trim();
    String first = rest.isEmpty() ? "" : rest.split("\\s+", 2)[0];
    OptionalLong seconds = Durations.parseSeconds(first);
    long now = clock.getAsLong();
    long until;
    String reason;
    if (seconds.isPresent() && seconds.getAsLong() > 0) {
      until = now + seconds.getAsLong() * 1000;
      reason = rest.substring(first.length()).trim();
    } else {
      until = Long.MAX_VALUE;
      reason = rest;
    }
    String storedReason = reason.isEmpty() ? null : reason;
    profiles.update(target.getUniqueId(), pr -> pr.withMute(until, storedReason));
    notifyStaff(sender, Component.translatable("w-essentials.mute.done", Argument.string("actor", sender.getName()),
        Argument.string("player", name(target)), until(until, now), reason(storedReason)));
    Player online = target.getPlayer();
    if (online != null) say.no(online, Component.translatable("w-essentials.mute.notice", until(until, now), reason(storedReason)));
    journal("mute", sender, target, ("/mute " + name(target) + " " + rest).trim(), null,
        EssentialsStore.json("until", until == Long.MAX_VALUE ? "never" : Instant.ofEpochMilli(until).toString(), "reason", storedReason));
    return Command.SINGLE_SUCCESS;
  }

  private int unmute(CommandSender sender, String name) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    OfflinePlayer target = known(sender, name);
    if (target == null) return Command.SINGLE_SUCCESS;
    if (!profiles.get(target.getUniqueId()).muted(clock.getAsLong())) {
      say.no(sender, Component.translatable("w-essentials.mute.not-muted", Argument.string("player", name(target))));
      return Command.SINGLE_SUCCESS;
    }
    profiles.update(target.getUniqueId(), pr -> pr.withMute(0, null));
    notifyStaff(sender, Component.translatable("w-essentials.mute.undone", Argument.string("actor", sender.getName()),
        Argument.string("player", name(target))));
    Player online = target.getPlayer();
    if (online != null) say.ok(online, Component.translatable("w-essentials.mute.lifted"));
    journal("unmute", sender, target, "/unmute " + name(target), null, null);
    return Command.SINGLE_SUCCESS;
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onChat(AsyncChatEvent event) {
    if (mutedNotice(event.getPlayer())) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onCommand(PlayerCommandPreprocessEvent event) {
    String label = event.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
    if (label.startsWith("minecraft:")) label = label.substring("minecraft:".length());
    if (MUTED_BLOCKS.contains(label) && mutedNotice(event.getPlayer())) event.setCancelled(true);
  }

  // ---- kick and bans ----

  /** A banned player who tries to join sees W's ban screen, with the time left, instead of vanilla's. */
  @EventHandler(priority = EventPriority.HIGH)
  void onPreLogin(AsyncPlayerPreLoginEvent event) {
    if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED || !config.get().staff().enabled()
        || !Bukkit.getOfflinePlayer(event.getUniqueId()).isBanned()) return;
    BanEntry<PlayerProfile> ban = Bukkit.getBanList(BanListType.PROFILE).getBanEntry(event.getPlayerProfile());
    long now = clock.getAsLong();
    if (ban == null || ban.getExpiration() != null && ban.getExpiration().getTime() <= now) return;
    long until = ban.getExpiration() == null ? Long.MAX_VALUE : ban.getExpiration().getTime();
    event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, GlobalTranslator.render(
        Component.translatable("w-essentials.ban.screen", until(until, now), reason(ban.getReason())), Locale.US));
  }

  private void disconnect(Player target, Component screen) {
    Threads.onThreadOf(scheduler, target, () -> target.kick(GlobalTranslator.render(screen, target.locale())));
  }

  private int kick(CommandSender sender, String name, String reason) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    Player target = online(sender, name);
    if (target == null || refused(sender, target)) return Command.SINGLE_SUCCESS;
    disconnect(target, Component.translatable("w-essentials.kick.screen", reason(reason)));
    notifyStaff(sender, Component.translatable("w-essentials.kick.done", Argument.string("actor", sender.getName()),
        Argument.string("player", target.getName()), reason(reason)));
    journal("kick", sender, target, ("/kick " + target.getName() + " " + (reason == null ? "" : reason)).trim(), null,
        EssentialsStore.json("reason", reason));
    return Command.SINGLE_SUCCESS;
  }

  private int tempban(CommandContext<CommandSourceStack> ctx, String reason) {
    CommandSender sender = ctx.getSource().getSender();
    String text = StringArgumentType.getString(ctx, "duration");
    OptionalLong seconds = Durations.parseSeconds(text);
    if (seconds.isEmpty() || seconds.getAsLong() <= 0) {
      say.no(sender, Component.translatable("w-essentials.staff.bad-duration", Argument.string("input", text)));
      return Command.SINGLE_SUCCESS;
    }
    return ban(sender, StringArgumentType.getString(ctx, "player"), seconds.getAsLong(), reason);
  }

  /** Bans {@code name}; {@code seconds} 0 bans until {@code /unban}. */
  private int ban(CommandSender sender, String name, long seconds, String reason) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    OfflinePlayer target = known(sender, name);
    if (target == null || refused(sender, target)) return Command.SINGLE_SUCCESS;
    long now = clock.getAsLong();
    long until = seconds == 0 ? Long.MAX_VALUE : now + seconds * 1000;
    Instant expires = seconds == 0 ? null : Instant.ofEpochMilli(until);
    Player online = target.getPlayer();
    if (online == null) {
      target.ban(reason, expires, sender.getName());
    } else {
      // Paper's own kick would show only the bare reason; W kicks with its ban screen instead.
      online.ban(reason, expires, sender.getName(), false);
      disconnect(online, Component.translatable("w-essentials.ban.screen", until(until, now), reason(reason)));
    }
    notifyStaff(sender, Component.translatable("w-essentials.ban.done", Argument.string("actor", sender.getName()),
        Argument.string("player", name(target)), until(until, now), reason(reason)));
    journal(seconds == 0 ? "ban" : "tempban", sender, target, ("/" + (seconds == 0 ? "ban " : "tempban ") + name(target)
            + (seconds == 0 ? "" : " " + Durations.format(seconds)) + " " + (reason == null ? "" : reason)).trim(), null,
        EssentialsStore.json("until", seconds == 0 ? "never" : Instant.ofEpochMilli(until).toString(), "reason", reason));
    return Command.SINGLE_SUCCESS;
  }

  private int unban(CommandSender sender, String name) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    OfflinePlayer target = Bukkit.getOfflinePlayerIfCached(name);
    if (target == null || !target.isBanned()) {
      say.no(sender, Component.translatable("w-essentials.ban.not-banned", Argument.string("player", name)));
      return Command.SINGLE_SUCCESS;
    }
    Bukkit.getBanList(BanListType.PROFILE).pardon(target.getPlayerProfile());
    notifyStaff(sender, Component.translatable("w-essentials.ban.undone", Argument.string("actor", sender.getName()),
        Argument.string("player", name(target))));
    journal("unban", sender, target, "/unban " + name(target), null, null);
    return Command.SINGLE_SUCCESS;
  }
}
