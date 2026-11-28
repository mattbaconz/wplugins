package dev.pluglabs.w.api;

import org.bukkit.plugin.Plugin;

/**
 * Translated MiniMessage text for W modules, registered with Bukkit's ServicesManager and returned
 * by {@link WKernel#messages()}.
 *
 * <p>A module ships its English messages in {@code lang/en_us.properties} and any translations as
 * {@code lang/<locale>.properties} (Minecraft locale codes such as {@code de_de}), all UTF-8. Every
 * key starts with the module's name and a dot, for example {@code w-economy.balance}. Values are
 * MiniMessage, with named arguments as tags:
 *
 * <pre>{@code
 * w-economy.balance=<gray>You have <white><amount></white> coins.
 * }</pre>
 *
 * <p>Send a message as a translatable component. Paper renders it in each player's client
 * language, falling back to the language without its country, then to English:
 *
 * <pre>{@code
 * player.sendMessage(Component.translatable("w-economy.balance", Argument.numeric("amount", 5)));
 * }</pre>
 *
 * <p>{@code Argument.string} inserts its value as plain text, so player input can't inject tags.
 * Keep unicode small caps out of the text: screen readers can't read them.
 */
public interface MessageService {

  /**
   * Loads the module's messages, or loads them again. The owner's edits in {@code
   * plugins/<module>/lang/<locale>.properties} win key by key over the jar's. Problems, such as an
   * owner key that doesn't exist, are logged to the module's logger; a bad line never stops the
   * rest from loading. {@code /w reload} reloads every loaded module.
   *
   * <p>Blocking file I/O: call it from {@code onEnable} or off the tick threads.
   */
  void load(Plugin module);

  /**
   * Loads messages for a named module hosted inside {@code owner}, reading from {@code
   * lang/<moduleName>/} in the jar (falling back to {@code lang/}).
   */
  default void load(Plugin owner, String moduleName) {
    load(owner);
  }
}
