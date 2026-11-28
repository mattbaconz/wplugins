package dev.pluglabs.w.claims;

import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.WKernel;
import org.bukkit.plugin.java.JavaPlugin;

/** Standalone W Claims plugin. Not final because MockBukkit loads plugins through a subclass. */
public class WClaimsPlugin extends JavaPlugin {

  private final ClaimsModule module = new ClaimsModule();

  @Override
  public void onEnable() {
    WKernel kernel = getServer().getServicesManager().load(WKernel.class);
    if (!module.enable(this, kernel)) {
      getServer().getPluginManager().disablePlugin(this);
    }
  }

  @Override
  public void onDisable() {
    module.disable(this);
  }

  Claims claims() {
    return module.claims();
  }

  ConfigService.Config<ClaimsConfig> config() {
    return module.config();
  }

  ClaimTool tool() {
    return module.tool();
  }

  ClaimCommands commands() {
    return module.commands();
  }

  InactiveClaims inactive() {
    return module.inactive();
  }

  ClaimMaps maps() {
    return module.maps();
  }
}
