package dev.pluglabs.w.claims;

import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.GroupService;
import dev.pluglabs.w.api.IncompatibleModuleException;
import dev.pluglabs.w.api.RegionService;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.WKernel;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Reusable W Claims lifecycle, hosted either by standalone {@link WClaimsPlugin} or inside the
 * all-in-one {@code WPlugins} bundle.
 */
public final class ClaimsModule implements Listener {

  public static final String MODULE_NAME = "w-claims";

  private static final Map<String, String> DESCRIPTIONS = Map.of(
      "claim", "See, list, abandon or buy claims",
      "trust", "Let a player use the claim you stand in",
      "untrust", "Take a player's trust in the claim you stand in",
      "group", "Make groups of players to trust together");

  private Claims claims;
  private ConfigService.Config<ClaimsConfig> config;
  private ClaimTool tool;
  private Protection protection;
  private ClaimCommands commands;
  private InactiveClaims inactive;
  private ClaimMaps maps;

  public boolean enable(JavaPlugin host, WKernel kernel) {
    try {
      kernel.register(MODULE_NAME, host.getPluginMeta().getVersion(), "^0.1.0");
    } catch (IncompatibleModuleException e) {
      host.getLogger().severe(e.getMessage());
      return false;
    }
    config = kernel.config().open(host, MODULE_NAME, "config.yml", ClaimsConfig.DEFAULTS);
    kernel.messages().load(host, MODULE_NAME);
    String server = PlainTextComponentSerializer.plainText().serialize(
        GlobalTranslator.render(Component.translatable("w-claims.server"), Locale.ENGLISH));
    Function<UUID, String> names = uuid -> uuid.equals(Region.SERVER) ? server : host.getServer().getOfflinePlayer(uuid).getName();
    claims = new Claims(host, MODULE_NAME, kernel.storage(), kernel.journal(), Clock.systemUTC(), names, host.getLogger(), config::get);
    claims.load().join();
    host.getServer().getServicesManager().register(RegionService.class, claims, host, ServicePriority.Normal);
    host.getServer().getServicesManager().register(GroupService.class, claims, host, ServicePriority.Normal);
    ClaimsPlaceholders.register(kernel.placeholders(), host, MODULE_NAME, claims, names);
    tool = new ClaimTool(claims, new Border(host), config::get, names, kernel.sounds());
    protection = new Protection(claims, names, System::nanoTime, kernel.sounds());
    inactive = new InactiveClaims(claims, config::get, Clock.systemUTC(), uuid -> {
      OfflinePlayer p = host.getServer().getOfflinePlayer(uuid);
      return p.isOnline() ? System.currentTimeMillis() : p.getLastSeen();
    }, names, host.getLogger());
    commands = new ClaimCommands(claims, tool, config::get, () -> host.getServer().getServicesManager().load(EconomyService.class),
        kernel.scheduler(), host.getDataFolder().toPath().getParent().resolve("GriefPreventionData"), inactive, host.getLogger(), kernel.sounds());
    if (host.getServer().getPluginManager().isPluginEnabled("WorldGuard")) {
      try {
        tool.guard(new WorldGuardCheck(host.getLogger()));
        host.getLogger().info("Checking WorldGuard regions before a claim is made or resized");
      } catch (LinkageError e) {
        host.getLogger().log(Level.WARNING, "Could not check WorldGuard regions; W Claims may not support this version of WorldGuard", e);
      }
    }
    host.getServer().getPluginManager().registerEvents(tool, host);
    host.getServer().getPluginManager().registerEvents(protection, host);
    host.getServer().getPluginManager().registerEvents(new EntryTitles(claims, tool, config::get), host);
    host.getServer().getPluginManager().registerEvents(this, host);
    host.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
      List<LiteralCommandNode<CommandSourceStack>> nodes = new ArrayList<>(commands.nodes());
      nodes.add(new GroupCommands(claims, kernel.sounds()).node());
      for (LiteralCommandNode<CommandSourceStack> node : nodes) {
        event.registrar().register(node, DESCRIPTIONS.get(node.getLiteral()), List.of());
      }
    });
    inactive.start(kernel.scheduler());
    maps = new ClaimMaps(claims, names, host.getLogger());
    showClaimsOn(host, "BlueMap", () -> new BlueMapLayer(maps::redraw));
    showClaimsOn(host, "squaremap", SquaremapLayer::new);
    showClaimsOn(host, "dynmap", () -> new DynmapLayer(maps::redraw));
    if (maps.any()) {
      maps.start(kernel.scheduler());
    }
    return true;
  }

  private void showClaimsOn(JavaPlugin host, String plugin, Supplier<ClaimMaps.Layer> layer) {
    if (!host.getServer().getPluginManager().isPluginEnabled(plugin)) {
      return;
    }
    try {
      maps.add(layer.get());
      host.getLogger().info("Showing claims on " + plugin);
    } catch (RuntimeException | LinkageError e) {
      host.getLogger().log(Level.WARNING, "Could not show claims on " + plugin + "; W Claims may not support this version of it", e);
    }
  }

  public void disable(JavaPlugin host) {
    if (claims == null) {
      return;
    }
    if (inactive != null) {
      inactive.stop();
    }
    if (maps != null) {
      maps.stop();
    }
    try {
      claims.flush().get(30, TimeUnit.SECONDS);
    } catch (Exception e) {
      host.getLogger().log(Level.SEVERE, "Could not save the last claim changes before shutdown", e);
    }
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    claims.forget(event.getPlayer().getUniqueId());
  }

  Claims claims() {
    return claims;
  }

  public ConfigService.Config<ClaimsConfig> config() {
    return config;
  }

  ClaimTool tool() {
    return tool;
  }

  ClaimCommands commands() {
    return commands;
  }

  InactiveClaims inactive() {
    return inactive;
  }

  ClaimMaps maps() {
    return maps;
  }
}
