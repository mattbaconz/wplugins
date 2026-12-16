package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.PlaceholderService;
import java.util.UUID;
import java.util.function.ToIntBiFunction;
import org.bukkit.plugin.Plugin;

/**
 * {@code %w_rewards_keys_<crate>%} (virtual keys: scoreboards ask from any thread, and an inventory
 * may only be read from its own), {@code %w_rewards_opens_<crate>%} and
 * {@code %w_rewards_guaranteed_in_<crate>%}, which is empty for a crate without a guarantee.
 */
final class RewardsPlaceholders {

  private RewardsPlaceholders() {}

  static void register(PlaceholderService service, Plugin owner, Catalog catalog, Grants grants) {
    String module = RewardsModule.MODULE_NAME;
    service.register(owner, module, "keys", of(catalog, (player, crate) -> grants.virtualKeys(player, crate.id())));
    service.register(owner, module, "opens", of(catalog, (player, crate) -> grants.opens(player, crate.id())));
    service.register(owner, module, "guaranteed_in", of(catalog, (player, crate) -> crate.guarantees() ? grants.guaranteedIn(player, crate) : -1));
  }

  private static PlaceholderService.Placeholder of(Catalog catalog, ToIntBiFunction<UUID, Crate> value) {
    return (player, arg) -> {
      Crate crate = player == null ? null : catalog.get(arg);
      if (crate == null) return null;
      int n = value.applyAsInt(player.getUniqueId(), crate);
      return n < 0 ? "" : Integer.toString(n);
    };
  }
}
