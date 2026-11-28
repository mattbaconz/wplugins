package dev.pluglabs.w.api;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.entity.Entity;

/** One scheduler for Paper and Folia. Pick the thread by what the work touches. */
public interface WScheduler {

  /** Runs on the global region: world-independent server state. */
  void runGlobal(Runnable task);

  /** Runs on the global region after {@code delayTicks} (at least 1). */
  void runGlobalLater(Runnable task, long delayTicks);

  /** Runs on the thread that owns {@code location}'s region. */
  void runAt(Location location, Runnable task);

  /**
   * Runs on the thread that owns {@code entity}. Returns false, and never runs the task, if the
   * entity was removed first.
   */
  boolean runFor(Entity entity, Runnable task);

  /** Runs off the tick threads, for I/O and slow work. Never touch the world from here. */
  void runAsync(Runnable task);

  /** Computes a value off the tick threads. */
  <T> CompletableFuture<T> supplyAsync(Supplier<T> work);
}
