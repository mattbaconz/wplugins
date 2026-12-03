package dev.pluglabs.w.claims;

import dev.pluglabs.w.api.PlaceholderService;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.RegionService.Trust;
import java.util.UUID;
import java.util.function.Function;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * A player's {@code %w_claims_claims%} (how many claims they have) and {@code blocks_used}; for an
 * online player also {@code blocks_total}, {@code blocks_free}, and for the spot they stand on
 * {@code here_owner} (the owner's name, "the server" for a server claim), {@code here_name} (the
 * claim's name, or in a subclaim its own name or else its claim's; empty when unnamed) and {@code here_trust} ({@code none},
 * {@code access}, {@code containers}, {@code build} or {@code manage}). The {@code here}
 * placeholders are empty in the wild.
 */
final class ClaimsPlaceholders {

  private ClaimsPlaceholders() {}

  /** @param names a player's last known name, or null */
  static void register(PlaceholderService service, Plugin module, Claims claims, Function<UUID, String> names) {
    register(service, module, module.getName(), claims, names);
  }

  static void register(PlaceholderService service, Plugin owner, String moduleName, Claims claims, Function<UUID, String> names) {
    service.register(owner, moduleName, "claims", (player, arg) -> player == null || !arg.isEmpty() ? null
        : String.valueOf(claims.regionsOf(player.getUniqueId()).size()));
    service.register(owner, moduleName, "blocks_used", (player, arg) -> player == null || !arg.isEmpty() ? null
        : String.valueOf(claims.used(player.getUniqueId())));
    // ponytail: reads the play-time statistic from whatever thread asks; Folia doesn't guard it, and a stale read only shows an old number.
    service.register(owner, moduleName, "blocks_total", (player, arg) -> {
      Player online = online(player, arg);
      return online == null ? null : String.valueOf(claims.allowance(online));
    });
    service.register(owner, moduleName, "blocks_free", (player, arg) -> {
      Player online = online(player, arg);
      return online == null ? null : String.valueOf(claims.allowance(online) - claims.used(online.getUniqueId()));
    });
    service.register(owner, moduleName, "here_owner", (player, arg) -> {
      Player online = online(player, arg);
      if (online == null) {
        return null;
      }
      Region region = claims.regionAt(online.getLocation()).orElse(null);
      if (region == null) {
        return "";
      }
      String name = names.apply(region.owner());
      return name == null ? region.owner().toString() : name;
    });
    service.register(owner, moduleName, "here_name", (player, arg) -> {
      Player online = online(player, arg);
      if (online == null) {
        return null;
      }
      Region region = claims.regionAt(online.getLocation()).orElse(null);
      String name = region == null ? null : claims.claimName(region.id());
      if (name == null && region != null && region.subclaim()) {
        name = claims.claimName(region.parent());
      }
      return name == null ? "" : name;
    });
    service.register(owner, moduleName, "here_trust", (player, arg) -> {
      Player online = online(player, arg);
      if (online == null) {
        return null;
      }
      Region region = claims.regionAt(online.getLocation()).orElse(null);
      if (region == null) {
        return "";
      }
      Trust trust = claims.trustOf(online.getUniqueId(), region);
      return trust == null ? "none" : Claims.name(trust);
    });
  }

  /** The player when they are online and there is no argument, or null. */
  private static Player online(OfflinePlayer player, String arg) {
    return player == null || !arg.isEmpty() ? null : player.getPlayer();
  }
}
