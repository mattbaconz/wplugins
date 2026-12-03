package dev.pluglabs.w.claims;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Currency;
import dev.pluglabs.w.api.EconomyService.Result;
import dev.pluglabs.w.api.GroupService.Group;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.RegionService.Trust;
import dev.pluglabs.w.api.SoundService;
import dev.pluglabs.w.api.WScheduler;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /claim} with {@code menu}, {@code list}, {@code abandon}, {@code trusted}, {@code buy}, {@code subdivide},
 * {@code restrict}, {@code name} and {@code flag}, {@code /trust} and {@code /untrust} as GriefPrevention players know them
 * (plus {@code group <name>} for the owner's trust groups), and the admin {@code /claim delete},
 * {@code ignore}, {@code server}, {@code give-blocks}, {@code import griefprevention [--dry-run]},
 * {@code inactive} and {@code restore <player>}. Each claim command acts on the claim the player
 * stands in, or on the subclaim when they stand in one.
 */
final class ClaimCommands {

  static final int MAX_BUY = 1_000_000;
  /** Lines a player sees of a long list, such as import problems; the console sees them all. */
  static final int LINES_SHOWN = 10;

  private final Claims claims;
  private final ClaimTool tool;
  private final Supplier<ClaimsConfig> config;
  private final Supplier<EconomyService> economy;
  private final WScheduler scheduler;
  private final Path griefPrevention;
  private final InactiveClaims inactive;
  private final Logger log;
  private final ClaimMenu menu;
  private final SoundService sounds;

  /**
   * @param economy the registered economy, or null when there is none
   * @param griefPrevention GriefPrevention's data folder, {@code plugins/GriefPreventionData}
   */
  ClaimCommands(Claims claims, ClaimTool tool, Supplier<ClaimsConfig> config, Supplier<EconomyService> economy, WScheduler scheduler,
      Path griefPrevention, InactiveClaims inactive, Logger log, SoundService sounds) {
    this.claims = claims;
    this.tool = tool;
    this.config = config;
    this.economy = economy;
    this.scheduler = scheduler;
    this.griefPrevention = griefPrevention;
    this.inactive = inactive;
    this.log = log;
    this.sounds = sounds;
    this.menu = new ClaimMenu(claims, tool, scheduler);
  }

  // Brigadier

  List<LiteralCommandNode<CommandSourceStack>> nodes() {
    LiteralArgumentBuilder<CommandSourceStack> trust = Commands.literal("trust").requires(permission("w.claims.claim"));
    RequiredArgumentBuilder<CommandSourceStack, String> trustee = target()
        .executes(ctx -> trust(sender(ctx), arg(ctx, "player"), Trust.BUILD));
    RequiredArgumentBuilder<CommandSourceStack, String> group = ownerGroup()
        .executes(ctx -> trustGroup(sender(ctx), arg(ctx, "group"), Trust.BUILD));
    for (Trust level : Trust.values()) {
      trustee.then(Commands.literal(Claims.name(level)).executes(ctx -> trust(sender(ctx), arg(ctx, "player"), level)));
      group.then(Commands.literal(Claims.name(level)).executes(ctx -> trustGroup(sender(ctx), arg(ctx, "group"), level)));
    }
    LiteralArgumentBuilder<CommandSourceStack> flag = Commands.literal("flag").executes(ctx -> flags(sender(ctx)));
    for (Claims.Flag f : Claims.Flag.values()) {
      flag.then(Commands.literal(f.key())
          .then(Commands.literal("on").executes(ctx -> flag(sender(ctx), f, true)))
          .then(Commands.literal("off").executes(ctx -> flag(sender(ctx), f, false)))
          .then(Commands.literal("default").executes(ctx -> flag(sender(ctx), f, null))));
    }
    return List.of(
        Commands.literal("claim").requires(permission("w.claims.claim"))
            .executes(ctx -> here(sender(ctx)))
            .then(Commands.literal("menu").executes(ctx -> menu(sender(ctx))))
            .then(Commands.literal("list").executes(ctx -> list(sender(ctx))))
            .then(Commands.literal("abandon").executes(ctx -> abandon(sender(ctx))))
            .then(Commands.literal("trusted").executes(ctx -> trusted(sender(ctx))))
            .then(Commands.literal("subdivide").executes(ctx -> subdivide(sender(ctx))))
            .then(Commands.literal("restrict").executes(ctx -> restrict(sender(ctx))))
            .then(Commands.literal("name").executes(ctx -> name(sender(ctx), null))
                .then(Commands.argument("name", StringArgumentType.greedyString()).executes(ctx -> name(sender(ctx), arg(ctx, "name")))))
            .then(flag)
            .then(Commands.literal("buy").requires(permission("w.claims.buy"))
                .then(Commands.argument("blocks", IntegerArgumentType.integer(1, MAX_BUY))
                    .executes(ctx -> buy(sender(ctx), IntegerArgumentType.getInteger(ctx, "blocks")))))
            .then(Commands.literal("delete").requires(permission("w.claims.admin")).executes(ctx -> delete(sender(ctx))))
            .then(Commands.literal("ignore").requires(permission("w.claims.admin")).executes(ctx -> ignore(sender(ctx))))
            .then(Commands.literal("server").requires(permission("w.claims.admin")).executes(ctx -> server(sender(ctx))))
            .then(Commands.literal("give-blocks").requires(permission("w.claims.admin"))
                .then(Commands.argument("player", StringArgumentType.word()).suggests(ONLINE)
                    .then(Commands.argument("amount", IntegerArgumentType.integer())
                        .executes(ctx -> giveBlocks(sender(ctx), arg(ctx, "player"), IntegerArgumentType.getInteger(ctx, "amount"))))))
            .then(Commands.literal("import").requires(permission("w.claims.admin"))
                .then(Commands.literal("griefprevention")
                    .executes(ctx -> async(() -> importGriefPrevention(sender(ctx), false)))
                    .then(Commands.literal("--dry-run").executes(ctx -> async(() -> importGriefPrevention(sender(ctx), true))))))
            .then(Commands.literal("inactive").requires(permission("w.claims.admin")).executes(ctx -> async(() -> inactive(sender(ctx)))))
            // A player or a UUID: a removed claim's owner may never have joined this server, as after an import.
            .then(Commands.literal("restore").requires(permission("w.claims.admin"))
                .then(Commands.argument("player", StringArgumentType.word()).executes(ctx -> restore(sender(ctx), arg(ctx, "player")))))
            .build(),
        // Brigadier prefers a literal, so a player called "group" can't be trusted by name.
        trust.then(Commands.literal("group").then(group)).then(trustee).build(),
        Commands.literal("untrust").requires(permission("w.claims.claim"))
            .then(Commands.literal("group").then(ownerGroup().executes(ctx -> untrustGroup(sender(ctx), arg(ctx, "group")))))
            .then(target().executes(ctx -> untrust(sender(ctx), arg(ctx, "player"))))
            .build());
  }

  static final SuggestionProvider<CommandSourceStack> ONLINE = (ctx, builder) -> {
    String typed = builder.getRemainingLowerCase();
    Bukkit.getOnlinePlayers().stream().map(Player::getName)
        .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(typed)).forEach(builder::suggest);
    return builder.buildFuture();
  };

  private static RequiredArgumentBuilder<CommandSourceStack, String> target() {
    return Commands.argument("player", StringArgumentType.word()).suggests((ctx, builder) -> {
      if ("public".startsWith(builder.getRemainingLowerCase())) {
        builder.suggest("public");
      }
      return ONLINE.getSuggestions(ctx, builder);
    });
  }

  /** The groups of whoever owns the claim the player stands in. */
  private RequiredArgumentBuilder<CommandSourceStack, String> ownerGroup() {
    return Commands.argument("group", StringArgumentType.word()).suggests((ctx, builder) -> {
      if (sender(ctx) instanceof Player p) {
        claims.regionAt(p.getLocation()).ifPresent(r -> suggest(builder, claims.groupsOf(r.owner())));
      }
      return builder.buildFuture();
    });
  }

  static void suggest(com.mojang.brigadier.suggestion.SuggestionsBuilder builder, List<Group> groups) {
    String typed = builder.getRemainingLowerCase();
    groups.stream().map(Group::name).filter(n -> n.toLowerCase(Locale.ROOT).startsWith(typed)).forEach(builder::suggest);
  }

  static CommandSender sender(CommandContext<CommandSourceStack> ctx) {
    return ctx.getSource().getSender();
  }

  static String arg(CommandContext<CommandSourceStack> ctx, String name) {
    return StringArgumentType.getString(ctx, name);
  }

  static Predicate<CommandSourceStack> permission(String node) {
    return source -> source.getSender().hasPermission(node);
  }

  // Helpers

  static Player player(CommandSender sender) {
    if (sender instanceof Player p) {
      return p;
    }
    sender.sendMessage(Component.translatable("w-claims.players-only"));
    return null;
  }

  /** The claim the player stands in, or null after telling them there is none. */
  private Region standingIn(Player player) {
    Region region = claims.regionAt(player.getLocation()).orElse(null);
    if (region == null) {
      say(player, "error", Component.translatable("w-claims.not-in-claim"));
    }
    return region;
  }

  static OfflinePlayer find(CommandSender sender, String name, SoundService sounds) {
    OfflinePlayer player = Bukkit.getOfflinePlayerIfCached(name);
    if (player == null) {
      sender.sendMessage(Component.translatable("w-claims.unknown-player", Argument.string("player", name)));
      sounds.play(sender, "error");
    }
    return player;
  }

  /** {@code public} or a player who has joined: their UUID, or null after saying who is unknown. */
  private UUID trustee(CommandSender sender, String name) {
    if (name.equalsIgnoreCase("public")) {
      return Region.PUBLIC;
    }
    OfflinePlayer player = find(sender, name, sounds);
    return player == null ? null : player.getUniqueId();
  }

  private Component who(UUID player, String typed) {
    if (player.equals(Region.PUBLIC)) {
      return Component.translatable("w-claims.everyone");
    }
    Group group = claims.group(player).orElse(null);
    if (group != null) {
      return label(group);
    }
    String name = Bukkit.getOfflinePlayer(player).getName();
    return Component.text(name == null ? typed : name);
  }

  static Component label(Group group) {
    return Component.translatable("w-claims.group.named", Argument.string("group", group.name()));
  }

  /** Whether {@code player} may change trust in {@code region}: managers and {@code /claim ignore} admins. */
  private boolean manages(Player player, Region region) {
    return claims.allows(player.getUniqueId(), region, Trust.MANAGE);
  }

  private boolean owns(Player player, Region region) {
    return region.owner().equals(player.getUniqueId()) || claims.ignoring(player.getUniqueId()) || claims.staff(player.getUniqueId(), region);
  }

  // Handlers. Each answers the sender and returns 1 when it did what was asked, 0 when it refused.

  int here(CommandSender sender) {
    Player player = player(sender);
    if (player == null) {
      return 0;
    }
    Region region = claims.regionAt(player.getLocation()).orElse(null);
    if (ClaimMenu.bedrock(player)) {
      // Typing commands is slow on a phone or console, so Bedrock players get the menu.
      return menu(player);
    }
    if (region != null) {
      tool.describe(player, region);
    } else {
      player.sendMessage(ClaimTool.inChat(tool.wild(player)));
    }
    return Command.SINGLE_SUCCESS;
  }

  int menu(CommandSender sender) {
    Player player = player(sender);
    if (player == null) {
      return 0;
    }
    player.showDialog(menu.dialog(player));
    return Command.SINGLE_SUCCESS;
  }

  int list(CommandSender sender) {
    Player player = player(sender);
    if (player == null) {
      return 0;
    }
    List<Region> owned = claims.regionsOf(player.getUniqueId());
    long total = claims.allowance(player);
    long used = owned.stream().mapToLong(Region::area).sum();
    if (owned.isEmpty()) {
      player.sendMessage(Component.translatable("w-claims.list.empty", Argument.numeric("free", total)));
      return Command.SINGLE_SUCCESS;
    }
    player.sendMessage(Component.translatable("w-claims.list.header",
        Argument.numeric("used", used), Argument.numeric("total", total), Argument.numeric("free", total - used)));
    for (Region r : owned) {
      World world = Bukkit.getWorld(r.world());
      player.sendMessage(Component.translatable("w-claims.list.line",
          Argument.string("world", world == null ? r.world().toString() : world.getName()),
          Argument.numeric("x", (r.minX() + r.maxX()) / 2), Argument.numeric("z", (r.minZ() + r.maxZ()) / 2),
          Argument.numeric("width", r.width()), Argument.numeric("length", r.length()), Argument.numeric("area", r.area()),
          Argument.component("name", name(r))));
    }
    return Command.SINGLE_SUCCESS;
  }

  int abandon(CommandSender sender) {
    Player player = player(sender);
    Region region = player == null ? null : standingIn(player);
    if (region == null) {
      return 0;
    }
    boolean server = claims.staff(player.getUniqueId(), region);
    if (!region.owner().equals(player.getUniqueId()) && !server) {
      say(player, "error", Component.translatable("w-claims.abandon.not-yours", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    if (claims.delete(region.id(), Actor.player(player), "/claim abandon").isEmpty()) {
      say(player, "error", Component.translatable("w-claims.gone"));
      return 0;
    }
    if (region.subclaim()) {
      say(player, "success", Component.translatable("w-claims.subclaim.removed", Argument.numeric("width", region.width()),
          Argument.numeric("length", region.length())));
      return Command.SINGLE_SUCCESS;
    }
    say(player, "success", server ? Component.translatable("w-claims.delete.done", Argument.string("owner", tool.owner(region)),
        Argument.numeric("width", region.width()), Argument.numeric("length", region.length()))
        : Component.translatable("w-claims.abandon.done", Argument.numeric("width", region.width()),
        Argument.numeric("length", region.length()), Argument.numeric("free", tool.free(player))));
    return Command.SINGLE_SUCCESS;
  }

  int trusted(CommandSender sender) {
    Player player = player(sender);
    Region region = player == null ? null : standingIn(player);
    if (region == null) {
      return 0;
    }
    if (!manages(player, region)) {
      say(player, "error", Component.translatable("w-claims.trust.no-permission", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    if (region.trust().isEmpty()) {
      player.sendMessage(Component.translatable("w-claims.trusted.none"));
    } else {
      player.sendMessage(Component.translatable("w-claims.trusted.header", Argument.string("owner", tool.owner(region))));
      region.trust().entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(e ->
          player.sendMessage(Component.translatable("w-claims.trusted.line", Argument.component("player", who(e.getKey(), e.getKey().toString())),
              Argument.component("level", Component.translatable("w-claims.level." + Claims.name(e.getValue()))))));
    }
    if (region.subclaim()) {
      player.sendMessage(Component.translatable(region.restricted() ? "w-claims.trusted.restricted" : "w-claims.trusted.inherits"));
    }
    return Command.SINGLE_SUCCESS;
  }

  int buy(CommandSender sender, int blocks) {
    Player player = player(sender);
    if (player == null) {
      return 0;
    }
    ClaimsConfig c = config.get();
    if (c.buyingOff()) {
      say(player, "error", Component.translatable("w-claims.buy.off"));
      return 0;
    }
    EconomyService money = economy.get();
    if (money == null) {
      say(player, "error", Component.translatable("w-claims.buy.no-economy"));
      return 0;
    }
    Currency currency = money.currency();
    OptionalLong price = currency.parse(c.pricePerBlock());
    if (price.isEmpty()) {
      // A price with more decimals than the currency has, such as 0.5 for whole coins.
      say(player, "error", Component.translatable("w-claims.buy.bad-price"));
      return 0;
    }
    long cost;
    try {
      cost = Math.multiplyExact(price.getAsLong(), blocks);
    } catch (ArithmeticException e) {
      say(player, "error", Component.translatable("w-claims.buy.too-large"));
      return 0;
    }
    Actor actor = Actor.player(player);
    String cause = "/claim buy " + blocks;
    Account account = Account.player(player.getUniqueId());
    Result paid = money.transfer(account, Account.WORLD, currency, cost, actor, cause);
    switch (paid.status()) {
      case OK -> { }
      case INSUFFICIENT_FUNDS -> {
        say(player, "error", Component.translatable("w-claims.buy.insufficient", Argument.string("cost", currency.format(cost)),
            Argument.string("balance", currency.format(paid.fromBalance()))));
        return 0;
      }
      case TOO_LARGE -> {
        say(player, "error", Component.translatable("w-claims.buy.too-large"));
        return 0;
      }
    }
    // ponytail: payment and blocks are two writes; a crash between them keeps the payment. Both are journaled.
    if (claims.addBonus(player.getUniqueId(), blocks, actor, cause).isEmpty()) {
      money.transfer(Account.WORLD, account, currency, cost, actor, cause + " (refund)");
      say(player, "error", Component.translatable("w-claims.buy.too-large"));
      return 0;
    }
    say(player, "money", Component.translatable("w-claims.buy.done", Argument.numeric("blocks", blocks),
        Argument.string("cost", currency.format(cost)), Argument.numeric("free", tool.free(player))));
    return Command.SINGLE_SUCCESS;
  }

  int trust(CommandSender sender, String name, Trust level) {
    Player player = player(sender);
    Region region = player == null ? null : standingIn(player);
    if (region == null) {
      return 0;
    }
    if (!manages(player, region)) {
      say(player, "error", Component.translatable("w-claims.trust.no-permission", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    if (level == Trust.MANAGE && !owns(player, region)) {
      say(player, "error", Component.translatable("w-claims.trust.owner-only", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    UUID target = trustee(player, name);
    if (target == null) {
      return 0;
    }
    if (target.equals(region.owner())) {
      say(player, "error", Component.translatable("w-claims.trust.is-owner", Argument.string("player", tool.owner(region))));
      return 0;
    }
    if (target.equals(Region.PUBLIC) && level == Trust.MANAGE) {
      say(player, "error", Component.translatable("w-claims.trust.public-manage"));
      return 0;
    }
    Trust before = region.trust().get(target);
    if (before == Trust.MANAGE && !owns(player, region)) {
      say(player, "error", Component.translatable("w-claims.untrust.manager", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    if (claims.trust(region.id(), target, level, Actor.player(player), "/trust " + name + " " + Claims.name(level)).isEmpty()) {
      say(player, "error", Component.translatable("w-claims.gone"));
      return 0;
    }
    say(player, "success", Component.translatable("w-claims.trust.done." + Claims.name(level), Argument.component("player", who(target, name))));
    return Command.SINGLE_SUCCESS;
  }

  int untrust(CommandSender sender, String name) {
    Player player = player(sender);
    Region region = player == null ? null : standingIn(player);
    if (region == null) {
      return 0;
    }
    if (!manages(player, region)) {
      say(player, "error", Component.translatable("w-claims.trust.no-permission", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    UUID target = trustee(player, name);
    if (target == null) {
      return 0;
    }
    Trust before = region.trust().get(target);
    if (before == null) {
      player.sendMessage(Component.translatable("w-claims.untrust.not-trusted", Argument.component("player", who(target, name))));
      return 0;
    }
    if (before == Trust.MANAGE && !owns(player, region)) {
      say(player, "error", Component.translatable("w-claims.untrust.manager", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    if (claims.trust(region.id(), target, null, Actor.player(player), "/untrust " + name).isEmpty()) {
      say(player, "error", Component.translatable("w-claims.gone"));
      return 0;
    }
    say(player, "success", Component.translatable("w-claims.untrust.done", Argument.component("player", who(target, name))));
    return Command.SINGLE_SUCCESS;
  }

  /** The owner's group called {@code name}, or null after saying there is none. */
  private Group ownersGroup(Player player, Region region, String name) {
    Group group = claims.group(region.owner(), name).orElse(null);
    if (group == null) {
      say(player, "error", region.owner().equals(player.getUniqueId())
          ? Component.translatable("w-claims.group.unknown", Argument.string("group", name))
          : Component.translatable("w-claims.group.unknown-of", Argument.string("owner", tool.owner(region)), Argument.string("group", name)));
    }
    return group;
  }

  int trustGroup(CommandSender sender, String name, Trust level) {
    Player player = player(sender);
    Region region = player == null ? null : standingIn(player);
    if (region == null) {
      return 0;
    }
    if (!manages(player, region)) {
      say(player, "error", Component.translatable("w-claims.trust.no-permission", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    if (level == Trust.MANAGE && !owns(player, region)) {
      say(player, "error", Component.translatable("w-claims.trust.owner-only", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    Group group = ownersGroup(player, region, name);
    if (group == null) {
      return 0;
    }
    if (region.trust().get(group.id()) == Trust.MANAGE && !owns(player, region)) {
      say(player, "error", Component.translatable("w-claims.untrust.manager", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    String cause = "/trust group " + group.name() + " " + Claims.name(level);
    if (claims.trust(region.id(), group.id(), level, Actor.player(player), cause).isEmpty()) {
      say(player, "error", Component.translatable("w-claims.gone"));
      return 0;
    }
    say(player, "success", Component.translatable("w-claims.trust.done." + Claims.name(level), Argument.component("player", label(group))));
    return Command.SINGLE_SUCCESS;
  }

  int untrustGroup(CommandSender sender, String name) {
    Player player = player(sender);
    Region region = player == null ? null : standingIn(player);
    if (region == null) {
      return 0;
    }
    if (!manages(player, region)) {
      say(player, "error", Component.translatable("w-claims.trust.no-permission", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    Group group = ownersGroup(player, region, name);
    if (group == null) {
      return 0;
    }
    Trust before = region.trust().get(group.id());
    if (before == null) {
      player.sendMessage(Component.translatable("w-claims.untrust.not-trusted", Argument.component("player", label(group))));
      return 0;
    }
    if (before == Trust.MANAGE && !owns(player, region)) {
      say(player, "error", Component.translatable("w-claims.untrust.manager", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    if (claims.trust(region.id(), group.id(), null, Actor.player(player), "/untrust group " + group.name()).isEmpty()) {
      say(player, "error", Component.translatable("w-claims.gone"));
      return 0;
    }
    say(player, "success", Component.translatable("w-claims.untrust.done", Argument.component("player", label(group))));
    return Command.SINGLE_SUCCESS;
  }

  int delete(CommandSender sender) {
    Player player = player(sender);
    Region region = player == null ? null : standingIn(player);
    if (region == null) {
      return 0;
    }
    if (claims.delete(region.id(), Actor.player(player), "/claim delete").isEmpty()) {
      say(player, "error", Component.translatable("w-claims.gone"));
      return 0;
    }
    say(player, "success", Component.translatable(region.subclaim() ? "w-claims.subclaim.deleted" : "w-claims.delete.done", Argument.string("owner", tool.owner(region)),
        Argument.numeric("width", region.width()), Argument.numeric("length", region.length())));
    return Command.SINGLE_SUCCESS;
  }

  int ignore(CommandSender sender) {
    Player player = player(sender);
    if (player == null) {
      return 0;
    }
    say(player, "success", Component.translatable(claims.toggleIgnore(player.getUniqueId()) ? "w-claims.ignore.on" : "w-claims.ignore.off"));
    return Command.SINGLE_SUCCESS;
  }

  int server(CommandSender sender) {
    Player player = player(sender);
    if (player == null) {
      return 0;
    }
    say(player, "success", Component.translatable(tool.toggleServer(player.getUniqueId()) ? "w-claims.server.on" : "w-claims.server.off"));
    return Command.SINGLE_SUCCESS;
  }

  int subdivide(CommandSender sender) {
    Player player = player(sender);
    if (player == null) {
      return 0;
    }
    say(player, "success", tool.toggleSubdivide(player.getUniqueId())
        ? Component.translatable("w-claims.subdivide.on", Argument.component("tool", Component.translatable(config.get().toolItem().translationKey())))
        : Component.translatable("w-claims.subdivide.off"));
    return Command.SINGLE_SUCCESS;
  }

  /** Stops or restarts trust in the claim around a subclaim from counting in it, as GriefPrevention's {@code /restrictsubclaim}. */
  int restrict(CommandSender sender) {
    Player player = player(sender);
    Region region = player == null ? null : standingIn(player);
    if (region == null) {
      return 0;
    }
    if (!region.subclaim()) {
      say(player, "error", Component.translatable("w-claims.restrict.not-subclaim"));
      return 0;
    }
    if (!owns(player, region)) {
      say(player, "error", Component.translatable("w-claims.restrict.not-yours", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    boolean restricted = !region.restricted();
    if (claims.restrict(region.id(), restricted, Actor.player(player), "/claim restrict").isEmpty()) {
      say(player, "error", Component.translatable("w-claims.gone"));
      return 0;
    }
    say(player, "success", Component.translatable(restricted ? "w-claims.restrict.on" : "w-claims.restrict.off"));
    return Command.SINGLE_SUCCESS;
  }

  /** A claim's name and a separator for a list line, or nothing when it has no name. */
  private Component name(Region region) {
    String name = claims.claimName(region.id());
    return name == null ? Component.empty() : Component.translatable("w-claims.list.name", Argument.string("name", name)).append(Component.space());
  }

  /** Names the claim or subclaim the player stands in; {@code off} removes its name, and no name says how. */
  int name(CommandSender sender, String name) {
    Player player = player(sender);
    Region region = player == null ? null : standingIn(player);
    if (region == null) {
      return 0;
    }
    if (!owns(player, region)) {
      say(player, "error", Component.translatable("w-claims.name.not-yours", Argument.string("owner", tool.owner(region))));
      return 0;
    }
    if (name == null) {
      player.sendMessage(Component.translatable("w-claims.name.usage"));
      return 0;
    }
    String wanted = name.strip();
    boolean clear = wanted.equalsIgnoreCase("off");
    if (!clear && !Claims.CLAIM_NAME.matcher(wanted).matches()) {
      say(player, "error", Component.translatable("w-claims.name.invalid"));
      return 0;
    }
    if (claims.rename(region.id(), clear ? null : wanted, Actor.player(player), "/claim name " + wanted).isEmpty()) {
      say(player, "error", Component.translatable("w-claims.gone"));
      return 0;
    }
    say(player, "success", clear ? Component.translatable("w-claims.name.cleared")
        : Component.translatable("w-claims.name.set", Argument.string("name", wanted)));
    return Command.SINGLE_SUCCESS;
  }

  /** The claim around a subclaim, or the claim itself; flags belong to the whole claim. */
  private Region claimOf(Region region) {
    return region.subclaim() ? claims.byId(region.parent()).orElse(null) : region;
  }

  static Component flagName(Claims.Flag flag) {
    return Component.translatable("w-claims.flag." + flag.key());
  }

  static Component state(boolean on) {
    return Component.translatable(on ? "w-claims.flag.on" : "w-claims.flag.off");
  }

  /** The flags of the claim the player stands in; the owner clicks one to change it. */
  int flags(CommandSender sender) {
    Player player = player(sender);
    Region region = player == null ? null : standingIn(player);
    Region claim = region == null ? null : claimOf(region);
    if (claim == null) {
      return 0;
    }
    boolean owner = owns(player, claim);
    player.sendMessage(Component.translatable("w-claims.flag.header", Argument.string("owner", tool.owner(claim))));
    for (Claims.Flag f : Claims.Flag.values()) {
      boolean on = claims.flag(claim, f);
      boolean changeable = owner && claims.canChange(player, f);
      Tag toggle = changeable
          ? Tag.styling(ClickEvent.runCommand("/claim flag " + f.key() + (on ? " off" : " on")),
              HoverEvent.showText(Component.translatable("w-claims.flag.click", Argument.component("state", state(!on)))))
          : Tag.styling(style -> { });
      String source = owner && !changeable ? "fixed" : claims.flagSet(claim.id(), f) != null ? "custom" : "default";
      player.sendMessage(Component.translatable("w-claims.flag.line", Argument.component("flag", flagName(f)),
          Argument.component("state", state(on)), Argument.tag("toggle", toggle),
          Argument.component("source", Component.translatable("w-claims.flag." + source))));
    }
    return Command.SINGLE_SUCCESS;
  }

  /** Turns a flag on or off in the claim the player stands in, or back to the server default when {@code on} is null. */
  int flag(CommandSender sender, Claims.Flag flag, Boolean on) {
    Player player = player(sender);
    Region region = player == null ? null : standingIn(player);
    Region claim = region == null ? null : claimOf(region);
    if (claim == null) {
      return 0;
    }
    if (!owns(player, claim)) {
      say(player, "error", Component.translatable("w-claims.flag.not-yours", Argument.string("owner", tool.owner(claim))));
      return 0;
    }
    if (!claims.canChange(player, flag)) {
      say(player, "error", Component.translatable("w-claims.flag.locked", Argument.component("flag", flagName(flag))));
      return 0;
    }
    String cause = "/claim flag " + flag.key() + " " + (on == null ? "default" : on ? "on" : "off");
    Region now = claims.setFlag(claim.id(), flag, on, Actor.player(player), cause).orElse(null);
    if (now == null) {
      say(player, "error", Component.translatable("w-claims.gone"));
      return 0;
    }
    say(player, "success", Component.translatable(on == null ? "w-claims.flag.reset" : "w-claims.flag.set",
        Argument.component("flag", flagName(flag)), Argument.component("state", state(claims.flag(now, flag)))));
    return Command.SINGLE_SUCCESS;
  }

  int giveBlocks(CommandSender sender, String name, int amount) {
    OfflinePlayer target = find(sender, name, sounds);
    if (target == null) {
      return 0;
    }
    String shown = target.getName() == null ? name : target.getName();
    OptionalLong bonus = claims.addBonus(target.getUniqueId(), amount, Actor.sender(sender), "/claim give-blocks " + shown + " " + amount);
    if (bonus.isEmpty()) {
      say(sender, "error", Component.translatable("w-claims.give-blocks.below-zero", Argument.string("player", shown),
          Argument.numeric("bonus", claims.bonus(target.getUniqueId()))));
      return 0;
    }
    say(sender, "success", Component.translatable("w-claims.give-blocks.done", Argument.string("player", shown),
        Argument.numeric("bonus", bonus.getAsLong())));
    return Command.SINGLE_SUCCESS;
  }

  /** What the next inactivity check removes, and what it would soon after. Blocking: lastSeen may read player files. */
  void inactive(CommandSender sender) {
    InactiveClaims.Plan plan = inactive.plan();
    if (plan.days() == 0) {
      tell(sender, Component.translatable("w-claims.inactive.off"));
      return;
    }
    // Rounded up, so a check seconds away isn't "in 0h 0m".
    long minutes = Math.max(0, (inactive.nextCheck() - System.currentTimeMillis() + 59_999) / 60_000);
    tell(sender, Component.translatable("w-claims.inactive.header", Argument.numeric("days", plan.days()),
        Argument.numeric("hours", minutes / 60), Argument.numeric("minutes", minutes % 60)));
    if (plan.due().isEmpty() && plan.soon().isEmpty()) {
      tell(sender, Component.translatable("w-claims.inactive.none"));
      return;
    }
    owners(sender, "w-claims.inactive.due", plan.due());
    owners(sender, "w-claims.inactive.soon", plan.soon());
  }

  void owners(CommandSender sender, String header, List<InactiveClaims.Owner> owners) {
    if (owners.isEmpty()) {
      return;
    }
    tell(sender, Component.translatable(header, Argument.numeric("count", owners.stream().mapToInt(o -> o.claims().size()).sum())));
    long now = System.currentTimeMillis();
    int shown = sender instanceof Player ? Math.min(owners.size(), LINES_SHOWN) : owners.size();
    for (InactiveClaims.Owner o : owners.subList(0, shown)) {
      String name = Bukkit.getOfflinePlayer(o.owner()).getName();
      String ids = o.claims().stream().map(r -> String.valueOf(r.id())).collect(Collectors.joining(", "));
      tell(sender, o.lastSeen() == 0
          ? Component.translatable("w-claims.inactive.never", Argument.string("player", name == null ? o.owner().toString() : name),
              Argument.string("claims", ids))
          : Component.translatable("w-claims.inactive.line", Argument.string("player", name == null ? o.owner().toString() : name),
              Argument.numeric("days", (now - o.lastSeen()) / InactiveClaims.DAY), Argument.string("claims", ids)));
    }
    if (shown < owners.size()) {
      sender.sendMessage(Component.translatable("w-claims.more", Argument.numeric("count", owners.size() - shown)));
    }
  }

  int restore(CommandSender sender, String name) {
    UUID uuid = parseUuid(name);
    OfflinePlayer target = uuid != null ? Bukkit.getOfflinePlayer(uuid) : find(sender, name, sounds);
    if (target == null) {
      return 0;
    }
    String shown = target.getName() == null ? name : target.getName();
    claims.restore(target.getUniqueId(), Actor.sender(sender), "/claim restore " + shown).whenComplete((r, error) -> {
      if (error != null) {
        log.log(Level.SEVERE, "Could not restore " + shown + "'s claims", error);
        tell(sender, Component.translatable("w-claims.restore.failed"));
      } else if (r.restored() == 0 && r.already() == 0 && r.blocked().isEmpty()) {
        tell(sender, Component.translatable("w-claims.restore.none", Argument.string("player", shown)));
      } else {
        replyAndLog(sender, Component.translatable("w-claims.restore.done", Argument.string("player", shown),
            Argument.numeric("count", r.restored()), Argument.numeric("already", r.already()), Argument.numeric("blocked", r.blocked().size())));
        r.blocked().forEach((c, there) -> {
          World world = Bukkit.getWorld(c.world());
          tell(sender, Component.translatable("w-claims.restore.blocked", Argument.numeric("x", c.minX()), Argument.numeric("z", c.minZ()),
              Argument.string("world", world == null ? c.world().toString() : world.getName()), Argument.string("owner", tool.owner(there))));
        });
      }
    });
    return Command.SINGLE_SUCCESS;
  }

  private static UUID parseUuid(String text) {
    try {
      return UUID.fromString(text);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /** Runs file work off the tick threads; its reply follows. */
  private int async(Runnable work) {
    scheduler.runAsync(work);
    return Command.SINGLE_SUCCESS;
  }

  /** Logs the reply for the server's records and sends it, except to the console, which sees the log. */
  private void replyAndLog(CommandSender sender, Component summary) {
    log.info(sender.getName() + ": " + PlainTextComponentSerializer.plainText().serialize(GlobalTranslator.render(summary, Locale.ENGLISH)));
    if (!(sender instanceof ConsoleCommandSender)) {
      sender.sendMessage(summary);
    }
  }

  /** RCON never sees a reply that comes after its command returned, so replies to it go to the server log too. */
  /** Sends {@code message} with its theme sound, {@code success}, {@code error} or {@code money}. */
  private void say(Audience to, String cue, Component message) {
    to.sendMessage(message);
    sounds.play(to, cue);
  }

  private void tell(CommandSender sender, Component message) {
    sender.sendMessage(message);
    if (sender instanceof RemoteConsoleCommandSender) {
      log.info(sender.getName() + ": " + PlainTextComponentSerializer.plainText().serialize(GlobalTranslator.render(message, Locale.ENGLISH)));
    }
  }

  /** Vanilla play time in ticks, which counts for offline players too; 0 for a player this server has no stats for. */
  private static long playTicks(UUID player) {
    try {
      return Bukkit.getOfflinePlayer(player).getStatistic(Statistic.PLAY_ONE_MINUTE);
    } catch (RuntimeException e) {
      return 0;
    }
  }

  /**
   * Reads GriefPrevention's claims and claim blocks, imports them unless {@code dryRun}, and reports
   * to the sender. Blocking file reads: call it off the tick threads. Returns null when nothing could
   * be read.
   */
  GriefPreventionImport.Plan importGriefPrevention(CommandSender sender, boolean dryRun) {
    Path claimData = griefPrevention.resolve("ClaimData");
    if (!Files.isDirectory(claimData)) {
      tell(sender, Component.translatable("w-claims.import.missing", Argument.string("path", claimData.toString())));
      return null;
    }
    if (GriefPreventionImport.usesDatabase(griefPrevention)) {
      tell(sender, Component.translatable("w-claims.import.database"));
      return null;
    }
    Map<String, UUID> worlds = new HashMap<>();
    Bukkit.getWorlds().forEach(w -> worlds.put(w.getName().toLowerCase(Locale.ROOT), w.getUID()));
    GriefPreventionImport.Read read;
    try {
      read = GriefPreventionImport.read(griefPrevention, worlds);
    } catch (IOException e) {
      tell(sender, Component.translatable("w-claims.import.read-failed",
          Argument.string("path", griefPrevention.toString()), Argument.string("error", String.valueOf(e.getMessage()))));
      return null;
    }
    GriefPreventionImport.Plan plan = GriefPreventionImport.plan(read, claims, tool::owner);
    List<GriefPreventionImport.Problem> problems = new ArrayList<>(read.problems());
    problems.addAll(plan.problems());
    List<Claims.Adopted> imported = new ArrayList<>();
    ToLongFunction<UUID> allowance = uuid -> claims.allowance(uuid, playTicks(uuid));
    Set<UUID> players = GriefPreventionImport.players(read, plan.claims());
    Map<UUID, Long> topUps;
    if (dryRun) {
      imported.addAll(plan.claims());
      Map<UUID, Long> planned = new HashMap<>();
      plan.claims().forEach(c -> planned.merge(c.owner(), c.area(), Long::sum));
      topUps = GriefPreventionImport.topUps(read, players, uuid -> claims.used(uuid) + planned.getOrDefault(uuid, 0L), allowance);
    } else {
      Actor actor = Actor.sender(sender);
      String cause = "/claim import griefprevention";
      List<Claims.Outcome> adopted = claims.adopt(plan.claims(), "claim.import", actor, cause);
      for (int i = 0; i < adopted.size(); i++) {
        Claims.Adopted c = plan.claims().get(i);
        if (adopted.get(i).status() == Claims.Status.OK) {
          imported.add(c);
        } else {
          // Someone claimed the land after the plan was made.
          problems.add(new GriefPreventionImport.Problem(c.from(), "overlaps", tool.owner(adopted.get(i).conflict())));
        }
      }
      topUps = GriefPreventionImport.topUps(read, players, claims::used, allowance);
      topUps.forEach((uuid, add) -> claims.addBonus(uuid, add, actor, cause));
    }
    long area = imported.stream().mapToLong(Claims.Adopted::area).sum();
    int subclaims = imported.stream().mapToInt(c -> c.subclaims().size()).sum();
    int trusted = imported.stream().mapToInt(c -> c.trust().size() + c.subclaims().stream().mapToInt(sub -> sub.trust().size()).sum()).sum();
    replyAndLog(sender, Component.translatable(dryRun ? "w-claims.import.dry-run" : "w-claims.import.done",
        Argument.numeric("files", read.files()), Argument.numeric("count", imported.size()), Argument.numeric("subclaims", subclaims),
        Argument.numeric("area", area),
        Argument.numeric("trusted", trusted), Argument.numeric("players", topUps.size()),
        Argument.numeric("blocks", topUps.values().stream().mapToLong(Long::longValue).sum()), Argument.numeric("already", plan.already()),
        Argument.numeric("skipped", read.files() - imported.size() - subclaims - plan.already())));
    // Players see the first few; the console and RCON, whose lines go to the log, see them all.
    int shown = sender instanceof Player ? Math.min(problems.size(), LINES_SHOWN) : problems.size();
    for (GriefPreventionImport.Problem p : problems.subList(0, shown)) {
      tell(sender, Component.translatable("w-claims.import.problem." + p.key(), Argument.string("file", p.file()),
          Argument.string("detail", p.detail())));
    }
    if (shown < problems.size()) {
      sender.sendMessage(Component.translatable("w-claims.more", Argument.numeric("count", problems.size() - shown)));
    }
    return plan;
  }
}
