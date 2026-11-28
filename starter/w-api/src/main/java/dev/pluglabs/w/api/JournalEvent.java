package dev.pluglabs.w.api;

import java.util.UUID;
import java.util.regex.Pattern;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;

/**
 * One thing that happened, for the {@link JournalService}.
 *
 * @param type what happened, as lowercase dotted words: the domain, then the action, such as {@code
 *     economy.transfer} or {@code claim.create}
 * @param actor who did it
 * @param subject the player it was done to, or null
 * @param cause why it happened: the command line, the event or the rule, such as {@code /pay Alex 5}
 * @param before the state before, as a JSON object holding only what changed, or null
 * @param after the state after, in the same shape, or null
 */
public record JournalEvent(String type, Actor actor, Actor subject, String cause, String before, String after) {

  private static final Pattern TYPE = Pattern.compile("[a-z0-9_]+(\\.[a-z0-9_]+)+");

  public JournalEvent {
    if (type == null || !TYPE.matcher(type).matches()) {
      throw new IllegalArgumentException(
          "journal event type \"" + type + "\" must be lowercase dotted words, like economy.transfer");
    }
    if (actor == null) {
      throw new IllegalArgumentException(type + " needs an actor; use Actor.system(\"<module>\") for scheduled work");
    }
    if (cause == null || cause.isBlank()) {
      throw new IllegalArgumentException(type + " needs a cause, such as the command line");
    }
  }

  /**
   * Who did something, or who it was done to. {@code uuid} is null for the console, RCON, command
   * blocks and plugins.
   */
  public record Actor(UUID uuid, String name) {

    public Actor {
      if (name == null || name.isBlank()) {
        throw new IllegalArgumentException("a journal actor needs a name");
      }
    }

    /** The player or entity behind a command, or the console, RCON or command block by name. */
    public static Actor sender(CommandSender sender) {
      return sender instanceof Entity e ? new Actor(e.getUniqueId(), e.getName()) : new Actor(null, sender.getName());
    }

    public static Actor player(OfflinePlayer player) {
      String name = player.getName();
      return new Actor(player.getUniqueId(), name == null ? player.getUniqueId().toString() : name);
    }

    /** Work no one typed, such as a scheduled reset: name the module or the rule. */
    public static Actor system(String name) {
      return new Actor(null, name);
    }
  }
}
