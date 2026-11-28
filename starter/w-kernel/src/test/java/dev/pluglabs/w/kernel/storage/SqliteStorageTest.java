package dev.pluglabs.w.kernel.storage;

import static java.util.concurrent.TimeUnit.SECONDS;
import static java.util.stream.Collectors.joining;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqliteStorageTest {

  static final String V1 = "CREATE TABLE economy_accounts (id TEXT PRIMARY KEY, balance INTEGER NOT NULL)";
  static final String V2 = "ALTER TABLE economy_accounts ADD COLUMN frozen INTEGER NOT NULL DEFAULT 0";
  static final String V3 = """
      CREATE TABLE economy_log (
        id INTEGER PRIMARY KEY,
        account TEXT NOT NULL REFERENCES economy_accounts (id),
        amount INTEGER NOT NULL);
      CREATE INDEX economy_log_account ON economy_log (account);
      """;

  @TempDir Path dir;
  private final List<SqliteStorage> opened = new ArrayList<>();

  private SqliteStorage open() {
    SqliteStorage storage = new SqliteStorage(dir.resolve("w.db"), Logger.getLogger("w-test"));
    opened.add(storage);
    return storage;
  }

  @AfterEach
  void closeAll() {
    opened.forEach(SqliteStorage::close);
  }

  static String text(Connection c, String sql) throws SQLException {
    try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
      return rs.next() ? rs.getString(1) : null;
    }
  }

  static int update(Connection c, String sql) throws SQLException {
    try (Statement s = c.createStatement()) {
      return s.executeUpdate(sql);
    }
  }

  static String failure(CompletableFuture<?> future) {
    return assertThrows(CompletionException.class, future::join).getCause().getMessage();
  }

  @Test
  void opensInWalModeWithForeignKeysOn() {
    SqliteStorage storage = open();
    assertEquals("wal", storage.read(c -> text(c, "PRAGMA journal_mode")).join());
    assertEquals("1", storage.read(c -> text(c, "PRAGMA foreign_keys")).join());
    assertEquals("1", storage.read(c -> text(c, "PRAGMA synchronous")).join(), "NORMAL");
    assertEquals("5000", storage.read(c -> text(c, "PRAGMA busy_timeout")).join());
    assertTrue(storage.describe().join().endsWith("wal journal"), storage.describe().join());
  }

  @Test
  void migrationsRunOnceAndInOrder() {
    SqliteStorage storage = open();
    assertEquals(2, storage.migrate("economy", List.of(V1, V2)).join());
    assertEquals(0, storage.migrate("economy", List.of(V1, V2)).join());
    assertEquals(1, storage.migrate("economy", List.of(V1, V2, V3)).join());
    assertEquals("economy_log_account",
        storage.read(c -> text(c, "SELECT name FROM sqlite_master WHERE name = 'economy_log_account'")).join(),
        "every statement of a multi-statement migration runs");
    assertEquals("3", storage.read(c -> text(c, "SELECT count(*) FROM w_migrations WHERE module = 'economy'")).join());
    assertEquals(1, storage.migrate("claims", List.of("CREATE TABLE claims_regions (id INTEGER PRIMARY KEY)")).join(),
        "each module numbers its own migrations");
  }

  @Test
  void aFailedMigrationIsRolledBackAndCanBeFixed() {
    SqliteStorage storage = open();
    storage.migrate("economy", List.of(V1)).join();
    String broken = "CREATE TABLE economy_log (id INTEGER PRIMARY KEY); INSERT INTO economy_nope VALUES (1);";

    String message = failure(storage.migrate("economy", List.of(V1, broken)));
    assertTrue(message.startsWith("economy migration 2 failed and was rolled back: "), message);
    assertNull(storage.read(c -> text(c, "SELECT name FROM sqlite_master WHERE name = 'economy_log'")).join(),
        "the table its first statement made is gone too");
    assertEquals("1", storage.read(c -> text(c, "SELECT max(version) FROM w_migrations")).join());

    assertEquals(1, storage.migrate("economy", List.of(V1, "CREATE TABLE economy_log (id INTEGER PRIMARY KEY)")).join());
  }

  @Test
  void anEditedMigrationIsRefused() {
    SqliteStorage storage = open();
    storage.migrate("economy", List.of(V1, V2, V3)).join();

    String edited = V1.replace("balance INTEGER NOT NULL", "balance INTEGER");
    assertEquals("economy migration 1 changed after it ran on this server; "
        + "ship the change as a new migration instead of editing an old one.",
        failure(storage.migrate("economy", List.of(edited, V2, V3))));

    String windows = "\r\n" + V3.replace("\n", "\r\n") + "  ";
    assertEquals(0, storage.migrate("economy", List.of(V1, V2, windows)).join(),
        "line endings and surrounding whitespace are not edits");
  }

  @Test
  void aDatabaseFromANewerBuildIsRefused() {
    SqliteStorage storage = open();
    storage.migrate("economy", List.of(V1, V2)).join();
    assertEquals("economy data in w.db is at migration 2, but this build of economy only has 1; "
        + "install the newer build again or restore a backup from backups/.",
        failure(storage.migrate("economy", List.of(V1))));
  }

  @Test
  void backsUpBeforeMigratingExistingData() throws Exception {
    SqliteStorage storage = open();
    storage.migrate("economy", List.of(V1)).join();
    assertFalse(Files.exists(dir.resolve("backups")), "a fresh database needs no backup");

    storage.write(c -> update(c, "INSERT INTO economy_accounts VALUES ('alice', 100)")).join();
    storage.migrate("economy", List.of(V1, V2)).join();

    List<Path> backups;
    try (Stream<Path> files = Files.list(dir.resolve("backups"))) {
      backups = files.toList();
    }
    assertEquals(1, backups.size());
    String name = backups.getFirst().getFileName().toString();
    assertTrue(name.matches("w-\\d{8}-\\d{6}-economy-before-v2\\.db"), name);
    try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + backups.getFirst())) {
      assertEquals("100", text(c, "SELECT balance FROM economy_accounts WHERE id = 'alice'"));
      assertNull(text(c, "SELECT name FROM pragma_table_info('economy_accounts') WHERE name = 'frozen'"),
          "the backup is from before migration 2");
    }
  }

  @Test
  void aWriteIsOneTransaction() {
    SqliteStorage storage = open();
    storage.migrate("economy", List.of(V1)).join();

    assertEquals("payment declined", failure(storage.write(c -> {
      update(c, "INSERT INTO economy_accounts VALUES ('alice', 100)");
      throw new IllegalStateException("payment declined");
    })));
    String clash = failure(storage.write(c -> {
      update(c, "INSERT INTO economy_accounts VALUES ('bob', 100)");
      return update(c, "INSERT INTO economy_accounts VALUES ('bob', 50)");
    }));
    assertTrue(clash.contains("UNIQUE constraint failed"), clash);

    assertEquals("0", storage.read(c -> text(c, "SELECT count(*) FROM economy_accounts")).join());
  }

  @Test
  void writesLandInOrderAndNeverBlockReads() throws Exception {
    SqliteStorage storage = open();
    storage.migrate("economy", List.of("CREATE TABLE economy_log (seq INTEGER PRIMARY KEY AUTOINCREMENT, n INTEGER NOT NULL)")).join();
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<Integer> held = storage.write(c -> {
      int rows = update(c, "INSERT INTO economy_log (n) VALUES (-1)");
      started.countDown();
      await(release);
      return rows;
    });
    List<CompletableFuture<Integer>> queued = IntStream.range(0, 200)
        .mapToObj(i -> storage.write(c -> update(c, "INSERT INTO economy_log (n) VALUES (" + i + ")")))
        .toList();

    assertTrue(started.await(5, SECONDS));
    assertEquals("0", storage.read(c -> text(c, "SELECT count(*) FROM economy_log")).get(5, SECONDS),
        "a read sees the last commit while a write holds the lock");

    release.countDown();
    held.join();
    queued.forEach(CompletableFuture::join);
    assertEquals(IntStream.range(-1, 200).mapToObj(String::valueOf).collect(joining(",")),
        storage.read(c -> text(c, "SELECT group_concat(n) FROM (SELECT n FROM economy_log ORDER BY seq)")).join());
  }

  @Test
  void closeFinishesQueuedWritesFirst() {
    SqliteStorage storage = open();
    storage.migrate("economy", List.of(V1)).join();
    for (int i = 0; i < 50; i++) {
      int n = i;
      storage.write(c -> update(c, "INSERT INTO economy_accounts VALUES ('p" + n + "', " + n + ")"));
    }
    storage.close();

    assertEquals("W storage is closed because the W Kernel is disabled", failure(storage.read(c -> 1)));
    assertEquals("50", open().read(c -> text(c, "SELECT count(*) FROM economy_accounts")).join());
  }

  private static void await(CountDownLatch latch) throws SQLException {
    try {
      if (!latch.await(10, SECONDS)) {
        throw new SQLException("test latch timed out");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new SQLException(e);
    }
  }
}
