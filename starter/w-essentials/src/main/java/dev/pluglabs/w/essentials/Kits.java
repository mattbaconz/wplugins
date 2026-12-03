package dev.pluglabs.w.essentials;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.WScheduler;
import dev.pluglabs.w.api.WStorage;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;

/** Kits saved from an admin's inventory, with cooldowns, and a starter kit for first joins. */
final class Kits implements Listener {

  static final String USE = "w.essentials.kit";
  static final String GIVE = "w.essentials.kit.give";
  static final String ADMIN = "w.essentials.kit.admin";
  /** A restricted kit needs {@code w.essentials.kits.<name>}. */
  static final String PER_KIT = "w.essentials.kits.";
  static final long ONCE = -1;

  record Kit(String name, byte[] items, long cooldownSeconds, boolean restricted) {}

  private final Supplier<EssentialsConfig> config;
  private final WStorage storage;
  private final EssentialsStore store;
  private final WScheduler scheduler;
  private final LongSupplier clock;
  private final Feedback say;
  private final Map<String, Kit> kits = new ConcurrentHashMap<>();
  /** Player → kit → when they last claimed it, epoch millis. */
  private final Map<UUID, Map<String, Long>> uses = new ConcurrentHashMap<>();
  private final CompletableFuture<Void> ready;

  Kits(Supplier<EssentialsConfig> config, EssentialsStore store, WScheduler scheduler, LongSupplier clockMillis, Feedback say) {
    this.config = config;
    this.storage = store.storage();
    this.store = store;
    this.scheduler = scheduler;
    this.clock = clockMillis;
    this.say = say;
    this.ready = storage == null ? store.migrated() : store.migrated().thenCompose(v -> load());
  }

  CompletableFuture<Void> ready() {
    return ready;
  }

  private CompletableFuture<Void> load() {
    return storage.read(c -> {
      try (PreparedStatement ps = c.prepareStatement("SELECT name, items, cooldown_seconds, restricted FROM w_essentials_kits");
           ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          kits.put(rs.getString(1), new Kit(rs.getString(1), rs.getBytes(2), rs.getLong(3), rs.getInt(4) != 0));
        }
      }
      try (PreparedStatement ps = c.prepareStatement("SELECT player_uuid, kit, used_at FROM w_essentials_kit_uses");
           ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          uses.computeIfAbsent(UUID.fromString(rs.getString(1)), k -> new ConcurrentHashMap<>()).put(rs.getString(2), rs.getLong(3));
        }
      }
      return null;
    });
  }

  List<String> names() {
    return kits.keySet().stream().sorted().toList();
  }

  boolean canUse(CommandSender who, Kit kit) {
    return who.hasPermission(USE) && (!kit.restricted() || who.hasPermission(PER_KIT + kit.name()));
  }

  /** Seconds until {@code player} can claim {@code kit} again: 0 when ready, {@link #ONCE} when claimed for good. */
  long wait(UUID player, Kit kit) {
    Long used = uses.getOrDefault(player, Map.of()).get(kit.name());
    if (used == null || kit.cooldownSeconds() == 0) return 0;
    if (kit.cooldownSeconds() == ONCE) return ONCE;
    long left = kit.cooldownSeconds() - (clock.getAsLong() - used) / 1000;
    return Math.max(0, left);
  }

  List<LiteralCommandNode<CommandSourceStack>> nodes() {
    SuggestionProvider<CommandSourceStack> usable = (ctx, builder) -> {
      CommandSender sender = ctx.getSource().getSender();
      String rem = builder.getRemainingLowerCase();
      for (Kit kit : kits.values()) {
        if ((canUse(sender, kit) || sender.hasPermission(GIVE)) && kit.name().startsWith(rem)) builder.suggest(kit.name());
      }
      return builder.buildFuture();
    };
    SuggestionProvider<CommandSourceStack> all = (ctx, builder) -> {
      String rem = builder.getRemainingLowerCase();
      for (String name : kits.keySet()) if (name.startsWith(rem)) builder.suggest(name);
      return builder.buildFuture();
    };
    return List.of(
        Commands.literal("kit").requires(src -> src.getSender().hasPermission(USE) || src.getSender().hasPermission(GIVE))
            .executes(ctx -> list(ctx.getSource().getSender()))
            .then(Commands.argument("name", StringArgumentType.word()).suggests(usable)
                .executes(ctx -> claim(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name")))
                .then(Commands.argument("player", StringArgumentType.word())
                    .requires(src -> src.getSender().hasPermission(GIVE))
                    .suggests(Messaging.visiblePlayers(true))
                    .executes(ctx -> give(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name"),
                        StringArgumentType.getString(ctx, "player")))))
            .build(),
        Commands.literal("createkit").requires(src -> src.getSender().hasPermission(ADMIN))
            .then(Commands.argument("name", StringArgumentType.word()).suggests(all)
                .executes(ctx -> create(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name"), "once", "public"))
                .then(Commands.argument("cooldown", StringArgumentType.word())
                    .suggests((ctx, b) -> { for (String s : List.of("once", "0", "1h", "1d", "7d")) b.suggest(s); return b.buildFuture(); })
                    .executes(ctx -> create(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name"),
                        StringArgumentType.getString(ctx, "cooldown"), "public"))
                    .then(Commands.argument("access", StringArgumentType.word())
                        .suggests((ctx, b) -> b.suggest("public").suggest("restricted").buildFuture())
                        .executes(ctx -> create(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name"),
                            StringArgumentType.getString(ctx, "cooldown"), StringArgumentType.getString(ctx, "access"))))))
            .build(),
        Commands.literal("delkit").requires(src -> src.getSender().hasPermission(ADMIN))
            .then(Commands.argument("name", StringArgumentType.word()).suggests(all)
                .executes(ctx -> delete(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "name"))))
            .build());
  }

  private boolean off(CommandSender sender) {
    if (config.get().kits().enabled()) return false;
    say.no(sender, Component.translatable("w-essentials.disabled"));
    return true;
  }

  private Kit find(CommandSender sender, String name) {
    Kit kit = kits.get(name.toLowerCase(Locale.ROOT));
    if (kit == null) say.no(sender, Component.translatable("w-essentials.kit.missing", Argument.string("name", name)));
    return kit;
  }

  private Component status(Player p, Kit kit) {
    long wait = wait(p.getUniqueId(), kit);
    if (wait == ONCE) return Component.translatable("w-essentials.kit.status.claimed");
    if (wait > 0) return Component.translatable("w-essentials.kit.status.wait", Argument.string("time", Durations.format(wait)));
    return Component.translatable("w-essentials.kit.status.ready");
  }

  private int list(CommandSender sender) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    List<Kit> visible = kits.values().stream().filter(k -> canUse(sender, k) || sender.hasPermission(GIVE))
        .sorted((a, b) -> a.name().compareTo(b.name())).toList();
    if (visible.isEmpty()) {
      sender.sendMessage(Component.translatable("w-essentials.kit.none"));
      return Command.SINGLE_SUCCESS;
    }
    sender.sendMessage(Component.translatable("w-essentials.kit.list",
        Argument.component("list", Feedback.clickList(visible.stream().map(Kit::name).toList(), "/kit ", "w-essentials.kit.list"))));
    if (sender instanceof Player p) {
      try {
        p.showDialog(dialog(p, visible));
      } catch (UnsupportedOperationException ignored) {
        // Headless/MockBukkit tests still receive the chat list above.
      }
    }
    return Command.SINGLE_SUCCESS;
  }

  private Dialog dialog(Player p, List<Kit> visible) {
    List<ActionButton> buttons = new ArrayList<>();
    for (Kit kit : visible) {
      buttons.add(ActionButton.builder(text(p, Component.translatable("w-essentials.kit.menu.entry",
              Argument.string("name", kit.name()), Argument.component("status", status(p, kit)))))
          .tooltip(text(p, Component.translatable("w-essentials.kit.menu.claim", Argument.string("name", kit.name()))))
          .width(200)
          .action(DialogAction.staticAction(ClickEvent.runCommand("/kit " + kit.name())))
          .build());
    }
    return Dialog.create(d -> d.empty()
        .base(DialogBase.builder(text(p, Component.translatable("w-essentials.kit.menu.title")))
            .body(List.of(DialogBody.plainMessage(text(p, Component.translatable("w-essentials.kit.menu.body")))))
            .build())
        .type(DialogType.multiAction(buttons)
            .columns(1)
            .exitAction(ActionButton.builder(text(p, Component.translatable("w-essentials.home.menu.close"))).build())
            .build()));
  }

  private static Component text(Player p, Component c) {
    return GlobalTranslator.render(c, p.locale());
  }

  private int claim(CommandSender sender, String name) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    if (!(sender instanceof Player p)) {
      say.no(sender, Component.translatable("w-essentials.players-only"));
      return Command.SINGLE_SUCCESS;
    }
    Kit kit = find(p, name);
    if (kit == null) return Command.SINGLE_SUCCESS;
    if (!canUse(p, kit)) {
      say.no(p, Component.translatable("w-essentials.kit.no-permission", Argument.string("name", kit.name())));
      return Command.SINGLE_SUCCESS;
    }
    long wait = wait(p.getUniqueId(), kit);
    if (wait != 0) {
      say.no(p, wait == ONCE
          ? Component.translatable("w-essentials.kit.claimed", Argument.string("name", kit.name()))
          : Component.translatable("w-essentials.kit.cooldown", Argument.string("name", kit.name()),
              Argument.string("time", Durations.format(wait))));
      return Command.SINGLE_SUCCESS;
    }
    markUsed(p.getUniqueId(), kit);
    hand(p, kit);
    say.ok(p, Component.translatable("w-essentials.kit.received", Argument.string("name", kit.name())));
    return Command.SINGLE_SUCCESS;
  }

  private int give(CommandSender sender, String name, String playerName) {
    if (off(sender)) return Command.SINGLE_SUCCESS;
    Kit kit = find(sender, name);
    if (kit == null) return Command.SINGLE_SUCCESS;
    Player target = Messaging.visible(sender, playerName);
    if (target == null) {
      say.no(sender, Component.translatable("w-essentials.player-offline", Argument.string("player", playerName)));
      return Command.SINGLE_SUCCESS;
    }
    hand(target, kit);
    say.ok(sender, Component.translatable("w-essentials.kit.given", Argument.string("name", kit.name()),
        Argument.string("player", target.getName())));
    if (!target.equals(sender)) say.ok(target, Component.translatable("w-essentials.kit.received", Argument.string("name", kit.name())));
    store.record("essentials.kit.give", Actor.sender(sender), Actor.player(target), "/kit " + kit.name() + " " + target.getName(),
        EssentialsStore.json("kit", kit.name()));
    return Command.SINGLE_SUCCESS;
  }

  private int create(CommandSender sender, String name, String cooldownText, String access) {
    if (!(sender instanceof Player p)) {
      say.no(sender, Component.translatable("w-essentials.players-only"));
      return Command.SINGLE_SUCCESS;
    }
    if (!EssentialsStore.validName(name)) {
      say.no(p, Component.translatable("w-essentials.bad-name"));
      return Command.SINGLE_SUCCESS;
    }
    long cooldown;
    if (cooldownText.equalsIgnoreCase("once")) {
      cooldown = ONCE;
    } else {
      OptionalLong parsed = Durations.parseSeconds(cooldownText);
      if (parsed.isEmpty()) {
        say.no(p, Component.translatable("w-essentials.kit.bad-cooldown", Argument.string("input", cooldownText)));
        return Command.SINGLE_SUCCESS;
      }
      cooldown = parsed.getAsLong();
    }
    boolean restricted;
    if (access.equalsIgnoreCase("restricted")) restricted = true;
    else if (access.equalsIgnoreCase("public")) restricted = false;
    else {
      say.no(p, Component.translatable("w-essentials.kit.bad-access", Argument.string("input", access)));
      return Command.SINGLE_SUCCESS;
    }
    List<ItemStack> items = Arrays.stream(p.getInventory().getContents()).filter(s -> s != null && !s.isEmpty()).toList();
    if (items.isEmpty()) {
      say.no(p, Component.translatable("w-essentials.kit.empty"));
      return Command.SINGLE_SUCCESS;
    }
    String key = name.toLowerCase(Locale.ROOT);
    Kit kit = new Kit(key, ItemStack.serializeItemsAsBytes(items), cooldown, restricted);
    boolean existed = kits.put(key, kit) != null;
    if (storage != null) {
      storage.write(c -> {
        try (PreparedStatement ps = c.prepareStatement("""
            INSERT INTO w_essentials_kits (name, items, cooldown_seconds, restricted) VALUES (?, ?, ?, ?)
            ON CONFLICT (name) DO UPDATE SET items = excluded.items, cooldown_seconds = excluded.cooldown_seconds,
              restricted = excluded.restricted
            """)) {
          ps.setString(1, kit.name());
          ps.setBytes(2, kit.items());
          ps.setLong(3, kit.cooldownSeconds());
          ps.setInt(4, kit.restricted() ? 1 : 0);
          ps.executeUpdate();
          return null;
        }
      });
    }
    String shownCooldown = cooldown == ONCE ? "once" : cooldown == 0 ? "none" : Durations.format(cooldown);
    say.ok(p, Component.translatable(existed ? "w-essentials.kit.updated" : "w-essentials.kit.created",
        Argument.string("name", key), Argument.numeric("count", items.size()), Argument.string("cooldown", shownCooldown),
        Argument.string("permission", restricted ? PER_KIT + key : USE)));
    store.record("essentials.kit.create", Actor.sender(p), null, "/createkit " + key + " " + cooldownText + " " + access,
        EssentialsStore.json("kit", key, "items", Integer.toString(items.size()), "cooldown", Long.toString(cooldown),
            "restricted", Boolean.toString(restricted)));
    return Command.SINGLE_SUCCESS;
  }

  private int delete(CommandSender sender, String name) {
    String key = name.toLowerCase(Locale.ROOT);
    if (kits.remove(key) == null) {
      say.no(sender, Component.translatable("w-essentials.kit.missing", Argument.string("name", name)));
      return Command.SINGLE_SUCCESS;
    }
    uses.values().forEach(m -> m.remove(key));
    if (storage != null) {
      storage.write(c -> {
        try (PreparedStatement a = c.prepareStatement("DELETE FROM w_essentials_kits WHERE name = ?");
             PreparedStatement b = c.prepareStatement("DELETE FROM w_essentials_kit_uses WHERE kit = ?")) {
          a.setString(1, key);
          a.executeUpdate();
          b.setString(1, key);
          b.executeUpdate();
          return null;
        }
      });
    }
    say.ok(sender, Component.translatable("w-essentials.kit.deleted", Argument.string("name", key)));
    store.record("essentials.kit.delete", Actor.sender(sender), null, "/delkit " + key, EssentialsStore.json("kit", key));
    return Command.SINGLE_SUCCESS;
  }

  private void markUsed(UUID player, Kit kit) {
    long now = clock.getAsLong();
    uses.computeIfAbsent(player, k -> new ConcurrentHashMap<>()).put(kit.name(), now);
    if (storage == null) return;
    storage.write(c -> {
      try (PreparedStatement ps = c.prepareStatement("""
          INSERT INTO w_essentials_kit_uses (player_uuid, kit, used_at) VALUES (?, ?, ?)
          ON CONFLICT (player_uuid, kit) DO UPDATE SET used_at = excluded.used_at
          """)) {
        ps.setString(1, player.toString());
        ps.setString(2, kit.name());
        ps.setLong(3, now);
        ps.executeUpdate();
        return null;
      }
    });
  }

  /** Puts the kit in {@code player}'s inventory; what doesn't fit drops at their feet. */
  private void hand(Player player, Kit kit) {
    Threads.onThreadOf(scheduler, player, () -> {
      ItemStack[] items = ItemStack.deserializeItemsFromBytes(kit.items());
      for (ItemStack left : player.getInventory().addItem(items).values()) {
        player.getWorld().dropItemNaturally(player.getLocation(), left);
      }
    });
  }

  @EventHandler
  void onJoin(PlayerJoinEvent event) {
    Player p = event.getPlayer();
    if (p.hasPlayedBefore()) return;
    ready.thenRun(() -> Threads.onThreadOf(scheduler, p, () -> giveStarter(p)));
  }

  private void giveStarter(Player p) {
    EssentialsConfig.Kits cfg = config.get().kits();
    if (!cfg.enabled() || cfg.starterKit() == null || cfg.starterKit().isBlank() || !p.isOnline()) return;
    Kit kit = kits.get(cfg.starterKit().toLowerCase(Locale.ROOT));
    if (kit == null || uses.getOrDefault(p.getUniqueId(), Map.of()).containsKey(kit.name())) return;
    markUsed(p.getUniqueId(), kit);
    hand(p, kit);
    p.sendMessage(Component.translatable("w-essentials.kit.starter", Argument.string("name", kit.name())));
  }
}
