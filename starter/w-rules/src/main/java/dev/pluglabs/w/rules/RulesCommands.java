package dev.pluglabs.w.rules;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.SoundService;
import dev.pluglabs.w.api.WScheduler;
import dev.pluglabs.w.rules.RulesConfig.KeepMode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.GameRules;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** {@code /rules}, {@code /pvp [on|off]}, {@code /withdraw [hearts]}, and {@code /revive <player>}. */
final class RulesCommands {

  private final Supplier<RulesConfig> config;
  private final Pvp pvp;
  private final Deaths deaths;
  private final CombatTag combatTag;
  private final Lifesteal lifesteal;
  private final Supplier<EconomyService> economy;
  private final WScheduler scheduler;
  private final Function<RulesConfig, CompletableFuture<Boolean>> applyPreset;
  private final SoundService sounds;

  RulesCommands(Supplier<RulesConfig> config, Pvp pvp, Deaths deaths, CombatTag combatTag, Lifesteal lifesteal,
      Supplier<EconomyService> economy, WScheduler scheduler, Function<RulesConfig, CompletableFuture<Boolean>> applyPreset,
      SoundService sounds) {
    this.sounds = sounds;
    this.config = config;
    this.pvp = pvp;
    this.deaths = deaths;
    this.combatTag = combatTag;
    this.lifesteal = lifesteal;
    this.economy = economy;
    this.scheduler = scheduler;
    this.applyPreset = applyPreset;
  }

  List<LiteralCommandNode<CommandSourceStack>> nodes() {
    var preset = Commands.literal("preset").requires(permission("w.rules.admin"));
    for (String name : RulesPresets.names()) {
      preset.then(Commands.literal(name)
          .executes(ctx -> presetInfo(ctx.getSource().getSender(), name))
          .then(Commands.literal("apply").executes(ctx -> presetApply(ctx.getSource().getSender(), name))));
    }

    return List.of(
        Commands.literal("rules").requires(permission("w.rules.rules"))
            .executes(ctx -> rules(ctx.getSource().getSender()))
            .then(preset)
            .build(),
        Commands.literal("pvp").requires(permission("w.rules.pvp"))
            .executes(ctx -> pvp(ctx.getSource().getSender(), null))
            .then(Commands.literal("on").executes(ctx -> pvp(ctx.getSource().getSender(), true)))
            .then(Commands.literal("off").executes(ctx -> pvp(ctx.getSource().getSender(), false)))
            .build(),
        Commands.literal("withdraw").requires(permission("w.rules.withdraw"))
            .executes(ctx -> withdraw(ctx.getSource().getSender(), 1))
            .then(Commands.argument("hearts", IntegerArgumentType.integer(1, 20))
                .executes(ctx -> withdraw(ctx.getSource().getSender(), IntegerArgumentType.getInteger(ctx, "hearts"))))
            .build(),
        Commands.literal("revive").requires(permission("w.rules.admin"))
            .then(Commands.argument("player", StringArgumentType.word())
                .suggests((ctx, builder) -> {
                  String rem = builder.getRemainingLowerCase();
                  for (Player online : Bukkit.getOnlinePlayers()) {
                    if (online.getName().toLowerCase(Locale.ROOT).startsWith(rem)) {
                      builder.suggest(online.getName());
                    }
                  }
                  return builder.buildFuture();
                })
                .executes(ctx -> revive(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"))))
            .build());
  }

  private static Predicate<CommandSourceStack> permission(String node) {
    return source -> source.getSender().hasPermission(node);
  }

  List<Component> lines(CommandSender sender) {
    RulesConfig c = config.get();
    Player player = sender instanceof Player p ? p : null;
    List<Component> lines = new ArrayList<>();
    lines.add(Component.translatable("w-rules.rules.header"));
    switch (c.pvp().mode()) {
      case ON -> lines.add(Component.translatable("w-rules.rules.pvp.on"));
      case OFF -> lines.add(Component.translatable("w-rules.rules.pvp.off"));
      case CHOICE -> lines.add(player == null
          ? Component.translatable(c.pvp().onByDefault() ? "w-rules.rules.pvp.choice-default-on" : "w-rules.rules.pvp.choice-default-off")
          : Component.translatable("w-rules.rules.pvp.choice", Argument.component("state",
              Component.translatable(pvp.on(player) ? "w-rules.pvp.state.on" : "w-rules.pvp.state.off"))));
    }
    KeepMode keep = player == null ? c.keepInventory().mode() : deaths.keepMode(player);
    if (keep == KeepMode.VANILLA) {
      boolean rule = player != null && Boolean.TRUE.equals(player.getWorld().getGameRuleValue(GameRules.KEEP_INVENTORY));
      lines.add(Component.translatable(player == null ? "w-rules.rules.keep.vanilla" : rule ? "w-rules.rules.keep.everything" : "w-rules.rules.keep.nothing"));
    } else {
      lines.add(Component.translatable("w-rules.rules.keep." + keep.name().toLowerCase(Locale.ROOT)));
    }
    RulesConfig.DeathPenalty penalty = c.deathPenalty();
    EconomyService eco = penalty.moneyPercent() == 0 ? null : economy.get();
    if (eco != null) {
      long max = Deaths.max(penalty, eco.currency());
      lines.add(max > 0
          ? Component.translatable("w-rules.rules.penalty.max", Argument.numeric("percent", penalty.moneyPercent()),
              Argument.string("max", eco.currency().format(max)))
          : Component.translatable("w-rules.rules.penalty", Argument.numeric("percent", penalty.moneyPercent())));
    }
    if (c.combatTag().enabled()) {
      lines.add(Component.translatable(c.combatTag().killOnLogout() ? "w-rules.rules.combat" : "w-rules.rules.combat.no-kill",
          Argument.numeric("seconds", c.combatTag().durationSeconds())));
    }
    if (c.lifesteal().enabled()) {
      lines.add(Component.translatable("w-rules.rules.lifesteal",
          Argument.numeric("gain", c.lifesteal().heartsPerKill()),
          Argument.numeric("max", c.lifesteal().maxHearts())));
    }
    return lines;
  }

  private int rules(CommandSender sender) {
    lines(sender).forEach(sender::sendMessage);
    return Command.SINGLE_SUCCESS;
  }

  private int presetInfo(CommandSender sender, String name) {
    sender.sendMessage(Component.translatable("w-rules.preset.preview", Argument.string("preset", name),
        Argument.tag("apply", Tag.styling(ClickEvent.suggestCommand("/rules preset " + name + " apply")))));
    return Command.SINGLE_SUCCESS;
  }

  private int presetApply(CommandSender sender, String name) {
    Optional<RulesConfig> preset = RulesPresets.get(name);
    if (preset.isEmpty()) {
      say(sender, "error", Component.translatable("w-rules.preset.unknown", Argument.string("preset", name)));
      return Command.SINGLE_SUCCESS;
    }
    applyPreset.apply(preset.get()).whenComplete((applied, failure) -> {
      boolean ok = failure == null && Boolean.TRUE.equals(applied);
      Runnable reply = () -> say(sender, ok ? "success" : "error",
          Component.translatable(ok ? "w-rules.preset.applied" : "w-rules.preset.failed", Argument.string("preset", name)));
      if (sender instanceof Player player) {
        scheduler.runFor(player, reply);
      } else {
        scheduler.runGlobal(reply);
      }
    });
    return Command.SINGLE_SUCCESS;
  }

  private int pvp(CommandSender sender, Boolean on) {
    if (!(sender instanceof Player player)) {
      say(sender, "error", Component.translatable("w-rules.players-only"));
      return Command.SINGLE_SUCCESS;
    }
    switch (config.get().pvp().mode()) {
      case ON -> player.sendMessage(Component.translatable("w-rules.pvp.always-on"));
      case OFF -> player.sendMessage(Component.translatable("w-rules.pvp.always-off"));
      case CHOICE -> {
        boolean want = on != null ? on : !pvp.on(player);
        if (!want && combatTag != null && combatTag.inCombat(player.getUniqueId())) {
          say(player, "error", Component.translatable("w-rules.pvp.in-combat",
              Argument.numeric("seconds", combatTag.remainingSeconds(player.getUniqueId()))));
          return Command.SINGLE_SUCCESS;
        }
        boolean was = pvp.on(player);
        long wait = pvp.choose(player, want);
        if (wait > 0) {
          say(player, "error", Component.translatable("w-rules.pvp.wait", Argument.numeric("seconds", wait)));
        } else if (want == was) {
          player.sendMessage(Component.translatable(want ? "w-rules.pvp.already-on" : "w-rules.pvp.already-off"));
        } else {
          say(player, "success", Component.translatable(want ? "w-rules.pvp.now-on" : "w-rules.pvp.now-off"));
        }
      }
    }
    return Command.SINGLE_SUCCESS;
  }

  private int withdraw(CommandSender sender, int amount) {
    if (!(sender instanceof Player player)) {
      say(sender, "error", Component.translatable("w-rules.players-only"));
      return Command.SINGLE_SUCCESS;
    }
    String error = lifesteal.withdraw(player, amount);
    if (error != null) {
      say(player, "error", Component.translatable(error));
    } else {
      say(player, "success", Component.translatable("w-rules.lifesteal.withdraw.done",
          Argument.numeric("amount", amount),
          Argument.numeric("total", lifesteal.hearts(player.getUniqueId()))));
    }
    return Command.SINGLE_SUCCESS;
  }

  private int revive(CommandSender sender, String targetName) {
    if (!config.get().lifesteal().enabled()) {
      sender.sendMessage(Component.translatable("w-rules.lifesteal.disabled"));
      return Command.SINGLE_SUCCESS;
    }
    Player online = Bukkit.getPlayerExact(targetName);
    OfflinePlayer target = online != null ? online : Bukkit.getOfflinePlayerIfCached(targetName);
    if (target == null) {
      say(sender, "error", Component.translatable("w-rules.lifesteal.revive.unknown", Argument.string("player", targetName)));
      return Command.SINGLE_SUCCESS;
    }
    lifesteal.revive(target.getUniqueId(), target.getName() == null ? targetName : target.getName(), Actor.sender(sender));
    say(sender, "success", Component.translatable("w-rules.lifesteal.revive.done", Argument.string("player", targetName)));
    return Command.SINGLE_SUCCESS;
  }

  /** Sends {@code message} with the theme sound {@code cue}; the console hears nothing. */
  private void say(CommandSender to, String cue, Component message) {
    to.sendMessage(message);
    sounds.play(to, cue);
  }
}
