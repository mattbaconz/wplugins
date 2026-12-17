package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.IncompatibleModuleException;
import dev.pluglabs.w.api.WKernel;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.random.RandomGenerator;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Reusable W Rewards lifecycle, hosted either by standalone {@link WRewardsPlugin} or inside the
 * all-in-one {@code WPlugins} bundle.
 */
public final class RewardsModule {

  public static final String MODULE_NAME = "w-rewards";
  static final String USE = "w.rewards.crates";
  static final String KEYS = "w.rewards.keys";
  static final String ADMIN = "w.rewards.admin";

  private ConfigService.Config<RewardsConfig> config;
  private Catalog catalog;
  private RewardsStore store;
  private Keys keys;
  private Grants grants;
  private CrateBlocks blocks;
  private Openings openings;
  private Browse browse;
  private Editor editor;
  private CrateCommands commands;
  private Pack pack;
  /** What rolls the rewards, and the wall clock for cooldowns. Tests swap them. */
  RandomGenerator random = new SecureRandom();
  LongSupplier clock = System::currentTimeMillis;

  public boolean enable(JavaPlugin host, WKernel kernel) {
    try {
      kernel.register(MODULE_NAME, host.getPluginMeta().getVersion(), "^0.1.0");
    } catch (IncompatibleModuleException e) {
      host.getLogger().severe(e.getMessage());
      return false;
    }
    // Studio knows a module by the config it opens last, so config.yml goes after crates.yml.
    catalog = new Catalog(kernel.config().open(host, MODULE_NAME, "crates.yml", CratesConfig.DEFAULTS), host.getLogger());
    config = kernel.config().open(host, MODULE_NAME, "config.yml", RewardsConfig.DEFAULTS);
    kernel.messages().load(host, MODULE_NAME);
    store = new RewardsStore(kernel.storage(), kernel.journal(), host.getLogger());
    Feedback say = new Feedback(kernel.sounds());
    keys = new Keys(catalog);
    grants = new Grants(catalog, store, keys, kernel.scheduler(), say, host.getLogger(), random, () -> clock.getAsLong());

    blocks = new CrateBlocks(store, catalog, grants, config::get, kernel.scheduler(), say);
    openings = new Openings(grants, catalog, blocks, config::get, kernel.scheduler(), kernel.sounds());
    browse = new Browse(catalog, grants, openings, blocks, config::get);
    editor = new Editor(catalog, browse, keys, blocks, store, kernel.scheduler(), say, Prompt.dialog(kernel.scheduler()));
    commands = new CrateCommands(catalog, store, keys, grants, openings, browse, editor, blocks, config::get, say);
    blocks.clicks = new CrateBlocks.Clicks() {
      @Override
      public void preview(Player player, Crate crate, Block block) {
        browse.preview(player, crate, block, null);
      }

      @Override
      public void open(Player player, Crate crate, boolean many, Block block) {
        openings.open(player, crate, many ? config.get().crates().massOpen() : 1, block);
      }
    };

    var events = host.getServer().getPluginManager();
    for (Listener l : List.of(new Menu.Events(kernel.scheduler()), keys, grants, openings, blocks)) events.registerEvents(l, host);
    // Bundled, the module's files are in their own folder, like the configs (see ConfigService).
    Path folder = host.getDataFolder().toPath();
    if (!host.getName().equalsIgnoreCase(MODULE_NAME)) folder = folder.resolve("rewards");
    pack = Pack.load(host.getResource(Pack.RESOURCE), folder, config::get,
        () -> catalog.crates().values().stream().anyMatch(c -> !c.config().model().isBlank()), host.getPluginMeta().getVersion(), host.getLogger());
    if (pack != null) events.registerEvents(pack, host);
    host.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS,
        event -> event.registrar().register(commands.node(), "See, open and edit crates", List.of("crate")));
    RewardsPlaceholders.register(kernel.placeholders(), host, catalog, grants);
    blocks.start();
    host.getServer().getOnlinePlayers().forEach(grants::join);
    return true;
  }

  public void disable() {
    if (grants != null) grants.stop();
    if (blocks != null) blocks.stop();
    // SQLite writes are queued on shared WStorage, flushed by Kernel on shutdown.
  }

  public ConfigService.Config<RewardsConfig> config() { return config; }
  Catalog catalog() { return catalog; }
  RewardsStore store() { return store; }
  Keys keys() { return keys; }
  Grants grants() { return grants; }
  CrateBlocks blocks() { return blocks; }
  Openings openings() { return openings; }
  Browse browse() { return browse; }
  Editor editor() { return editor; }
  CrateCommands commands() { return commands; }
  Pack pack() { return pack; }
}
