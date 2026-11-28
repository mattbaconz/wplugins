package dev.pluglabs.w.kernel.studio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.WStorage;
import dev.pluglabs.w.kernel.config.ConfigHandle;
import dev.pluglabs.w.kernel.config.ConfigLoader;
import dev.pluglabs.w.kernel.config.ConfigWriter;
import dev.pluglabs.w.kernel.config.ModuleConfigs;
import dev.pluglabs.w.kernel.config.Problem;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Server-side WStudio bridge:
 * <ul>
 *   <li>Exports live typed configs, JSON Schemas (2020-12), Economy Ledger &amp; anti-dupe metrics,
 *       and Journal events as one Studio snapshot JSON.</li>
 *   <li>Dry-run validates candidate JSON patches against each module's Java record schema while
 *       strictly enforcing {@code @Privileged} field protection.</li>
 *   <li>Applies validated patches atomically with rollback snapshots and journal audit events.</li>
 * </ul>
 */
public final class StudioBridge {

  private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
  private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

  public record FieldDiff(String module, String path, JsonElement before, JsonElement after) {}

  public record PatchPlan(
      boolean ok,
      List<FieldDiff> diffs,
      List<String> errors,
      Map<String, String> mergedYamlByModule) {}

  public record ApplyResult(boolean ok, String rollbackId, List<FieldDiff> diffs, List<String> errors) {}

  private final JavaPlugin host;
  private final String kernelModuleName;
  private final ConfigHandle<?> hostConfig;
  private final ModuleConfigs moduleConfigs;
  private final WStorage storage;
  private final JournalService journal;

  public StudioBridge(JavaPlugin host, String kernelModuleName, ConfigHandle<?> hostConfig,
      ModuleConfigs moduleConfigs, WStorage storage, JournalService journal) {
    this.host = host;
    this.kernelModuleName = kernelModuleName;
    this.hostConfig = hostConfig;
    this.moduleConfigs = moduleConfigs;
    this.storage = storage;
    this.journal = journal;
  }

  public Path studioDir() {
    return host.getDataFolder().toPath().resolve("studio");
  }

  /** Collects every open config handle keyed by module name. */
  public Map<String, ConfigHandle<?>> allConfigs() {
    Map<String, ConfigHandle<?>> map = new LinkedHashMap<>();
    map.put(kernelModuleName, hostConfig);
    for (ModuleConfigs.Entry e : moduleConfigs.entries()) {
      map.put(e.moduleName(), e.handle());
    }
    return map;
  }

  /** Builds a complete WStudio snapshot JSON (off-tick blocking DB + schema read). */
  public CompletableFuture<JsonObject> buildSnapshot() {
    JsonObject root = new JsonObject();
    root.addProperty("formatVersion", 1);
    root.addProperty("generatedAt", Instant.now().toString());

    JsonObject server = new JsonObject();
    server.addProperty("name", host.getServer().getName());
    server.addProperty("minecraftVersion", host.getServer().getMinecraftVersion());
    server.addProperty("javaVersion", System.getProperty("java.version"));
    server.addProperty("pluginName", host.getName());
    server.addProperty("pluginVersion", host.getPluginMeta().getVersion());
    root.add("server", server);

    JsonObject modules = new JsonObject();
    allConfigs().forEach((name, handle) -> {
      JsonObject mod = new JsonObject();
      mod.addProperty("file", handle.label());
      mod.add("schema", JsonParser.parseString(handle.schemaJson()));
      mod.add("config", handle.currentJson());
      JsonArray priv = new JsonArray();
      handle.privilegedPaths().forEach(priv::add);
      mod.add("privilegedPaths", priv);
      modules.add(name, mod);
    });
    root.add("modules", modules);

    CompletableFuture<JsonObject> ecoFuture = readEconomyAnalytics();
    CompletableFuture<JsonArray> journalFuture = journal.recent(null, null, 150).thenApply(entries -> {
      JsonArray arr = new JsonArray();
      for (JournalService.Entry e : entries) {
        JsonObject o = new JsonObject();
        o.addProperty("id", e.id());
        o.addProperty("at", e.at().toString());
        o.addProperty("module", e.module());
        o.addProperty("type", e.event().type());
        o.addProperty("actor", e.event().actor().name());
        o.addProperty("subject", e.event().subject() == null ? null : e.event().subject().name());
        o.addProperty("cause", e.event().cause());
        if (e.event().before() != null) o.add("before", JsonParser.parseString(e.event().before()));
        if (e.event().after() != null) o.add("after", JsonParser.parseString(e.event().after()));
        arr.add(o);
      }
      return arr;
    });

    return CompletableFuture.allOf(ecoFuture, journalFuture).thenApply(v -> {
      root.add("economy", ecoFuture.join());
      root.add("journal", journalFuture.join());
      return root;
    });
  }

  public CompletableFuture<Path> exportSnapshotToDisk() {
    return buildSnapshot().thenApply(snapshot -> {
      try {
        Path dir = studioDir();
        Files.createDirectories(dir);
        Path out = dir.resolve("snapshot-" + STAMP.format(Instant.now()) + ".json");
        Files.writeString(out, PRETTY.toJson(snapshot) + "\n", StandardCharsets.UTF_8);
        return out;
      } catch (IOException e) {
        throw new RuntimeException("Could not write Studio snapshot: " + e.getMessage(), e);
      }
    });
  }

  /**
   * Validates a Studio patch JSON ({@code {"modules": {"w-rules": { ... }}}}): enforces
   * {@code @Privileged} paths, validates against real Java config records, and computes field diffs.
   */
  public PatchPlan previewPatch(String patchJson) {
    List<FieldDiff> diffs = new ArrayList<>();
    List<String> errors = new ArrayList<>();
    Map<String, String> mergedYaml = new LinkedHashMap<>();

    JsonObject root;
    try {
      JsonElement parsed = JsonParser.parseString(patchJson);
      if (!parsed.isJsonObject() || !parsed.getAsJsonObject().has("modules")
          || !parsed.getAsJsonObject().get("modules").isJsonObject()) {
        return new PatchPlan(false, List.of(), List.of("Patch must be a JSON object with a \"modules\" object."), Map.of());
      }
      root = parsed.getAsJsonObject().getAsJsonObject("modules");
    } catch (RuntimeException e) {
      return new PatchPlan(false, List.of(), List.of("Invalid JSON patch: " + e.getMessage()), Map.of());
    }

    Map<String, ConfigHandle<?>> configs = allConfigs();
    for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
      String module = entry.getKey();
      ConfigHandle<?> handle = configs.get(module);
      if (handle == null) {
        errors.add("Unknown or unloaded module \"" + module + "\".");
        continue;
      }
      if (!entry.getValue().isJsonObject()) {
        errors.add("Patch for module \"" + module + "\" must be a JSON object.");
        continue;
      }
      JsonObject current = handle.currentJson().getAsJsonObject();
      JsonObject merged = deepMerge(current, entry.getValue().getAsJsonObject());

      List<FieldDiff> modDiffs = new ArrayList<>();
      diffObjects(module, "", current, merged, modDiffs);

      Set<String> privileged = handle.privilegedPaths();
      for (FieldDiff d : modDiffs) {
        if (isPrivileged(d.path(), privileged)) {
          errors.add("Refused privileged setting \"" + module + "." + d.path()
              + "\": edit this directly on the server filesystem.");
        }
      }

      // JSON is valid YAML 1.2, so ConfigLoader validates types, @Range bounds, and compact constructors directly.
      String candidateJson = PRETTY.toJson(merged);
      ConfigLoader.Result<?> validation = handle.validateYaml(candidateJson);
      for (Problem p : validation.problems()) {
        if (p.isError()) {
          errors.add(module + ": " + p);
        }
      }
      if (validation.ok() && !modDiffs.isEmpty()) {
        diffs.addAll(modDiffs);
        mergedYaml.put(module, handle.formatYaml((Record) validation.value()));
      }
    }

    return new PatchPlan(errors.isEmpty(), List.copyOf(diffs), List.copyOf(errors), Map.copyOf(mergedYaml));
  }

  /** Atomically backs up affected configs, applies validated patch, runs reload, and journals it. */
  public ApplyResult applyPatch(String patchJson, CommandSender actor, Runnable reloadAll) {
    PatchPlan plan = previewPatch(patchJson);
    if (!plan.ok()) {
      return new ApplyResult(false, null, plan.diffs(), plan.errors());
    }
    if (plan.mergedYamlByModule().isEmpty()) {
      return new ApplyResult(true, null, List.of(), List.of());
    }

    String rollbackId = STAMP.format(Instant.now()) + "-" + UUID.randomUUID().toString().substring(0, 6);
    Path rollbackDir = studioDir().resolve("rollbacks").resolve(rollbackId);
    Map<String, ConfigHandle<?>> configs = allConfigs();

    try {
      Files.createDirectories(rollbackDir);
      JsonObject manifest = new JsonObject();
      manifest.addProperty("rollbackId", rollbackId);
      manifest.addProperty("createdAt", Instant.now().toString());
      manifest.addProperty("actor", actor.getName());
      JsonArray files = new JsonArray();

      // 1. Snapshot exact pre-apply configs for atomic rollback.
      for (String module : plan.mergedYamlByModule().keySet()) {
        ConfigHandle<?> h = configs.get(module);
        String backupName = module + ".yml";
        if (Files.isRegularFile(h.file())) {
          Files.copy(h.file(), rollbackDir.resolve(backupName));
        }
        JsonObject f = new JsonObject();
        f.addProperty("module", module);
        f.addProperty("backup", backupName);
        files.add(f);
      }
      manifest.add("files", files);
      Files.writeString(rollbackDir.resolve("manifest.json"), PRETTY.toJson(manifest) + "\n", StandardCharsets.UTF_8);

      // 2. Write every new commented YAML file.
      for (Map.Entry<String, String> e : plan.mergedYamlByModule().entrySet()) {
        ConfigHandle<?> h = configs.get(e.getKey());
        Files.createDirectories(h.file().toAbsolutePath().getParent());
        Files.writeString(h.file(), e.getValue(), StandardCharsets.UTF_8);
      }
    } catch (IOException e) {
      return new ApplyResult(false, null, plan.diffs(), List.of("Failed writing config files: " + e.getMessage()));
    }

    reloadAll.run();
    journal.record(kernelModuleName, new JournalEvent("studio.apply", Actor.sender(actor), null,
        "/wplugins studio apply", null,
        "{\"rollbackId\":\"" + rollbackId + "\",\"changed\":" + plan.diffs().size() + "}"));
    return new ApplyResult(true, rollbackId, plan.diffs(), List.of());
  }

  /** Restores configs from a previously created rollback snapshot and triggers live reload. */
  public List<String> rollback(String rollbackId, CommandSender actor, Runnable reloadAll) {
    if (rollbackId == null || !rollbackId.matches("[A-Za-z0-9_-]{4,64}")) {
      return List.of("Invalid rollback ID.");
    }
    Path dir = studioDir().resolve("rollbacks").resolve(rollbackId);
    Path manifestFile = dir.resolve("manifest.json");
    if (!Files.isRegularFile(manifestFile)) {
      return List.of("Rollback snapshot \"" + rollbackId + "\" not found.");
    }
    Map<String, ConfigHandle<?>> configs = allConfigs();
    try {
      JsonObject manifest = JsonParser.parseString(Files.readString(manifestFile, StandardCharsets.UTF_8)).getAsJsonObject();
      JsonArray files = manifest.getAsJsonArray("files");
      for (JsonElement el : files) {
        JsonObject f = el.getAsJsonObject();
        String module = f.get("module").getAsString();
        String backup = f.get("backup").getAsString();
        ConfigHandle<?> h = configs.get(module);
        Path src = dir.resolve(backup);
        if (h != null && Files.isRegularFile(src)) {
          Files.writeString(h.file(), Files.readString(src, StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        }
      }
      reloadAll.run();
      journal.record(kernelModuleName, new JournalEvent("studio.rollback", Actor.sender(actor), null,
          "/wplugins studio rollback " + rollbackId, null, "{\"rollbackId\":\"" + rollbackId + "\"}"));
      return List.of();
    } catch (IOException | RuntimeException e) {
      return List.of("Rollback failed: " + e.getMessage());
    }
  }

  private CompletableFuture<JsonObject> readEconomyAnalytics() {
    if (storage == null) {
      return CompletableFuture.completedFuture(emptyEconomy());
    }
    return storage.read(c -> {
      // Check if w-economy tables exist in w.db yet.
      try (PreparedStatement check = c.prepareStatement(
          "SELECT name FROM sqlite_master WHERE type='table' AND name='economy_balances'");
           ResultSet rs = check.executeQuery()) {
        if (!rs.next()) {
          return emptyEconomy();
        }
      }
      JsonObject eco = new JsonObject();
      eco.addProperty("available", true);

      long totalSupply = 0;
      int playerCount = 0;
      JsonArray top = new JsonArray();
      try (PreparedStatement ps = c.prepareStatement(
          "SELECT account, currency, balance FROM economy_balances WHERE account LIKE 'player:%' ORDER BY balance DESC");
           ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          long bal = rs.getLong("balance");
          totalSupply += Math.max(0, bal);
          playerCount++;
          if (top.size() < 15) {
            String acct = rs.getString("account");
            JsonObject row = new JsonObject();
            row.addProperty("account", resolveAccountDisplay(acct));
            row.addProperty("currency", rs.getString("currency"));
            row.addProperty("balance", bal);
            top.add(row);
          }
        }
      }
      eco.addProperty("totalSupply", totalSupply);
      eco.addProperty("playerAccounts", playerCount);
      eco.add("topHolders", top);

      long since = System.currentTimeMillis() - 86_400_000L;
      long mint24h = 0, burn24h = 0, transfer24h = 0;
      int txCount24h = 0;
      JsonArray anomalies = new JsonArray();
      JsonArray recent = new JsonArray();

      try (PreparedStatement ps = c.prepareStatement(
          "SELECT id, at, currency, from_account, to_account, amount, actor, cause FROM economy_transactions ORDER BY id DESC LIMIT 100");
           ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          long at = rs.getLong("at");
          String from = rs.getString("from_account");
          String to = rs.getString("to_account");
          long amount = rs.getLong("amount");
          String actor = rs.getString("actor");
          String cause = rs.getString("cause");

          if (at >= since) {
            txCount24h++;
            if ("world".equals(from)) {
              mint24h += amount;
              if (totalSupply > 0 && amount > totalSupply / 4 && !"CONSOLE".equalsIgnoreCase(actor)) {
                JsonObject a = new JsonObject();
                a.addProperty("severity", "HIGH");
                a.addProperty("code", "LARGE_MINT_SPIKE");
                a.addProperty("message", "Single mint of " + amount + " to " + to + " by " + actor + " (>25% of supply)");
                anomalies.add(a);
              }
            } else if ("world".equals(to)) {
              burn24h += amount;
            } else {
              transfer24h += amount;
            }
          }
          if (recent.size() < 50) {
            JsonObject tx = new JsonObject();
            tx.addProperty("id", rs.getLong("id"));
            tx.addProperty("at", Instant.ofEpochMilli(at).toString());
            tx.addProperty("currency", rs.getString("currency"));
            tx.addProperty("from", resolveAccountDisplay(from));
            tx.addProperty("to", resolveAccountDisplay(to));
            tx.addProperty("amount", amount);
            tx.addProperty("actor", actor);
            tx.addProperty("cause", cause);
            recent.add(tx);
          }
        }
      }
      if (mint24h > 0 && burn24h > 0 && mint24h > burn24h * 3) {
        JsonObject a = new JsonObject();
        a.addProperty("severity", "WARN");
        a.addProperty("code", "INFLATION_RATIO");
        a.addProperty("message", "24h faucet/sink ratio exceeds 3:1 (mint=" + mint24h + ", burn=" + burn24h + ")");
        anomalies.add(a);
      }
      eco.addProperty("mint24h", mint24h);
      eco.addProperty("burn24h", burn24h);
      eco.addProperty("transferVolume24h", transfer24h);
      eco.addProperty("txCount24h", txCount24h);
      eco.add("anomalies", anomalies);
      eco.add("recentTransactions", recent);
      return eco;
    });
  }

  private String resolveAccountDisplay(String account) {
    if (account == null || !account.startsWith("player:")) {
      return account;
    }
    try {
      UUID id = UUID.fromString(account.substring("player:".length()));
      String name = host.getServer().getOfflinePlayer(id).getName();
      return name != null && !name.isBlank() ? "player:" + name : account;
    } catch (IllegalArgumentException e) {
      return account;
    }
  }

  private static JsonObject emptyEconomy() {
    JsonObject eco = new JsonObject();
    eco.addProperty("available", false);
    eco.addProperty("totalSupply", 0);
    eco.addProperty("playerAccounts", 0);
    eco.addProperty("mint24h", 0);
    eco.addProperty("burn24h", 0);
    eco.addProperty("transferVolume24h", 0);
    eco.addProperty("txCount24h", 0);
    eco.add("topHolders", new JsonArray());
    eco.add("anomalies", new JsonArray());
    eco.add("recentTransactions", new JsonArray());
    return eco;
  }

  private static boolean isPrivileged(String path, Set<String> privilegedPaths) {
    for (String p : privilegedPaths) {
      if (path.equals(p) || path.startsWith(p + ".")) {
        return true;
      }
    }
    return false;
  }

  private static JsonObject deepMerge(JsonObject base, JsonObject patch) {
    JsonObject out = base.deepCopy();
    for (Map.Entry<String, JsonElement> e : patch.entrySet()) {
      String key = e.getKey();
      JsonElement val = e.getValue();
      if (val.isJsonObject() && out.has(key) && out.get(key).isJsonObject()) {
        out.add(key, deepMerge(out.getAsJsonObject(key), val.getAsJsonObject()));
      } else {
        out.add(key, val.deepCopy());
      }
    }
    return out;
  }

  private static void diffObjects(String module, String prefix, JsonObject before, JsonObject after, List<FieldDiff> out) {
    for (String key : after.keySet()) {
      String path = prefix.isEmpty() ? key : prefix + "." + key;
      JsonElement b = before.get(key);
      JsonElement a = after.get(key);
      if (b != null && b.isJsonObject() && a != null && a.isJsonObject()) {
        diffObjects(module, path, b.getAsJsonObject(), a.getAsJsonObject(), out);
      } else if (b == null ? a != null : !b.equals(a)) {
        out.add(new FieldDiff(module, path, b, a));
      }
    }
  }
}
