package dev.pluglabs.w.essentials;

import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.WKernel;
import org.bukkit.plugin.java.JavaPlugin;

/** Standalone W Essentials plugin shell delegating lifecycle to {@link EssentialsModule}. */
public class WEssentialsPlugin extends JavaPlugin {

  private final EssentialsModule module = new EssentialsModule();

  @Override
  public void onEnable() {
    WKernel kernel = getServer().getServicesManager().load(WKernel.class);
    if (kernel == null) {
      getLogger().severe("W Kernel is not loaded; disabling w-essentials.");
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

  public ConfigService.Config<EssentialsConfig> config() { return module.config(); }
  EssentialsStore store() { return module.store(); }
  Teleporter teleporter() { return module.teleporter(); }
  TpaManager tpa() { return module.tpa(); }
  Profiles profiles() { return module.profiles(); }
  Presence presence() { return module.presence(); }
  Kits kits() { return module.kits(); }
  void clock(java.util.function.LongSupplier clock) { module.clock = clock; }
  Staff staff() { return module.staff(); }
}
