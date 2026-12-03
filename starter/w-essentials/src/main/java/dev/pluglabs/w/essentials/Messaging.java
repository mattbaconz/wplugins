package dev.pluglabs.w.essentials;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/** {@code /msg}, {@code /r}, {@code /ignore} and {@code /socialspy}, plus hiding ignored players' chat. */
final class Messaging implements Listener {

  static final String IGNORE_EXEMPT = "w.essentials.ignore.exempt";
  static final String SOCIALSPY = "w.essentials.socialspy";

  private final Supplier<EssentialsConfig> config;
  private final Profiles profiles;
  private final Predicate<UUID> afk;
  private final Predicate<Player> muted;
  private final Feedback say;
  private final Map<UUID, UUID> replyTo = new ConcurrentHashMap<>();

  Messaging(Supplier<EssentialsConfig> config, Profiles profiles, Predicate<UUID> afk, Predicate<Player> muted, Feedback say) {
    this.config = config;
    this.profiles = profiles;
    this.afk = afk;
    this.muted = muted;
    this.say = say;
  }

  /** Online players {@code sender} can see, for suggestions. Vanished staff stay hidden. */
  static SuggestionProvider<CommandSourceStack> visiblePlayers(boolean includeSelf) {
    return (ctx, builder) -> {
      CommandSender sender = ctx.getSource().getSender();
      String rem = builder.getRemainingLowerCase();
      for (Player online : Bukkit.getOnlinePlayers()) {
        if (!includeSelf && online.equals(sender)) continue;
        if (sender instanceof Player p && !p.canSee(online)) continue;
        if (online.getName().toLowerCase(java.util.Locale.ROOT).startsWith(rem)) builder.suggest(online.getName());
      }
      return builder.buildFuture();
    };
  }

  /** The online player named {@code name} that {@code viewer} can see, or null. */
  static Player visible(CommandSender viewer, String name) {
    Player target = Bukkit.getPlayerExact(name);
    if (target == null) return null;
    return viewer instanceof Player p && !p.canSee(target) ? null : target;
  }

  List<LiteralCommandNode<CommandSourceStack>> nodes() {
    return List.of(
        Commands.literal("msg").requires(src -> src.getSender().hasPermission("w.essentials.msg"))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(visiblePlayers(false))
                .then(Commands.argument("message", StringArgumentType.greedyString())
                    .executes(ctx -> msg(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"),
                        StringArgumentType.getString(ctx, "message")))))
            .build(),
        Commands.literal("r").requires(src -> src.getSender().hasPermission("w.essentials.msg"))
            .then(Commands.argument("message", StringArgumentType.greedyString())
                .executes(ctx -> reply(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "message"))))
            .build(),
        Commands.literal("ignore").requires(src -> src.getSender().hasPermission("w.essentials.ignore"))
            .executes(ctx -> listIgnored(ctx.getSource().getSender()))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(visiblePlayers(false))
                .executes(ctx -> ignore(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"))))
            .build(),
        Commands.literal("socialspy").requires(src -> src.getSender().hasPermission(SOCIALSPY))
            .executes(ctx -> socialSpy(ctx.getSource().getSender()))
            .build());
  }

  private boolean off(CommandSender sender) {
    if (config.get().messaging().enabled()) return false;
    say.no(sender, Component.translatable("w-essentials.disabled"));
    return true;
  }

  private int msg(CommandSender sender, String targetName, String text) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    Player target = visible(sender, targetName);
    if (target == null) {
      say.no(sender, Component.translatable("w-essentials.player-offline", Argument.string("player", targetName)));
      return Command.SINGLE_SUCCESS;
    }
    deliver(sender, target, text);
    return Command.SINGLE_SUCCESS;
  }

  private int reply(CommandSender sender, String text) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    if (!(sender instanceof Player p)) {
      say.no(sender, Component.translatable("w-essentials.players-only"));
      return Command.SINGLE_SUCCESS;
    }
    UUID last = replyTo.get(p.getUniqueId());
    Player target = last == null ? null : Bukkit.getPlayer(last);
    if (target == null || !p.canSee(target)) {
      say.no(p, Component.translatable("w-essentials.msg.no-reply"));
      return Command.SINGLE_SUCCESS;
    }
    deliver(p, target, text);
    return Command.SINGLE_SUCCESS;
  }

  private void deliver(CommandSender sender, Player target, String text) {
    if (sender.equals(target)) {
      say.no(sender, Component.translatable("w-essentials.msg.self"));
      return;
    }
    if (sender instanceof Player p && muted.test(p)) return;
    Component from = sender instanceof Player p ? p.displayName() : Component.translatable("w-essentials.msg.console");
    String fromName = sender.getName();
    sender.sendMessage(Component.translatable("w-essentials.msg.to",
        Argument.component("player", target.displayName()), Argument.string("message", text)));
    boolean ignored = sender instanceof Player p
        && profiles.ignores(target.getUniqueId(), p.getUniqueId())
        && !p.hasPermission(IGNORE_EXEMPT);
    // An ignored sender sees their line as sent, so ignoring never starts an argument.
    if (!ignored) {
      say.send(target, Component.translatable("w-essentials.msg.from",
          Argument.component("player", from), Argument.string("message", text),
          Argument.tag("reply", Tag.styling(ClickEvent.suggestCommand("/msg " + fromName + " ")))), "request");
      if (sender instanceof Player p) {
        replyTo.put(target.getUniqueId(), p.getUniqueId());
        replyTo.put(p.getUniqueId(), target.getUniqueId());
      }
      if (afk.test(target.getUniqueId())) {
        sender.sendMessage(Component.translatable("w-essentials.msg.afk", Argument.component("player", target.displayName())));
      }
    }
    Component spy = Component.translatable("w-essentials.msg.spy",
        Argument.string("player", fromName), Argument.string("target", target.getName()), Argument.string("message", text));
    for (Player staff : Bukkit.getOnlinePlayers()) {
      if (staff.equals(sender) || staff.equals(target)) continue;
      if (profiles.get(staff.getUniqueId()).socialSpy() && staff.hasPermission(SOCIALSPY)) staff.sendMessage(spy);
    }
  }

  private int ignore(CommandSender sender, String name) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    if (!(sender instanceof Player p)) {
      say.no(sender, Component.translatable("w-essentials.players-only"));
      return Command.SINGLE_SUCCESS;
    }
    OfflinePlayer other = Bukkit.getOfflinePlayerIfCached(name);
    if (other == null) {
      say.no(p, Component.translatable("w-essentials.player-unknown", Argument.string("player", name)));
      return Command.SINGLE_SUCCESS;
    }
    if (other.getUniqueId().equals(p.getUniqueId())) {
      say.no(p, Component.translatable("w-essentials.ignore.self"));
      return Command.SINGLE_SUCCESS;
    }
    String shown = other.getName() == null ? name : other.getName();
    boolean already = profiles.ignores(p.getUniqueId(), other.getUniqueId());
    if (!already && other.getPlayer() != null && other.getPlayer().hasPermission(IGNORE_EXEMPT)) {
      say.no(p, Component.translatable("w-essentials.ignore.exempt", Argument.string("player", shown)));
      return Command.SINGLE_SUCCESS;
    }
    boolean now = profiles.toggleIgnore(p.getUniqueId(), other.getUniqueId());
    say.ok(p, Component.translatable(now ? "w-essentials.ignore.on" : "w-essentials.ignore.off", Argument.string("player", shown)));
    return Command.SINGLE_SUCCESS;
  }

  private int listIgnored(CommandSender sender) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    if (!(sender instanceof Player p)) {
      say.no(sender, Component.translatable("w-essentials.players-only"));
      return Command.SINGLE_SUCCESS;
    }
    List<String> names = profiles.ignored(p.getUniqueId()).stream()
        .map(id -> Bukkit.getOfflinePlayer(id).getName())
        .filter(n -> n != null)
        .sorted(String.CASE_INSENSITIVE_ORDER)
        .toList();
    if (names.isEmpty()) {
      p.sendMessage(Component.translatable("w-essentials.ignore.none"));
    } else {
      p.sendMessage(Component.translatable("w-essentials.ignore.list",
          Argument.component("list", Feedback.clickList(names, "/ignore ", "w-essentials.ignore.list"))));
    }
    return Command.SINGLE_SUCCESS;
  }

  private int socialSpy(CommandSender sender) {
    if (!(sender instanceof Player p)) {
      say.no(sender, Component.translatable("w-essentials.players-only"));
      return Command.SINGLE_SUCCESS;
    }
    boolean on = profiles.update(p.getUniqueId(), pr -> pr.withSpy(!pr.socialSpy())).socialSpy();
    say.ok(p, Component.translatable(on ? "w-essentials.socialspy.on" : "w-essentials.socialspy.off"));
    return Command.SINGLE_SUCCESS;
  }

  /** Players don't see public chat from people they ignore. */
  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onChat(AsyncChatEvent event) {
    Player sender = event.getPlayer();
    if (!config.get().messaging().enabled() || sender.hasPermission(IGNORE_EXEMPT)) return;
    UUID id = sender.getUniqueId();
    event.viewers().removeIf(v -> v instanceof Player viewer && profiles.ignores(viewer.getUniqueId(), id));
  }

  @EventHandler
  void onQuit(PlayerQuitEvent event) {
    replyTo.remove(event.getPlayer().getUniqueId());
  }
}
