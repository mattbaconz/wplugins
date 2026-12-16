package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.WScheduler;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.TextDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.util.List;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.entity.Player;

/** Asks an admin for text. */
interface Prompt {

  int LINES = 12;

  /**
   * @param initial what is in the field to begin with
   * @param multiline whether the answer can have more than one line
   * @param then gets the answer, trimmed, on the player's thread
   * @param cancel runs when the player backs out
   */
  void ask(Player player, Component title, Component about, String initial, boolean multiline, Consumer<String> then, Runnable cancel);

  /** Asks with a vanilla dialog, which needs no chat tricks and which Geyser shows as a form. */
  static Prompt dialog(WScheduler scheduler) {
    return (player, title, about, initial, multiline, then, cancel) -> {
      ClickCallback.Options once = ClickCallback.Options.builder().uses(1).lifetime(ClickCallback.DEFAULT_LIFETIME).build();
      Component label = Text.render(player, title);
      TextDialogInput.Builder input = DialogInput.text("value", label).labelVisible(false).width(300).initial(initial)
          .maxLength(Math.max(4000, initial.length()));
      if (multiline) input.multiline(TextDialogInput.MultilineOptions.create(LINES, 120));
      player.closeInventory();
      player.showDialog(Dialog.create(d -> d.empty()
          .base(DialogBase.builder(label).body(List.of(DialogBody.plainMessage(Text.render(player, about), 300))).inputs(List.of(input.build())).build())
          .type(DialogType.confirmation(
              ActionButton.builder(Text.render(player, Component.translatable("w-rewards.edit.save")))
                  .action(DialogAction.customClick((response, audience) -> {
                    String value = response.getText("value");
                    scheduler.runFor(player, () -> then.accept(value == null ? "" : value.trim()));
                  }, once)).build(),
              ActionButton.builder(Text.render(player, Component.translatable("w-rewards.edit.cancel")))
                  .action(DialogAction.customClick((response, audience) -> scheduler.runFor(player, cancel), once)).build()))));
    };
  }
}
