package dev.pluglabs.w.api;

import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

/**
 * Placeholders for tab lists, scoreboards and chat, registered with Bukkit's ServicesManager and
 * returned by {@link WKernel#placeholders()}. When PlaceholderAPI or MiniPlaceholders is installed,
 * the Kernel serves them as {@code %w_<module>_<name>%} and {@code <w_<module>_<name>>}, where
 * {@code <module>} is the module's name in lowercase without its {@code w-} prefix: W Economy's
 * {@code balance} is {@code %w_economy_balance%}.
 *
 * <p>A placeholder can take one argument: {@code %w_economy_top_name_1%} in PlaceholderAPI and
 * {@code <w_economy_top_name:1>} in MiniPlaceholders.
 */
public interface PlaceholderService {

  /**
   * Registers a placeholder, replacing the module's earlier one with the same name. The Kernel
   * removes a module's placeholders when the module is disabled.
   *
   * @param name lowercase letters, digits and {@code _}, such as {@code top_name}
   */
  void register(Plugin module, String name, Placeholder placeholder);

  /**
   * Registers a placeholder for a named module hosted inside {@code owner}, deriving the {@code
   * w_<module>_} prefix from {@code moduleName}.
   */
  default void register(Plugin owner, String moduleName, String name, Placeholder placeholder) {
    register(owner, name, placeholder);
  }

  /**
   * A placeholder's value. Tab and scoreboard plugins call it on any thread, often many times a
   * second, so keep it cheap and thread-safe.
   */
  @FunctionalInterface
  interface Placeholder {

    /**
     * @param player the player it is shown to, or null when there is none, such as the console
     * @param argument the argument, or an empty string when there is none
     * @return plain text, never parsed for colours or tags; null when the argument is invalid or
     *     the placeholder needs a player and there is none
     */
    String value(OfflinePlayer player, String argument);
  }
}
