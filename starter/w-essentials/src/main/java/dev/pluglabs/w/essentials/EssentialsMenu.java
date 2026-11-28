package dev.pluglabs.w.essentials;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.entity.Player;

/**
 * Paper 1.21.11+ / 26.x vanilla Dialog menus for {@code /homes} and {@code /warps}.
 * Automatically rendered as native Bedrock Forms via Geyser/Floodgate.
 */
final class EssentialsMenu {

  private final EssentialsStore store;

  EssentialsMenu(EssentialsStore store) {
    this.store = store;
  }

  Dialog homesDialog(Player player) {
    List<ActionButton> actions = new ArrayList<>();
    for (String home : store.homeNames(player.getUniqueId())) {
      actions.add(ActionButton.builder(text(player, "w-essentials.home.menu.entry", Argument.string("name", home)))
          .tooltip(text(player, "w-essentials.home.menu.go", Argument.string("name", home)))
          .width(200)
          .action(DialogAction.staticAction(ClickEvent.runCommand("/home " + home)))
          .build());
    }
    Dialog setForm = Dialog.create(d -> d.empty()
        .base(DialogBase.builder(text(player, "w-essentials.home.menu.set"))
            .inputs(List.of(DialogInput.text("name", text(player, "w-essentials.home.menu.name")).maxLength(24).build()))
            .build())
        .type(DialogType.notice(ActionButton.builder(text(player, "w-essentials.home.menu.set"))
            .action(DialogAction.commandTemplate("/sethome $(name)")).build())));
    actions.add(ActionButton.builder(text(player, "w-essentials.home.menu.set"))
        .width(200)
        .action(DialogAction.staticAction(ClickEvent.showDialog(setForm)))
        .build());

    return Dialog.create(d -> d.empty()
        .base(DialogBase.builder(text(player, "w-essentials.home.menu.title"))
            .body(List.of(DialogBody.plainMessage(text(player, "w-essentials.home.menu.body"))))
            .build())
        .type(DialogType.multiAction(actions)
            .columns(1)
            .exitAction(ActionButton.builder(text(player, "w-essentials.home.menu.close")).build())
            .build()));
  }

  Dialog warpsDialog(Player player) {
    List<ActionButton> actions = new ArrayList<>();
    for (String warp : store.warpNames()) {
      actions.add(ActionButton.builder(text(player, "w-essentials.warp.menu.entry", Argument.string("name", warp)))
          .tooltip(text(player, "w-essentials.warp.menu.go", Argument.string("name", warp)))
          .width(200)
          .action(DialogAction.staticAction(ClickEvent.runCommand("/warp " + warp)))
          .build());
    }
    return Dialog.create(d -> d.empty()
        .base(DialogBase.builder(text(player, "w-essentials.warp.menu.title"))
            .body(List.of(DialogBody.plainMessage(text(player, "w-essentials.warp.menu.body"))))
            .build())
        .type(DialogType.multiAction(actions)
            .columns(1)
            .exitAction(ActionButton.builder(text(player, "w-essentials.home.menu.close")).build())
            .build()));
  }

  private static Component text(Player player, String key, ComponentLike... args) {
    return GlobalTranslator.render(Component.translatable(key, args), player.locale());
  }
}
