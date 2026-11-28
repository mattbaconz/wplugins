package dev.pluglabs.w.kernel.placeholder;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

/** W placeholders as {@code %w_...%} in PlaceholderAPI. Touch it only when PlaceholderAPI is enabled. */
public final class PapiBridge extends PlaceholderExpansion {

  private final Plugin kernel;
  private final Placeholders placeholders;

  PapiBridge(Plugin kernel, Placeholders placeholders) {
    this.kernel = kernel;
    this.placeholders = placeholders;
  }

  /** Registers the {@code w} expansion and returns what unregisters it. */
  public static Runnable register(Plugin kernel, Placeholders placeholders) {
    PapiBridge bridge = new PapiBridge(kernel, placeholders);
    bridge.register();
    return bridge::unregister;
  }

  @Override
  public String getIdentifier() {
    return "w";
  }

  @Override
  public String getAuthor() {
    return "PLUG Labs";
  }

  @Override
  public String getVersion() {
    return kernel.getPluginMeta().getVersion();
  }

  /** Kept through {@code /papi reload}: the Kernel registers it, not a PlaceholderAPI download. */
  @Override
  public boolean persist() {
    return true;
  }

  @Override
  public String onRequest(OfflinePlayer player, String params) {
    return placeholders.resolve(player, params);
  }
}
