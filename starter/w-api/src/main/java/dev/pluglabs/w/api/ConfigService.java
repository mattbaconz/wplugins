package dev.pluglabs.w.api;

import org.bukkit.plugin.Plugin;

/**
 * Typed YAML config files for W modules, returned by {@link WKernel#config()}.
 *
 * <p>A module describes a file as a record whose components are its settings, with {@link
 * dev.pluglabs.w.api.config.Doc} comments and {@link dev.pluglabs.w.api.config.Range} limits:
 *
 * <pre>{@code
 * public record EconomyConfig(
 *     @Doc("Money a player gets on their first join, such as 100 or 12.50.") String startingBalance) {}
 * }</pre>
 *
 * <p>Keys are the components in kebab-case ({@code starting-balance}). Supported types: {@code
 * boolean}, {@code int}, {@code long}, {@code double}, {@code String}, enums (written in
 * kebab-case), nested records, {@code List<T>} and {@code Map<String, T>}. A compact constructor
 * may throw {@link IllegalArgumentException} to reject a value or a combination of values; its
 * message becomes the error.
 */
public interface ConfigService {

  /** A live config file. */
  interface Config<R extends Record> {

    /** The current settings: always complete and valid. */
    R get();

    /**
     * Writes {@code value} back to this config file with its {@code @Doc} comments and schema
     * modeline, then reloads it live. Off-tick blocking I/O.
     */
    default void saveAndReload(R value) throws java.io.IOException {
      throw new UnsupportedOperationException("saveAndReload is not supported by this config implementation");
    }

    /**
     * Reads the file again, applies {@code change} to it and saves the result, as one step. Use it
     * for edits made in game: changes the owner made by hand since the last reload are kept, and two
     * edits at once both land. Nothing is written when the file has an error or {@code change}
     * throws. Off-tick blocking I/O.
     */
    default void update(java.util.function.UnaryOperator<R> change) throws java.io.IOException {
      saveAndReload(change.apply(get()));
    }
  }

  /**
   * Opens {@code plugins/<module>/<file>}. When the file is missing it writes the defaults with
   * their comments, and it keeps a JSON schema beside the file for editors. Each problem is logged
   * to the module's logger with its line and a fix. With any error the defaults stay live until
   * the file is fixed; {@code /w reload} reads it again, and a reload with errors keeps the
   * previous settings.
   *
   * <p>Blocking file I/O: call it from {@code onEnable}.
   */
  <R extends Record> Config<R> open(Plugin module, String file, R defaults);

  /**
   * Opens a config file for a named module hosted inside {@code owner} (for example {@code
   * plugins/WPlugins/economy/config.yml} when bundled).
   */
  default <R extends Record> Config<R> open(Plugin owner, String moduleName, String file, R defaults) {
    return open(owner, file, defaults);
  }
}
