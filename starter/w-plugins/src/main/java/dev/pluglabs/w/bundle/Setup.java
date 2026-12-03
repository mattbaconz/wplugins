package dev.pluglabs.w.bundle;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.pluglabs.w.api.ConfigService.Config;
import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.claims.ClaimsConfig;
import dev.pluglabs.w.economy.EconomyConfig;
import dev.pluglabs.w.essentials.EssentialsConfig;
import dev.pluglabs.w.rules.RulesPresets;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * {@code /wplugins setup}: one pick writes a server style's rules, claims, starting money and homes
 * into each enabled module's config, live. Ops get a one-line hint on join until they pick a style
 * or keep their settings.
 */
final class Setup implements Listener {

  static final String PERMISSION = "w.kernel.setup";

  /** A server style. Its rules are the w-rules preset of the same name. */
  record Preset(String name, String startingBalance, int claimBlocks, ClaimsConfig.Rule claimPvp, int homes) {}

  static final List<Preset> PRESETS = List.of(
      new Preset("cozy", "100", 1_000, new ClaimsConfig.Rule(false, false), 5),
      new Preset("economy-smp", "500", 250, new ClaimsConfig.Rule(true, true), 3),
      new Preset("lifesteal", "0", 150, new ClaimsConfig.Rule(true, false), 2));

  private static final ClickCallback.Options ONCE = ClickCallback.Options.builder().lifetime(Duration.ofMinutes(10)).build();

  private final WPluginsPlugin plugin;
  private final Path marker;
  private volatile boolean done;

  Setup(WPluginsPlugin plugin) {
    this.plugin = plugin;
    this.marker = plugin.getDataFolder().toPath().resolve("setup-done.txt");
    this.done = Files.exists(marker);
  }

  LiteralArgumentBuilder<CommandSourceStack> command() {
    var setup = Commands.literal("setup").requires(src -> src.getSender().hasPermission(PERMISSION))
        .executes(ctx -> open(ctx.getSource().getSender()));
    for (Preset preset : PRESETS) {
      setup.then(Commands.literal(preset.name()).executes(ctx -> apply(ctx.getSource().getSender(), preset)));
    }
    return setup.then(Commands.literal("keep").executes(ctx -> keep(ctx.getSource().getSender())));
  }

  @EventHandler
  public void onJoin(PlayerJoinEvent event) {
    Player player = event.getPlayer();
    if (done || !player.hasPermission(PERMISSION)) {
      return;
    }
    // A moment after join, so the hint isn't buried under the join messages.
    plugin.scheduler().runGlobalLater(() -> plugin.scheduler().runFor(player, () -> {
      if (!done) {
        player.sendMessage(Component.translatable("w-kernel.setup.hint",
            Argument.tag("open", Tag.styling(ClickEvent.callback(who -> show(who), ONCE)))));
      }
    }), 40);
  }

  private int open(CommandSender sender) {
    if (sender instanceof Player player) {
      player.showDialog(menu(player));
      return Command.SINGLE_SUCCESS;
    }
    sender.sendMessage(Component.translatable("w-kernel.setup.list"));
    for (Preset preset : PRESETS) {
      sender.sendMessage(Component.translatable("w-kernel.setup.list-line", Argument.string("name", preset.name()),
          Argument.component("about", Component.translatable("w-kernel.setup." + preset.name() + ".about"))));
    }
    return Command.SINGLE_SUCCESS;
  }

  /** Opens the menu from a click, rechecking the permission since anyone can send a click. */
  private void show(Object who) {
    if (who instanceof Player player && player.hasPermission(PERMISSION)) {
      player.showDialog(menu(player));
    }
  }

  private Dialog menu(Player player) {
    List<ActionButton> buttons = new ArrayList<>();
    for (Preset preset : PRESETS) {
      // No tooltip: it covered the buttons below, and the next screen shows what the style changes.
      buttons.add(ActionButton.builder(text(player, "w-kernel.setup." + preset.name()))
          .width(200)
          .action(DialogAction.customClick((view, who) -> {
            if (who instanceof Player p && p.hasPermission(PERMISSION)) {
              p.showDialog(confirm(p, preset));
            }
          }, ONCE))
          .build());
    }
    buttons.add(ActionButton.builder(text(player, "w-kernel.setup.keep"))
        .tooltip(text(player, "w-kernel.setup.keep.about"))
        .width(200)
        .action(DialogAction.customClick((view, who) -> {
          if (who instanceof Player p && p.hasPermission(PERMISSION)) {
            keep(p);
          }
        }, ONCE))
        .build());
    return Dialog.create(d -> d.empty()
        .base(DialogBase.builder(text(player, "w-kernel.setup.title"))
            .body(List.of(DialogBody.plainMessage(text(player, "w-kernel.setup.body"))))
            .build())
        .type(DialogType.multiAction(buttons)
            .columns(1)
            .exitAction(ActionButton.builder(text(player, "w-kernel.setup.later")).build())
            .build()));
  }

  private Dialog confirm(Player player, Preset preset) {
    List<DialogBody> body = changes(preset).stream()
        .<DialogBody>map(line -> DialogBody.plainMessage(GlobalTranslator.render(line, player.locale())))
        .toList();
    return Dialog.create(d -> d.empty()
        .base(DialogBase.builder(text(player, "w-kernel.setup." + preset.name())).body(body).build())
        .type(DialogType.confirmation(
            ActionButton.builder(text(player, "w-kernel.setup.apply"))
                .action(DialogAction.customClick((view, who) -> {
                  if (who instanceof Player p && p.hasPermission(PERMISSION)) {
                    apply(p, preset);
                  }
                }, ONCE))
                .build(),
            ActionButton.builder(text(player, "w-kernel.setup.back"))
                .action(DialogAction.staticAction(ClickEvent.showDialog(menu(player))))
                .build())));
  }

  /** What a preset changes on this server, one line each, for the modules that are on. */
  List<Component> changes(Preset preset) {
    List<Component> lines = new ArrayList<>();
    lines.add(Component.translatable("w-kernel.setup." + preset.name() + ".about"));
    if (plugin.rulesModule() != null) {
      lines.add(Component.translatable("w-kernel.setup.change.rules", Argument.string("preset", preset.name())));
    }
    if (plugin.economyModule() != null) {
      lines.add(Component.translatable("w-kernel.setup.change.money", Argument.string("amount", preset.startingBalance())));
    }
    if (plugin.claimsModule() != null) {
      lines.add(Component.translatable("w-kernel.setup.change.claims", Argument.numeric("blocks", preset.claimBlocks())));
      ClaimsConfig.Rule pvp = preset.claimPvp();
      lines.add(Component.translatable("w-kernel.setup.change.claim-pvp."
          + (pvp.ownersCanChange() ? "owners" : pvp.enabled() ? "on" : "off")));
    }
    if (plugin.essentialsModule() != null) {
      lines.add(Component.translatable("w-kernel.setup.change.homes", Argument.numeric("homes", preset.homes())));
    }
    lines.add(Component.translatable("w-kernel.setup.change.note"));
    return lines;
  }

  private int apply(CommandSender sender, Preset preset) {
    plugin.scheduler().supplyAsync(() -> {
      try {
        write(preset);
        plugin.journal().record("w-kernel", new JournalEvent("kernel.setup", Actor.sender(sender), null,
            "/wplugins setup " + preset.name(), null, "{\"preset\":\"" + preset.name() + "\"}"));
        return true;
      } catch (IOException | RuntimeException e) {
        plugin.getLogger().log(Level.WARNING, "Could not write the " + preset.name() + " setup", e);
        return false;
      }
    }).thenAccept(ok -> reply(sender, () -> {
      if (!ok) {
        say(sender, "error", Component.translatable("w-kernel.setup.failed"));
        return;
      }
      say(sender, "success", Component.translatable("w-kernel.setup.applied",
          Argument.component("name", Component.translatable("w-kernel.setup." + preset.name()))));
      if (plugin.essentialsModule() != null) {
        EssentialsConfig.Kits kits = plugin.essentialsModule().config().get().kits();
        if (kits.enabled() && !kits.starterKit().isBlank()) {
          sender.sendMessage(Component.translatable("w-kernel.setup.next-kit", Argument.string("kit", kits.starterKit())));
        }
      }
    }));
    return Command.SINGLE_SUCCESS;
  }

  /** Writes the preset into each enabled module's config file and reloads it. Blocking I/O. */
  void write(Preset preset) throws IOException {
    if (plugin.rulesModule() != null) {
      plugin.rulesModule().config().saveAndReload(RulesPresets.get(preset.name()).orElseThrow());
    }
    if (plugin.economyModule() != null) {
      Config<EconomyConfig> economy = plugin.economyModule().config();
      economy.saveAndReload(new EconomyConfig(preset.startingBalance(), economy.get().currency()));
    }
    if (plugin.claimsModule() != null) {
      Config<ClaimsConfig> claims = plugin.claimsModule().config();
      ClaimsConfig c = claims.get();
      ClaimsConfig.Flags f = c.flags();
      claims.saveAndReload(new ClaimsConfig(c.tool(), preset.claimBlocks(), c.blocksPerHour(), c.maxPlaytimeBlocks(),
          c.pricePerBlock(), c.minWidth(), c.minArea(), c.disabledWorlds(), c.inactiveDays(),
          new ClaimsConfig.Flags(preset.claimPvp(), f.mobs(), f.explosions(), f.fire()), c.entryTitles()));
    }
    if (plugin.essentialsModule() != null) {
      Config<EssentialsConfig> essentials = plugin.essentialsModule().config();
      EssentialsConfig e = essentials.get();
      EssentialsConfig.Homes h = e.homes();
      essentials.saveAndReload(new EssentialsConfig(
          new EssentialsConfig.Homes(h.enabled(), preset.homes(), h.warmupSeconds(), h.cooldownSeconds()),
          e.warps(), e.spawn(), e.tpa(), e.rtp(), e.back(), e.chat(), e.messaging(), e.nick(), e.kits(), e.afk(), e.staff()));
    }
    markDone(preset.name());
  }

  private int keep(CommandSender sender) {
    plugin.scheduler().supplyAsync(() -> {
      try {
        markDone("keep");
        return true;
      } catch (IOException e) {
        plugin.getLogger().log(Level.WARNING, "Could not write " + marker, e);
        return false;
      }
    }).thenAccept(ok -> reply(sender, () -> say(sender, ok ? "success" : "error",
        Component.translatable(ok ? "w-kernel.setup.kept" : "w-kernel.setup.failed"))));
    return Command.SINGLE_SUCCESS;
  }

  private void markDone(String choice) throws IOException {
    Files.createDirectories(marker.getParent());
    Files.writeString(marker, choice + System.lineSeparator());
    done = true;
  }

  private void reply(CommandSender sender, Runnable reply) {
    if (sender instanceof Player player) {
      plugin.scheduler().runFor(player, reply);
    } else {
      plugin.scheduler().runGlobal(reply);
    }
  }

  private void say(CommandSender to, String cue, Component message) {
    to.sendMessage(message);
    plugin.sounds().play(to, cue);
  }

  private static Component text(Player player, String key, ComponentLike... args) {
    return GlobalTranslator.render(Component.translatable(key, args), player.locale());
  }
}
