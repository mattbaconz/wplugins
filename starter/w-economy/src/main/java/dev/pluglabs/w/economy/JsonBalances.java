package dev.pluglabs.w.economy;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import dev.pluglabs.w.api.EconomyService.Currency;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

/**
 * W Economy's own export, {@code plugins/w-economy/exports/economy-<UTC time>.json}:
 *
 * <pre>{@code
 * {
 *   "format": "w-economy/1",
 *   "exported": "2026-11-19T18:03:00Z",
 *   "currency": "coins",
 *   "decimals": 2,
 *   "balances": [ { "player": "<uuid>", "name": "Alex", "balance": "12.50" } ]
 * }
 * }</pre>
 *
 * Balances are decimal strings, so no tool rounds them through a double. {@code name} is a hint for
 * people reading the file; an import takes names from the server, as everywhere else in W.
 */
final class JsonBalances {

  static final String FORMAT = "w-economy/1";
  static final String BALANCE = "balance";

  private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
  private static final Gson STRICT = new GsonBuilder().setStrictness(Strictness.STRICT).create();
  private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

  record Exported(Path file, int count, long total) {}

  private JsonBalances() {}

  /** Writes every player with money in the ledger's currency. Blocking: call it off the tick threads. */
  static Exported export(Ledger ledger, Path folder, Instant now, Function<UUID, String> names) throws IOException {
    Currency currency = ledger.currency();
    JsonArray balances = new JsonArray();
    long total = 0;
    for (Map.Entry<UUID, Long> e : ledger.top(currency)) {
      JsonObject entry = new JsonObject();
      entry.addProperty("player", e.getKey().toString());
      String name = names.apply(e.getKey());
      if (name != null) {
        entry.addProperty("name", name);
      }
      entry.addProperty(BALANCE, BigDecimal.valueOf(e.getValue(), currency.decimals()).toPlainString());
      balances.add(entry);
      total += e.getValue();
    }
    JsonObject root = new JsonObject();
    root.addProperty("format", FORMAT);
    root.addProperty("exported", now.toString());
    root.addProperty("currency", currency.id());
    root.addProperty("decimals", currency.decimals());
    root.add("balances", balances);
    Files.createDirectories(folder);
    Path file = folder.resolve("economy-" + STAMP.format(now) + ".json");
    Path partial = file.resolveSibling(file.getFileName() + ".partial");
    Files.writeString(partial, PRETTY.toJson(root) + "\n");
    Files.move(partial, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    return new Exported(file, balances.size(), total);
  }

  /**
   * Reads an export into rows like an EssentialsX import. A file that isn't a W Economy export in
   * {@code currency} throws, with the reason as the message. Blocking: call it off the tick threads.
   */
  static EssentialsImport.Report read(Path file, Currency currency) throws IOException {
    JsonObject root;
    try {
      root = STRICT.fromJson(Files.readString(file), JsonObject.class);
    } catch (JsonParseException e) {
      throw new IOException("not valid JSON (" + e.getMessage() + ")");
    }
    if (root == null || !FORMAT.equals(string(root.get("format")))) {
      throw new IOException("not a W Economy export: its format isn't \"" + FORMAT + "\"");
    }
    if (!currency.id().equals(string(root.get("currency")))) {
      throw new IOException("its currency is \"" + string(root.get("currency")) + "\", but this server's is \"" + currency.id() + "\"");
    }
    if (!(root.get("balances") instanceof JsonArray balances)) {
      throw new IOException("it has no balances list");
    }
    String fileName = file.getFileName().toString();
    List<EssentialsImport.Row> rows = new ArrayList<>();
    SortedMap<String, Integer> fields = new TreeMap<>();
    List<EssentialsImport.Problem> problems = new ArrayList<>();
    for (int i = 0; i < balances.size(); i++) {
      String where = fileName + " entry " + (i + 1);
      JsonObject entry = balances.get(i) instanceof JsonObject o ? o : new JsonObject();
      entry.keySet().stream().filter(key -> !key.equals("player")).forEach(key -> fields.merge(key, 1, Integer::sum));
      String player = string(entry.get("player"));
      UUID uuid;
      try {
        uuid = UUID.fromString(String.valueOf(player));
      } catch (IllegalArgumentException e) {
        problems.add(new EssentialsImport.Problem(where, "bad-player", String.valueOf(player), ""));
        continue;
      }
      EssentialsImport.Row row = EssentialsImport.row(where, uuid, string(entry.get(BALANCE)), currency, problems);
      if (row != null) {
        rows.add(row);
      }
    }
    return new EssentialsImport.Report(BALANCE, rows, fields, problems);
  }

  /** A JSON string or number as text; null for anything else. */
  private static String string(JsonElement e) {
    return e != null && e.isJsonPrimitive() && !e.getAsJsonPrimitive().isBoolean() ? e.getAsString() : null;
  }
}
