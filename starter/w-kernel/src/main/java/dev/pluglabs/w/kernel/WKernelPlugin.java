package dev.pluglabs.w.kernel;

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
import java.util.concurrent.CompletableFuture;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Standalone W Kernel plugin: services, scheduler, config, storage, messages, the journal and
 * {@code /wplugins} for modular installs. Not final because MockBukkit loads plugins through a
 * generated subclass.
 */
public class WKernelPlugin extends JavaPlugin implements WKernel {

  public static final SemVer API_VERSION = WKernelRuntime.API_VERSION;

  private WKernelRuntime<KernelConfig> runtime;

  @Override
  public void onEnable() {
    runtime = new WKernelRuntime<>(this, "w-kernel", KernelConfig.DEFAULTS,
        KernelConfig::debugGuard, c -> c.journal().keepDays());
    runtime.enable();
    // Register this plugin instance directly as WKernel too so standalone callers asserting identity match.
    getServer().getServicesManager().unregister(WKernel.class, runtime);
    getServer().getServicesManager().register(WKernel.class, this, this, ServicePriority.Normal);
  }

  @Override
  public void onDisable() {
    if (runtime != null) {
      runtime.disable();
    }
  }

  static void checkRange(SemVer kernel, String who, String name, String apiRange) throws IncompatibleModuleException {
    WKernelRuntime.checkRange(kernel, who, name, apiRange);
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

  CompletableFuture<Long> reloadNow(CommandSender sender) {
    return runtime.reloadNow(sender);
  }
}
