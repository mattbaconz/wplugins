package dev.pluglabs.w.kernel.storage;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.pluglabs.w.api.WStorage;
import dev.pluglabs.w.kernel.text.Messages;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * {@link WStorage} on one SQLite file in WAL mode behind one HikariCP pool. SQLite takes one writer
 * at a time, so writes and migrations queue on a single thread in submission order; reads have
 * their own threads and, thanks to WAL, never wait for a write.
 */
public final class SqliteStorage implements WStorage, AutoCloseable {

  private static final int READERS = 3;
  private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

  private final Path file;
  private final Logger log;
  private final HikariDataSource pool;
  // ponytail: one writer thread is SQLite's own limit; a MariaDB or PostgreSQL backend would want a writer pool.
  private final ExecutorService writer =
      Executors.newSingleThreadExecutor(Thread.ofPlatform().name("w-storage-write").daemon().factory());
  private final ExecutorService readers =
      Executors.newFixedThreadPool(READERS, Thread.ofPlatform().name("w-storage-read-", 1).daemon().factory());

  public SqliteStorage(Path file, Logger log) {
    this.file = file.toAbsolutePath();
    this.log = log;
    try {
      Files.createDirectories(this.file.getParent());
    } catch (IOException e) {
      throw new UncheckedIOException("could not create " + this.file.getParent(), e);
    }
    SQLiteConfig sqlite = new SQLiteConfig();
    sqlite.setJournalMode(SQLiteConfig.JournalMode.WAL);
    // NORMAL is crash-safe in WAL mode; only a power cut can lose the last few commits.
    sqlite.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
    sqlite.setBusyTimeout(5_000);
    sqlite.enforceForeignKeys(true);
    sqlite.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
    SQLiteDataSource source = new SQLiteDataSource(sqlite);
    source.setUrl("jdbc:sqlite:" + this.file);
    HikariConfig config = new HikariConfig();
    config.setPoolName("w-storage");
    config.setDataSource(source);
    config.setMaximumPoolSize(READERS + 1);
    pool = new HikariDataSource(config);
  }

  @Override
  public <T> CompletableFuture<T> read(SqlWork<T> work) {
    return run(readers, work);
  }

  @Override
  public <T> CompletableFuture<T> write(SqlWork<T> work) {
    return run(writer, c -> inTransaction(c, work));
  }

  @Override
  public CompletableFuture<Integer> migrate(String module, List<String> migrations) {
    if (module == null || module.isBlank()) {
      throw new IllegalArgumentException("module name is blank");
    }
    List<String> copy = List.copyOf(migrations);
    return run(writer, c -> migrate(c, module, copy));
  }

  /** For the startup log: the SQLite and driver versions in use and the journal mode. */
  public CompletableFuture<String> describe() {
    return read(c -> "SQLite " + scalar(c, "SELECT sqlite_version()")
        + " (sqlite-jdbc " + c.getMetaData().getDriverVersion() + "), "
        + scalar(c, "PRAGMA journal_mode") + " journal");
  }

  /** Finishes queued writes (up to 30 seconds), then closes the pool. Later calls fail. */
  @Override
  public void close() {
    writer.shutdown();
    readers.shutdown();
    try {
      if (!writer.awaitTermination(30, TimeUnit.SECONDS)) {
        log.severe(Messages.plain(Component.translatable("w-kernel.storage.lost-writes")));
      }
      readers.awaitTermination(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    pool.close();
  }

  private <T> CompletableFuture<T> run(ExecutorService on, SqlWork<T> work) {
    try {
      return CompletableFuture.supplyAsync(() -> {
        try (Connection c = pool.getConnection()) {
          return work.run(c);
        } catch (SQLException e) {
          throw new CompletionException(e);
        }
      }, on);
    } catch (RejectedExecutionException e) {
      return CompletableFuture.failedFuture(
          new IllegalStateException("W storage is closed because the W Kernel is disabled"));
    }
  }

  private static <T> T inTransaction(Connection c, SqlWork<T> work) throws SQLException {
    c.setAutoCommit(false);
    try {
      T result = work.run(c);
      c.commit();
      return result;
    } catch (Throwable t) {
      try {
        c.rollback();
      } catch (SQLException rollback) {
        t.addSuppressed(rollback);
      }
      throw t;
    } finally {
      c.setAutoCommit(true);
    }
  }

  private int migrate(Connection c, String module, List<String> migrations) throws SQLException {
    try (Statement s = c.createStatement()) {
      s.executeUpdate("""
          CREATE TABLE IF NOT EXISTS w_migrations (
            module TEXT NOT NULL,
            version INTEGER NOT NULL,
            checksum TEXT NOT NULL,
            applied_at INTEGER NOT NULL,
            PRIMARY KEY (module, version))""");
    }
    Map<Integer, String> applied = new HashMap<>();
    try (PreparedStatement ps = c.prepareStatement("SELECT version, checksum FROM w_migrations WHERE module = ?")) {
      ps.setString(1, module);
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          applied.put(rs.getInt(1), rs.getString(2));
        }
      }
    }
    int newest = applied.isEmpty() ? 0 : Collections.max(applied.keySet());
    if (newest > migrations.size()) {
      throw new SQLException(module + " data in w.db is at migration " + newest + ", but this build of " + module
          + " only has " + migrations.size() + "; install the newer build again or restore a backup from backups/.");
    }
    for (Map.Entry<Integer, String> done : applied.entrySet()) {
      if (!checksum(migrations.get(done.getKey() - 1)).equals(done.getValue())) {
        throw new SQLException(module + " migration " + done.getKey()
            + " changed after it ran on this server; ship the change as a new migration instead of editing an old one.");
      }
    }
    List<Integer> pending = IntStream.rangeClosed(1, migrations.size())
        .filter(v -> !applied.containsKey(v)).boxed().toList();
    if (pending.isEmpty()) {
      return 0;
    }
    if (hasTables(c)) {
      backup(c, module, pending.getFirst());
    }
    for (int version : pending) {
      String sql = migrations.get(version - 1);
      try {
        inTransaction(c, tx -> {
          try (Statement s = tx.createStatement()) {
            s.executeUpdate(sql);
          }
          try (PreparedStatement ps = tx.prepareStatement("INSERT INTO w_migrations VALUES (?, ?, ?, ?)")) {
            ps.setString(1, module);
            ps.setInt(2, version);
            ps.setString(3, checksum(sql));
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
          }
          return null;
        });
      } catch (SQLException e) {
        throw new SQLException(module + " migration " + version + " failed and was rolled back: " + e.getMessage(), e);
      }
    }
    String versions = pending.size() == 1 ? "" + pending.getFirst() : pending.getFirst() + "-" + pending.getLast();
    log.info(Messages.plain(Component.translatable("w-kernel.storage.migrated",
        Argument.string("module", module), Argument.string("versions", versions))));
    return pending.size();
  }

  private static boolean hasTables(Connection c) throws SQLException {
    return scalar(c, "SELECT name FROM sqlite_master WHERE type = 'table'"
        + " AND name NOT LIKE 'sqlite_%' AND name <> 'w_migrations' LIMIT 1") != null;
  }

  // ponytail: backups are never pruned; add a keep-N setting once a real server's backups/ grows.
  private void backup(Connection c, String module, int before) throws SQLException {
    String failed = "could not back up w.db before " + module + " migration " + before + ", so it did not run: ";
    String base = "w-" + LocalDateTime.now().format(STAMP) + "-" + module.replaceAll("[^A-Za-z0-9_-]", "_")
        + "-before-v" + before;
    Path dir = file.resolveSibling("backups");
    Path target = dir.resolve(base + ".db");
    try {
      Files.createDirectories(dir);
      for (int i = 2; Files.exists(target); i++) {
        target = dir.resolve(base + "-" + i + ".db");
      }
    } catch (IOException e) {
      throw new SQLException(failed + e, e);
    }
    try (Statement s = c.createStatement()) {
      s.executeUpdate("VACUUM INTO '" + target.toString().replace("'", "''") + "'");
    } catch (SQLException e) {
      throw new SQLException(failed + e.getMessage(), e);
    }
    log.info(Messages.plain(Component.translatable("w-kernel.storage.backup", Argument.string("file", target.getFileName().toString()),
        Argument.string("module", module), Argument.numeric("version", before))));
  }

  private static String scalar(Connection c, String sql) throws SQLException {
    try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
      return rs.next() ? rs.getString(1) : null;
    }
  }

  /** Line endings and surrounding whitespace are not edits. */
  static String checksum(String sql) {
    try {
      byte[] bytes = sql.replace("\r\n", "\n").strip().getBytes(StandardCharsets.UTF_8);
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every JVM has SHA-256", e);
    }
  }
}
