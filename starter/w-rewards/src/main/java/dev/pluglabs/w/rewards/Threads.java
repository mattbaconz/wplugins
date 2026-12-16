package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.WScheduler;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/** Runs entity work on the thread that owns the entity: now if we already do, else on its scheduler. */
final class Threads {

  private Threads() {}

  static void onThreadOf(WScheduler scheduler, Entity entity, Runnable task) {
    if (Bukkit.isOwnedByCurrentRegion(entity)) {
      task.run();
    } else {
      scheduler.runFor(entity, task);
    }
  }

  /** Whether this is the player's live object. After a rejoin the old one still says it is online, and what it is given is lost. */
  static boolean live(Player player) {
    return Bukkit.getPlayer(player.getUniqueId()) == player;
  }
}
