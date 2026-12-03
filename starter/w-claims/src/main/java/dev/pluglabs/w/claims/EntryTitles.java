package dev.pluglabs.w.claims;

import dev.pluglabs.w.api.RegionService.Region;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.title.Title;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * Shows a named claim's name as a title when a player walks or teleports into it, and a named
 * subclaim's in the action bar. Walking between a claim and its subclaims doesn't repeat the title.
 */
final class EntryTitles implements Listener {

  private static final Title.Times TIMES = Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(2_000), Duration.ofMillis(500));

  /** Where a player was: the claim and subclaim ids, 0 for none. */
  private record Spot(long claim, long sub) {}

  private final Claims claims;
  private final ClaimTool tool;
  private final Supplier<ClaimsConfig> config;
  private final Map<UUID, Spot> last = new ConcurrentHashMap<>();

  EntryTitles(Claims claims, ClaimTool tool, Supplier<ClaimsConfig> config) {
    this.claims = claims;
    this.tool = tool;
    this.config = config;
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onMove(PlayerMoveEvent event) {
    if (event.hasChangedBlock()) {
      arrive(event.getPlayer(), event.getTo());
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onTeleport(PlayerTeleportEvent event) {
    arrive(event.getPlayer(), event.getTo());
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    last.remove(event.getPlayer().getUniqueId());
  }

  void arrive(Player player, Location to) {
    Region here = claims.regionAt(to).orElse(null);
    Spot now = here == null ? new Spot(0, 0) : here.subclaim() ? new Spot(here.parent(), here.id()) : new Spot(here.id(), 0);
    Spot before = last.put(player.getUniqueId(), now);
    if (here == null || now.equals(before) || !config.get().entryTitles()) {
      return;
    }
    if (before == null || before.claim() != now.claim()) {
      String name = claims.claimName(now.claim());
      Region claim = here.subclaim() ? claims.byId(here.parent()).orElse(here) : here;
      if (name != null) {
        player.showTitle(Title.title(Component.translatable("w-claims.entry.title", Argument.string("name", name)),
            Component.translatable("w-claims.entry.subtitle", Argument.string("owner", tool.owner(claim))), TIMES));
      }
    }
    if (now.sub() != 0 && (before == null || before.sub() != now.sub())) {
      String name = claims.claimName(now.sub());
      if (name != null) {
        player.sendActionBar(Component.translatable("w-claims.entry.subclaim", Argument.string("name", name)));
      }
    }
  }
}
