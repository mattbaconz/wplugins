package dev.pluglabs.w.essentials;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.WScheduler;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.minimessage.tag.standard.StandardTags;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** {@code /nick}: plain nicknames for everyone, MiniMessage colours with {@code w.essentials.nick.color}. */
final class Nicks implements Listener {

  static final String OTHERS = "w.essentials.nick.others";
  static final String COLOR = "w.essentials.nick.color";
  private static final Pattern PLAIN = Pattern.compile("[A-Za-z0-9_]+");

  /** Colours and simple styles only: no click, hover, obfuscated or other tags in a nickname. */
  private static final MiniMessage STYLED = MiniMessage.builder()
      .tags(TagResolver.resolver(StandardTags.color(), StandardTags.gradient(), StandardTags.rainbow(), StandardTags.reset(),
          StandardTags.decorations(TextDecoration.BOLD), StandardTags.decorations(TextDecoration.ITALIC),
          StandardTags.decorations(TextDecoration.UNDERLINED), StandardTags.decorations(TextDecoration.STRIKETHROUGH)))
      .build();

  private final Supplier<EssentialsConfig> config;
  private final Profiles profiles;
  private final EssentialsStore store;
  private final WScheduler scheduler;
  private final Feedback say;

  Nicks(Supplier<EssentialsConfig> config, Profiles profiles, EssentialsStore store, WScheduler scheduler, Feedback say) {
    this.config = config;
    this.profiles = profiles;
    this.store = store;
    this.scheduler = scheduler;
    this.say = say;
  }

  static Component render(String nick) {
    return STYLED.deserialize(nick);
  }

  static String plain(String nick) {
    return PlainTextComponentSerializer.plainText().serialize(render(nick));
  }

  List<LiteralCommandNode<CommandSourceStack>> nodes() {
    return List.of(Commands.literal("nick").requires(src -> src.getSender().hasPermission("w.essentials.nick"))
        .then(Commands.argument("nick", StringArgumentType.greedyString())
            .suggests((ctx, builder) -> {
              builder.suggest("off");
              if (ctx.getSource().getSender().hasPermission(OTHERS)) {
                return Messaging.visiblePlayers(false).getSuggestions(ctx, builder);
              }
              return builder.buildFuture();
            })
            .executes(ctx -> nick(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "nick"))))
        .build());
  }

  private int nick(CommandSender sender, String args) {
    if (!config.get().nick().enabled()) {
      say.no(sender, Component.translatable("w-essentials.disabled"));
      return Command.SINGLE_SUCCESS;
    }
    // "/nick <player> <nick>" when the first word is a plain name and more follows; otherwise it's all the
    // nickname, so MiniMessage tags with spaces in them stay one nickname.
    String[] parts = args.trim().split("\\s+", 2);
    Player target;
    String nick;
    if (parts.length == 2 && sender.hasPermission(OTHERS) && PLAIN.matcher(parts[0]).matches()) {
      target = Messaging.visible(sender, parts[0]);
      if (target == null) {
        say.no(sender, Component.translatable("w-essentials.player-offline", Argument.string("player", parts[0])));
        return Command.SINGLE_SUCCESS;
      }
      nick = parts[1].trim();
    } else if (sender instanceof Player p) {
      target = p;
      nick = args.trim();
    } else {
      say.no(sender, Component.translatable(sender instanceof Player ? "w-essentials.nick.usage" : "w-essentials.players-only"));
      return Command.SINGLE_SUCCESS;
    }

    String before = profiles.get(target.getUniqueId()).nick();
    if (nick.equalsIgnoreCase("off")) {
      profiles.update(target.getUniqueId(), pr -> pr.withNick(null));
      apply(target, null);
      say.ok(sender, Component.translatable("w-essentials.nick.cleared", Argument.string("player", target.getName())));
      store.record("essentials.nick.set", Actor.sender(sender), Actor.player(target), "/nick " + args,
          EssentialsStore.json("nick", before), EssentialsStore.json("nick", null));
      return Command.SINGLE_SUCCESS;
    }

    if (!sender.hasPermission(COLOR) && nick.indexOf('<') >= 0) {
      say.no(sender, Component.translatable("w-essentials.nick.no-color"));
      return Command.SINGLE_SUCCESS;
    }
    String plain = plain(nick);
    int max = config.get().nick().maxLength();
    if (!PLAIN.matcher(plain).matches() || plain.length() > max) {
      say.no(sender, Component.translatable("w-essentials.nick.invalid", Argument.numeric("max", max)));
      return Command.SINGLE_SUCCESS;
    }
    if (takenBy(plain, target.getUniqueId())) {
      say.no(sender, Component.translatable("w-essentials.nick.taken", Argument.string("nick", plain)));
      return Command.SINGLE_SUCCESS;
    }
    profiles.update(target.getUniqueId(), pr -> pr.withNick(nick));
    apply(target, nick);
    say.ok(sender, Component.translatable("w-essentials.nick.set",
        Argument.string("player", target.getName()), Argument.component("nick", render(nick))));
    store.record("essentials.nick.set", Actor.sender(sender), Actor.player(target), "/nick " + args,
        EssentialsStore.json("nick", before), EssentialsStore.json("nick", nick));
    return Command.SINGLE_SUCCESS;
  }

  /** True when {@code plain} is another player's name or nickname, so no one can pose as them. */
  private boolean takenBy(String plain, UUID self) {
    OfflinePlayer named = Bukkit.getOfflinePlayerIfCached(plain);
    if (named != null && !named.getUniqueId().equals(self)) return true;
    String wanted = plain.toLowerCase(Locale.ROOT);
    for (Map.Entry<UUID, Profiles.Profile> e : profiles.all().entrySet()) {
      String other = e.getValue().nick();
      if (other != null && !e.getKey().equals(self) && plain(other).toLowerCase(Locale.ROOT).equals(wanted)) return true;
    }
    return false;
  }

  private void apply(Player player, String nick) {
    Component name = nick == null ? null : render(nick);
    boolean tab = config.get().nick().tabList();
    Threads.onThreadOf(scheduler, player, () -> {
      player.displayName(name);
      if (tab) player.playerListName(name);
    });
  }

  @EventHandler(priority = EventPriority.LOW)
  void onJoin(PlayerJoinEvent event) {
    String nick = profiles.get(event.getPlayer().getUniqueId()).nick();
    if (nick != null && config.get().nick().enabled()) apply(event.getPlayer(), nick);
  }
}
