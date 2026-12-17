package dev.pluglabs.w.bundle;

import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.IncompatibleModuleException;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.MessageService;
import dev.pluglabs.w.api.PlaceholderService;
import dev.pluglabs.w.api.SemVer;
import dev.pluglabs.w.api.SoundService;
import dev.pluglabs.w.api.WKernel;
import dev.pluglabs.w.api.WScheduler;
import dev.pluglabs.w.api.WStorage;
import dev.pluglabs.w.claims.ClaimsModule;
import dev.pluglabs.w.economy.EconomyModule;
import dev.pluglabs.w.essentials.EssentialsModule;
import dev.pluglabs.w.kernel.WKernelRuntime;
import dev.pluglabs.w.rewards.RewardsModule;
import dev.pluglabs.w.rules.RulesModule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * All-in-one modular WPlugins jar: drops into {@code plugins/} with zero extra dependencies,
 * provides {@code w-kernel} for external addons, and starts each module enabled in {@code
 * config.yml}. Not final because MockBukkit loads plugins through a subclass.
 */
public class WPluginsPlugin extends JavaPlugin implements WKernel {

  private WKernelRuntime<WPluginsConfig> runtime;
  private EconomyModule economy;
  private ClaimsModule claims;
  private RulesModule rules;
  private EssentialsModule essentials;
  private RewardsModule rewards;

  protected WPluginsConfig defaultConfig() {
    return WPluginsConfig.DEFAULTS;
  }

  private boolean hasSettingsFromBeforeRewards() {
    Path file = getDataFolder().toPath().resolve("config.yml");
    try {
      return Files.exists(file) && Files.readAllLines(file).stream().noneMatch(line -> line.strip().startsWith("rewards:"));
    } catch (IOException e) {
      return true; // the config loader reports the unreadable file
    }
  }

  @Override
  public void onEnable() {
    // A server from before W Rewards has no setting for it, and an update shouldn't add crates nobody asked for.
    boolean upgraded = hasSettingsFromBeforeRewards();
    runtime = new WKernelRuntime<>(this, "w-kernel", upgraded ? defaultConfig().withoutRewards() : defaultConfig(),
        WPluginsConfig::debugGuard, c -> c.journal().keepDays());
    runtime.enable();
    getServer().getServicesManager().unregister(WKernel.class, runtime);
    getServer().getServicesManager().register(WKernel.class, this, this, ServicePriority.Normal);

    WPluginsConfig.Modules enabled = runtime.hostConfig().modules();
    if (enabled.economy()) {
      EconomyModule mod = new EconomyModule();
      if (mod.enable(this, this, getDataFolder().toPath().resolve("economy").resolve("exports"))) {
        economy = mod;
      }
    }
    if (enabled.claims()) {
      ClaimsModule mod = new ClaimsModule();
      if (mod.enable(this, this)) {
        claims = mod;
      }
    }
    if (enabled.rules()) {
      RulesModule mod = new RulesModule();
      if (mod.enable(this, this)) {
        rules = mod;
      }
    }
    if (enabled.essentials()) {
      EssentialsModule mod = new EssentialsModule();
      if (mod.enable(this, this)) {
        essentials = mod;
      }
    }
    if (enabled.rewards()) {
      RewardsModule mod = new RewardsModule();
      if (mod.enable(this, this)) {
        rewards = mod;
      }
    } else if (upgraded) {
      getLogger().info("W Rewards (crates) is off. To turn it on, set \"rewards: true\" under \"modules:\" in plugins/WPlugins/config.yml and restart.");
    }
    Setup setup = new Setup(this);
    runtime.addSubcommand(setup.command());
    getServer().getPluginManager().registerEvents(setup, this);
  }

  @Override
  public void onDisable() {
    // Flush modules in reverse dependency order before closing shared SQLite storage. One module failing
    // to stop must not keep the others, or the storage flush that saves their queued writes, from running.
    if (rewards != null) stop("W Rewards", rewards::disable);
    if (essentials != null) stop("W Essentials", essentials::disable);
    if (rules != null) stop("W Rules", rules::disable);
    if (claims != null) stop("W Claims", () -> claims.disable(this));
    if (economy != null) stop("W Economy", () -> economy.disable(this));
    rewards = null;
    essentials = null;
    rules = null;
    claims = null;
    economy = null;
    if (runtime != null) {
      runtime.disable();
    }
    getServer().getServicesManager().unregisterAll(this);
  }

  private void stop(String module, Runnable disable) {
    try {
      disable.run();
    } catch (RuntimeException | LinkageError e) {
      getLogger().log(Level.SEVERE, module + " failed to stop cleanly. The other modules are still stopping and saving.", e);
    }
  }

  WKernelRuntime<WPluginsConfig> runtime() {
    return runtime;
  }

  EconomyModule economyModule() {
    return economy;
  }

  ClaimsModule claimsModule() {
    return claims;
  }

  RulesModule rulesModule() {
    return rules;
  }

  EssentialsModule essentialsModule() {
    return essentials;
  }

  RewardsModule rewardsModule() {
    return rewards;
  }

  CompletableFuture<Long> reloadNow(CommandSender sender) {
    return runtime.reloadNow(sender);
  }

  @Override
  public SemVer apiVersion() {
    return runtime.apiVersion();
  }

  @Override
  public void register(Plugin module, String apiRange) throws IncompatibleModuleException {
    runtime.register(module, apiRange);
  }

  @Override
  public void register(String name, String version, String apiRange) throws IncompatibleModuleException {
    runtime.register(name, version, apiRange);
  }

  @Override
  public WScheduler scheduler() {
    return runtime.scheduler();
  }

  @Override
  public WStorage storage() {
    return runtime.storage();
  }

  @Override
  public ConfigService config() {
    return runtime.config();
  }

  @Override
  public MessageService messages() {
    return runtime.messages();
  }

  @Override
  public JournalService journal() {
    return runtime.journal();
  }

  @Override
  public PlaceholderService placeholders() {
    return runtime.placeholders();
  }

  @Override
  public SoundService sounds() {
    return runtime.sounds();
  }

  @Override
  public void assertOffTickThread(String what) {
    runtime.assertOffTickThread(what);
  }

  @Override
  public void assertOwns(Location location, String what) {
    runtime.assertOwns(location, what);
  }
}
