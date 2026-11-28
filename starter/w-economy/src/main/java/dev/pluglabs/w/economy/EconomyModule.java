package dev.pluglabs.w.economy;

import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.IncompatibleModuleException;
import dev.pluglabs.w.api.LedgerService;
import dev.pluglabs.w.api.WKernel;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Reusable W Economy lifecycle, hosted either by standalone {@link WEconomyPlugin} or inside the
 * all-in-one {@code WPlugins} bundle.
 */
public final class EconomyModule implements Listener {

  public static final String MODULE_NAME = "w-economy";

  private static final Map<String, String> DESCRIPTIONS = Map.of(
      "balance", "Your balance, or another player's",
      "pay", "Pay another player",
      "baltop", "The richest players",
      "eco", "Give, take or set a player's balance");
  private static final Map<String, List<String>> ALIASES = Map.of("balance", List.of("bal"), "baltop", List.of("balancetop"));

  private Ledger ledger;
  private ConfigService.Config<EconomyConfig> config;
  private EconomyCommands commands;

  public boolean enable(JavaPlugin host, WKernel kernel, Path exportsDir) {
    try {
      kernel.register(MODULE_NAME, host.getPluginMeta().getVersion(), "^0.1.0");
    } catch (IncompatibleModuleException e) {
      host.getLogger().severe(e.getMessage());
      return false;
    }
    config = kernel.config().open(host, MODULE_NAME, "config.yml", EconomyConfig.DEFAULTS);
    ledger = new Ledger(MODULE_NAME, kernel.storage(), kernel.journal(), Clock.systemUTC(),
        uuid -> host.getServer().getOfflinePlayer(uuid).getName(), host.getLogger(), () -> config.get().coins());
    // WStorage asks modules to wait for their migrations in onEnable, before the server has started.
    ledger.load().join();
    kernel.messages().load(host, MODULE_NAME);
    host.getServer().getServicesManager().register(EconomyService.class, ledger, host, ServicePriority.Normal);
    host.getServer().getServicesManager().register(LedgerService.class, ledger, host, ServicePriority.Normal);
    commands = new EconomyCommands(ledger, kernel.scheduler(),
        host.getDataFolder().toPath().getParent().resolve("Essentials").resolve("userdata"),
        exportsDir, host.getLogger(), kernel.sounds());
    host.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
      for (LiteralCommandNode<CommandSourceStack> node : commands.nodes()) {
        event.registrar().register(node, DESCRIPTIONS.get(node.getLiteral()), ALIASES.getOrDefault(node.getLiteral(), List.of()));
      }
    });
    host.getServer().getPluginManager().registerEvents(this, host);
    new EconomyPlaceholders(ledger, uuid -> host.getServer().getOfflinePlayer(uuid).getName(), System::currentTimeMillis)
        .register(kernel.placeholders(), host, MODULE_NAME);
    if (host.getServer().getPluginManager().getPlugin("Vault") != null) {
      VaultEconomy.register(host, ledger);
      host.getLogger().info("Registered as the Vault economy.");
      if (hasClass(host, "net.milkbowl.vault2.economy.Economy")) {
        VaultUnlockedEconomy.register(host, ledger, uuid -> host.getServer().getOfflinePlayer(uuid).getName());
        host.getLogger().info("Registered as the VaultUnlocked economy.");
      }
    }
    return true;
  }

  public void disable(JavaPlugin host) {
    if (ledger == null) {
      return;
    }
    try {
      ledger.flush().get(30, TimeUnit.SECONDS);
    } catch (Exception e) {
      host.getLogger().log(Level.SEVERE, "Could not save the last transfers before shutdown", e);
    }
  }

  private static boolean hasClass(JavaPlugin host, String name) {
    try {
      Class.forName(name, false, host.getClass().getClassLoader());
      return true;
    } catch (ClassNotFoundException | LinkageError e) {
      return false;
    }
  }

  @EventHandler
  public void onJoin(PlayerJoinEvent event) {
    long amount = ledger.currency().parse(config.get().startingBalance()).orElse(0);
    EconomyService.Result given = ledger.welcome(event.getPlayer().getUniqueId(), amount);
    if (given != null && given.status() == EconomyService.Status.OK) {
      event.getPlayer().sendMessage(Component.translatable("w-economy.welcome", Argument.string("amount", ledger.currency().format(amount))));
    }
  }

  public Ledger ledger() {
    return ledger;
  }

  public ConfigService.Config<EconomyConfig> config() {
    return config;
  }

  EconomyCommands commands() {
    return commands;
  }
}
