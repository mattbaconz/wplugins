package dev.pluglabs.w.api;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The W database, shared by every module through the Kernel's one connection pool. Today it is one
 * SQLite file, {@code plugins/w-kernel/w.db}, in WAL mode. Prefix your tables with your module
 * name, for example {@code economy_accounts}.
 *
 * <p>Every call returns at once and runs on a storage thread, and its future completes there too:
 * hop back with {@link WScheduler} before you touch the world. Never wait for another storage call
 * from inside {@code work}; writes run one at a time, so that wait never ends.
 */
public interface WStorage {

  /**
   * Brings this module's tables up to date. Migration {@code n} is {@code migrations.get(n - 1)}:
   * append new ones and never edit, reorder or remove one that has shipped. Each pending migration
   * runs in its own transaction and is recorded, so it never runs twice. When any are pending and
   * the database already holds tables, the Kernel first backs it up to {@code
   * plugins/w-kernel/backups/}. A migration may hold several statements but no {@code BEGIN} or
   * {@code COMMIT}.
   *
   * <p>Call it from {@code onEnable} and wait for it before using your tables. It fails if a shipped
   * migration changed, if the database was written by a newer build of the module, or if a
   * migration fails (that one is rolled back).
   *
   * @return how many migrations ran
   */
  CompletableFuture<Integer> migrate(String module, List<String> migrations);

  /** Runs {@code work} on a reader thread. Reads run alongside each other and alongside writes. */
  <T> CompletableFuture<T> read(SqlWork<T> work);

  /**
   * Runs {@code work} as one transaction: committed when it returns, rolled back if it throws.
   * Writes run one at a time, in the order they were submitted.
   */
  <T> CompletableFuture<T> write(SqlWork<T> work);

  /** Database work on a pooled connection. Don't close the connection or change its auto-commit. */
  @FunctionalInterface
  interface SqlWork<T> {
    T run(Connection connection) throws SQLException;
  }
}
