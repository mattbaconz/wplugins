package dev.pluglabs.w.rewards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.WScheduler;
import dev.pluglabs.w.api.WStorage;
import dev.pluglabs.w.economy.Ledger;
import dev.pluglabs.w.kernel.journal.Journal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * Plays hundreds of random games in which the database, the player's file and the scheduler each lag
 * behind the server, and which crash, stop or lose the player between any two steps. Every reward is
 * one diamond, one coin, one key for another crate and one command, so at the end each used key must
 * have made exactly one of each.
 */
class GrantsCrashTest {

  private static final int KEYS = 12;

  /** A database whose writes are committed one by one, when the test says so. A crash loses the rest. */
  private static final class Disk implements WStorage {
    final Connection c;
    final Deque<Runnable> writes = new ArrayDeque<>();
    final Set<String> migrated = new HashSet<>();

    Disk() throws SQLException {
      c = DriverManager.getConnection("jdbc:sqlite::memory:");
      c.setAutoCommit(false);
    }

    @Override
    public CompletableFuture<Integer> migrate(String module, List<String> migrations) {
      if (!migrated.add(module)) return CompletableFuture.completedFuture(0);
      return now(c -> {
        try (Statement s = c.createStatement()) {
          for (String sql : migrations) s.executeUpdate(sql);
        }
        return migrations.size();
      });
    }

    @Override
    public <T> CompletableFuture<T> read(SqlWork<T> work) {
      return now(work);
    }

    @Override
    public <T> CompletableFuture<T> write(SqlWork<T> work) {
      CompletableFuture<T> done = new CompletableFuture<>();
      writes.add(() -> now(work).whenComplete((v, e) -> {
        if (e == null) done.complete(v);
        else done.completeExceptionally(e);
      }));
      return done;
    }

    private <T> CompletableFuture<T> now(SqlWork<T> work) {
      try {
        T value = work.run(c);
        c.commit();
        return CompletableFuture.completedFuture(value);
      } catch (SQLException | RuntimeException e) {
        try {
          c.rollback();
        } catch (SQLException again) {
          e.addSuppressed(again);
        }
        return CompletableFuture.failedFuture(e);
      }
    }
  }

  private record Task(Entity entity, Runnable run) {}

  /** Runs tasks one by one, when the test says so. A player's own tasks go when they leave. */
  private static final class Ticks implements WScheduler {
    final Deque<Task> tasks = new ArrayDeque<>();

    @Override
    public void runGlobal(Runnable task) {
      tasks.add(new Task(null, task));
    }

    @Override
    public void runGlobalLater(Runnable task, long delayTicks) {
      tasks.add(new Task(null, task));
    }

    @Override
    public void runAt(Location location, Runnable task) {
      tasks.add(new Task(null, task));
    }

    @Override
    public boolean runFor(Entity entity, Runnable task) {
      return tasks.add(new Task(entity, task));
    }

    @Override
    public void runAsync(Runnable task) {
      tasks.add(new Task(null, task));
    }

    @Override
    public <T> CompletableFuture<T> supplyAsync(Supplier<T> work) {
      return CompletableFuture.completedFuture(work.get());
    }
  }

  /** What is in the player's file: their inventory and the notes that are saved with it. */
  private record PlayerFile(ItemStack[] items, Map<String, Marks.Mark> marks) {
    static PlayerFile of(PlayerMock player) {
      ItemStack[] items = player.getInventory().getContents();
      for (int i = 0; i < items.length; i++) items[i] = items[i] == null ? null : items[i].clone();
      return new PlayerFile(items, Marks.read(player));
    }

    void load(PlayerMock player) {
      ItemStack[] copy = items.clone();
      for (int i = 0; i < copy.length; i++) copy[i] = copy[i] == null ? null : copy[i].clone();
      player.getInventory().setContents(copy);
      Marks.write(player, marks);
    }
  }

  private ServerMock server;
  private Plugin plugin;
  private int commandsRun;
  /** An error some code logged. Thrown from here it would vanish in a future. */
  private AssertionError broken;
  private final StringBuilder warnings = new StringBuilder();
  /** Warnings that left commands for the owner to run, over all games. */
  private long listed;
  private final Logger log = Logger.getAnonymousLogger();

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    plugin = MockBukkit.createMockPlugin();
    server.getCommandMap().register("test", new Command("mark") {
      @Override
      public boolean execute(CommandSender sender, String label, String[] args) {
        commandsRun++;
        return true;
      }
    });
    log.setUseParentHandlers(false);
    log.addHandler(new Handler() {
      @Override
      public void publish(LogRecord r) {
        warnings.append(r.getMessage()).append('\n');
        if (r.getThrown() != null) broken = new AssertionError(r.getMessage(), r.getThrown());
      }

      @Override
      public void flush() {}

      @Override
      public void close() {}
    });
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  private final class Game {
    final Random random;
    final int kept;
    final Disk disk = new Disk();
    final PlayerMock player;
    final List<String> steps = new ArrayList<>();
    final CratesConfig crates = config();
    Ticks ticks;
    RewardsStore store;
    Grants grants;
    Ledger ledger;
    PlayerFile file;
    boolean online = true;

    Game(long seed) throws SQLException {
      random = new Random(seed);
      kept = seed % 2 == 0 ? 2 : 64; // half of the games also clear finished opens as they go
      player = server.addPlayer("P" + seed);
      boot();
      new Keys(catalog()).give(player, catalog().get("main"), KEYS / 2);
      save();
      grants.join(player);
      drain();
      Actor who = Actor.player(player);
      grants.addKeys(who, who, "main", KEYS - KEYS / 2, "test");
      disk.writes.remove().run();
    }

    private Catalog catalog() {
      ConfigService.Config<CratesConfig> fixed = () -> crates;
      return new Catalog(fixed, log);
    }

    private void boot() {
      if (ledger != null) server.getServicesManager().unregister(EconomyService.class, ledger);
      disk.writes.clear();
      ticks = new Ticks();
      Journal journal = new Journal(disk, Clock.systemUTC());
      ledger = new Ledger("w-economy", disk, journal, Clock.systemUTC(), id -> player.getName(), log,
          () -> new EconomyService.Currency("coins", 2, "coin", "coins"));
      CompletableFuture<Void> loaded = ledger.load();
      while (!disk.writes.isEmpty()) disk.writes.remove().run();
      loaded.join();
      server.getServicesManager().register(EconomyService.class, ledger, plugin, ServicePriority.Normal);
      Catalog catalog = catalog();
      store = new RewardsStore(disk, journal, log);
      assertTrue(store.ready(), "the store loads at once here");
      grants = new Grants(catalog, store, new Keys(catalog), ticks, new Feedback((who, cue) -> {}), log, random, System::currentTimeMillis);
      grants.savePlayer = p -> save();
      grants.kept = kept;
    }

    private void save() {
      file = PlayerFile.of(player);
    }

    private void quit() {
      ticks.tasks.removeIf(t -> t.entity() == player);
      player.disconnect();
      online = false;
    }

    private void join() {
      player.reconnect();
      file.load(player);
      online = true;
      grants.join(player);
    }

    private void drain() {
      while (!disk.writes.isEmpty() || !ticks.tasks.isEmpty()) {
        if (!disk.writes.isEmpty()) disk.writes.remove().run();
        else ticks.tasks.remove().run().run();
      }
    }

    private void step() {
      int what = random.nextInt(100);
      if (!online) {
        if (what < 30) {
          steps.add("join");
          join();
          return;
        }
      } else if (what < 15) {
        int wanted = 1 + random.nextInt(3);
        Grants.Opened opened = grants.open(player, catalog().get("main"), wanted);
        steps.add("open " + wanted + (opened == null ? " refused" : " " + opened.grant().id));
        if (opened == null) return;
        if (random.nextBoolean()) {
          opened.grant().held = true;
          ticks.runFor(player, () -> grants.finish(player, opened.grant(), () -> {}));
        } else {
          grants.finish(player, opened.grant(), () -> {});
        }
        return;
      } else if (what < 20) {
        steps.add("autosave");
        save();
        return;
      } else if (what < 25) {
        steps.add("fill");
        for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
          if (player.getInventory().getItem(slot) == null) player.getInventory().setItem(slot, new ItemStack(Material.DIRT, 64));
        }
        return;
      } else if (what < 30) {
        steps.add("clear and claim");
        player.getInventory().remove(Material.DIRT);
        grants.claim(player);
        return;
      } else if (what < 34) {
        steps.add("quit");
        save();
        quit();
        return;
      }
      if (what < 60) {
        if (disk.writes.isEmpty()) return;
        steps.add("write");
        disk.writes.remove().run();
      } else if (what < 92) {
        if (ticks.tasks.isEmpty()) return;
        steps.add("tick");
        ticks.tasks.remove().run().run();
      } else if (what < 95) {
        steps.add("stop");
        grants.stop();
        if (online) {
          save();
          quit();
        }
        while (!disk.writes.isEmpty()) disk.writes.remove().run();
        boot();
      } else {
        steps.add("crash");
        if (online) quit();
        boot();
      }
    }

    private int carried(Material type) {
      int count = 0;
      for (ItemStack item : player.getInventory().getContents()) if (item != null && item.getType() == type) count += item.getAmount();
      return count;
    }

    void play() {
      commandsRun = 0;
      warnings.setLength(0);
      for (int i = 0; i < 150; i++) step();
      // Everything settles: a last visit hands over what is left, and two more find nothing to add.
      for (int visit = 0; visit < 3; visit++) {
        if (!online) join();
        player.getInventory().remove(Material.DIRT);
        drain();
        grants.claim(player);
        drain();
        check("visit " + visit);
        save();
        quit();
      }
      boot();
      join();
      drain();
      check("after a restart");
      assertTrue(store.player(player.getUniqueId()).grants.isEmpty(), () -> "rows left\n" + steps);
      assertTrue(Marks.read(player).isEmpty(), () -> "notes left\n" + steps);
      listed += warnings.toString().lines().filter(l -> l.contains("mark ")).count();
      quit();
    }

    private void check(String when) {
      UUID id = player.getUniqueId();
      int used = KEYS - Keys.count(player, "main") - grants.virtualKeys(id, "main");
      String story = when + ", after " + steps;
      if (broken != null) throw broken;
      assertEquals(used, carried(Material.DIAMOND), "items: " + story);
      assertEquals(used, grants.virtualKeys(id, "other"), "keys: " + story);
      assertEquals(used * 100L, ledger.balance(Account.player(id), ledger.currency()), "money: " + story);
      long maybe = warnings.toString().lines().mapToLong(l -> l.split("mark ", -1).length - 1).sum();
      assertTrue(commandsRun <= used, "commands ran twice: " + story);
      assertTrue(commandsRun + maybe >= used, "commands lost without a word: " + story);
      // The owner is told to run these by hand, so they must be ready to paste.
      assertTrue(!warnings.toString().contains("{player}"), "a command left for the owner still says {player}: " + story);
    }
  }

  private static CratesConfig config() {
    CratesConfig.Reward all = CratesConfig.Reward.of(1, "common", "minecraft:diamond").withMoney("1").withKeys(Map.of("other", 1))
        .withCommands(List.of("mark {player}"));
    CratesConfig.Crate crate = CratesConfig.Crate.DEFAULTS;
    return CratesConfig.DEFAULTS.withCrates(Map.of("main", crate.withRewards(Map.of("all", all)),
        "other", crate.withRewards(Map.of("stick", CratesConfig.Reward.of(1, "common", "minecraft:stick")))));
  }

  @Test
  void everyUsedKeyMakesExactlyOneRewardWhateverHappens() throws SQLException {
    int crashes = 0;
    int opened = 0;
    for (long seed = 0; seed < 600; seed++) {
      Game game = new Game(seed);
      try {
        game.play();
      } catch (RuntimeException e) {
        throw new AssertionError("seed " + seed + " " + game.steps, e);
      } catch (AssertionError e) {
        throw new AssertionError("seed " + seed, e);
      } finally {
        // Or the next game might find this one's economy: Bukkit keeps equal priorities in no fixed order.
        server.getServicesManager().unregister(EconomyService.class, game.ledger);
        game.disk.c.close();
      }
      crashes += (int) game.steps.stream().filter("crash"::equals).count();
      opened += (int) game.steps.stream().filter(s -> s.startsWith("open") && !s.endsWith("refused")).count();
    }
    assertTrue(crashes > 1000 && opened > 1000, crashes + " crashes and " + opened + " opens are too few to mean anything");
    assertTrue(listed > 0, "no game left a command for the owner, so the {player} check means nothing");
  }
}
