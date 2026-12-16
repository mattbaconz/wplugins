package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.WKernel;
import org.bukkit.plugin.java.JavaPlugin;

/** Standalone W Rewards plugin shell delegating lifecycle to {@link RewardsModule}. */
public class WRewardsPlugin extends JavaPlugin {

  private final RewardsModule module = new RewardsModule();

  @Override
  public void onEnable() {
    WKernel kernel = getServer().getServicesManager().load(WKernel.class);
    if (kernel == null) {
      getLogger().severe("W Kernel is not loaded; disabling w-rewards.");
      getServer().getPluginManager().disablePlugin(this);
      return;
    }
    if (!module.enable(this, kernel)) {
      getServer().getPluginManager().disablePlugin(this);
    }
  }

  @Override
  public void onDisable() {
    module.disable();
  }

  RewardsModule module() {
    return module;
  }
}
