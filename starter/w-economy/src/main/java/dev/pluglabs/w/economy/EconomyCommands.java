package dev.pluglabs.w.economy;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Currency;
import dev.pluglabs.w.api.EconomyService.Result;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.SoundService;
import dev.pluglabs.w.api.WScheduler;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.logging.Logger;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /balance}, {@code /pay}, {@code /baltop} and {@code /eco}, with {@code /eco export} and
 * {@code /eco import essentials|json <file> [--dry-run]}. Players are looked up by the name the server last saw them with, so an
 * offline player works once they have joined.
 */
final class EconomyCommands {

  static final int PAGE = 10;
  /** Import problems a player sees; the console sees them all. */
  static final int PROBLEMS_SHOWN = 10;

  private final Ledger ledger;
  private final WScheduler scheduler;
  private final Path essentials;
  private final Path exports;
  private final Logger log;
  private final SoundService sounds;

  /**
   * @param essentials EssentialsX's {@code userdata} folder
   * @param exports where {@code /eco export} writes and {@code /eco import json} reads
   */
  EconomyCommands(Ledger ledger, WScheduler scheduler, Path essentials, Path exports, Logger log, SoundService sounds) {
    this.sounds = sounds;
    this.ledger = ledger;
    this.scheduler = scheduler;
    this.essentials = essentials;
    this.exports = exports;
    this.log = log;
  }

  private Currency currency() {
    return ledger.currency();
  }

  private String money(long minor) {
    return currency().format(minor);
  }

  private long balance(UUID player) {
    return ledger.balance(Account.player(player), currency());
  }

  // Brigadier

  List<LiteralCommandNode<CommandSourceStack>> nodes() {
    return List.of(
        Commands.literal("balance").requires(permission("w.economy.balance"))
            .executes(ctx -> balance(sender(ctx), null))
            .then(player().requires(permission("w.economy.balance.others"))
                .executes(ctx -> balance(sender(ctx), arg(ctx, "player"))))
            .build(),
        Commands.literal("pay").requires(permission("w.economy.pay"))
            .then(player().then(amount().executes(ctx -> pay(sender(ctx), arg(ctx, "player"), arg(ctx, "amount")))))
            .build(),
        Commands.literal("baltop").requires(permission("w.economy.baltop"))
            .executes(ctx -> baltop(sender(ctx), 1))
            .then(Commands.argument("page", IntegerArgumentType.integer(1))
                .executes(ctx -> baltop(sender(ctx), IntegerArgumentType.getInteger(ctx, "page"))))
            .build(),
        Commands.literal("eco").requires(permission("w.economy.admin"))
            .then(admin("give"))
            .then(admin("take"))
            .then(admin("set"))
            .then(Commands.literal("export").executes(ctx -> async(() -> exportNow(sender(ctx)))))
            .then(Commands.literal("import")
                .then(Commands.literal("essentials")
                    .executes(ctx -> async(() -> importNow(sender(ctx), false)))
                    .then(Commands.literal("--dry-run").executes(ctx -> async(() -> importNow(sender(ctx), true)))))
                .then(Commands.literal("json").then(Commands.argument("file", StringArgumentType.word())
                    .executes(ctx -> async(() -> importJsonNow(sender(ctx), arg(ctx, "file"), false)))
                    .then(Commands.literal("--dry-run")
                        .executes(ctx -> async(() -> importJsonNow(sender(ctx), arg(ctx, "file"), true)))))))
            .build());
  }

  private ArgumentBuilder<CommandSourceStack, ?> admin(String action) {
    return Commands.literal(action)
        .then(player().then(amount().executes(ctx -> eco(sender(ctx), action, arg(ctx, "player"), arg(ctx, "amount")))));
  }

  private static final SuggestionProvider<CommandSourceStack> ONLINE = (ctx, builder) -> {
    String typed = builder.getRemainingLowerCase();
    Bukkit.getOnlinePlayers().stream().map(Player::getName)
        .filter(n -> n.toLowerCase().startsWith(typed)).forEach(builder::suggest);
    return builder.buildFuture();
  };

  private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> player() {
    return Commands.argument("player", StringArgumentType.word()).suggests(ONLINE);
  }

  private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> amount() {
    return Commands.argument("amount", StringArgumentType.word());
  }

  private static CommandSender sender(CommandContext<CommandSourceStack> ctx) {
    return ctx.getSource().getSender();
  }

  private static String arg(CommandContext<CommandSourceStack> ctx, String name) {
    return StringArgumentType.getString(ctx, name);
  }

  private static Predicate<CommandSourceStack> permission(String node) {
    return source -> source.getSender().hasPermission(node);
  }

  // Handlers. Each answers the sender and returns 1 when it did what was asked, 0 when it refused.

  private OfflinePlayer find(CommandSender sender, String name) {
    OfflinePlayer player = Bukkit.getOfflinePlayerIfCached(name);
    if (player == null) {
      say(sender, "error", Component.translatable("w-economy.unknown-player", Argument.string("player", name)));
    }
    return player;
  }

  private OptionalLong amount(CommandSender sender, String text, boolean zeroAllowed) {
    OptionalLong minor = currency().parse(text);
    if (minor.isEmpty() || (!zeroAllowed && minor.getAsLong() == 0)) {
      int decimals = currency().decimals();
      say(sender, "error", decimals == 0
          ? Component.translatable("w-economy.bad-amount-whole", Argument.string("amount", text))
          : Component.translatable("w-economy.bad-amount", Argument.string("amount", text), Argument.numeric("decimals", decimals),
              Argument.string("example", new BigDecimal("12.5").setScale(decimals).toPlainString())));
      return OptionalLong.empty();
    }
    return minor;
  }

  private static String name(OfflinePlayer player, String typed) {
    return player.getName() == null ? typed : player.getName();
  }

  int balance(CommandSender sender, String name) {
    if (name == null) {
      if (!(sender instanceof Player self)) {
        say(sender, "error", Component.translatable("w-economy.balance.console"));
        return 0;
      }
      sender.sendMessage(Component.translatable("w-economy.balance.self", Argument.string("balance", money(balance(self.getUniqueId())))));
      return Command.SINGLE_SUCCESS;
    }
    OfflinePlayer player = find(sender, name);
    if (player == null) {
      return 0;
    }
    sender.sendMessage(Component.translatable("w-economy.balance.other",
        Argument.string("player", name(player, name)), Argument.string("balance", money(balance(player.getUniqueId())))));
    return Command.SINGLE_SUCCESS;
  }

  int pay(CommandSender sender, String name, String amountText) {
    if (!(sender instanceof Player payer)) {
      say(sender, "error", Component.translatable("w-economy.pay.players-only"));
      return 0;
    }
    OfflinePlayer to = find(sender, name);
    if (to == null) {
      return 0;
    }
    if (to.getUniqueId().equals(payer.getUniqueId())) {
      say(sender, "error", Component.translatable("w-economy.pay.self"));
      return 0;
    }
    OptionalLong amount = amount(sender, amountText, false);
    if (amount.isEmpty()) {
      return 0;
    }
    String toName = name(to, name);
    Result r = ledger.transfer(Account.player(payer.getUniqueId()), Account.player(to.getUniqueId()), currency(),
        amount.getAsLong(), Actor.sender(payer), "/pay " + toName + " " + amountText);
    switch (r.status()) {
      case OK -> {
        say(payer, "success", Component.translatable("w-economy.pay.sent", Argument.string("amount", money(amount.getAsLong())),
            Argument.string("player", toName), Argument.string("balance", money(r.fromBalance()))));
        Player online = to.getPlayer();
        if (online != null) {
          say(online, "money", Component.translatable("w-economy.pay.received",
              Argument.string("amount", money(amount.getAsLong())), Argument.string("player", payer.getName())));
        }
        return Command.SINGLE_SUCCESS;
      }
      case INSUFFICIENT_FUNDS -> say(payer, "error", Component.translatable("w-economy.pay.insufficient",
          Argument.string("balance", money(r.fromBalance()))));
      case TOO_LARGE -> say(payer, "error", Component.translatable("w-economy.too-large", Argument.string("player", toName)));
    }
    return 0;
  }

  int baltop(CommandSender sender, int page) {
    List<Map.Entry<UUID, Long>> top = ledger.top(currency());
    if (top.isEmpty()) {
      sender.sendMessage(Component.translatable("w-economy.baltop.empty"));
      return Command.SINGLE_SUCCESS;
    }
    int pages = (top.size() + PAGE - 1) / PAGE;
    int shown = Math.min(page, pages);
    sender.sendMessage(Component.translatable("w-economy.baltop.header",
        Argument.numeric("page", shown), Argument.numeric("pages", pages)));
    for (int i = (shown - 1) * PAGE; i < Math.min(top.size(), shown * PAGE); i++) {
      UUID uuid = top.get(i).getKey();
      String known = Bukkit.getOfflinePlayer(uuid).getName();
      String name = known == null ? uuid.toString() : known;
      sender.sendMessage(Component.translatable(i < 3 ? "w-economy.baltop.line.top" : "w-economy.baltop.line", Argument.numeric("rank", i + 1),
          Argument.string("player", name), Argument.string("balance", money(top.get(i).getValue())),
          Argument.tag("pay", Tag.styling(ClickEvent.suggestCommand("/pay " + name + " ")))));
    }
    List<Component> turns = new ArrayList<>();
    if (shown > 1) turns.add(pageButton("previous", shown - 1));
    if (shown < pages) turns.add(pageButton("next", shown + 1));
    if (!turns.isEmpty()) {
      sender.sendMessage(Component.join(JoinConfiguration.separator(Component.text("   ")), turns));
    }
    return Command.SINGLE_SUCCESS;
  }

  private static Component pageButton(String which, int page) {
    return Component.translatable("w-economy.baltop." + which, Argument.numeric("page", page))
        .clickEvent(ClickEvent.runCommand("/baltop " + page));
  }

  /** Sends {@code message} with the theme sound {@code cue}; the console hears nothing. */
  private void say(Audience to, String cue, Component message) {
    to.sendMessage(message);
    sounds.play(to, cue);
  }

  int eco(CommandSender sender, String action, String name, String amountText) {
    OfflinePlayer player = find(sender, name);
    if (player == null) {
      return 0;
    }
    OptionalLong amount = amount(sender, amountText, action.equals("set"));
    if (amount.isEmpty()) {
      return 0;
    }
    String playerName = name(player, name);
    Account account = Account.player(player.getUniqueId());
    Actor actor = Actor.sender(sender);
    String cause = "/eco " + action + " " + playerName + " " + amountText;
    Result r = switch (action) {
      case "give" -> ledger.transfer(Account.WORLD, account, currency(), amount.getAsLong(), actor, cause);
      case "take" -> ledger.transfer(account, Account.WORLD, currency(), amount.getAsLong(), actor, cause);
      default -> ledger.set(account, currency(), amount.getAsLong(), actor, cause);
    };
    switch (r.status()) {
      case OK -> { }
      case INSUFFICIENT_FUNDS -> {
        say(sender, "error", Component.translatable("w-economy.eco.insufficient",
            Argument.string("player", playerName), Argument.string("balance", money(r.fromBalance()))));
        return 0;
      }
      case TOO_LARGE -> {
        say(sender, "error", Component.translatable("w-economy.too-large", Argument.string("player", playerName)));
        return 0;
      }
    }
    say(sender, "success", Component.translatable("w-economy.eco.done",
        Argument.string("player", playerName), Argument.string("balance", money(balance(player.getUniqueId())))));
    return Command.SINGLE_SUCCESS;
  }

  /** Runs file work off the tick threads; its reply follows. */
  private int async(Runnable work) {
    scheduler.runAsync(work);
    return Command.SINGLE_SUCCESS;
  }

  /**
   * Logs the reply, which RCON never sees because it comes after the command returns, and sends it,
   * except to the console, which sees the log.
   */
  private void replyAndLog(CommandSender sender, Component summary) {
    log.info(sender.getName() + ": " + PlainTextComponentSerializer.plainText().serialize(GlobalTranslator.render(summary, Locale.ENGLISH)));
    if (!(sender instanceof ConsoleCommandSender)) {
      sender.sendMessage(summary);
    }
  }

  /** Writes every balance to a new JSON file in {@code exports}. Blocking: call it off the tick threads. */
  JsonBalances.Exported exportNow(CommandSender sender) {
    try {
      JsonBalances.Exported exported = JsonBalances.export(ledger, exports, Instant.now(), uuid -> Bukkit.getOfflinePlayer(uuid).getName());
      replyAndLog(sender, Component.translatable("w-economy.export.done", Argument.numeric("count", exported.count()),
          Argument.string("total", money(exported.total())), Argument.string("path", exported.file().toString()),
          Argument.string("file", exported.file().getFileName().toString())));
      return exported;
    } catch (IOException e) {
      replyAndLog(sender, Component.translatable("w-economy.export.failed",
          Argument.string("path", exports.toString()), Argument.string("error", String.valueOf(e.getMessage()))));
      return null;
    }
  }

  /** Reads a {@code /eco export} file from {@code exports} and imports it like EssentialsX balances. */
  EssentialsImport.Report importJsonNow(CommandSender sender, String name, boolean dryRun) {
    Path file = exports.resolve(name);
    // Brigadier's word() has no slashes, so the name can't leave the exports folder.
    if (!name.endsWith(".json") || !Files.isRegularFile(file)) {
      say(sender, "error", Component.translatable("w-economy.import.no-file",
          Argument.string("file", name), Argument.string("path", exports.toString())));
      return null;
    }
    return importFrom(sender, dryRun, name, file, "/eco import json " + name, () -> JsonBalances.read(file, currency()));
  }

  private interface Reader {
    EssentialsImport.Report read() throws IOException;
  }

  /**
   * Reads the EssentialsX balances, imports them unless {@code dryRun}, and reports to the sender.
   * Blocking file reads: call it off the tick threads. Returns null when nothing could be read.
   */
  EssentialsImport.Report importNow(CommandSender sender, boolean dryRun) {
    if (!Files.isDirectory(essentials)) {
      say(sender, "error", Component.translatable("w-economy.import.missing", Argument.string("path", essentials.toString())));
      return null;
    }
    return importFrom(sender, dryRun, "EssentialsX", essentials, "/eco import essentials", () -> EssentialsImport.read(essentials, currency()));
  }

  private EssentialsImport.Report importFrom(CommandSender sender, boolean dryRun, String source, Path path, String cause, Reader reader) {
    EssentialsImport.Report report;
    try {
      report = reader.read();
    } catch (IOException e) {
      say(sender, "error", Component.translatable("w-economy.import.read-failed",
          Argument.string("path", path.toString()), Argument.string("error", String.valueOf(e.getMessage()))));
      return null;
    }
    Map.Entry<Integer, Integer> changes = EssentialsImport.changes(ledger, report);
    if (!dryRun) {
      EssentialsImport.apply(ledger, report, Actor.sender(sender), cause);
    }
    replyAndLog(sender, Component.translatable(dryRun ? "w-economy.import.dry-run" : "w-economy.import.done",
        Argument.string("source", source), Argument.numeric("count", report.rows().size()), Argument.string("total", money(report.total())),
        Argument.numeric("changes", changes.getKey()), Argument.numeric("replaced", changes.getValue())));
    sender.sendMessage(Component.translatable("w-economy.import.fields",
        Argument.string("mapped", report.mapped()), Argument.string("unmapped", report.unmapped())));
    List<EssentialsImport.Problem> problems = report.problems();
    int shown = sender instanceof ConsoleCommandSender ? problems.size() : Math.min(problems.size(), PROBLEMS_SHOWN);
    for (EssentialsImport.Problem p : problems.subList(0, shown)) {
      sender.sendMessage(Component.translatable("w-economy.import.problem." + p.key(), Argument.string("file", p.file()),
          Argument.string("field", report.field()), Argument.string("money", p.money()), Argument.string("rounded", p.detail())));
    }
    if (shown < problems.size()) {
      sender.sendMessage(Component.translatable("w-economy.import.more", Argument.numeric("count", problems.size() - shown)));
    }
    return report;
  }
}
