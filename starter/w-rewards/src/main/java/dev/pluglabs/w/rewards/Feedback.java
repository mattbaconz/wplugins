package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.SoundService;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;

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
}
