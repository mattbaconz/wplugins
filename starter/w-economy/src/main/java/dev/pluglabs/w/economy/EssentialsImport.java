package dev.pluglabs.w.economy;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Currency;
import dev.pluglabs.w.api.EconomyService.Status;
import dev.pluglabs.w.api.JournalEvent.Actor;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Reads EssentialsX balances from {@code plugins/Essentials/userdata/<uuid>.yml}, where each
 * player's balance is the {@code money} field, and sets each player's W balance to match.
 */
final class EssentialsImport {

  /** The only field W imports. Every other field is reported as not imported. */
  static final String MONEY = "money";

  record Row(String file, UUID player, long minor) {}

  /** A file W skipped or changed, as a {@code w-economy.import.problem.*} key and its money text. */
  record Problem(String file, String key, String money, String detail) {}

  /**
   * @param field the field W imports, such as {@code money}
   * @param fields how many entries have each top-level field
   */
  record Report(String field, List<Row> rows, SortedMap<String, Integer> fields, List<Problem> problems) {

    long total() {
      // ponytail: a long sum; overflows only past 92 trillion coins across every player.
      return rows.stream().mapToLong(Row::minor).sum();
    }

    String mapped() {
      return fields.containsKey(field) ? field + " (" + fields.get(field) + ")" : "none";
    }

    String unmapped() {
      String rest = fields.entrySet().stream().filter(e -> !e.getKey().equals(field))
          .map(e -> e.getKey() + " (" + e.getValue() + ")").collect(Collectors.joining(", "));
      return rest.isEmpty() ? "none" : rest;
    }
  }

  private EssentialsImport() {}

  /** Blocking file reads: call it off the tick threads. */
  static Report read(Path userdata, Currency currency) throws IOException {
    List<Path> files;
    try (Stream<Path> list = Files.list(userdata)) {
      files = list.filter(f -> f.getFileName().toString().endsWith(".yml")).sorted().toList();
    }
    List<Row> rows = new ArrayList<>();
    SortedMap<String, Integer> fields = new TreeMap<>();
    List<Problem> problems = new ArrayList<>();
    for (Path path : files) {
      String file = path.getFileName().toString();
      UUID player;
      try {
        player = UUID.fromString(file.substring(0, file.length() - ".yml".length()));
      } catch (IllegalArgumentException e) {
        problems.add(new Problem(file, "not-uuid", "", ""));
        continue;
      }
      YamlConfiguration yaml = new YamlConfiguration();
      try {
        yaml.load(path.toFile());
      } catch (InvalidConfigurationException e) {
        problems.add(new Problem(file, "bad-yaml", "", ""));
        continue;
      }
      for (String key : yaml.getKeys(false)) {
        fields.merge(key, 1, Integer::sum);
      }
      if (yaml.getBoolean("npc")) {
        problems.add(new Problem(file, "npc", "", ""));
        continue;
      }
      Row row = row(file, player, yaml.getString(MONEY), currency, problems);
      if (row != null) {
        rows.add(row);
      }
    }
    return new Report(MONEY, rows, fields, problems);
  }

  /** The row for one entry's money text, or null after adding the problem that skips it. */
  static Row row(String file, UUID player, String money, Currency currency, List<Problem> problems) {
    if (money == null) {
      problems.add(new Problem(file, "no-money", "", ""));
      return null;
    }
    BigDecimal value;
    try {
      value = new BigDecimal(money.trim());
    } catch (NumberFormatException e) {
      problems.add(new Problem(file, "not-a-number", money, ""));
      return null;
    }
    if (value.signum() < 0) {
      problems.add(new Problem(file, "negative", money, ""));
      return null;
    }
    BigDecimal rounded = value.setScale(currency.decimals(), RoundingMode.HALF_UP);
    long minor;
    try {
      minor = rounded.movePointRight(currency.decimals()).longValueExact();
    } catch (ArithmeticException e) {
      problems.add(new Problem(file, "too-large", money, ""));
      return null;
    }
    if (rounded.compareTo(value) != 0) {
      problems.add(new Problem(file, "rounded", money, rounded.toPlainString()));
    }
    return new Row(file, player, minor);
  }

  /** Rows whose W balance differs from the imported one, and how many of those hold money in W now. */
  static Map.Entry<Integer, Integer> changes(Ledger ledger, Report report) {
    int changes = 0;
    int replaced = 0;
    for (Row row : report.rows()) {
      long now = ledger.balance(Account.player(row.player()), ledger.currency());
      if (now != row.minor()) {
        changes++;
        if (now != 0) {
          replaced++;
        }
      }
    }
    return Map.entry(changes, replaced);
  }

  /** Sets each player's W balance to the imported one; a refused row is added to the report's problems. */
  static void apply(Ledger ledger, Report report, Actor actor, String cause) {
    for (Row row : report.rows()) {
      if (ledger.set(Account.player(row.player()), ledger.currency(), row.minor(), actor, cause).status() != Status.OK) {
        String money = BigDecimal.valueOf(row.minor(), ledger.currency().decimals()).toPlainString();
        report.problems().add(new Problem(row.file(), "too-large", money, ""));
      }
    }
  }
}
