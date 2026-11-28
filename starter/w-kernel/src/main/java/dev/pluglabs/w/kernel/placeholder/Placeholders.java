package dev.pluglabs.w.kernel.placeholder;

import dev.pluglabs.w.api.PlaceholderService;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

/** Every module's placeholders by full key, such as {@code economy_balance}. */
public final class Placeholders implements PlaceholderService {

  private static final Pattern NAME = Pattern.compile("[a-z0-9_]{1,64}");

  private record Entry(Plugin module, Placeholder placeholder) {}

  private final Map<String, Entry> entries = new ConcurrentHashMap<>();
  private volatile Runnable changed = () -> {};

  @Override
  public void register(Plugin module, String name, Placeholder placeholder) {
    register(module, module.getName(), name, placeholder);
  }

  @Override
  public void register(Plugin owner, String moduleName, String name, Placeholder placeholder) {
    if (name == null || !NAME.matcher(name).matches()) {
      throw new IllegalArgumentException("placeholder name \"" + name + "\" must be lowercase letters, digits or _");
    }
    entries.put(prefix(moduleName) + "_" + name, new Entry(owner, placeholder));
    changed.run();
  }

  /** The module part of a key: its name in lowercase without a {@code w-} prefix, other characters as {@code _}. */
  static String prefix(Plugin module) {
    return prefix(module.getName());
  }

  static String prefix(String moduleName) {
    String name = moduleName.toLowerCase(Locale.ROOT);
    return (name.startsWith("w-") ? name.substring(2) : name).replaceAll("[^a-z0-9_]", "_");
  }

  /** Removes the module's placeholders. */
  public void unload(Plugin module) {
    if (entries.values().removeIf(e -> e.module() == module)) {
      changed.run();
    }
  }

  /** Runs after every change, on the thread that made it. */
  void onChange(Runnable changed) {
    this.changed = changed;
  }

  /** Every placeholder by full key. */
  Map<String, Placeholder> all() {
    Map<String, Placeholder> out = new java.util.TreeMap<>();
    entries.forEach((key, e) -> out.put(key, e.placeholder()));
    return out;
  }

  /**
   * PlaceholderAPI's text after {@code w_}: a full key, or the longest key followed by {@code _}
   * and the argument. Null when nothing matches.
   */
  public String resolve(OfflinePlayer player, String params) {
    Entry exact = entries.get(params);
    if (exact != null) {
      return exact.placeholder().value(player, "");
    }
    String best = null;
    for (String key : entries.keySet()) {
      if (params.startsWith(key + "_") && (best == null || key.length() > best.length())) {
        best = key;
      }
    }
    Entry entry = best == null ? null : entries.get(best);
    return entry == null ? null : entry.placeholder().value(player, params.substring(best.length() + 1));
  }
}
