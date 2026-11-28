package dev.pluglabs.w.economy;

import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.WKernel;
import org.bukkit.plugin.java.JavaPlugin;

/** Standalone W Economy plugin. Not final because MockBukkit loads plugins through a subclass. */
public class WEconomyPlugin extends JavaPlugin {

  private final EconomyModule module = new EconomyModule();

  @Override
  public void onEnable() {
    WKernel kernel = getServer().getServicesManager().load(WKernel.class);
    if (!module.enable(this, kernel, getDataFolder().toPath().resolve("exports"))) {
      getServer().getPluginManager().disablePlugin(this);
    }
  }

  @Override
  public void onDisable() {
    module.disable(this);
  }

  Ledger ledger() {
    return module.ledger();
  }

  ConfigService.Config<EconomyConfig> config() {
    return module.config();
  }

  EconomyCommands commands() {
    return module.commands();
  }
}
