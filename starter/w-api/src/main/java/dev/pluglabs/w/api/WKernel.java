package dev.pluglabs.w.api;

import org.bukkit.Location;
import org.bukkit.plugin.Plugin;

/**
 * The W Kernel, registered with Bukkit's ServicesManager. Modules and third-party plugins get it
 * with {@code Bukkit.getServicesManager().load(WKernel.class)}.
 */
public interface WKernel {

  /** The w-api version this Kernel implements. */
  SemVer apiVersion();

  /**
   * Registers a W module. Call it from the module's {@code onEnable}.
   *
   * @param apiRange the w-api versions the module was built for, as a caret range like {@code
   *     ^0.1.0}
   * @throws IncompatibleModuleException if this Kernel's w-api is outside the range; the module
   *     should disable itself, and the message says what to update
   */
  void register(Plugin module, String apiRange) throws IncompatibleModuleException;

  /**
   * Registers a module by name and version (used when multiple modules share one host plugin, such
   * as the WPlugins bundle).
   */
  default void register(String name, String version, String apiRange) throws IncompatibleModuleException {
    throw new UnsupportedOperationException("This WKernel does not support named module registration");
  }

  WScheduler scheduler();

  /** The shared W database. */
  WStorage storage();

  /** Typed config files for modules. */
  ConfigService config();

  /** Translated messages. */
  MessageService messages();

  /** The event journal: who did what, when and why. */
  JournalService journal();

  /** Placeholders for PlaceholderAPI and MiniPlaceholders. */
  PlaceholderService placeholders();

  /** The owner's feedback sounds. */
  default SoundService sounds() {
    return SoundService.NONE;
  }

  /**
   * Debug guard: fails when blocking work runs on a tick thread. A no-op unless the owner turned
   * the guard on, and before the server finishes starting.
   *
   * @param what what is about to block, for the error message
   */
  void assertOffTickThread(String what);

  /** Debug guard: fails when the current thread does not own the region of {@code location}. */
  void assertOwns(Location location, String what);
}
