package dev.pluglabs.w.essentials;

import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.IncompatibleModuleException;
import dev.pluglabs.w.api.WKernel;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Reusable W Essentials lifecycle, hosted either by standalone {@link WEssentialsPlugin} or inside
 * the all-in-one {@code WPlugins} bundle.
 */
public final class EssentialsModule {

  public static final String MODULE_NAME = "w-essentials";

  private static final Map<String, String> DESCRIPTIONS = Map.ofEntries(
      Map.entry("home", "Teleport to one of your homes"),
      Map.entry("sethome", "Save a home where you stand"),
      Map.entry("delhome", "Delete one of your homes"),
      Map.entry("homes", "List or open your homes menu"),
      Map.entry("warp", "Teleport to a server warp"),
      Map.entry("warps", "List or open server warps"),
      Map.entry("setwarp", "Set a server warp where you stand"),
      Map.entry("delwarp", "Delete a server warp"),
      Map.entry("spawn", "Teleport to server spawn"),
      Map.entry("setspawn", "Set the server spawn"),
      Map.entry("tpa", "Ask to teleport to another player"),
      Map.entry("tpahere", "Ask another player to teleport to you"),
      Map.entry("tpaccept", "Accept a teleport request"),
      Map.entry("tpdeny", "Deny a teleport request"),
      Map.entry("tptoggle", "Toggle incoming teleport requests"),
      Map.entry("rtp", "Randomly teleport to a safe location"),
      Map.entry("back", "Return to your previous location"),
      Map.entry("wessentials", "W Essentials admin and EssentialsX importer"),
      Map.entry("msg", "Send a private message"),
      Map.entry("r", "Reply to your last private message"),
      Map.entry("ignore", "Ignore or unignore a player, or list who you ignore"),
      Map.entry("socialspy", "See other players' private messages"),
      Map.entry("afk", "Mark yourself away from keyboard"),
      Map.entry("seen", "See when a player was last online"),
      Map.entry("nick", "Set or clear a nickname"),
      Map.entry("kit", "List or claim kits"),
      Map.entry("createkit", "Save your inventory as a kit"),
      Map.entry("delkit", "Delete a kit"),
      Map.entry("fly", "Toggle flight"),
      Map.entry("heal", "Restore health and hunger and clear harmful effects"),
      Map.entry("feed", "Restore hunger"),
      Map.entry("gm", "Change game mode"),
      Map.entry("gmc", "Switch to creative mode"),
      Map.entry("gms", "Switch to survival mode"),
      Map.entry("gma", "Switch to adventure mode"),
      Map.entry("gmsp", "Switch to spectator mode"),
      Map.entry("vanish", "Hide from other players"),
      Map.entry("invsee", "Look inside a player's inventory or ender chest"),
      Map.entry("mute", "Stop a player from chatting"),
      Map.entry("unmute", "Let a muted player chat again"),
      Map.entry("kick", "Disconnect a player"),
      Map.entry("ban", "Ban a player until unbanned"),
      Map.entry("tempban", "Ban a player for a while"),
      Map.entry("unban", "Lift a player's ban"));

  private static final Map<String, List<String>> ALIASES = Map.of(
      "msg", List.of("tell", "w", "whisper", "m", "pm"),
      "r", List.of("reply"),
      "socialspy", List.of("spy"),
      "vanish", List.of("v"),
      "kit", List.of("kits"));

  private ConfigService.Config<EssentialsConfig> config;
  private EssentialsStore store;
  private Teleporter teleporter;
  private TpaManager tpa;
  private EssentialsMenu menu;
  private EssentialsCommands commands;
  private Profiles profiles;
  private Presence presence;
  private Messaging messaging;
  private Nicks nicks;
  private Kits kits;
  private Staff staff;
  /** Wall clock for AFK, kits and mutes; tests swap it. */
  java.util.function.LongSupplier clock = System::currentTimeMillis;

  public boolean enable(JavaPlugin host, WKernel kernel) {
    try {
      kernel.register(MODULE_NAME, host.getPluginMeta().getVersion(), "^0.1.0");
    } catch (IncompatibleModuleException e) {
      host.getLogger().severe(e.getMessage());
      return false;
    }
    config = kernel.config().open(host, MODULE_NAME, "config.yml", EssentialsConfig.DEFAULTS);
    kernel.messages().load(host, MODULE_NAME);
    store = new EssentialsStore(kernel.storage(), kernel.journal());
    Feedback say = new Feedback(kernel.sounds());
    teleporter = new Teleporter(host, config::get, store, System::nanoTime, say);
    tpa = new TpaManager(config::get, teleporter, System::nanoTime, say);
    menu = new EssentialsMenu(store);
    Path pluginsDir = host.getDataFolder().toPath().toAbsolutePath().normalize().getParent();
    commands = new EssentialsCommands(config::get, store, teleporter, tpa, menu, kernel.scheduler(), pluginsDir, say);

    profiles = new Profiles(store.storage(), store.migrated());
    presence = new Presence(config::get, profiles, kernel.scheduler(), () -> clock.getAsLong(), say);
    staff = new Staff(host, config::get, profiles, store, kernel.scheduler(), () -> clock.getAsLong(), say);
    messaging = new Messaging(config::get, profiles, presence::isAfk, staff::mutedNotice, say);
    nicks = new Nicks(config::get, profiles, store, kernel.scheduler(), say);
    kits = new Kits(config::get, store, kernel.scheduler(), () -> clock.getAsLong(), say);

    var events = host.getServer().getPluginManager();
    for (org.bukkit.event.Listener l : List.of(teleporter, presence, messaging, nicks, kits, staff)) events.registerEvents(l, host);
    presence.start();

    kernel.placeholders().register(host, MODULE_NAME, "homes",
        (p, arg) -> p == null ? "0" : Integer.toString(store.homesOf(p.getUniqueId()).size()));
    kernel.placeholders().register(host, MODULE_NAME, "homes_max",
        (p, arg) -> p instanceof org.bukkit.entity.Player online
            ? Integer.toString(commands.maxHomes(online))
            : Integer.toString(config.get().homes().defaultMax()));
    kernel.placeholders().register(host, MODULE_NAME, "warps",
        (p, arg) -> Integer.toString(store.warpNames().size()));
    kernel.placeholders().register(host, MODULE_NAME, "tptoggle",
        (p, arg) -> p == null ? "true" : Boolean.toString(tpa.accepting(p.getUniqueId())));
    kernel.placeholders().register(host, MODULE_NAME, "afk",
        (p, arg) -> p == null ? "false" : Boolean.toString(presence.isAfk(p.getUniqueId())));
    kernel.placeholders().register(host, MODULE_NAME, "vanished",
        (p, arg) -> p == null ? "false" : Boolean.toString(profiles.get(p.getUniqueId()).vanished()));
    kernel.placeholders().register(host, MODULE_NAME, "nick", (p, arg) -> {
      if (p == null) return "";
      String nick = profiles.get(p.getUniqueId()).nick();
      return nick == null ? (p.getName() == null ? "" : p.getName()) : Nicks.plain(nick);
    });

    host.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
      List<LiteralCommandNode<CommandSourceStack>> nodes = new ArrayList<>(commands.nodes());
      nodes.addAll(messaging.nodes());
      nodes.addAll(presence.nodes());
      nodes.addAll(nicks.nodes());
      nodes.addAll(kits.nodes());
      nodes.addAll(staff.nodes());
      for (LiteralCommandNode<CommandSourceStack> node : nodes) {
        event.registrar().register(node, DESCRIPTIONS.getOrDefault(node.getLiteral(), "W Essentials"),
            ALIASES.getOrDefault(node.getLiteral(), List.of()));
      }
    });
    return true;
  }

  public void disable() {
    if (presence != null) presence.stop();
    // SQLite writes are queued on shared WStorage, flushed by Kernel on shutdown.
  }

  public ConfigService.Config<EssentialsConfig> config() { return config; }
  EssentialsStore store() { return store; }
  Teleporter teleporter() { return teleporter; }
  TpaManager tpa() { return tpa; }
  Profiles profiles() { return profiles; }
  Presence presence() { return presence; }
  Kits kits() { return kits; }
  Staff staff() { return staff; }
}
