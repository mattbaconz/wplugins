package dev.pluglabs.w.rules;

import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.WKernel;
import org.bukkit.plugin.java.JavaPlugin;

/** Standalone W Rules plugin. Not final because MockBukkit loads plugins through a subclass. */
public class WRulesPlugin extends JavaPlugin {

  private final RulesModule module = new RulesModule();

  @Override
  public void onEnable() {
    WKernel kernel = getServer().getServicesManager().load(WKernel.class);
    if (!module.enable(this, kernel)) {
      getServer().getPluginManager().disablePlugin(this);
    }
  }

  @Override
  public void onDisable() {
    module.disable();
  }

  ConfigService.Config<RulesConfig> config() {
    return module.config();
  }

  Pvp pvp() {
    return module.pvp();
  }

  RulesCommands commands() {
    return module.commands();
  }
}
