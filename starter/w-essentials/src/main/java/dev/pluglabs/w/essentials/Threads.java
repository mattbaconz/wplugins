package dev.pluglabs.w.essentials;

import dev.pluglabs.w.api.WScheduler;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;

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
}
