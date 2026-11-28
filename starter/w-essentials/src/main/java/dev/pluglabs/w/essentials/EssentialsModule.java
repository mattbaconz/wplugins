package dev.pluglabs.w.essentials;

import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.IncompatibleModuleException;
import dev.pluglabs.w.api.WKernel;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.nio.file.Path;
import java.util.Map;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Reusable W Essentials lifecycle, hosted either by standalone {@link WEssentialsPlugin} or inside
 * the all-in-one {@code WPlugins} bundle.
 */
public final class EssentialsModule {

  public static final String MODULE_NAME = "w-essentials";

  private static final Map<String, String> DESCRIPTIONS = Map.ofEntries(
      Map.entry("home", "Teleport to one of your homes"),
      Map.entry("sethome", "Save a home where you stand"),
      Map.entry("delhome", "Delete one of your homes"),
      Map.entry("homes", "List or open your homes menu"),
      Map.entry("warp", "Teleport to a server warp"),
      Map.entry("warps", "List or open server warps"),
      Map.entry("setwarp", "Set a server warp where you stand"),
      Map.entry("delwarp", "Delete a server warp"),
      Map.entry("spawn", "Teleport to server spawn"),
      Map.entry("setspawn", "Set the server spawn"),
      Map.entry("tpa", "Ask to teleport to another player"),
      Map.entry("tpahere", "Ask another player to teleport to you"),
      Map.entry("tpaccept", "Accept a teleport request"),
      Map.entry("tpdeny", "Deny a teleport request"),
      Map.entry("tptoggle", "Toggle incoming teleport requests"),
      Map.entry("rtp", "Randomly teleport to a safe location"),
      Map.entry("back", "Return to your previous location"),
      Map.entry("wessentials", "W Essentials admin and EssentialsX importer"));

  private ConfigService.Config<EssentialsConfig> config;
  private EssentialsStore store;
  private Teleporter teleporter;
  private TpaManager tpa;
  private EssentialsMenu menu;
  private EssentialsCommands commands;

  public boolean enable(JavaPlugin host, WKernel kernel) {
    try {
      kernel.register(MODULE_NAME, host.getPluginMeta().getVersion(), "^0.1.0");
    } catch (IncompatibleModuleException e) {
      host.getLogger().severe(e.getMessage());
      return false;
    }
    config = kernel.config().open(host, MODULE_NAME, "config.yml", EssentialsConfig.DEFAULTS);
    kernel.messages().load(host, MODULE_NAME);
    store = new EssentialsStore(kernel.storage(), kernel.journal());
    Feedback say = new Feedback(kernel.sounds());
    teleporter = new Teleporter(host, config::get, store, System::nanoTime, say);
    tpa = new TpaManager(config::get, teleporter, System::nanoTime, say);
    menu = new EssentialsMenu(store);
    Path pluginsDir = host.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
    commands = new EssentialsCommands(config::get, store, teleporter, tpa, menu, kernel.scheduler(), pluginsDir, say);

    host.getServer().getPluginManager().registerEvents(teleporter, host);

    kernel.placeholders().register(host, MODULE_NAME, "homes",
        (p, arg) -> p == null ? "0" : Integer.toString(store.homesOf(p.getUniqueId()).size()));
    kernel.placeholders().register(host, MODULE_NAME, "homes_max",
        (p, arg) -> p instanceof org.bukkit.entity.Player online
            ? Integer.toString(commands.maxHomes(online))
            : Integer.toString(config.get().homes().defaultMax()));
    kernel.placeholders().register(host, MODULE_NAME, "warps",
        (p, arg) -> Integer.toString(store.warpNames().size()));
    kernel.placeholders().register(host, MODULE_NAME, "tptoggle",
        (p, arg) -> p == null ? "true" : Boolean.toString(tpa.accepting(p.getUniqueId())));

    host.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
      for (LiteralCommandNode<CommandSourceStack> node : commands.nodes()) {
        event.registrar().register(node, DESCRIPTIONS.getOrDefault(node.getLiteral(), "W Essentials"));
      }
    });
    return true;
  }

  public void disable() {
    // SQLite writes are queued on shared WStorage, flushed by Kernel on shutdown.
  }

  public ConfigService.Config<EssentialsConfig> config() { return config; }
  EssentialsStore store() { return store; }
  Teleporter teleporter() { return teleporter; }
  TpaManager tpa() { return tpa; }
}
