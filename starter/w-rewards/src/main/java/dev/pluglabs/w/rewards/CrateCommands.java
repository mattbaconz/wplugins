package dev.pluglabs.w.rewards;

import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.JournalEvent.Actor;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /crates}: the menu, {@code preview}, {@code open}, {@code keys} and {@code claim} for
 * players; {@code key give|take} for staff, the console and vote plugins; {@code edit}, {@code create},
 * {@code delete} and {@code place} for owners.
 */
final class CrateCommands {

  private static final int MAX_KEYS = 10_000;

  private final Catalog catalog;
  private final RewardsStore store;
  private final Keys keys;
  private final Grants grants;
  private final Openings openings;
  private final Browse browse;
  private final Editor editor;
  private final CrateBlocks blocks;
  private final Supplier<RewardsConfig> config;
  private final Feedback say;

  CrateCommands(Catalog catalog, RewardsStore store, Keys keys, Grants grants, Openings openings, Browse browse, Editor editor, CrateBlocks blocks,
      Supplier<RewardsConfig> config, Feedback say) {
    this.catalog = catalog;
    this.store = store;
    this.keys = keys;
    this.grants = grants;
    this.openings = openings;
    this.browse = browse;
    this.editor = editor;
    this.blocks = blocks;
    this.config = config;
    this.say = say;
  }

  // ---- Brigadier

  LiteralCommandNode<CommandSourceStack> node() {
    return Commands.literal("crates").requires(permission(RewardsModule.USE).or(permission(RewardsModule.KEYS)).or(permission(RewardsModule.ADMIN)))
        .executes(ctx -> player(ctx, browse::list))
        .then(Commands.literal("preview").then(crate().executes(ctx -> preview(sender(ctx), crate(ctx)))))
        .then(Commands.literal("open").then(crate()
            .executes(ctx -> open(sender(ctx), crate(ctx), 1))
            .then(Commands.literal("all").executes(ctx -> open(sender(ctx), crate(ctx), Integer.MAX_VALUE)))
            .then(amount().executes(ctx -> open(sender(ctx), crate(ctx), amount(ctx))))))
        .then(Commands.literal("claim").executes(ctx -> player(ctx, this::claim)))
        .then(Commands.literal("keys")
            .executes(ctx -> player(ctx, p -> keys(p, p.getName())))
            .then(name().requires(permission(RewardsModule.KEYS)).executes(ctx -> keys(sender(ctx), name(ctx)))))
        .then(Commands.literal("key").requires(permission(RewardsModule.KEYS))
            .then(Commands.literal("give")
                .then(keyAmount(Commands.literal("*"), true))
                .then(keyAmount(name(), true)))
            .then(Commands.literal("take").then(keyAmount(name(), false))))
        .then(admin("edit").executes(ctx -> player(ctx, editor::list))
            .then(crate().executes(ctx -> player(ctx, p -> editor.edit(p, crate(ctx))))))
        .then(admin("create").then(Commands.argument("crate", StringArgumentType.greedyString())
            .executes(ctx -> player(ctx, p -> editor.create(p, crate(ctx))))))
        .then(admin("delete").then(crate().executes(ctx -> player(ctx, p -> known(p, crate(ctx), c -> {
          editor.delete(p, c.id(), () -> {});
          return 1;
        })))))
        .then(admin("place").then(crate().executes(ctx -> player(ctx, p -> known(p, crate(ctx), c -> {
          blocks.startPlacing(p, c);
          return 1;
        })))))
        .build();
  }

  /** {@code <crate> [amount] [physical]} after whom the keys are for. */
  private ArgumentBuilder<CommandSourceStack, ?> keyAmount(ArgumentBuilder<CommandSourceStack, ?> who, boolean give) {
    RequiredArgumentBuilder<CommandSourceStack, Integer> amount = amount().executes(ctx -> change(ctx, give, amount(ctx), false));
    if (give) amount.then(Commands.literal("physical").executes(ctx -> change(ctx, true, amount(ctx), true)));
    return who.then(crate().executes(ctx -> change(ctx, give, 1, false)).then(amount));
  }

  private int change(CommandContext<CommandSourceStack> ctx, boolean give, int amount, boolean physical) {
    // The only place without a player argument is "give *".
    boolean everyone = ctx.getNodes().stream().anyMatch(n -> n.getNode().getName().equals("*"));
    if (!give) return take(sender(ctx), name(ctx), crate(ctx), amount);
    return give(sender(ctx), everyone ? null : name(ctx), crate(ctx), amount, physical);
  }

  private static LiteralArgumentBuilder<CommandSourceStack> admin(String name) {
    return Commands.literal(name).requires(permission(RewardsModule.ADMIN));
  }

  private RequiredArgumentBuilder<CommandSourceStack, String> crate() {
    return Commands.argument("crate", StringArgumentType.word()).suggests(suggest(() -> catalog.crates().keySet().stream()));
  }

  private static RequiredArgumentBuilder<CommandSourceStack, String> name() {
    return Commands.argument("player", StringArgumentType.word()).suggests(suggest(() -> Bukkit.getOnlinePlayers().stream().map(Player::getName)));
  }

  private static RequiredArgumentBuilder<CommandSourceStack, Integer> amount() {
    return Commands.argument("amount", IntegerArgumentType.integer(1, MAX_KEYS));
  }

  private static SuggestionProvider<CommandSourceStack> suggest(Supplier<Stream<String>> options) {
    return (ctx, builder) -> {
      String typed = builder.getRemainingLowerCase();
      options.get().filter(o -> o.toLowerCase().startsWith(typed)).forEach(builder::suggest);
      return builder.buildFuture();
    };
  }

  private static CommandSender sender(CommandContext<CommandSourceStack> ctx) {
    return ctx.getSource().getSender();
  }

  private static String crate(CommandContext<CommandSourceStack> ctx) {
    return StringArgumentType.getString(ctx, "crate");
  }

  private static String name(CommandContext<CommandSourceStack> ctx) {
    return StringArgumentType.getString(ctx, "player");
  }

  private static int amount(CommandContext<CommandSourceStack> ctx) {
    return IntegerArgumentType.getInteger(ctx, "amount");
  }

  private static Predicate<CommandSourceStack> permission(String node) {
    return source -> source.getSender().hasPermission(node);
  }

  // ---- handlers: each answers the sender and returns 1 when it did what was asked, 0 when it refused

  private int player(CommandContext<CommandSourceStack> ctx, Consumer<Player> command) {
    if (!(sender(ctx) instanceof Player player)) {
      say.no(sender(ctx), Component.translatable("w-rewards.command.players-only"));
      return 0;
    }
    command.accept(player);
    return 1;
  }

  private int known(CommandSender sender, String id, ToIntFunction<Crate> then) {
    Crate crate = catalog.get(id);
    if (crate != null) return then.applyAsInt(crate);
    say.no(sender, Component.translatable("w-rewards.unknown-crate", Argument.string("crate", id)));
    return 0;
  }

  int preview(CommandSender sender, String id) {
    return known(sender, id, crate -> {
      if (!(sender instanceof Player player)) {
        say.no(sender, Component.translatable("w-rewards.command.players-only"));
        return 0;
      }
      browse.preview(player, crate, null, () -> browse.list(player));
      return 1;
    });
  }

  int open(CommandSender sender, String id, int wanted) {
    return known(sender, id, crate -> {
      if (!(sender instanceof Player player)) {
        say.no(sender, Component.translatable("w-rewards.command.players-only"));
        return 0;
      }
      if (!crate.config().remote()) {
        say.no(player, Component.translatable("w-rewards.command.not-remote", Argument.component("crate", Text.crate(crate))));
        return 0;
      }
      return openings.open(player, crate, Math.min(wanted, config.get().crates().massOpen()), null) ? 1 : 0;
    });
  }

  private void claim(Player player) {
    if (!grants.claim(player)) say.send(player, Component.translatable("w-rewards.command.nothing-waiting"), "click");
  }

  int keys(CommandSender sender, String name) {
    Player online = Bukkit.getPlayerExact(name);
    OfflinePlayer player = online != null ? online : find(sender, name);
    if (player == null) return 0;
    UUID id = player.getUniqueId();
    // Another player's inventory may belong to another thread, so only their virtual keys can be counted there.
    boolean carried = online != null && Bukkit.isOwnedByCurrentRegion(online);
    sender.sendMessage(Component.translatable("w-rewards.command.keys", Argument.string("player", shown(player, name))));
    int lines = 0;
    for (Crate crate : catalog.crates().values()) {
      int virtual = grants.virtualKeys(id, crate.id());
      int physical = carried ? Keys.count(online, crate.id()) : 0;
      if (virtual + physical == 0) continue;
      lines++;
      sender.sendMessage(Component.translatable(physical == 0 ? "w-rewards.command.keys-line" : "w-rewards.command.keys-line-carried",
          Argument.component("key", catalog.keyName(crate.id())), Argument.numeric("count", virtual + physical), Argument.numeric("carried", physical)));
    }
    if (lines == 0) sender.sendMessage(Component.translatable("w-rewards.command.keys-none"));
    return 1;
  }

  /** Gives keys to {@code name}, or to everyone online when that is null. */
  int give(CommandSender sender, String name, String id, int amount, boolean physical) {
    return known(sender, id, crate -> {
      if (!store.ready()) {
        say.no(sender, Component.translatable("w-rewards.open.loading"));
        return 0;
      }
      if (name == null) {
        List<? extends Player> everyone = List.copyOf(Bukkit.getOnlinePlayers());
        everyone.forEach(p -> give(sender, p, crate, amount, physical));
        say.ok(sender, Component.translatable("w-rewards.command.gave-all", Argument.numeric("count", amount),
            Argument.component("key", catalog.keyName(id)), Argument.numeric("players", everyone.size())));
        return everyone.size();
      }
      OfflinePlayer player = find(sender, name);
      if (player == null) return 0;
      if (physical && player.getPlayer() == null) {
        say.no(sender, Component.translatable("w-rewards.command.physical-offline", Argument.string("player", shown(player, name))));
        return 0;
      }
      give(sender, player, crate, amount, physical);
      say.ok(sender, Component.translatable("w-rewards.command.gave", Argument.numeric("count", amount), Argument.component("key", catalog.keyName(id)),
          Argument.string("player", shown(player, name))));
      return 1;
    });
  }

  private void give(CommandSender sender, OfflinePlayer player, Crate crate, int amount, boolean physical) {
    Actor who = Actor.sender(sender);
    Actor subject = Actor.player(player);
    Player online = player.getPlayer();
    Component got = Component.translatable("w-rewards.command.got", Argument.numeric("count", amount), Argument.component("key", catalog.keyName(crate.id())));
    if (!physical) {
      grants.addKeys(who, subject, crate.id(), amount, "/crates key give");
      if (online != null) say.send(online, got, "success");
      return;
    }
    grants.onThread(online, () -> {
      int left = keys.give(online, crate, amount);
      if (left < amount) {
        JsonObject after = new JsonObject();
        after.addProperty("crate", crate.id());
        after.addProperty("physical_keys", amount - left);
        store.journal("crate.key.give", who, subject, "/crates key give", after.toString());
      }
      // What doesn't fit isn't dropped on the ground: it goes on their account.
      if (left > 0) grants.addKeys(who, subject, crate.id(), left, "/crates key give, inventory full");
      say.send(online, got, "success");
    });
  }

  /** Takes virtual keys. Carried ones are items, which staff can take like any other. */
  int take(CommandSender sender, String name, String id, int amount) {
    OfflinePlayer player = find(sender, name);
    if (player == null) return 0;
    int taken = store.ready() ? grants.addKeys(Actor.sender(sender), Actor.player(player), id, -amount, "/crates key take") : 0;
    Component key = catalog.keyName(id);
    if (taken == 0) {
      say.no(sender, Component.translatable("w-rewards.command.took-none", Argument.component("key", key), Argument.string("player", shown(player, name))));
      return 0;
    }
    say.ok(sender, Component.translatable("w-rewards.command.took", Argument.numeric("count", taken), Argument.component("key", key),
        Argument.string("player", shown(player, name))));
    return 1;
  }

  private OfflinePlayer find(CommandSender sender, String name) {
    OfflinePlayer player = Bukkit.getOfflinePlayerIfCached(name);
    if (player == null) say.no(sender, Component.translatable("w-rewards.command.unknown-player", Argument.string("player", name)));
    return player;
  }

  private static String shown(OfflinePlayer player, String typed) {
    return player.getName() == null ? typed : player.getName();
  }
}
