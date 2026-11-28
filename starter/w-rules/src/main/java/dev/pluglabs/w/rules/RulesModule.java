package dev.pluglabs.w.rules;

import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.IncompatibleModuleException;
import dev.pluglabs.w.api.RegionService;
import dev.pluglabs.w.api.WKernel;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.bukkit.NamespacedKey;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Reusable W Rules lifecycle, hosted either by standalone {@link WRulesPlugin} or inside the
 * all-in-one {@code WPlugins} bundle.
 */
public final class RulesModule {

  public static final String MODULE_NAME = "w-rules";

  private static final Map<String, String> DESCRIPTIONS = Map.of(
      "rules", "See the rules on this server or switch presets",
      "pvp", "Turn your PvP on or off",
      "withdraw", "Withdraw spare Lifesteal hearts into items",
      "revive", "Revive an eliminated Lifesteal player");

  private ConfigService.Config<RulesConfig> config;
  private Pvp pvp;
  private Deaths deaths;
  private CombatTag combatTag;
  private Lifesteal lifesteal;
  private BansAndCaps bansAndCaps;
  private MessagesAndSpawn messagesAndSpawn;
  private RulesCommands commands;

  public boolean enable(JavaPlugin host, WKernel kernel) {
    try {
      kernel.register(MODULE_NAME, host.getPluginMeta().getVersion(), "^0.1.0");
    } catch (IncompatibleModuleException e) {
      host.getLogger().severe(e.getMessage());
      return false;
    }
    config = kernel.config().open(host, MODULE_NAME, "config.yml", RulesConfig.DEFAULTS);
    kernel.messages().load(host, MODULE_NAME);
    Supplier<EconomyService> economy = () -> host.getServer().getServicesManager().load(EconomyService.class);
    Supplier<RegionService> regions = () -> host.getServer().getServicesManager().load(RegionService.class);

    NamespacedKey pvpKey = NamespacedKey.fromString("w-rules:pvp");
    NamespacedKey heartKey = NamespacedKey.fromString("w-rules:heart");

    pvp = new Pvp(config::get, pvpKey, System::nanoTime);
    deaths = new Deaths(config::get, economy);
    combatTag = new CombatTag(host, config::get, kernel.journal(), System::nanoTime, kernel.sounds());
    lifesteal = new Lifesteal(host, config::get, kernel.storage(), kernel.journal(), heartKey, combatTag::lastAttacker);
    bansAndCaps = new BansAndCaps(config::get);
    messagesAndSpawn = new MessagesAndSpawn(config::get, regions);

    commands = new RulesCommands(config::get, pvp, deaths, combatTag, lifesteal, economy, kernel.scheduler(),
        preset -> applyPresetAsync(host, kernel, preset), kernel.sounds());

    var pm = host.getServer().getPluginManager();
    pm.registerEvents(pvp, host);
    pm.registerEvents(deaths, host);
    pm.registerEvents(combatTag, host);
    pm.registerEvents(lifesteal, host);
    pm.registerEvents(bansAndCaps, host);
    pm.registerEvents(messagesAndSpawn, host);

    kernel.placeholders().register(host, MODULE_NAME, "in_combat",
        (p, arg) -> p == null ? "false" : Boolean.toString(combatTag.inCombat(p.getUniqueId())));
    kernel.placeholders().register(host, MODULE_NAME, "combat_seconds",
        (p, arg) -> p == null ? "0" : Long.toString(combatTag.remainingSeconds(p.getUniqueId())));
    kernel.placeholders().register(host, MODULE_NAME, "hearts",
        (p, arg) -> p == null ? "0" : Integer.toString(lifesteal.hearts(p.getUniqueId())));
    kernel.placeholders().register(host, MODULE_NAME, "hearts_max",
        (p, arg) -> Integer.toString(config.get().lifesteal().maxHearts()));

    host.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
      for (LiteralCommandNode<CommandSourceStack> node : commands.nodes()) {
        event.registrar().register(node, DESCRIPTIONS.get(node.getLiteral()));
      }
    });
    return true;
  }

  private CompletableFuture<Boolean> applyPresetAsync(JavaPlugin host, WKernel kernel, RulesConfig preset) {
    return kernel.scheduler().supplyAsync(() -> {
      try {
        config.saveAndReload(preset);
        return true;
      } catch (IOException e) {
        host.getLogger().warning("Could not write preset config: " + e.getMessage());
        return false;
      }
    });
  }

  public void disable() {
    if (combatTag != null) {
      combatTag.disable();
    }
  }

  public ConfigService.Config<RulesConfig> config() { return config; }
  Pvp pvp() { return pvp; }
  CombatTag combatTag() { return combatTag; }
  Lifesteal lifesteal() { return lifesteal; }
  BansAndCaps bansAndCaps() { return bansAndCaps; }
  MessagesAndSpawn messagesAndSpawn() { return messagesAndSpawn; }
  RulesCommands commands() { return commands; }
}
