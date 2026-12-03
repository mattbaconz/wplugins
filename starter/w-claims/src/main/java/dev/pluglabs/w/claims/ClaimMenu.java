package dev.pluglabs.w.claims;

import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.RegionService.Trust;
import dev.pluglabs.w.api.WScheduler;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput.OptionEntry;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.entity.Player;

/**
 * {@code /claim menu}: what the player can do in the claim they stand in, as buttons. It is a vanilla
 * dialog, which Geyser shows Bedrock players as a form, and Bedrock players get it from plain
 * {@code /claim}. Every button runs the command a Java player would type, so the menu can never do
 * more than the commands allow, and their answers arrive in chat as usual. Flag buttons run theirs
 * from a callback, as if typed, so the flags can stay on screen with their new state.
 */
final class ClaimMenu {

  /** What a button asks before its command runs. */
  enum Form { NONE, TRUST, UNTRUST, ABANDON, NAME, FLAGS }

  /** A button: its label's lang key, and the command it runs once its form, if any, is filled in. */
  record Button(String key, String command, Form form) {}

  /** Flag buttons are rebuilt on every click; these outlive any dialog left open. */
  private static final ClickCallback.Options FLAG_CLICK =
      ClickCallback.Options.builder().uses(ClickCallback.UNLIMITED_USES).lifetime(ClickCallback.DEFAULT_LIFETIME).build();

  private final Claims claims;
  private final ClaimTool tool;
  private final WScheduler scheduler;

  ClaimMenu(Claims claims, ClaimTool tool, WScheduler scheduler) {
    this.claims = claims;
    this.tool = tool;
    this.scheduler = scheduler;
  }

  /** Whether Floodgate let the player in from Bedrock: it gives them a UUID made from their Xbox id, with nothing in the top half. */
  static boolean bedrock(Player player) {
    return player.getUniqueId().getMostSignificantBits() == 0;
  }

  /** The buttons for {@code player} standing in {@code here}, or in unclaimed land when it is null. */
  List<Button> buttons(Player player, Region here) {
    List<Button> buttons = new ArrayList<>();
    if (here != null) {
      UUID id = player.getUniqueId();
      if (claims.allows(id, here, Trust.MANAGE)) {
        buttons.add(new Button("w-claims.menu.trust", "/trust $(player) $(level)", Form.TRUST));
        buttons.add(new Button("w-claims.menu.untrust", "/untrust $(player)", Form.UNTRUST));
        buttons.add(new Button("w-claims.menu.trusted", "/claim trusted", Form.NONE));
      }
      if (here.owner().equals(id) || claims.staff(id, here)) {
        buttons.add(new Button("w-claims.menu.name", "/claim name $(name)", Form.NAME));
        if (here.subclaim()) {
          buttons.add(new Button(here.restricted() ? "w-claims.menu.unrestrict" : "w-claims.menu.restrict", "/claim restrict", Form.NONE));
          buttons.add(new Button("w-claims.menu.remove-subclaim", "/claim abandon", Form.ABANDON));
        } else {
          if (!flagButtons(player, here).isEmpty()) {
            buttons.add(new Button("w-claims.menu.flags", "/claim flag", Form.FLAGS));
          }
          buttons.add(new Button(tool.subdividing(id) ? "w-claims.menu.subdivide-off" : "w-claims.menu.subdivide", "/claim subdivide", Form.NONE));
          buttons.add(new Button("w-claims.menu.abandon", "/claim abandon", Form.ABANDON));
        }
      }
    }
    buttons.add(new Button("w-claims.menu.list", "/claim list", Form.NONE));
    return buttons;
  }

  /** A button for each flag the player may change in {@code claim}, each turning it the other way. */
  List<Button> flagButtons(Player player, Region claim) {
    return Arrays.stream(Claims.Flag.values()).filter(f -> claims.canChange(player, f))
        .map(f -> new Button("w-claims.flag." + f.key(), "/claim flag " + f.key() + (claims.flag(claim, f) ? " off" : " on"), Form.NONE))
        .toList();
  }

  /** The menu for where the player stands, in their language: Geyser can't translate W's own text. */
  Dialog dialog(Player player) {
    Region here = claims.regionAt(player.getLocation()).orElse(null);
    Component about = here == null ? tool.wild(player) : tool.description(player, here);
    List<ActionButton> actions = buttons(player, here).stream().map(b -> button(player, b, here)).toList();
    return Dialog.create(d -> d.empty()
        .base(DialogBase.builder(text(player, "w-claims.menu.title")).body(List.of(DialogBody.plainMessage(render(player, about)))).build())
        .type(DialogType.multiAction(actions).columns(1).exitAction(ActionButton.builder(text(player, "w-claims.menu.close")).build()).build()));
  }

  private ActionButton button(Player player, Button b, Region here) {
    Component label = text(player, b.key());
    DialogAction action = switch (b.form()) {
      case NONE -> DialogAction.staticAction(ClickEvent.runCommand(b.command()));
      case TRUST -> open(form(player, label, b.command(), List.of(name(player),
          DialogInput.singleOption("level", text(player, "w-claims.menu.level"), Arrays.stream(Trust.values())
              .map(t -> OptionEntry.create(Claims.name(t), text(player, "w-claims.level." + Claims.name(t)), t == Trust.BUILD)).toList()).build())));
      case UNTRUST -> open(form(player, label, b.command(), List.of(name(player))));
      case NAME -> {
        String current = claims.claimName(here.id());
        yield open(form(player, label, b.command(), List.of(DialogInput.text("name", text(player, "w-claims.menu.name-input"))
            .initial(current == null ? "" : current).maxLength(32).build())));
      }
      case FLAGS -> open(flags(player, here));
      case ABANDON -> open(Dialog.create(d -> d.empty()
          .base(DialogBase.builder(label).body(List.of(DialogBody.plainMessage(render(player, Component.translatable(
              here.subclaim() ? "w-claims.menu.remove-subclaim-confirm" : "w-claims.menu.abandon-confirm",
              Argument.numeric("width", here.width()), Argument.numeric("length", here.length())))))).build())
          .type(DialogType.confirmation(
              ActionButton.builder(text(player, here.subclaim() ? "w-claims.menu.remove-subclaim-yes" : "w-claims.menu.abandon-yes"))
                  .action(DialogAction.staticAction(ClickEvent.runCommand(b.command()))).build(),
              ActionButton.builder(text(player, "w-claims.menu.cancel")).build()))));
    };
    return ActionButton.builder(label).width(200).action(action).build();
  }

  /**
   * The flags of {@code claim}, a button each. On Java a click changes the flag and the server swaps in
   * this dialog again with the new state, so it stays open; Close asks the server to close it. Geyser
   * forms close on every click anyway, so Bedrock buttons run the plain command.
   */
  Dialog flags(Player player, Region claim) {
    boolean java = !bedrock(player);
    List<ActionButton> buttons = flagButtons(player, claim).stream().map(f -> ActionButton.builder(render(player,
            Component.translatable("w-claims.menu.flag", Argument.component("flag", Component.translatable(f.key())),
                Argument.component("state", ClaimCommands.state(f.command().endsWith(" off"))))))
        .width(200).action(java
            ? DialogAction.customClick((response, audience) -> toggle(audience, f.command(), claim.id()), FLAG_CLICK)
            : DialogAction.staticAction(ClickEvent.runCommand(f.command())))
        .build()).toList();
    ActionButton.Builder close = ActionButton.builder(text(player, "w-claims.menu.close"));
    DialogBase.Builder base = DialogBase.builder(text(player, "w-claims.menu.flags"))
        .body(List.of(DialogBody.plainMessage(text(player, "w-claims.menu.flags-about"))));
    if (java) {
      base.canCloseWithEscape(true).pause(false).afterAction(DialogBase.DialogAfterAction.NONE);
      close.action(DialogAction.customClick((response, audience) -> audience.closeDialog(), FLAG_CLICK));
    }
    return Dialog.create(d -> d.empty().base(base.build()).type(DialogType.multiAction(buttons).columns(1).exitAction(close.build()).build()));
  }

  /** A flag button's click: runs its command as the player typing it, then shows the flags again, or closes them once the player has left the claim. */
  private void toggle(Audience audience, String command, long claim) {
    if (!(audience instanceof Player player)) {
      return;
    }
    scheduler.runFor(player, () -> {
      player.performCommand(command.substring(1));
      Region here = claims.regionAt(player.getLocation()).orElse(null);
      if (here != null && here.id() == claim && !flagButtons(player, here).isEmpty()) {
        player.showDialog(flags(player, here));
      } else {
        player.closeDialog();
      }
    });
  }

  /** A form with {@code inputs} whose one button runs {@code template} with what was typed. */
  private static Dialog form(Player player, Component title, String template, List<DialogInput> inputs) {
    return Dialog.create(d -> d.empty()
        .base(DialogBase.builder(title).inputs(inputs).build())
        .type(DialogType.notice(ActionButton.builder(title).action(DialogAction.commandTemplate(template)).build())));
  }

  private static DialogInput name(Player player) {
    // A Bedrock name from Floodgate has a prefix, so leave room beyond Java's 16 characters.
    return DialogInput.text("player", text(player, "w-claims.menu.player")).maxLength(32).build();
  }

  private static DialogAction open(Dialog dialog) {
    return DialogAction.staticAction(ClickEvent.showDialog(dialog));
  }

  private static Component text(Player player, String key) {
    return render(player, Component.translatable(key));
  }

  private static Component render(Player player, Component message) {
    return GlobalTranslator.render(message, player.locale());
  }
}
