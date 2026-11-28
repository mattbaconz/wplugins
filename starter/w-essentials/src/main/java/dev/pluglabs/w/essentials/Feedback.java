package dev.pluglabs.w.essentials;

import dev.pluglabs.w.api.SoundService;
import java.util.List;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.minimessage.translation.Argument;

/** Sends a message with its theme sound: {@code success}, {@code error} or another cue. */
record Feedback(SoundService sounds) {

  void ok(Audience who, Component message) {
    send(who, message, "success");
  }

  void no(Audience who, Component message) {
    send(who, message, "error");
  }

  void send(Audience who, Component message, String cue) {
    who.sendMessage(message);
    sounds.play(who, cue);
  }

  /** {@code names} as clickable entries that run {@code command + name}, joined by the lang separator. */
  static Component clickList(List<String> names, String command, String key) {
    return Component.join(JoinConfiguration.separator(Component.translatable("w-essentials.list.separator").append(Component.space())),
        names.stream().map(n -> Component.translatable(key + ".entry", Argument.string("name", n))
            .clickEvent(ClickEvent.runCommand(command + n))
            .hoverEvent(HoverEvent.showText(Component.translatable(key + ".hover", Argument.string("name", n)))))
            .toList());
  }
}
