package dev.pluglabs.w.api;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.plugin.Plugin;

/**
 * The W event journal: an append-only record of who did what, when and why, kept in {@link
 * WStorage} for audits, incident response and history. Registered with Bukkit's ServicesManager and
 * returned by {@link WKernel#journal()}. Any plugin may record events, not only W modules.
 *
 * <pre>{@code
 * JsonObject before = new JsonObject();
 * before.addProperty("balance", 100);
 * JsonObject after = new JsonObject();
 * after.addProperty("balance", 95);
 * journal.record(this, new JournalEvent("economy.transfer", Actor.sender(sender), Actor.player(target),
 *     "/pay " + target.getName() + " 5", before.toString(), after.toString()));
 * }</pre>
 *
 * <p>Recorded events never change. The Kernel deletes them once they are older than the owner's
 * {@code journal.keep-days} in {@code plugins/w-kernel/config.yml} (90 days by default). Player
 * events are personal data: record what an audit needs, never chat or IP addresses.
 *
 * <p>Every call returns at once, and its future completes on a storage thread, as with {@link
 * WStorage}. A {@link #recent} call sees the events whose {@code record} future has completed.
 */
public interface JournalService {

  /**
   * Records an event in its own write.
   *
   * @return the event's id. Ids only grow and are never reused.
   * @throws IllegalArgumentException at once when {@code before} or {@code after} is not a JSON
   *     object
   */
  CompletableFuture<Long> record(Plugin module, JournalEvent event);

  /** Records an event under an explicit module name (for example {@code w-economy} inside a bundle). */
  default CompletableFuture<Long> record(String module, JournalEvent event) {
    throw new UnsupportedOperationException("This JournalService does not support named module recording");
  }

  /**
   * Records an event inside your own {@link WStorage#write}, so it commits or rolls back with your
   * change. Use it when a change must never happen without its event, such as moving money.
   *
   * @throws IllegalStateException when {@code connection} is not inside a {@link WStorage#write}
   */
  long record(Connection connection, Plugin module, JournalEvent event) throws SQLException;

  /** Records an event inside an active {@link WStorage#write} under an explicit module name. */
  default long record(Connection connection, String module, JournalEvent event) throws SQLException {
    throw new UnsupportedOperationException("This JournalService does not support named module recording");
  }

  /**
   * The newest events first.
   *
   * @param type an event type, which also matches the types under it ({@code economy} matches
   *     {@code economy.transfer}), or null for every type
   * @param player a player who did the event or had it done to them, or null for everyone
   * @param limit how many, from 1 to 1000
   */
  CompletableFuture<List<Entry>> recent(String type, UUID player, int limit);

  /** A recorded event. {@code module} is the name of the plugin that recorded it. */
  record Entry(long id, Instant at, String module, JournalEvent event) {}
}
