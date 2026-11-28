package dev.pluglabs.w.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Currency;
import dev.pluglabs.w.api.EconomyService.Result;
import dev.pluglabs.w.api.EconomyService.Status;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService.Entry;
import dev.pluglabs.w.api.LedgerService.Transaction;
import dev.pluglabs.w.api.WStorage;
import dev.pluglabs.w.kernel.journal.Journal;
import dev.pluglabs.w.kernel.storage.SqliteStorage;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LedgerTest {

  static final Instant T0 = Instant.parse("2026-11-19T12:00:00Z");
  static final Plugin MODULE = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[] {Plugin.class},
      (proxy, method, args) -> method.getName().equals("getName") ? "w-economy" : null);
  static final UUID ALEX_ID = UUID.fromString("00000000-0000-0000-0000-00000000a1e5");
  static final UUID STEVE_ID = UUID.fromString("00000000-0000-0000-0000-0000000057e7");
  static final Account ALEX = Account.player(ALEX_ID);
  static final Account STEVE = Account.player(STEVE_ID);
  static final Actor CONSOLE = Actor.system("CONSOLE");

  @TempDir Path dir;
  SqliteStorage storage;
  Journal journal;

  @BeforeEach
  void open() {
    storage = new SqliteStorage(dir.resolve("w.db"), Logger.getLogger("w-test"));
    journal = new Journal(storage, Clock.fixed(T0, ZoneOffset.UTC));
    journal.ready().join();
  }

  @AfterEach
  void close() {
    storage.close();
  }

  Ledger ledger(WStorage on) {
    Ledger ledger = new Ledger(MODULE, on, journal, Clock.fixed(T0, ZoneOffset.UTC),
        uuid -> uuid.equals(ALEX_ID) ? "Alex" : uuid.equals(STEVE_ID) ? "Steve" : null, Logger.getLogger("w-test"));
    ledger.load().join();
    return ledger;
  }

  Result give(Ledger ledger, Account to, long amount) {
    return ledger.transfer(Account.WORLD, to, Ledger.COINS, amount, CONSOLE, "/eco give " + amount);
  }

  <T> T sql(SqlRead<T> read) {
    return storage.read(read::run).join();
  }

  interface SqlRead<T> {
    T run(Connection c) throws SQLException;
  }

  static long scalar(Connection c, String sql) throws SQLException {
    try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  static Map<String, Long> stored(Connection c, String sql) throws SQLException {
    Map<String, Long> out = new HashMap<>();
    try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
      while (rs.next()) {
        if (rs.getLong(2) != 0) {
          out.put(rs.getString(1), rs.getLong(2));
        }
      }
    }
    return out;
  }

  @Test
  void tenThousandRandomTransfersStayBalanced() {
    Ledger ledger = ledger(storage);
    Random random = new Random(19_11_2026L);
    List<Account> accounts = new ArrayList<>(List.of(Account.WORLD, Account.system("shop")));
    for (int i = 0; i < 48; i++) {
      accounts.add(Account.player(new UUID(0, i + 1)));
    }
    Map<String, Long> model = new HashMap<>();
    int ok = 0;
    int refused = 0;
    for (int i = 0; i < 10_000; i++) {
      Account from = accounts.get(random.nextInt(accounts.size()));
      Account to = accounts.get(random.nextInt(accounts.size()));
      if (from.equals(to)) {
        continue;
      }
      long amount = 1 + random.nextInt(i < 500 ? 1_000_000 : 50_000);
      Result r = ledger.transfer(from, to, Ledger.COINS, amount, CONSOLE, "test " + i);
      long fromBefore = model.getOrDefault(from.id(), 0L);
      if (from.player() != null && fromBefore < amount) {
        assertEquals(Status.INSUFFICIENT_FUNDS, r.status(), "transfer " + i);
        refused++;
        continue;
      }
      assertEquals(Status.OK, r.status(), "transfer " + i);
      model.merge(from.id(), -amount, Long::sum);
      model.merge(to.id(), amount, Long::sum);
      ok++;
    }
    assertTrue(ok > 5_000 && refused > 100, ok + " ok, " + refused + " refused: the mix should test both");
    ledger.flush().join();

    long memorySum = 0;
    for (Account a : accounts) {
      assertEquals(model.getOrDefault(a.id(), 0L), ledger.balance(a, Ledger.COINS), a.id());
      assertTrue(a.player() == null || ledger.balance(a, Ledger.COINS) >= 0, a.id() + " went negative");
      memorySum += ledger.balance(a, Ledger.COINS);
    }
    assertEquals(0, memorySum);

    model.values().removeIf(v -> v == 0);
    int transfers = ok;
    sql(c -> {
      assertEquals(0, scalar(c, "SELECT SUM(balance) FROM economy_balances"));
      assertEquals(model, stored(c, "SELECT account, balance FROM economy_balances"));
      assertEquals(model, stored(c, "SELECT account, SUM(delta) FROM (SELECT to_account AS account, amount AS delta FROM"
          + " economy_transactions UNION ALL SELECT from_account, -amount FROM economy_transactions) GROUP BY account"),
          "stored balances equal a replay of the stored transfers");
      assertEquals(transfers, scalar(c, "SELECT COUNT(*) FROM economy_transactions"));
      assertEquals(transfers, scalar(c, "SELECT COUNT(*) FROM w_journal WHERE type = 'economy.transfer'"));
      return null;
    });

    Ledger reloaded = ledger(storage);
    for (Account a : accounts) {
      assertEquals(ledger.balance(a, Ledger.COINS), reloaded.balance(a, Ledger.COINS), a.id());
    }
    assertEquals(transfers + 1, give(reloaded, ALEX, 1).id(), "ids continue after a restart");
  }

  @Test
  void playersNeverGoBelowZeroAndBadTransfersAreRefused() {
    Ledger ledger = ledger(storage);
    assertEquals(new Result(Status.OK, 1, -500, 500), give(ledger, ALEX, 500), "the world may go below zero");

    Result tooMuch = ledger.transfer(ALEX, STEVE, Ledger.COINS, 501, new Actor(ALEX_ID, "Alex"), "/pay Steve 5.01");
    assertEquals(new Result(Status.INSUFFICIENT_FUNDS, 0, 500, 0), tooMuch);
    assertEquals(500, ledger.balance(ALEX, Ledger.COINS));

    give(ledger, STEVE, Long.MAX_VALUE - 1_000);
    assertEquals(Status.TOO_LARGE, give(ledger, STEVE, 2_000).status());

    assertThrows(IllegalArgumentException.class, () -> give(ledger, ALEX, 0));
    assertThrows(IllegalArgumentException.class, () -> ledger.transfer(ALEX, ALEX, Ledger.COINS, 1, CONSOLE, "self"));
    assertThrows(IllegalArgumentException.class, () -> ledger.transfer(ALEX, STEVE, Ledger.COINS, 1, CONSOLE, " "));
    assertThrows(IllegalArgumentException.class, () -> new Account("player:not-a-uuid"));
    assertThrows(IllegalArgumentException.class, () -> Account.system("Has Spaces"));
  }

  @Test
  void transfersAreAppendOnlyAndJournalled() {
    Ledger ledger = ledger(storage);
    give(ledger, ALEX, 1_000);
    long paid = ledger.transfer(ALEX, STEVE, Ledger.COINS, 250, new Actor(ALEX_ID, "Alex"), "/pay Steve 2.50").id();
    ledger.flush().join();

    List<Transaction> history = ledger.history(ALEX, 10).join();
    assertEquals(List.of(paid, 1L), history.stream().map(Transaction::id).toList(), "newest first, both directions");
    assertEquals(new Transaction(paid, T0, ALEX, STEVE, "coins", 250, new Actor(ALEX_ID, "Alex"), "/pay Steve 2.50"),
        history.getFirst());
    assertEquals(1, ledger.history(STEVE, 10).join().size());

    Entry pay = journal.recent("economy", STEVE_ID, 10).join().getFirst();
    assertEquals(new Actor(ALEX_ID, "Alex"), pay.event().actor());
    assertEquals(new Actor(STEVE_ID, "Steve"), pay.event().subject());
    assertEquals("{\"coins\":{\"player:" + ALEX_ID + "\":1000,\"player:" + STEVE_ID + "\":0}}", pay.event().before());
    assertEquals("{\"coins\":{\"player:" + ALEX_ID + "\":750,\"player:" + STEVE_ID + "\":250}}", pay.event().after());
    Entry minted = journal.recent("economy.transfer", ALEX_ID, 10).join().getLast();
    assertEquals(new Actor(ALEX_ID, "Alex"), minted.event().subject(), "the console gave Alex money");

    for (String change : List.of("UPDATE economy_transactions SET amount = 1", "DELETE FROM economy_transactions")) {
      Throwable e = assertThrows(Exception.class, () -> storage.write(c -> {
        try (Statement s = c.createStatement()) {
          return s.executeUpdate(change);
        }
      }).join());
      assertTrue(String.valueOf(e.getCause().getMessage()).contains("W Economy transfers"), change + ": " + e);
    }
  }

  @Test
  void aFailedWriteKeepsItsTransfersForTheNextOne() {
    AtomicBoolean failNext = new AtomicBoolean();
    WStorage flaky = new WStorage() {
      public CompletableFuture<Integer> migrate(String module, List<String> migrations) {
        return storage.migrate(module, migrations);
      }

      public <T> CompletableFuture<T> read(SqlWork<T> work) {
        return storage.read(work);
      }

      public <T> CompletableFuture<T> write(SqlWork<T> work) {
        return storage.write(c -> {
          T result = work.run(c);
          if (failNext.getAndSet(false)) {
            throw new SQLException("disk full");
          }
          return result;
        });
      }
    };
    Ledger ledger = ledger(flaky);
    give(ledger, ALEX, 100);
    ledger.flush().join();
    failNext.set(true);
    give(ledger, ALEX, 20);
    ledger.flush().join();
    assertFalse(failNext.get(), "the write queued by that transfer failed, and this flush saved it");
    give(ledger, ALEX, 3);
    ledger.flush().join();

    assertEquals(123, ledger.balance(ALEX, Ledger.COINS));
    sql(c -> {
      assertEquals(123, scalar(c, "SELECT balance FROM economy_balances WHERE account = 'player:" + ALEX_ID + "'"));
      assertEquals(3, scalar(c, "SELECT COUNT(*) FROM economy_transactions"));
      assertEquals(3, scalar(c, "SELECT COUNT(*) FROM w_journal"), "the rolled-back journal event is written once");
      return null;
    });
  }

  static Currency coins(int decimals) {
    return new Currency("coins", decimals, "coin", "coins");
  }

  static Logger capture(List<String> into) {
    Logger log = Logger.getAnonymousLogger();
    log.setUseParentHandlers(false);
    log.addHandler(new Handler() {
      @Override
      public void publish(LogRecord r) {
        into.add(r.getMessage());
      }

      @Override
      public void flush() {}

      @Override
      public void close() {}
    });
    return log;
  }

  @Test
  void theFirstTransferFixesTheDecimals() {
    List<String> warnings = new ArrayList<>();
    AtomicReference<Currency> config = new AtomicReference<>(coins(3));
    Ledger first = new Ledger(MODULE, storage, journal, Clock.fixed(T0, ZoneOffset.UTC), uuid -> null, capture(warnings), config::get);
    first.load().join();
    assertEquals(3, first.currency().decimals(), "nothing has moved, so config.yml decides");
    config.set(coins(0));
    assertEquals(0, first.currency().decimals());
    give(first, ALEX, 5);
    first.flush().join();
    assertEquals(0L, (long) this.<Long>sql(c -> scalar(c, "SELECT decimals FROM economy_currencies WHERE id = 'coins'")));

    config.set(coins(2));
    assertEquals(0, first.currency().decimals(), "money has moved in whole coins");
    assertEquals("5 coins", first.currency().format(first.balance(ALEX, first.currency())));
    first.currency();
    assertEquals(1, warnings.size(), "once per value: " + warnings);
    assertTrue(warnings.getFirst().contains("is 2, but balances have been stored with 0 decimals"), warnings.getFirst());

    Ledger restarted = new Ledger(MODULE, storage, journal, Clock.fixed(T0, ZoneOffset.UTC), uuid -> null, capture(warnings), config::get);
    restarted.load().join();
    assertEquals(0, restarted.currency().decimals(), "read back from w.db");
    assertEquals(5, restarted.balance(ALEX, restarted.currency()));
    assertEquals(2, warnings.size(), "a restart warns again: " + warnings);

    for (String change : List.of("UPDATE economy_currencies SET decimals = 2", "DELETE FROM economy_currencies")) {
      Throwable e = assertThrows(Exception.class, () -> storage.write(c -> {
        try (Statement st = c.createStatement()) {
          return st.executeUpdate(change);
        }
      }).join());
      assertTrue(String.valueOf(e.getCause().getMessage()).contains("decimals never change"), change + ": " + e);
    }
  }

  @Test
  void moneyFromBeforeTheDecimalsTableStaysInHundredths() {
    storage.migrate("w-economy", Ledger.MIGRATIONS.subList(0, 1)).join();
    storage.write(c -> {
      try (Statement st = c.createStatement()) {
        return st.executeUpdate("INSERT INTO economy_transactions VALUES"
            + " (1, 0, 'coins', 'system:world', 'player:" + ALEX_ID + "', 1250, 'CONSOLE', NULL, '/eco give Alex 12.50')");
      }
    }).join();
    Ledger ledger = new Ledger(MODULE, storage, journal, Clock.fixed(T0, ZoneOffset.UTC), uuid -> null, Logger.getLogger("w-test"),
        () -> coins(0));
    ledger.load().join();
    assertEquals(2, ledger.currency().decimals());
    assertEquals("12.50 coins", ledger.currency().format(ledger.balance(ALEX, ledger.currency())));

    Throwable e = assertThrows(Exception.class, () -> storage.write(c -> {
      try (Statement st = c.createStatement()) {
        return st.executeUpdate("INSERT INTO economy_transactions VALUES"
            + " (2, 0, 'gems', 'system:world', 'player:" + ALEX_ID + "', 1, 'CONSOLE', NULL, 'test')");
      }
    }).join());
    assertTrue(String.valueOf(e.getCause().getMessage()).contains("decimals before its first transfer"), e.toString());
  }
}
