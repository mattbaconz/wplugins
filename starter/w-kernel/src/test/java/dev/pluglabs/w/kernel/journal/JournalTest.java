package dev.pluglabs.w.kernel.journal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService.Entry;
import dev.pluglabs.w.kernel.storage.SqliteStorage;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JournalTest {

  static final Instant T0 = Instant.parse("2026-11-19T12:00:00Z");
  static final Actor ALEX = new Actor(UUID.fromString("00000000-0000-0000-0000-00000000a1e5"), "Alex");
  static final Actor STEVE = new Actor(UUID.fromString("00000000-0000-0000-0000-0000000057e7"), "Steve");

  @TempDir Path dir;
  private final List<SqliteStorage> opened = new ArrayList<>();

  private SqliteStorage storage() {
    if (opened.isEmpty()) {
      opened.add(new SqliteStorage(dir.resolve("w.db"), Logger.getLogger("w-test")));
    }
    return opened.getFirst();
  }

  private Journal journal(Instant now) {
    Journal journal = new Journal(storage(), Clock.fixed(now, ZoneOffset.UTC));
    journal.ready().join();
    return journal;
  }

  @AfterEach
  void close() {
    opened.forEach(SqliteStorage::close);
  }

  static JournalEvent pay(Actor from, Actor to, int amount) {
    return new JournalEvent("economy.transfer", from, to, "/pay " + to.name() + " " + amount,
        "{\"balance\": 100}", "{\"balance\":" + (100 - amount) + "}");
  }

  static String failure(CompletableFuture<?> future) {
    return assertThrows(CompletionException.class, future::join).getCause().getMessage();
  }

  @Test
  void recordsEveryFieldAndReadsNewestFirst() {
    Journal journal = journal(T0);
    long first = journal.record("w-economy", pay(ALEX, STEVE, 5)).join();
    long second = journal.record("w-kernel", new JournalEvent("kernel.reload", Actor.system("CONSOLE"), null, "/w reload", null, null)).join();
    assertTrue(second > first);

    List<Entry> recent = journal.recent(null, null, 10).join();
    assertEquals(List.of(second, first), recent.stream().map(Entry::id).toList());
    Entry transfer = recent.get(1);
    assertEquals(T0, transfer.at());
    assertEquals("w-economy", transfer.module());
    assertEquals(new JournalEvent("economy.transfer", ALEX, STEVE, "/pay Steve 5", "{\"balance\":100}", "{\"balance\":95}"),
        transfer.event(), "the state is stored as compact JSON");
    assertEquals(new Actor(null, "CONSOLE"), recent.getFirst().event().actor());
    assertEquals(1, journal.recent(null, null, 1).join().size());
  }

  @Test
  void filtersByTypeAndItsChildrenAndByPlayer() {
    Journal journal = journal(T0);
    journal.record("w-economy", pay(ALEX, STEVE, 5)).join();
    journal.record("w-economy", new JournalEvent("economy.mint", Actor.system("w-economy"), STEVE, "daily reward", null, "{\"balance\":10}")).join();
    journal.record("w-claims", new JournalEvent("claim.create", ALEX, null, "claim tool", null, "{\"area\":64}")).join();
    journal.record("other", new JournalEvent("economyx.thing", ALEX, null, "test", null, null)).join();

    assertEquals(List.of("economy.mint", "economy.transfer"), types(journal.recent("economy", null, 10)));
    assertEquals(List.of("economy.transfer"), types(journal.recent("economy.transfer", null, 10)));
    assertEquals(List.of("economy.mint", "economy.transfer"), types(journal.recent(null, STEVE.uuid(), 10)),
        "a player matches as the actor or the subject");
    assertEquals(List.of("economyx.thing", "claim.create", "economy.transfer"), types(journal.recent(null, ALEX.uuid(), 10)));
    assertEquals(List.of("claim.create"), types(journal.recent("claim", ALEX.uuid(), 10)));
    assertEquals(List.of(), types(journal.recent("claim", STEVE.uuid(), 10)));
  }

  static List<String> types(CompletableFuture<List<Entry>> entries) {
    return entries.join().stream().map(e -> e.event().type()).toList();
  }

  @Test
  void eventsCannotBeChanged() {
    Journal journal = journal(T0);
    journal.record("w-economy", pay(ALEX, STEVE, 5)).join();
    String message = failure(storage().write(c -> {
      try (Statement s = c.createStatement()) {
        return s.executeUpdate("UPDATE w_journal SET state_after = '{\"balance\":1000}'");
      }
    }));
    assertTrue(message.contains("the W journal is append-only; record a new event instead"), message);
    assertEquals("{\"balance\":95}", journal.recent(null, null, 1).join().getFirst().event().after());
  }

  @Test
  void badEventsAreRefusedAtOnce() {
    Journal journal = journal(T0);
    assertEquals("journal event type \"Economy Transfer\" must be lowercase dotted words, like economy.transfer",
        assertThrows(IllegalArgumentException.class,
            () -> new JournalEvent("Economy Transfer", ALEX, null, "/pay", null, null)).getMessage());
    assertEquals("journal event type \"transfer\" must be lowercase dotted words, like economy.transfer",
        assertThrows(IllegalArgumentException.class, () -> new JournalEvent("transfer", ALEX, null, "/pay", null, null)).getMessage());
    assertEquals("economy.transfer needs a cause, such as the command line",
        assertThrows(IllegalArgumentException.class, () -> new JournalEvent("economy.transfer", ALEX, null, " ", null, null)).getMessage());
    assertThrows(IllegalArgumentException.class, () -> new JournalEvent("economy.transfer", null, null, "/pay", null, null));

    for (String bad : List.of("[1, 2]", "5", "{balance: 5}", "{'balance': 5}", "{\"balance\": 5} trailing", "", "not json")) {
      IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
          () -> journal.record("w-economy", new JournalEvent("economy.transfer", ALEX, null, "/pay", bad, null)), bad);
      assertTrue(e.getMessage().startsWith("economy.transfer before state must be a JSON object, like {\"balance\":5}, got: "),
          e.getMessage());
    }
    assertThrows(IllegalArgumentException.class, () -> journal.recent("economy.*", null, 10));
    assertThrows(IllegalArgumentException.class, () -> journal.recent(null, null, 1001));
    assertEquals(List.of(), journal.recent(null, null, 10).join(), "nothing bad was written");
  }

  @Test
  void anEventInsideAWriteCommitsAndRollsBackWithIt() throws Exception {
    Journal journal = journal(T0);
    storage().migrate("economy", List.of("CREATE TABLE economy_accounts (id TEXT PRIMARY KEY, balance INTEGER NOT NULL)")).join();

    String declined = failure(storage().write(c -> {
      try (Statement s = c.createStatement()) {
        s.executeUpdate("INSERT INTO economy_accounts VALUES ('alex', 95)");
      }
      journal.record(c, "w-economy", pay(ALEX, STEVE, 5));
      throw new SQLException("payment declined");
    }));
    assertEquals("payment declined", declined);
    assertEquals(List.of(), journal.recent(null, null, 10).join(), "the event rolled back with the payment");

    long id = storage().write(c -> journal.record(c, "w-economy", pay(ALEX, STEVE, 5))).join();
    assertEquals(id, journal.recent(null, null, 10).join().getFirst().id());

    String outside = failure(storage().read(c -> journal.record(c, "w-economy", pay(ALEX, STEVE, 5))));
    assertEquals("record(connection, ...) belongs inside WStorage.write", outside);
  }

  @Test
  void pruneDeletesOnlyOldEventsInBatchesAndIdsAreNeverReused() {
    Journal old = journal(T0);
    int many = Journal.PRUNE_BATCH * 2 + 1;
    storage().write(c -> {
      for (int i = 0; i < many; i++) {
        old.record(c, "w-economy", pay(ALEX, STEVE, 1));
      }
      return null;
    }).join();
    Journal later = journal(T0.plus(Duration.ofDays(30)));
    long kept = later.record("w-economy", pay(STEVE, ALEX, 2)).join();

    assertEquals(0, later.prune(Duration.ofDays(31)).join(), "nothing is older than 31 days");
    assertEquals(many, later.prune(Duration.ofDays(29)).join(), "every old event goes, across several batches");
    assertEquals(List.of(kept), later.recent(null, null, 1000).join().stream().map(Entry::id).toList());

    assertEquals(1, journal(T0.plus(Duration.ofDays(60))).prune(Duration.ofDays(1)).join());
    assertTrue(later.record("w-economy", pay(ALEX, STEVE, 3)).join() > kept, "an emptied journal never reuses an id");
  }
}
