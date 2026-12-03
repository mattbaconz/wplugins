package dev.pluglabs.w.essentials;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.WScheduler;
import dev.pluglabs.w.essentials.EssentialsStore.SavedLoc;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;

/** Brigadier command tree for W Essentials. */
final class EssentialsCommands {

  private final Supplier<EssentialsConfig> config;
  private final EssentialsStore store;
  private final Teleporter teleporter;
  private final TpaManager tpa;
  private final EssentialsMenu menu;
  private final WScheduler scheduler;
  private final Path pluginsDir;
  private final Feedback say;

  EssentialsCommands(Supplier<EssentialsConfig> config, EssentialsStore store, Teleporter teleporter,
      TpaManager tpa, EssentialsMenu menu, WScheduler scheduler, Path pluginsDir, Feedback say) {
    this.say = say;
    this.config = config;
    this.store = store;
    this.teleporter = teleporter;
    this.tpa = tpa;
    this.menu = menu;
    this.scheduler = scheduler;
    this.pluginsDir = pluginsDir;
  }

  List<LiteralCommandNode<CommandSourceStack>> nodes() {
    SuggestionProvider<CommandSourceStack> homeNames = (ctx, builder) -> {
      if (ctx.getSource().getSender() instanceof Player p) {
        String rem = builder.getRemainingLowerCase();
        for (String h : store.homeNames(p.getUniqueId())) {
          if (h.startsWith(rem)) builder.suggest(h);
        }
      }
      return builder.buildFuture();
    };
    SuggestionProvider<CommandSourceStack> warpNames = (ctx, builder) -> {
      String rem = builder.getRemainingLowerCase();
      for (String w : store.warpNames()) {
        if (w.startsWith(rem)) builder.suggest(w);
      }
      return builder.buildFuture();
    };
    SuggestionProvider<CommandSourceStack> otherPlayers = (ctx, builder) -> {
      String self = ctx.getSource().getSender().getName();
      String rem = builder.getRemainingLowerCase();
      CommandSender sender = ctx.getSource().getSender();
      for (Player online : Bukkit.getOnlinePlayers()) {
        if (sender instanceof Player viewer && !viewer.canSee(online)) continue;
        if (!online.getName().equalsIgnoreCase(self) && online.getName().toLowerCase(Locale.ROOT).startsWith(rem)) {
          builder.suggest(online.getName());
        }
      }
      return builder.buildFuture();
    };

    return List.of(
        Commands.literal("home").requires(perm("w.essentials.home"))
            .executes(ctx -> goHome(ctx.getSource().getSender(), "home"))
            .then(Commands.argument("name", StringArgumentType.word()).suggests(homeNames)
                .executes(ctx -> goHome(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name"))))
            .build(),
        Commands.literal("sethome").requires(perm("w.essentials.home"))
            .executes(ctx -> setHome(ctx.getSource().getSender(), "home"))
            .then(Commands.argument("name", StringArgumentType.word())
                .executes(ctx -> setHome(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name"))))
            .build(),
        Commands.literal("delhome").requires(perm("w.essentials.home"))
            .then(Commands.argument("name", StringArgumentType.word()).suggests(homeNames)
                .executes(ctx -> delHome(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name"))))
            .build(),
        Commands.literal("homes").requires(perm("w.essentials.home"))
            .executes(ctx -> listHomes(ctx.getSource().getSender()))
            .build(),
        Commands.literal("warp").requires(perm("w.essentials.warp"))
            .executes(ctx -> listWarps(ctx.getSource().getSender()))
            .then(Commands.argument("name", StringArgumentType.word()).suggests(warpNames)
                .executes(ctx -> goWarp(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name"))))
            .build(),
        Commands.literal("warps").requires(perm("w.essentials.warp"))
            .executes(ctx -> listWarps(ctx.getSource().getSender()))
            .build(),
        Commands.literal("setwarp").requires(perm("w.essentials.admin"))
            .then(Commands.argument("name", StringArgumentType.word())
                .executes(ctx -> setWarp(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name"))))
            .build(),
        Commands.literal("delwarp").requires(perm("w.essentials.admin"))
            .then(Commands.argument("name", StringArgumentType.word()).suggests(warpNames)
                .executes(ctx -> delWarp(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name"))))
            .build(),
        Commands.literal("spawn").requires(perm("w.essentials.spawn"))
            .executes(ctx -> goSpawn(ctx.getSource().getSender()))
            .build(),
        Commands.literal("setspawn").requires(perm("w.essentials.admin"))
            .executes(ctx -> setSpawn(ctx.getSource().getSender()))
            .build(),
        Commands.literal("tpa").requires(perm("w.essentials.tpa"))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(otherPlayers)
                .executes(ctx -> sendTpa(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"), false)))
            .build(),
        Commands.literal("tpahere").requires(perm("w.essentials.tpa"))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(otherPlayers)
                .executes(ctx -> sendTpa(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"), true)))
            .build(),
        Commands.literal("tpaccept").requires(perm("w.essentials.tpa"))
            .executes(ctx -> acceptTpa(ctx.getSource().getSender(), null))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(otherPlayers)
                .executes(ctx -> acceptTpa(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"))))
            .build(),
        Commands.literal("tpdeny").requires(perm("w.essentials.tpa"))
            .executes(ctx -> denyTpa(ctx.getSource().getSender(), null))
            .then(Commands.argument("player", StringArgumentType.word()).suggests(otherPlayers)
                .executes(ctx -> denyTpa(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "player"))))
            .build(),
        Commands.literal("tptoggle").requires(perm("w.essentials.tpa"))
            .executes(ctx -> toggleTpa(ctx.getSource().getSender()))
            .build(),
        Commands.literal("rtp").requires(perm("w.essentials.rtp"))
            .executes(ctx -> rtp(ctx.getSource().getSender()))
            .build(),
        Commands.literal("back").requires(perm("w.essentials.back"))
            .executes(ctx -> back(ctx.getSource().getSender()))
            .build(),
        Commands.literal("wessentials").requires(perm("w.essentials.admin"))
            .then(Commands.literal("import")
                .then(Commands.literal("essentialsx")
                    .executes(ctx -> importEssentialsX(ctx.getSource().getSender(), false))
                    .then(Commands.literal("--dry-run")
                        .executes(ctx -> importEssentialsX(ctx.getSource().getSender(), true)))))
            .build());
  }

  private static Predicate<CommandSourceStack> perm(String node) {
    return src -> src.getSender().hasPermission(node);
  }

  int maxHomes(Player player) {
    int max = config.get().homes().defaultMax();
    for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
      if (!info.getValue()) continue;
      String p = info.getPermission();
      if (p.startsWith("w.essentials.homes.")) {
        try {
          max = Math.max(max, Integer.parseInt(p.substring("w.essentials.homes.".length())));
        } catch (NumberFormatException ignored) {}
      }
    }
    return max;
  }

  private int goHome(CommandSender sender, String name) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    if (!config.get().homes().enabled()) {
      say.no(p, Component.translatable("w-essentials.disabled"));
      return Command.SINGLE_SUCCESS;
    }
    Optional<SavedLoc> loc = store.home(p.getUniqueId(), name);
    if (loc.isEmpty()) {
      say.no(p, Component.translatable("w-essentials.home.missing", Argument.string("name", name)));
      return Command.SINGLE_SUCCESS;
    }
    Optional<Location> resolved = loc.get().resolve();
    if (resolved.isEmpty()) {
      say.no(p, Component.translatable("w-essentials.world-missing"));
      return Command.SINGLE_SUCCESS;
    }
    long wait = teleporter.checkCooldown(p, "home", config.get().homes().cooldownSeconds());
    if (wait > 0) {
      say.no(p, Component.translatable("w-essentials.cooldown", Argument.numeric("seconds", wait)));
      return Command.SINGLE_SUCCESS;
    }
    teleporter.teleportWithWarmup(p, resolved.get(), config.get().homes().warmupSeconds(),
        Component.translatable("w-essentials.home.teleported", Argument.string("name", EssentialsStore.norm(name))));
    return Command.SINGLE_SUCCESS;
  }

  private int setHome(CommandSender sender, String name) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    if (!config.get().homes().enabled()) {
      say.no(p, Component.translatable("w-essentials.disabled"));
      return Command.SINGLE_SUCCESS;
    }
    if (!EssentialsStore.validName(name)) {
      say.no(p, Component.translatable("w-essentials.bad-name"));
      return Command.SINGLE_SUCCESS;
    }
    String key = EssentialsStore.norm(name);
    int max = maxHomes(p);
    boolean exists = store.home(p.getUniqueId(), key).isPresent();
    int count = store.homesOf(p.getUniqueId()).size();
    if (!exists && count >= max) {
      say.no(p, Component.translatable("w-essentials.home.limit", Argument.numeric("max", max)));
      return Command.SINGLE_SUCCESS;
    }
    store.setHome(p.getUniqueId(), p.getName(), key, SavedLoc.of(p.getLocation()),
        Actor.player(p), "/sethome " + key);
    say.ok(p, Component.translatable("w-essentials.home.set",
        Argument.string("name", key),
        Argument.numeric("count", store.homesOf(p.getUniqueId()).size()),
        Argument.numeric("max", max)));
    return Command.SINGLE_SUCCESS;
  }

  private int delHome(CommandSender sender, String name) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    String key = EssentialsStore.norm(name);
    if (store.home(p.getUniqueId(), key).isEmpty()) {
      say.no(p, Component.translatable("w-essentials.home.missing", Argument.string("name", key)));
      return Command.SINGLE_SUCCESS;
    }
    store.deleteHome(p.getUniqueId(), p.getName(), key, Actor.player(p));
    say.ok(p, Component.translatable("w-essentials.home.deleted", Argument.string("name", key)));
    return Command.SINGLE_SUCCESS;
  }

  private int listHomes(CommandSender sender) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    if (!config.get().homes().enabled()) {
      say.no(p, Component.translatable("w-essentials.disabled"));
      return Command.SINGLE_SUCCESS;
    }
    List<String> names = store.homeNames(p.getUniqueId());
    if (names.isEmpty()) {
      p.sendMessage(Component.translatable("w-essentials.home.none"));
    } else {
      p.sendMessage(Component.translatable("w-essentials.home.list",
          Argument.numeric("count", names.size()),
          Argument.numeric("max", maxHomes(p)),
          Argument.component("list", Feedback.clickList(names, "/home ", "w-essentials.home.list"))));
      try {
        p.showDialog(menu.homesDialog(p));
      } catch (UnsupportedOperationException ignored) {
        // Headless/MockBukkit tests still receive the chat list above.
      }
    }
    return Command.SINGLE_SUCCESS;
  }

  private int goWarp(CommandSender sender, String name) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    if (!config.get().warps().enabled()) {
      say.no(p, Component.translatable("w-essentials.disabled"));
      return Command.SINGLE_SUCCESS;
    }
    Optional<SavedLoc> loc = store.warp(name);
    if (loc.isEmpty()) {
      say.no(p, Component.translatable("w-essentials.warp.missing", Argument.string("name", name)));
      return Command.SINGLE_SUCCESS;
    }
    Optional<Location> resolved = loc.get().resolve();
    if (resolved.isEmpty()) {
      say.no(p, Component.translatable("w-essentials.world-missing"));
      return Command.SINGLE_SUCCESS;
    }
    long wait = teleporter.checkCooldown(p, "warp", config.get().warps().cooldownSeconds());
    if (wait > 0) {
      say.no(p, Component.translatable("w-essentials.cooldown", Argument.numeric("seconds", wait)));
      return Command.SINGLE_SUCCESS;
    }
    teleporter.teleportWithWarmup(p, resolved.get(), config.get().warps().warmupSeconds(),
        Component.translatable("w-essentials.warp.teleported", Argument.string("name", EssentialsStore.norm(name))));
    return Command.SINGLE_SUCCESS;
  }

  private int listWarps(CommandSender sender) {
    if (!config.get().warps().enabled()) {
      say.no(sender, Component.translatable("w-essentials.disabled"));
      return Command.SINGLE_SUCCESS;
    }
    List<String> names = store.warpNames();
    if (names.isEmpty()) {
      sender.sendMessage(Component.translatable("w-essentials.warp.none"));
    } else {
      sender.sendMessage(Component.translatable("w-essentials.warp.list",
          Argument.component("list", Feedback.clickList(names, "/warp ", "w-essentials.warp.list"))));
      if (sender instanceof Player p) {
        try {
          p.showDialog(menu.warpsDialog(p));
        } catch (UnsupportedOperationException ignored) {}
      }
    }
    return Command.SINGLE_SUCCESS;
  }

  private int setWarp(CommandSender sender, String name) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    if (!EssentialsStore.validName(name)) {
      say.no(p, Component.translatable("w-essentials.bad-name"));
      return Command.SINGLE_SUCCESS;
    }
    String key = EssentialsStore.norm(name);
    store.setWarp(key, SavedLoc.of(p.getLocation()), Actor.player(p), "/setwarp " + key);
    say.ok(p, Component.translatable("w-essentials.warp.set", Argument.string("name", key)));
    return Command.SINGLE_SUCCESS;
  }

  private int delWarp(CommandSender sender, String name) {
    String key = EssentialsStore.norm(name);
    if (store.warp(key).isEmpty()) {
      say.no(sender, Component.translatable("w-essentials.warp.missing", Argument.string("name", key)));
      return Command.SINGLE_SUCCESS;
    }
    store.deleteWarp(key, Actor.sender(sender));
    say.ok(sender, Component.translatable("w-essentials.warp.deleted", Argument.string("name", key)));
    return Command.SINGLE_SUCCESS;
  }

  private int goSpawn(CommandSender sender) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    if (!config.get().spawn().enabled()) {
      say.no(p, Component.translatable("w-essentials.disabled"));
      return Command.SINGLE_SUCCESS;
    }
    Optional<Location> resolved = store.spawn().flatMap(SavedLoc::resolve);
    if (resolved.isEmpty()) {
      say.no(p, Component.translatable("w-essentials.spawn.missing"));
      return Command.SINGLE_SUCCESS;
    }
    long wait = teleporter.checkCooldown(p, "spawn", config.get().spawn().cooldownSeconds());
    if (wait > 0) {
      say.no(p, Component.translatable("w-essentials.cooldown", Argument.numeric("seconds", wait)));
      return Command.SINGLE_SUCCESS;
    }
    teleporter.teleportWithWarmup(p, resolved.get(), config.get().spawn().warmupSeconds(),
        Component.translatable("w-essentials.spawn.teleported"));
    return Command.SINGLE_SUCCESS;
  }

  private int setSpawn(CommandSender sender) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    store.setSpawn(SavedLoc.of(p.getLocation()), Actor.player(p));
    say.ok(p, Component.translatable("w-essentials.spawn.set"));
    return Command.SINGLE_SUCCESS;
  }

  private int sendTpa(CommandSender sender, String targetName, boolean here) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    Player target = Messaging.visible(p, targetName);
    if (target == null) {
      say.no(p, Component.translatable("w-essentials.tpa.offline", Argument.string("player", targetName)));
      return Command.SINGLE_SUCCESS;
    }
    tpa.send(p, target, here);
    return Command.SINGLE_SUCCESS;
  }

  private int acceptTpa(CommandSender sender, String name) {
    Player p = player(sender);
    if (p != null) tpa.accept(p, name);
    return Command.SINGLE_SUCCESS;
  }

  private int denyTpa(CommandSender sender, String name) {
    Player p = player(sender);
    if (p != null) tpa.deny(p, name);
    return Command.SINGLE_SUCCESS;
  }

  private int toggleTpa(CommandSender sender) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    boolean nowOn = tpa.toggle(p.getUniqueId());
    say.ok(p, Component.translatable(nowOn ? "w-essentials.tpa.toggle-on" : "w-essentials.tpa.toggle-off"));
    return Command.SINGLE_SUCCESS;
  }

  private int rtp(CommandSender sender) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    EssentialsConfig.Rtp cfg = config.get().rtp();
    if (!cfg.enabled()) {
      say.no(p, Component.translatable("w-essentials.disabled"));
      return Command.SINGLE_SUCCESS;
    }
    long wait = teleporter.remainingCooldown(p, "rtp", cfg.cooldownSeconds());
    if (wait > 0) {
      say.no(p, Component.translatable("w-essentials.cooldown", Argument.numeric("seconds", wait)));
      return Command.SINGLE_SUCCESS;
    }
    teleporter.randomTeleport(p);
    return Command.SINGLE_SUCCESS;
  }

  private int back(CommandSender sender) {
    Player p = player(sender);
    if (p == null) return Command.SINGLE_SUCCESS;
    EssentialsConfig.Back cfg = config.get().back();
    if (!cfg.enabled()) {
      say.no(p, Component.translatable("w-essentials.disabled"));
      return Command.SINGLE_SUCCESS;
    }
    Optional<SavedLoc> prev = teleporter.lastLocation(p.getUniqueId());
    if (prev.isEmpty()) {
      say.no(p, Component.translatable("w-essentials.back.none"));
      return Command.SINGLE_SUCCESS;
    }
    Optional<Location> resolved = prev.get().resolve();
    if (resolved.isEmpty()) {
      say.no(p, Component.translatable("w-essentials.world-missing"));
      return Command.SINGLE_SUCCESS;
    }
    long wait = teleporter.checkCooldown(p, "back", cfg.cooldownSeconds());
    if (wait > 0) {
      say.no(p, Component.translatable("w-essentials.cooldown", Argument.numeric("seconds", wait)));
      return Command.SINGLE_SUCCESS;
    }
    teleporter.teleportWithWarmup(p, resolved.get(), config.get().back().warmupSeconds(),
        Component.translatable("w-essentials.back.done"));
    return Command.SINGLE_SUCCESS;
  }

  private int importEssentialsX(CommandSender sender, boolean dryRun) {
    Path essDir = pluginsDir.resolve("Essentials");
    if (!Files.isDirectory(essDir)) {
      say.no(sender, Component.translatable("w-essentials.import.missing",
          Argument.string("path", essDir.toString())));
      return Command.SINGLE_SUCCESS;
    }
    Actor actor = Actor.sender(sender);
    scheduler.runAsync(() -> {
      try {
        EssentialsXImporter.Result res = EssentialsXImporter.importFrom(essDir, store, dryRun, actor);
        say.ok(sender, Component.translatable(
            dryRun ? "w-essentials.import.dry-run" : "w-essentials.import.done",
            Argument.numeric("homes", res.homes()),
            Argument.numeric("warps", res.warps()),
            Argument.numeric("skipped", res.skipped())));
      } catch (IOException e) {
        say.no(sender, Component.translatable("w-essentials.import.failed", Argument.string("error", String.valueOf(e.getMessage()))));
      }
    });
    return Command.SINGLE_SUCCESS;
  }

  private Player player(CommandSender sender) {
    if (sender instanceof Player p) return p;
    say.no(sender, Component.translatable("w-essentials.players-only"));
    return null;
  }
}
