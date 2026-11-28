package dev.pluglabs.w.kernel;

import dev.pluglabs.w.api.WScheduler;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

/** Paper's region schedulers, which run the same code on Paper and Folia. */
final class PaperWScheduler implements WScheduler {

  private final Plugin plugin;

  PaperWScheduler(Plugin plugin) {
    this.plugin = plugin;
  }

  @Override
  public void runGlobal(Runnable task) {
    Bukkit.getGlobalRegionScheduler().execute(plugin, task);
  }

  @Override
  public void runGlobalLater(Runnable task, long delayTicks) {
    Bukkit.getGlobalRegionScheduler().runDelayed(plugin, t -> task.run(), delayTicks);
  }

  @Override
  public void runAt(Location location, Runnable task) {
    Bukkit.getRegionScheduler().execute(plugin, location, task);
  }

  @Override
  public boolean runFor(Entity entity, Runnable task) {
    return entity.getScheduler().execute(plugin, task, null, 1L);
  }

  @Override
  public void runAsync(Runnable task) {
    Bukkit.getAsyncScheduler().runNow(plugin, t -> task.run());
  }

  @Override
  public <T> CompletableFuture<T> supplyAsync(Supplier<T> work) {
    CompletableFuture<T> future = new CompletableFuture<>();
    runAsync(() -> {
      try {
        future.complete(work.get());
      } catch (Throwable e) {
        future.completeExceptionally(e);
      }
    });
    return future;
  }
}
