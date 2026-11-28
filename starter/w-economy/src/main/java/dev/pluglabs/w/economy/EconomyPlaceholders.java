package dev.pluglabs.w.economy;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Currency;
import dev.pluglabs.w.api.PlaceholderService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.LongSupplier;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

/**
 * {@code %w_economy_balance%} (formatted), {@code %w_economy_balance_raw%} (a plain number), and
 * the richest players by rank: {@code %w_economy_top_name_1%} and {@code %w_economy_top_balance_1%}.
 * A rank with nobody in it is empty.
 */
final class EconomyPlaceholders {

  /** Ranks past this are empty. */
  static final int TOP = 100;
  static final long TOP_REFRESH_MILLIS = 5_000;

  private record Row(String name, long balance) {}

  private record Snapshot(long at, List<Row> rows) {}

  private final Ledger ledger;
  private final Function<UUID, String> names;
  private final LongSupplier millis;
  private volatile Snapshot top;

  /**
   * @param names a player's last known name, or null
   * @param millis a clock for the top list's age
   */
  EconomyPlaceholders(Ledger ledger, Function<UUID, String> names, LongSupplier millis) {
    this.ledger = ledger;
    this.names = names;
    this.millis = millis;
  }

  void register(PlaceholderService service, Plugin module) {
    register(service, module, module.getName());
  }

  void register(PlaceholderService service, Plugin owner, String moduleName) {
    service.register(owner, moduleName, "balance", (player, arg) -> player == null || !arg.isEmpty() ? null : currency().format(balance(player)));
    service.register(owner, moduleName, "balance_raw", (player, arg) -> player == null || !arg.isEmpty() ? null
        : BigDecimal.valueOf(balance(player), currency().decimals()).toPlainString());
    service.register(owner, moduleName, "top_name", (player, arg) -> {
      Row row = rank(arg);
      return row == null ? (valid(arg) ? "" : null) : row.name();
    });
    service.register(owner, moduleName, "top_balance", (player, arg) -> {
      Row row = rank(arg);
      return row == null ? (valid(arg) ? "" : null) : currency().format(row.balance());
    });
  }

  private Currency currency() {
    return ledger.currency();
  }

  private long balance(OfflinePlayer player) {
    return ledger.balance(Account.player(player.getUniqueId()), currency());
  }

  private static boolean valid(String rank) {
    return rank.matches("[1-9][0-9]{0,8}");
  }

  /** The row at a 1-based rank, or null when the rank is invalid or nobody holds it. */
  private Row rank(String arg) {
    if (!valid(arg)) {
      return null;
    }
    int rank = Integer.parseInt(arg);
    List<Row> rows = top();
    return rank <= rows.size() ? rows.get(rank - 1) : null;
  }

  // ponytail: rebuilt at most every 5 s by whichever caller finds it stale; keep a sorted index if live ranks matter.
  private List<Row> top() {
    long now = millis.getAsLong();
    Snapshot snapshot = top;
    if (snapshot == null || now - snapshot.at() >= TOP_REFRESH_MILLIS) {
      List<Row> rows = ledger.top(currency()).stream().limit(TOP).map(this::row).toList();
      snapshot = new Snapshot(now, rows);
      top = snapshot;
    }
    return snapshot.rows();
  }

  private Row row(Map.Entry<UUID, Long> entry) {
    String name = names.apply(entry.getKey());
    return new Row(name == null ? entry.getKey().toString() : name, entry.getValue());
  }
}
