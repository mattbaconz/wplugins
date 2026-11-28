package dev.pluglabs.w.economy;

import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.LedgerService;
import dev.pluglabs.w.api.WStorage;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.plugin.Plugin;

/**
 * {@link EconomyService} and {@link LedgerService} on two {@link WStorage} tables. Balances live in
 * memory, so a transfer is decided at once on any thread; each one is queued and written later,
 * with whatever else queued meanwhile, in one transaction with its journal event. In the database
 * {@code economy_transactions} is append-only and a trigger posts every transfer to {@code
 * economy_balances}, so stored balances can only change through a stored transfer.
 */
public final class Ledger implements EconomyService, LedgerService {

  static final List<String> MIGRATIONS = List.of("""
      CREATE TABLE economy_transactions (
        id INTEGER PRIMARY KEY,
        at INTEGER NOT NULL,
        currency TEXT NOT NULL,
        from_account TEXT NOT NULL,
        to_account TEXT NOT NULL,
        amount INTEGER NOT NULL CHECK (amount > 0),
        actor TEXT NOT NULL,
        actor_uuid TEXT,
        cause TEXT NOT NULL,
        CHECK (from_account <> to_account));
      CREATE INDEX economy_transactions_from ON economy_transactions (from_account, id);
      CREATE INDEX economy_transactions_to ON economy_transactions (to_account, id);
      CREATE TABLE economy_balances (
        account TEXT NOT NULL,
        currency TEXT NOT NULL,
        balance INTEGER NOT NULL,
        PRIMARY KEY (account, currency)) WITHOUT ROWID;
      CREATE TRIGGER economy_transactions_post AFTER INSERT ON economy_transactions
      BEGIN
        INSERT INTO economy_balances VALUES (NEW.from_account, NEW.currency, -NEW.amount)
          ON CONFLICT (account, currency) DO UPDATE SET balance = balance + excluded.balance;
        INSERT INTO economy_balances VALUES (NEW.to_account, NEW.currency, NEW.amount)
          ON CONFLICT (account, currency) DO UPDATE SET balance = balance + excluded.balance;
      END;
      CREATE TRIGGER economy_transactions_no_update BEFORE UPDATE ON economy_transactions
      BEGIN
        SELECT RAISE(ABORT, 'W Economy transfers never change; make a new transfer instead');
      END;
      CREATE TRIGGER economy_transactions_no_delete BEFORE DELETE ON economy_transactions
      BEGIN
        SELECT RAISE(ABORT, 'W Economy transfers are never deleted; make a new transfer instead');
      END;
      """, """
      CREATE TABLE economy_currencies (
        id TEXT PRIMARY KEY,
        decimals INTEGER NOT NULL CHECK (decimals BETWEEN 0 AND 4)) WITHOUT ROWID;
      -- Money moved before this table existed was stored in hundredths.
      INSERT INTO economy_currencies SELECT DISTINCT currency, 2 FROM economy_transactions;
      CREATE TRIGGER economy_transactions_currency BEFORE INSERT ON economy_transactions
      WHEN NOT EXISTS (SELECT 1 FROM economy_currencies WHERE id = NEW.currency)
      BEGIN
        SELECT RAISE(ABORT, 'W Economy stores a currency''s decimals before its first transfer');
      END;
      CREATE TRIGGER economy_currencies_no_update BEFORE UPDATE ON economy_currencies
      BEGIN
        SELECT RAISE(ABORT, 'A currency''s decimals never change once money has moved: every balance is stored in them');
      END;
      CREATE TRIGGER economy_currencies_no_delete BEFORE DELETE ON economy_currencies
      BEGIN
        SELECT RAISE(ABORT, 'A currency''s decimals never change once money has moved: every balance is stored in them');
      END;
      """);

  /** The one currency. {@code config.yml} renames it and sets its decimals until money first moves; its id is fixed. */
  static final Currency COINS = new Currency("coins", 2, "coin", "coins");

  private record Key(String account, String currency) {}

  /** A decided transfer waiting to be written, with the balances it changed. */
  private record Pending(Transaction tx, long fromBefore, long toBefore) {}

  private final String moduleName;
  private final WStorage storage;
  private final JournalService journal;
  private final Clock clock;
  private final Function<UUID, String> names;
  private final Logger log;
  private final Supplier<Currency> currency;
  private final Map<Key, Long> balances = new ConcurrentHashMap<>();

  // ponytail: one lock for every transfer; stripe it per account if a server ever needs more than ~1M transfers a second.
  private final Object lock = new Object();
  private List<Pending> pending = new ArrayList<>();
  private boolean flushQueued;
  private long nextId;
  private volatile boolean loaded;
  /** The decimals {@code w.db} holds balances in, fixed by the first transfer; -1 until then. */
  private volatile int decimals = -1;
  /** The config decimals last warned about, so a mismatch is logged once per value. */
  private volatile int warnedFor = -1;

  /**
   * @param names a player's last known name, or null; called on a storage thread
   */
  public Ledger(Plugin module, WStorage storage, JournalService journal, Clock clock, Function<UUID, String> names, Logger log) {
    this(module.getName(), storage, journal, clock, names, log, () -> COINS);
  }

  /** @param currency {@link #COINS} with the names and pattern from the live config */
  public Ledger(Plugin module, WStorage storage, JournalService journal, Clock clock, Function<UUID, String> names, Logger log,
      Supplier<Currency> currency) {
    this(module.getName(), storage, journal, clock, names, log, currency);
  }

  /** @param moduleName the module name recorded in the journal (e.g. {@code w-economy}) */
  public Ledger(String moduleName, WStorage storage, JournalService journal, Clock clock, Function<UUID, String> names, Logger log,
      Supplier<Currency> currency) {
    this.currency = currency;
    this.moduleName = moduleName;
    this.storage = storage;
    this.journal = journal;
    this.clock = clock;
    this.names = names;
    this.log = log;
  }

  /** Creates or updates the tables and reads every balance. Transfers fail until it completes. */
  public CompletableFuture<Void> load() {
    return storage.migrate("w-economy", MIGRATIONS).thenCompose(ran -> storage.read(c -> {
      Map<String, Long> sums = new HashMap<>();
      try (PreparedStatement ps = c.prepareStatement("SELECT account, currency, balance FROM economy_balances");
           ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          balances.put(new Key(rs.getString(1), rs.getString(2)), rs.getLong(3));
          sums.merge(rs.getString(2), rs.getLong(3), Long::sum);
        }
      }
      sums.forEach((currency, sum) -> {
        if (sum != 0) {
          log.severe("The " + currency + " balances in w.db add up to " + sum + " instead of 0, so money was added or"
              + " removed outside W Economy. Restore the last backup from plugins/w-kernel/backups/ if this is unexpected.");
        }
      });
      try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(id), 0) FROM economy_transactions");
           ResultSet rs = ps.executeQuery()) {
        rs.next();
        synchronized (lock) {
          nextId = rs.getLong(1) + 1;
        }
      }
      try (PreparedStatement ps = c.prepareStatement("SELECT decimals FROM economy_currencies WHERE id = ?")) {
        ps.setString(1, COINS.id());
        try (ResultSet rs = ps.executeQuery()) {
          decimals = rs.next() ? rs.getInt(1) : -1;
        }
      }
      loaded = true;
      currency(); // warns now if config.yml asks for other decimals
      return null;
    }));
  }

  /**
   * The currency as {@code config.yml} names it. Its decimals are the config's until money first
   * moves, then the ones {@code w.db} holds balances in: changing them would rescale every balance.
   */
  @Override
  public Currency currency() {
    Currency live = currency.get();
    int stored = decimals;
    if (stored < 0 || live.decimals() == stored) {
      if (warnedFor != -1) {
        warnedFor = -1;
      }
      return live;
    }
    if (warnedFor != live.decimals()) {
      warnedFor = live.decimals();
      log.warning("currency.decimals in plugins/w-economy/config.yml is " + live.decimals() + ", but balances have been"
          + " stored with " + stored + " decimals since money first moved, so W Economy keeps " + stored + ". Changing it"
          + " would rescale every balance. Set it back to " + stored + " to clear this warning.");
    }
    return new Currency(live.id(), stored, live.singular(), live.plural(), live.pattern(), live.thousands());
  }

  @Override
  public List<Currency> currencies() {
    return List.of(currency());
  }

  @Override
  public Optional<Currency> currency(String id) {
    return currencies().stream().filter(c -> c.id().equals(id)).findFirst();
  }

  @Override
  public long balance(Account account, Currency currency) {
    return balances.getOrDefault(new Key(account.id(), currency.id()), 0L);
  }

  /** Players with money in {@code currency}, richest first; ties go to the lower UUID so pages stay stable. */
  List<Map.Entry<UUID, Long>> top(Currency currency) {
    // ponytail: sorts every balance per call; keep a sorted index if /baltop shows up in spark on big servers.
    return balances.entrySet().stream()
        .filter(e -> e.getKey().currency().equals(currency.id()) && e.getValue() > 0 && e.getKey().account().startsWith("player:"))
        .map(e -> Map.entry(new Account(e.getKey().account()).player(), e.getValue()))
        .sorted(Map.Entry.<UUID, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
        .toList();
  }

  @Override
  public Result transfer(Account from, Account to, Currency currency, long amount, Actor actor, String cause) {
    if (amount <= 0) {
      throw new IllegalArgumentException("transfer amount must be positive, got " + amount);
    }
    if (from.equals(to)) {
      throw new IllegalArgumentException("transfer from " + from.id() + " to itself");
    }
    // By id: a Currency from before a /w reload has the old names but is the same money.
    if (currency(currency.id()).isEmpty()) {
      throw new IllegalArgumentException("unknown currency " + currency.id());
    }
    if (actor == null || cause == null || cause.isBlank()) {
      throw new IllegalArgumentException("a transfer needs an actor and a cause, such as the command line");
    }
    if (!loaded) {
      throw new IllegalStateException("W Economy is still loading balances");
    }
    Key fromKey = new Key(from.id(), currency.id());
    Key toKey = new Key(to.id(), currency.id());
    synchronized (lock) {
      long fromBefore = balances.getOrDefault(fromKey, 0L);
      long toBefore = balances.getOrDefault(toKey, 0L);
      if (from.player() != null && fromBefore < amount) {
        return new Result(Status.INSUFFICIENT_FUNDS, 0, fromBefore, toBefore);
      }
      long fromAfter;
      long toAfter;
      try {
        fromAfter = Math.subtractExact(fromBefore, amount);
        toAfter = Math.addExact(toBefore, amount);
      } catch (ArithmeticException e) {
        return new Result(Status.TOO_LARGE, 0, fromBefore, toBefore);
      }
      if (decimals < 0) {
        decimals = this.currency.get().decimals();
      }
      long id = nextId++;
      balances.put(fromKey, fromAfter);
      balances.put(toKey, toAfter);
      pending.add(new Pending(new Transaction(id, clock.instant(), from, to, currency.id(), amount, actor, cause),
          fromBefore, toBefore));
      if (!flushQueued) {
        flushQueued = true;
        submitFlush();
      }
      return new Result(Status.OK, id, fromAfter, toAfter);
    }
  }

  /**
   * Sets a player's balance by moving the difference from or to {@link Account#WORLD}, decided under
   * the same lock as every transfer. When the balance already matches, nothing is recorded and the
   * result's id is 0.
   */
  /** Gives {@code amount} to a player W has never moved money for. Null when it has, or when the amount is 0. */
  Result welcome(UUID player, long amount) {
    Account account = Account.player(player);
    synchronized (lock) {
      if (amount <= 0 || balances.containsKey(new Key(account.id(), COINS.id()))) {
        return null;
      }
      return transfer(Account.WORLD, account, COINS, amount, Actor.system(moduleName), "starting balance");
    }
  }

  Result set(Account player, Currency currency, long target, Actor actor, String cause) {
    if (player.player() == null || target < 0) {
      throw new IllegalArgumentException("set needs a player account and a balance of at least 0");
    }
    synchronized (lock) {
      long change = target - balance(player, currency);
      if (change == 0) {
        return new Result(Status.OK, 0, balance(Account.WORLD, currency), target);
      }
      return change > 0
          ? transfer(Account.WORLD, player, currency, change, actor, cause)
          : transfer(player, Account.WORLD, currency, -change, actor, cause);
    }
  }

  @Override
  public CompletableFuture<Void> flush() {
    return submitFlush();
  }

  /**
   * Queues a write that takes everything pending when it runs. Writes run in submission order, so
   * this one finishes after every transfer decided before the call. A failed write puts its
   * transfers back for the next one; their order doesn't matter, as each only adds to balances.
   */
  private CompletableFuture<Void> submitFlush() {
    AtomicReference<List<Pending>> taken = new AtomicReference<>(List.of());
    CompletableFuture<Void> done = storage.write(c -> {
      List<Pending> batch;
      int scale;
      synchronized (lock) {
        batch = pending;
        pending = new ArrayList<>();
        flushQueued = false;
        scale = decimals;
      }
      taken.set(batch);
      insert(c, batch, scale);
      return null;
    });
    return done.whenComplete((v, error) -> {
      List<Pending> batch = taken.getAndSet(List.of());
      if (error != null && !batch.isEmpty()) {
        synchronized (lock) {
          batch.addAll(pending);
          pending = batch;
        }
        log.log(Level.SEVERE, batch.size() + " transfers are not saved yet; they stay in memory and are retried with the"
            + " next transfer or shutdown", error);
      }
    });
  }

  private void insert(Connection c, List<Pending> batch, int scale) throws SQLException {
    if (batch.isEmpty()) {
      return;
    }
    try (PreparedStatement ps = c.prepareStatement("INSERT OR IGNORE INTO economy_currencies VALUES (?, ?)")) {
      ps.setString(1, COINS.id());
      ps.setInt(2, scale);
      ps.executeUpdate();
    }
    try (PreparedStatement ps = c.prepareStatement("INSERT INTO economy_transactions"
        + " (id, at, currency, from_account, to_account, amount, actor, actor_uuid, cause) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
      for (Pending p : batch) {
        Transaction t = p.tx();
        ps.setLong(1, t.id());
        ps.setLong(2, t.at().toEpochMilli());
        ps.setString(3, t.currency());
        ps.setString(4, t.from().id());
        ps.setString(5, t.to().id());
        ps.setLong(6, t.amount());
        ps.setString(7, t.actor().name());
        ps.setString(8, t.actor().uuid() == null ? null : t.actor().uuid().toString());
        ps.setString(9, t.cause());
        ps.addBatch();
      }
      ps.executeBatch();
    }
    for (Pending p : batch) {
      journal.record(c, moduleName, event(p));
    }
  }

  /** The transfer's journal event: the balances it changed, by currency then account. */
  private JournalEvent event(Pending p) {
    Transaction t = p.tx();
    String before = "{\"%s\":{\"%s\":%d,\"%s\":%d}}".formatted(t.currency(), t.from().id(), p.fromBefore(), t.to().id(), p.toBefore());
    String after = "{\"%s\":{\"%s\":%d,\"%s\":%d}}".formatted(t.currency(), t.from().id(), p.fromBefore() - t.amount(),
        t.to().id(), p.toBefore() + t.amount());
    return new JournalEvent("economy.transfer", t.actor(), subject(t), t.cause(), before, after);
  }

  /** The player on the other side from the actor, preferring the receiver, so a player's history finds both. */
  private Actor subject(Transaction t) {
    for (Account account : List.of(t.to(), t.from())) {
      UUID player = account.player();
      if (player != null && !player.equals(t.actor().uuid())) {
        String name = names.apply(player);
        return new Actor(player, name == null ? player.toString() : name);
      }
    }
    return null;
  }

  @Override
  public CompletableFuture<List<Transaction>> history(Account account, int limit) {
    if (limit < 1 || limit > 1000) {
      throw new IllegalArgumentException("limit must be between 1 and 1000, got " + limit);
    }
    return storage.read(c -> {
      try (PreparedStatement ps = c.prepareStatement("SELECT id, at, currency, from_account, to_account, amount, actor,"
          + " actor_uuid, cause FROM economy_transactions WHERE from_account = ? OR to_account = ? ORDER BY id DESC LIMIT ?")) {
        ps.setString(1, account.id());
        ps.setString(2, account.id());
        ps.setInt(3, limit);
        List<Transaction> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
          while (rs.next()) {
            String uuid = rs.getString("actor_uuid");
            out.add(new Transaction(rs.getLong("id"), Instant.ofEpochMilli(rs.getLong("at")),
                new Account(rs.getString("from_account")), new Account(rs.getString("to_account")),
                rs.getString("currency"), rs.getLong("amount"),
                new Actor(uuid == null ? null : UUID.fromString(uuid), rs.getString("actor")), rs.getString("cause")));
          }
        }
        return out;
      }
    });
  }
}
