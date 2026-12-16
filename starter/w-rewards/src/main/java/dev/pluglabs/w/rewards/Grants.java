package dev.pluglabs.w.rewards;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Status;
import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.WScheduler;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.random.RandomGenerator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Takes keys, rolls rewards and hands them over, each exactly once.
 *
 * <p>An open is rolled and paid for in one step before anything is shown, so quitting, dying or
 * closing a menu can't change it. The hard part is a crash: the database and the player's inventory
 * are saved at different moments, and either can come back older than the other. So each side keeps
 * a note of what it did, and they are compared when the player joins:
 *
 * <ul>
 *   <li>The open, with everything it won, is a {@link Grant} row. It is written before anything is
 *       handed over, and stays until the items are known to be in the saved inventory: at the next
 *       join, or after a save once a player has {@link #kept} of them.
 *   <li>The player carries {@link Marks}, saved with the inventory: the keys taken for an open and
 *       the items handed over from it.
 *   <li>Row but no items noted: the inventory is from before the handover, so hand them over again.
 *   <li>Keys noted but no row: the open never reached the database, so the keys go back.
 *   <li>Row for physical keys that aren't noted: the inventory is from before they were taken and
 *       still has them, so the open is void.
 * </ul>
 *
 * <p>Reward keys are added in the same transaction that notes them. Money is checked against the
 * economy's journal after a crash. A console command can't be checked, so one that may or may not
 * have run is logged for the owner and not run again.
 */
final class Grants implements Listener {

  /** A rolled open. {@code odds} are the ones its first reward was rolled with. */
  record Opened(Grant grant, Crate crate, List<Reward> rewards, Odds odds) {}

  private static final Actor SYSTEM = Actor.system("W Rewards");

  private final Catalog catalog;
  private final RewardsStore store;
  private final Keys keys;
  private final WScheduler scheduler;
  private final Feedback say;
  private final Logger log;
  private final RandomGenerator random;
  private final LongSupplier clock;
  /** Writes the player's inventory to disk. Tests swap it. */
  Consumer<Player> savePlayer = Player::saveData;
  /** Opens kept for one player before the finished ones are cleared without waiting for a join. */
  int kept = 64;
  /** Dead players who are owed something; what is put in a dead player's inventory is lost. */
  private final Set<UUID> untilRespawn = ConcurrentHashMap.newKeySet();
  private volatile boolean stopping;

  Grants(Catalog catalog, RewardsStore store, Keys keys, WScheduler scheduler, Feedback say, Logger log, RandomGenerator random,
      LongSupplier clockMillis) {
    this.catalog = catalog;
    this.store = store;
    this.keys = keys;
    this.scheduler = scheduler;
    this.say = say;
    this.log = log;
    this.random = random;
    this.clock = clockMillis;
  }

  // ---- opening

  /** Seconds until {@code player} can open {@code crate} again. */
  long wait(UUID player, Crate crate) {
    PlayerData data = store.player(player);
    synchronized (data) {
      return wait(data.opens(crate.id()), crate);
    }
  }

  private long wait(PlayerData.Opens opens, Crate crate) {
    long cooldown = crate.cooldownSeconds();
    if (cooldown == 0 || opens.lastAt == 0) return 0;
    return Math.clamp(cooldown - Math.floorDiv(clock.getAsLong() - opens.lastAt, 1000L), 0L, cooldown);
  }

  Odds odds(UUID player, Crate crate) {
    PlayerData data = store.player(player);
    synchronized (data) {
      return crate.odds(data.opens(crate.id()), Text.economy() != null);
    }
  }

  /** How many more opens until {@code player}'s guaranteed win, at most. */
  int guaranteedIn(UUID player, Crate crate) {
    PlayerData data = store.player(player);
    synchronized (data) {
      return crate.guaranteedIn(data.opens(crate.id()));
    }
  }

  int opens(UUID player, String crate) {
    PlayerData data = store.player(player);
    synchronized (data) {
      return data.opens(crate).count;
    }
  }

  int wins(UUID player, Crate crate, Reward reward) {
    PlayerData data = store.player(player);
    synchronized (data) {
      return data.opens(crate.id()).wins.getOrDefault(reward.id(), 0);
    }
  }

  /**
   * Takes the keys for up to {@code wanted} opens, rolls them all and saves the result, or tells the
   * player why not and returns null. The caller hands over with {@link #finish}. Runs on the
   * player's thread.
   */
  Opened open(Player player, Crate crate, int wanted) {
    if (stopping || dead(player) || !Threads.live(player)) return null;
    Component name = Text.crate(crate);
    if (!store.ready()) return refuse(player, Component.translatable("w-rewards.open.loading"));
    if (!allowed(player, crate)) {
      return refuse(player, Component.translatable("w-rewards.open.no-permission", Argument.component("crate", name)));
    }
    if (crate.problem() != null || crate.rewards().isEmpty()) {
      if (!player.hasPermission(RewardsModule.ADMIN)) {
        return refuse(player, Component.translatable("w-rewards.open.broken", Argument.component("crate", name)));
      }
      Component why = crate.problem() == null ? Component.translatable("w-rewards.open.empty") : Component.text(crate.problem());
      return refuse(player, Component.translatable("w-rewards.open.broken-admin", Argument.component("crate", name),
          Argument.component("problem", why)));
    }
    EconomyService economy = Text.economy();
    PlayerData data = store.player(player.getUniqueId());
    synchronized (data) {
      PlayerData.Opens before = data.opens(crate.id());
      long wait = wait(before, crate);
      if (wait > 0) {
        return refuse(player, Component.translatable("w-rewards.open.cooldown", Argument.component("crate", name),
            Argument.string("time", Durations.format(wait))));
      }
      boolean needsKey = crate.config().needsKey();
      int physical = needsKey ? Keys.count(player, crate.id()) : 0;
      int most = needsKey ? Math.min(wanted, physical + data.keys(crate.id())) : 1;
      if (crate.cooldownSeconds() > 0) most = Math.min(most, 1);
      if (most < 1) {
        return refuse(player, Component.translatable("w-rewards.open.no-key", Argument.component("key", catalog.keyName(crate.id())),
            Argument.component("crate", name)));
      }

      // Roll on a copy: each roll sees the limits and the guarantee that the ones before it left.
      PlayerData.Opens after = before.copy();
      Odds shown = crate.odds(before, economy != null);
      List<Reward> rewards = new ArrayList<>();
      for (Odds odds = shown; rewards.size() < most && !odds.isEmpty(); odds = crate.odds(after, economy != null)) {
        Reward won = odds.roll(random);
        rewards.add(won);
        after.add(crate, won);
      }
      if (rewards.isEmpty()) {
        return refuse(player, Component.translatable("w-rewards.open.nothing-left", Argument.component("crate", name)));
      }
      after.lastAt = clock.getAsLong();

      int count = rewards.size();
      int taken = needsKey ? Math.min(physical, count) : 0;
      int virtual = needsKey ? count - taken : 0;
      Grant grant = grant(player, crate, taken, rewards, economy);
      if (grant == null) return refuse(player, Component.translatable("w-rewards.open.broken", Argument.component("crate", name)));

      if (taken > 0) {
        Keys.take(player, crate.id(), taken);
        Map<String, Marks.Mark> marks = Marks.read(player);
        marks.put(grant.id, new Marks.Mark(crate.id(), taken, 0));
        Marks.write(player, marks);
        // On disk before the open is, so a crash from here on finds the keys gone and the note that says why.
        savePlayer.accept(player);
      }
      data.addKeys(crate.id(), -virtual);
      data.crates.put(crate.id(), after);
      data.grants.put(grant.id, grant);

      Map<String, Integer> wins = new HashMap<>();
      for (Reward won : rewards) wins.merge(won.id(), 1, Integer::sum);
      JournalEvent event = new JournalEvent("crate.open", Actor.player(player), Actor.player(player), "opened crate " + crate.id(), null,
          json(grant, wins, virtual));
      int misses = after.misses;
      long at = after.lastAt;
      store.write("a crate open", c -> {
        RewardsStore.addKeys(c, grant.player, grant.crate, -virtual);
        RewardsStore.addOpens(c, grant, count, misses, at, wins);
        RewardsStore.addGrant(c, grant, at);
        store.journal(c, event);
      }).whenComplete((v, e) -> {
        if (e == null) {
          grant.saved.complete(null);
          return;
        }
        synchronized (data) {
          data.grants.remove(grant.id);
          data.addKeys(crate.id(), virtual);
          PlayerData.Opens now = data.opens(crate.id());
          now.count -= count;
          wins.forEach((reward, n) -> now.wins.merge(reward, -n, Integer::sum));
          if (now.lastAt == at) {
            now.lastAt = before.lastAt;
            now.misses = before.misses;
          }
        }
        grant.saved.completeExceptionally(e);
        onThread(player, () -> {
          if (!Threads.live(player)) return;
          refund(player);
          say.no(player, Component.translatable("w-rewards.open.not-saved", Argument.component("crate", name)));
        });
      });
      if (data.grants.size() > kept) {
        savePlayer.accept(player);
        clearFinished(player, data);
      }
      return new Opened(grant, crate, List.copyOf(rewards), shown);
    }
  }

  static boolean allowed(Player player, Crate crate) {
    return !crate.config().restricted() || player.hasPermission(RewardsModule.USE + "." + crate.id());
  }

  private Opened refuse(Player player, Component why) {
    say.no(player, why);
    return null;
  }

  private static Grant grant(Player player, Crate crate, int taken, List<Reward> rewards, EconomyService economy) {
    List<ItemStack> items = new ArrayList<>();
    Map<String, Integer> keys = new LinkedHashMap<>();
    List<String> commands = new ArrayList<>();
    long money = 0;
    for (Reward won : rewards) {
      items.addAll(won.items());
      won.config().keys().forEach((id, amount) -> keys.merge(id, amount, Integer::sum));
      commands.addAll(won.config().commands());
      if (!won.config().money().isBlank()) {
        OptionalLong amount = economy.currency().parse(won.config().money());
        if (amount.isEmpty()) return null;
        money = Math.addExact(money, amount.getAsLong());
      }
    }
    Grant grant = new Grant(UUID.randomUUID().toString(), player.getUniqueId(), crate.id(), taken, Grant.stacked(items), money,
        money == 0 ? "" : economy.currency().id(), keys, List.copyOf(commands), 0, new CompletableFuture<>());
    grant.settled = true;
    return grant;
  }

  private static String json(Grant grant, Map<String, Integer> wins, int virtual) {
    JsonObject out = new JsonObject();
    out.addProperty("open", grant.id);
    out.addProperty("crate", grant.crate);
    JsonObject rewards = new JsonObject();
    wins.forEach(rewards::addProperty);
    out.add("rewards", rewards);
    out.addProperty("physical_keys", grant.keysTaken);
    out.addProperty("virtual_keys", virtual);
    if (!grant.commands.isEmpty()) {
      JsonArray commands = new JsonArray();
      grant.commands.forEach(commands::add);
      out.add("commands", commands);
    }
    return out.toString();
  }

  /** Once {@code grant} is saved, runs {@code shown} and hands it over. If the player is gone, their next join does. */
  void finish(Player player, Grant grant, Runnable shown) {
    grant.saved.thenRun(() -> onThread(player, () -> {
      grant.held = false;
      if (!Threads.live(player)) return;
      shown.run();
      deliver(player);
    }));
  }

  // ---- handing over

  /** Hands over everything this player is owed that is saved and not being shown. Runs on their thread. */
  void deliver(Player player) {
    if (stopping || !Threads.live(player) || !store.ready() || !owes(player)) return;
    if (dead(player)) {
      afterRespawn(player.getUniqueId());
      return;
    }
    PlayerData data = store.player(player.getUniqueId());
    int waiting = 0;
    synchronized (data) {
      Map<String, Marks.Mark> marks = Marks.read(player);
      for (Grant grant : data.grants.values()) {
        if (!due(grant)) continue;
        waiting += items(player, grant, marks);
        pay(player, data, grant);
      }
    }
    if (waiting > 0) {
      say.send(player, Component.translatable("w-rewards.waiting", Argument.numeric("count", waiting)), "request");
    }
  }

  /** Also true while a death is being handled. Items handed over then would go with the rest of the inventory. */
  private static boolean dead(Player player) {
    return player.isDead() || player.getHealth() <= 0;
  }

  /** Tries again every second until the player is alive. Folia has no respawn event to wait for. */
  private void afterRespawn(UUID id) {
    if (!untilRespawn.add(id)) return;
    scheduler.runGlobalLater(() -> {
      untilRespawn.remove(id);
      Player player = Bukkit.getPlayer(id);
      if (player == null || stopping) return; // the next join hands it over
      if (!scheduler.runFor(player, () -> deliver(player))) afterRespawn(id);
    }, 20);
  }

  private static boolean due(Grant grant) {
    return grant.settled && !grant.held && !grant.has(Grant.CLOSED) && grant.isSaved();
  }

  /** Whether an open still has something to hand over. */
  private boolean owes(Player player) {
    PlayerData data = store.player(player.getUniqueId());
    synchronized (data) {
      if (data.grants.isEmpty()) return false;
      Map<String, Marks.Mark> marks = Marks.read(player);
      return data.grants.values().stream().anyMatch(g -> due(g) && !complete(g, marks.get(g.id)));
    }
  }

  private static boolean complete(Grant grant, Marks.Mark mark) {
    if (grant.items == null || !grant.paid()) return false;
    return mark == null ? grant.size() == 0 && grant.keysTaken == 0 : mark.given() >= grant.size();
  }

  /** Adds what fits, in order, and notes it on the player in the same tick. Returns how many items are left. */
  private static int items(Player player, Grant grant, Map<String, Marks.Mark> marks) {
    Marks.Mark mark = marks.getOrDefault(grant.id, new Marks.Mark(grant.crate, grant.keysTaken, 0));
    int size = grant.size();
    if (grant.items == null || mark.given() >= size && mark.keys() == 0) return 0;
    int given = mark.given();
    int skip = given;
    for (ItemStack item : grant.items) {
      if (skip >= item.getAmount()) {
        skip -= item.getAmount();
        continue;
      }
      ItemStack rest = item.clone();
      rest.setAmount(item.getAmount() - skip);
      skip = 0;
      int amount = rest.getAmount();
      int over = player.getInventory().addItem(rest).values().stream().mapToInt(ItemStack::getAmount).sum();
      given += amount - over;
      if (over > 0) break;
    }
    marks.put(grant.id, new Marks.Mark(grant.crate, given >= size ? 0 : mark.keys(), given));
    Marks.write(player, marks);
    return size - given;
  }

  /** Starts whatever this open gives besides items, unless it already has. Call it with the lock held. */
  private void pay(Player player, PlayerData data, Grant grant) {
    if (!grant.keys.isEmpty() && !grant.has(Grant.KEYS)) {
      grant.state |= Grant.KEYS;
      grant.keys.forEach(data::addKeys);
      store.write("crate reward keys", c -> {
        RewardsStore.setState(c, grant.id, Grant.KEYS, 0);
        for (Map.Entry<String, Integer> key : grant.keys.entrySet()) RewardsStore.addKeys(c, grant.player, key.getKey(), key.getValue());
      });
    }
    EconomyService economy = Text.economy();
    if (grant.money > 0 && !grant.has(Grant.MONEY_STARTED) && economy != null) {
      economy.currency(grant.currency).ifPresentOrElse(
          currency -> money(player.getName(), data, grant, economy, currency),
          () -> log.warning("Crate open " + grant.id + " owes " + player.getName() + " money in " + grant.currency
              + ", which is no longer a currency"));
    }
    if (!grant.commands.isEmpty() && !grant.has(Grant.COMMANDS_STARTED)) {
      grant.state |= Grant.COMMANDS_STARTED;
      grant.commandsQueued = true;
      store.saveState(grant, Grant.COMMANDS_STARTED, 0).whenComplete((v, e) -> {
        if (stopping) return;
        if (e != null) unqueue(data, grant);
        else scheduler.runGlobal(() -> commands(data, grant));
      });
    }
  }

  private void money(String player, PlayerData data, Grant grant, EconomyService economy, EconomyService.Currency currency) {
    grant.state |= Grant.MONEY_STARTED;
    store.saveState(grant, Grant.MONEY_STARTED, 0).whenComplete((v, e) -> {
      if (stopping) return; // the next start finds no payment in the journal and pays then
      Status paid = null;
      try {
        if (e == null) {
          paid = economy.transfer(Account.WORLD, Account.player(grant.player), currency, grant.money, SYSTEM,
              "crate " + grant.crate + ", open " + grant.id).status();
        }
      } catch (RuntimeException error) {
        log.log(Level.WARNING, "Crate open " + grant.id + " could not pay " + player + ", so the money waits for /crates claim", error);
      }
      synchronized (data) {
        grant.state = paid == Status.OK ? grant.state | Grant.MONEY : grant.state & ~Grant.MONEY_STARTED;
      }
      if (paid == Status.OK) {
        economy.flush().thenRun(() -> store.saveState(grant, Grant.MONEY, 0));
      } else {
        store.saveState(grant, 0, Grant.MONEY_STARTED);
        if (paid != null) log.warning(player + " can't hold " + currency.format(grant.money) + " more, so it waits for /crates claim");
      }
    });
  }

  /** Runs the console commands of an open, if its player is still here. */
  private void commands(PlayerData data, Grant grant) {
    Player player = Bukkit.getPlayer(grant.player);
    synchronized (data) {
      if (stopping || !grant.commandsQueued) return;
      if (player == null) {
        unqueue(data, grant);
        return;
      }
      grant.commandsQueued = false;
    }
    for (String command : grant.commands) {
      String line = command.replace("{player}", player.getName());
      try {
        if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line)) {
          log.warning("Crate " + grant.crate + ": there is no command \"" + line + "\"");
        }
      } catch (RuntimeException e) {
        log.log(Level.WARNING, "Crate " + grant.crate + ": the command \"" + line + "\" failed", e);
      }
    }
    synchronized (data) {
      grant.state |= Grant.COMMANDS;
    }
    store.saveState(grant, Grant.COMMANDS, 0);
  }

  /** Puts commands that haven't run back to waiting. */
  private void unqueue(PlayerData data, Grant grant) {
    synchronized (data) {
      if (!grant.commandsQueued) return;
      grant.commandsQueued = false;
      grant.state &= ~Grant.COMMANDS_STARTED;
    }
    store.saveState(grant, 0, Grant.COMMANDS_STARTED);
  }

  /** How many single items {@code player} is owed but has no room for. */
  int waiting(Player player) {
    PlayerData data = store.player(player.getUniqueId());
    synchronized (data) {
      if (data.grants.isEmpty()) return 0;
      Map<String, Marks.Mark> marks = Marks.read(player);
      return data.grants.values().stream().filter(Grants::due)
          .mapToInt(g -> g.size() - (marks.containsKey(g.id) ? marks.get(g.id).given() : 0)).sum();
    }
  }

  // ---- after a join, when the saved inventory says what really happened

  @EventHandler
  void onJoin(PlayerJoinEvent event) {
    join(event.getPlayer());
  }

  void join(Player player) {
    store.loaded().thenRun(() -> onThread(player, () -> settle(player)));
  }

  /** Compares the notes saved with this player's inventory to the database, then hands over what is owed. */
  void settle(Player player) {
    if (stopping || !Threads.live(player)) return;
    PlayerData data = store.player(player.getUniqueId());
    List<Grant> voided = new ArrayList<>();
    boolean owed = false;
    synchronized (data) {
      Map<String, Marks.Mark> marks = Marks.read(player);
      for (Grant grant : List.copyOf(data.grants.values())) {
        Marks.Mark mark = marks.get(grant.id);
        if (grant.has(Grant.CLOSED)) continue;
        grant.held = false;
        grant.settled = true;
        if (!grant.isSaved()) {
          grant.saved.thenRun(() -> onThread(player, () -> deliver(player)));
          continue;
        }
        if (grant.has(Grant.COMMANDS_STARTED) && !grant.has(Grant.COMMANDS) && !grant.commandsQueued) {
          grant.state |= Grant.COMMANDS;
          store.saveState(grant, Grant.COMMANDS, 0);
          log.warning("The server stopped while it was running these commands for " + player.getName()
              + ", so they may not have run. They won't be run again; check, and run them yourself if needed: "
              + String.join(" | ", grant.commands.stream().map(command -> command.replace("{player}", player.getName())).toList()));
        }
        if (grant.keysTaken > 0 && mark == null) {
          data.grants.remove(grant.id);
          voided.add(grant);
        } else if (!complete(grant, mark)) {
          owed = true;
        }
      }
      clearFinished(player, data);
    }
    if (!voided.isEmpty()) {
      Actor who = Actor.player(player);
      store.write("void crate opens", c -> {
        for (Grant grant : voided) {
          RewardsStore.delete(c, grant.id);
          store.journal(c, new JournalEvent("crate.void", SYSTEM, who,
              "open " + grant.id + ": the player's saved inventory is from before its keys were used", null,
              keysJson(grant.crate, grant.keysTaken)));
        }
      });
    }
    refund(player);
    if (owed) {
      say.send(player, Component.translatable("w-rewards.owed"), "request");
      deliver(player);
    }
  }

  /**
   * Closes the opens whose items are in the player's file, and forgets the closed ones whose note
   * has left it. Call it with the lock held, while the player is as their file has them: right after
   * they joined or were saved.
   */
  private void clearFinished(Player player, PlayerData data) {
    List<String> done = new ArrayList<>();
    List<String> gone = new ArrayList<>();
    Map<String, Marks.Mark> marks = Marks.read(player);
    for (Grant grant : List.copyOf(data.grants.values())) {
      Marks.Mark mark = marks.get(grant.id);
      if (grant.has(Grant.CLOSED) && mark == null) {
        data.grants.remove(grant.id);
        gone.add(grant.id);
      } else if (grant.has(Grant.CLOSED) || due(grant) && complete(grant, mark)) {
        grant.state |= Grant.CLOSED;
        done.add(grant.id);
      }
    }
    if (gone.isEmpty() && done.isEmpty()) return;
    store.write("finished crate rewards", c -> {
      for (String id : gone) RewardsStore.delete(c, id);
      for (String id : done) RewardsStore.close(c, id);
    }).thenRun(() -> onThread(player, () -> {
      // Only now: if the note went first, a crash could leave a row that looks undelivered.
      if (!Threads.live(player)) return;
      Map<String, Marks.Mark> now = Marks.read(player);
      now.keySet().removeAll(done);
      Marks.write(player, now);
    }));
  }

  private static String keysJson(String crate, int keys) {
    JsonObject out = new JsonObject();
    out.addProperty("crate", crate);
    out.addProperty("physical_keys", keys);
    return out.toString();
  }

  /** Gives back keys that were taken for an open the database doesn't have. */
  private void refund(Player player) {
    PlayerData data = store.player(player.getUniqueId());
    synchronized (data) {
      Map<String, Marks.Mark> marks = Marks.read(player);
      for (Map.Entry<String, Marks.Mark> entry : Map.copyOf(marks).entrySet()) {
        if (data.grants.containsKey(entry.getKey())) continue;
        Marks.Mark mark = entry.getValue();
        Crate crate = catalog.get(mark.crate());
        int left = crate == null ? 0 : keys.give(player, crate, mark.keys());
        if (left == 0) marks.remove(entry.getKey());
        else marks.put(entry.getKey(), new Marks.Mark(mark.crate(), left, 0));
        Marks.write(player, marks);
        if (crate != null && mark.keys() > left) {
          store.journal("crate.refund", SYSTEM, Actor.player(player), "open " + entry.getKey() + " was never saved",
              keysJson(mark.crate(), mark.keys() - left));
        }
      }
    }
  }

  /** {@code /crates claim}: hands over what is waiting. Returns whether there was anything. */
  boolean claim(Player player) {
    if (!store.ready()) return false;
    boolean owed = owes(player);
    refund(player);
    deliver(player);
    return owed;
  }

  // ---- virtual keys

  int virtualKeys(UUID player, String crate) {
    PlayerData data = store.player(player);
    synchronized (data) {
      return data.keys(crate);
    }
  }

  /** Adds virtual keys, or takes them when {@code amount} is negative. Returns how many that really was. */
  int addKeys(Actor who, Actor player, String crate, int amount, String cause) {
    PlayerData data = store.player(player.uuid());
    synchronized (data) {
      int change = Math.max(amount, -data.keys(crate));
      if (change == 0) return 0;
      data.addKeys(crate, change);
      JsonObject after = new JsonObject();
      after.addProperty("crate", crate);
      after.addProperty("change", change);
      after.addProperty("virtual_keys", data.keys(crate));
      store.write("virtual keys", c -> {
        RewardsStore.addKeys(c, player.uuid(), crate, change);
        store.journal(c, new JournalEvent(change > 0 ? "crate.key.give" : "crate.key.take", who, player, cause, null, after.toString()));
      });
      return Math.abs(change);
    }
  }

  // ---- stopping

  /** Nothing is handed over from here on; it all waits for the next join. */
  void stop() {
    stopping = true;
    for (PlayerData data : store.players()) {
      List<Grant> queued;
      synchronized (data) {
        queued = data.grants.values().stream().filter(g -> g.commandsQueued).toList();
      }
      queued.forEach(grant -> unqueue(data, grant));
    }
  }

  void onThread(Player player, Runnable task) {
    if (!stopping) Threads.onThreadOf(scheduler, player, task);
  }
}
