package dev.pluglabs.w.claims;

import static dev.pluglabs.w.claims.ClaimCommands.arg;
import static dev.pluglabs.w.claims.ClaimCommands.find;
import static dev.pluglabs.w.claims.ClaimCommands.permission;
import static dev.pluglabs.w.claims.ClaimCommands.player;
import static dev.pluglabs.w.claims.ClaimCommands.sender;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.GroupService.Group;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.SoundService;
import dev.pluglabs.w.claims.Claims.GroupChange;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /group list|create|delete|add|remove}: a player's named groups, which {@code /trust group}
 * trusts in their claims all at once.
 */
final class GroupCommands {

  private final Claims claims;
  private final SoundService sounds;

  GroupCommands(Claims claims, SoundService sounds) {
    this.claims = claims;
    this.sounds = sounds;
  }

  LiteralCommandNode<CommandSourceStack> node() {
    return Commands.literal("group").requires(permission("w.claims.claim"))
        .executes(ctx -> list(sender(ctx)))
        .then(Commands.literal("list").executes(ctx -> list(sender(ctx))))
        .then(Commands.literal("create")
            .then(Commands.argument("group", StringArgumentType.word()).executes(ctx -> create(sender(ctx), arg(ctx, "group")))))
        .then(Commands.literal("delete").then(own().executes(ctx -> delete(sender(ctx), arg(ctx, "group")))))
        .then(Commands.literal("add").then(own()
            .then(Commands.argument("player", StringArgumentType.word()).suggests(ClaimCommands.ONLINE)
                .executes(ctx -> member(sender(ctx), arg(ctx, "group"), arg(ctx, "player"), true)))))
        .then(Commands.literal("remove").then(own()
            .then(Commands.argument("player", StringArgumentType.word()).suggests((ctx, builder) -> {
              if (sender(ctx) instanceof Player p) {
                String typed = builder.getRemainingLowerCase();
                claims.group(p.getUniqueId(), arg(ctx, "group")).ifPresent(g -> g.members().stream().map(GroupCommands::name)
                    .filter(Objects::nonNull).filter(n -> n.toLowerCase(Locale.ROOT).startsWith(typed)).forEach(builder::suggest));
              }
              return builder.buildFuture();
            }).executes(ctx -> member(sender(ctx), arg(ctx, "group"), arg(ctx, "player"), false)))))
        .build();
  }

  /** One of the sender's own groups. */
  private RequiredArgumentBuilder<CommandSourceStack, String> own() {
    return Commands.argument("group", StringArgumentType.word()).suggests((ctx, builder) -> {
      if (sender(ctx) instanceof Player p) {
        ClaimCommands.suggest(builder, claims.groupsOf(p.getUniqueId()));
      }
      return builder.buildFuture();
    });
  }

  private static String name(UUID player) {
    return Bukkit.getOfflinePlayer(player).getName();
  }

  /** The player's group called {@code name}, or null after saying there is none. */
  private Group mine(Player player, String name) {
    Group group = claims.group(player.getUniqueId(), name).orElse(null);
    if (group == null) {
      say(player, "error", Component.translatable("w-claims.group.unknown", Argument.string("group", name)));
    }
    return group;
  }

  // Handlers. Each answers the sender and returns 1 when it did what was asked, 0 when it refused.

  int list(CommandSender sender) {
    Player player = player(sender);
    if (player == null) {
      return 0;
    }
    List<Group> groups = claims.groupsOf(player.getUniqueId());
    if (groups.isEmpty()) {
      player.sendMessage(Component.translatable("w-claims.group.list.empty"));
      return Command.SINGLE_SUCCESS;
    }
    player.sendMessage(Component.translatable("w-claims.group.list.header"));
    for (Group g : groups) {
      String members = g.members().stream().map(u -> Objects.requireNonNullElse(name(u), u.toString()))
          .sorted(String.CASE_INSENSITIVE_ORDER).collect(Collectors.joining(", "));
      player.sendMessage(Component.translatable("w-claims.group.list.line", Argument.string("group", g.name()),
          Argument.numeric("count", g.members().size()),
          Argument.component("members", members.isEmpty() ? Component.translatable("w-claims.group.list.no-members") : Component.text(members))));
    }
    return Command.SINGLE_SUCCESS;
  }

  int create(CommandSender sender, String name) {
    Player player = player(sender);
    if (player == null) {
      return 0;
    }
    if (!Claims.GROUP_NAME.matcher(name).matches()) {
      say(player, "error", Component.translatable("w-claims.group.bad-name"));
      return 0;
    }
    GroupChange made = claims.createGroup(player.getUniqueId(), name, Actor.player(player), "/group create " + name);
    switch (made.status()) {
      case OK -> say(player, "success", Component.translatable("w-claims.group.created", Argument.string("group", made.group().name())));
      case TAKEN -> say(player, "error", Component.translatable("w-claims.group.taken", Argument.string("group", made.group().name())));
      default -> say(player, "error", Component.translatable("w-claims.group.limit", Argument.numeric("max", Claims.MAX_GROUPS)));
    }
    return made.status() == Claims.GroupStatus.OK ? Command.SINGLE_SUCCESS : 0;
  }

  int delete(CommandSender sender, String name) {
    Player player = player(sender);
    Group group = player == null ? null : mine(player, name);
    if (group == null) {
      return 0;
    }
    if (claims.deleteGroup(group.id(), Actor.player(player), "/group delete " + group.name()).isEmpty()) {
      say(player, "error", Component.translatable("w-claims.group.unknown", Argument.string("group", name)));
      return 0;
    }
    say(player, "success", Component.translatable("w-claims.group.deleted", Argument.string("group", group.name())));
    return Command.SINGLE_SUCCESS;
  }

  int member(CommandSender sender, String groupName, String playerName, boolean in) {
    Player player = player(sender);
    Group group = player == null ? null : mine(player, groupName);
    if (group == null) {
      return 0;
    }
    OfflinePlayer target = find(player, playerName, sounds);
    if (target == null) {
      return 0;
    }
    if (target.getUniqueId().equals(player.getUniqueId())) {
      say(player, "error", Component.translatable("w-claims.group.self"));
      return 0;
    }
    String shown = target.getName() == null ? playerName : target.getName();
    String cause = "/group " + (in ? "add " : "remove ") + group.name() + " " + shown;
    GroupChange change = claims.member(group.id(), target.getUniqueId(), in, Actor.player(player), cause);
    ComponentLike g = Argument.string("group", group.name());
    ComponentLike p = Argument.string("player", shown);
    say(player, switch (change.status()) {
      case OK -> "success";
      case UNCHANGED -> "";
      default -> "error";
    }, switch (change.status()) {
      case OK -> Component.translatable(in ? "w-claims.group.added" : "w-claims.group.removed", p, g);
      case UNCHANGED -> Component.translatable(in ? "w-claims.group.already-in" : "w-claims.group.not-in", p, g);
      case LIMIT -> Component.translatable("w-claims.group.full", g, Argument.numeric("max", Claims.MAX_MEMBERS));
      case GONE, TAKEN -> Component.translatable("w-claims.group.unknown", g);
    });
    return change.status() == Claims.GroupStatus.OK ? Command.SINGLE_SUCCESS : 0;
  }

  /** Sends {@code message} with its theme sound; an empty cue plays none. */
  private void say(Player player, String cue, Component message) {
    player.sendMessage(message);
    if (!cue.isEmpty()) {
      sounds.play(player, cue);
    }
  }
}
