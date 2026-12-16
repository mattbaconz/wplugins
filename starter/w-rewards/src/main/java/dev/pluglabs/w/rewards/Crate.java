package dev.pluglabs.w.rewards;

import java.util.List;
import org.bukkit.inventory.ItemStack;

/**
 * A crate ready to open.
 *
 * @param guaranteeRank the lowest tier that counts for the guarantee, when there is one
 * @param problem why it can't be opened until the owner fixes it, or null
 */
record Crate(String id, CratesConfig.Crate config, ItemStack icon, ItemStack key, List<Reward> rewards, int guaranteeRank, String problem) {

  long cooldownSeconds() {
    return Durations.parseSeconds(config.cooldown()).orElse(0);
  }

  boolean guarantees() {
    return config.guaranteeAfter() > 0;
  }

  /** How many more opens until a guaranteed win, at most: 1 when the next one is it. */
  int guaranteedIn(PlayerData.Opens opens) {
    return Math.max(1, config.guaranteeAfter() - opens.misses);
  }

  /**
   * What a player with this history can win now: rewards past their limit are out, and so are money
   * rewards while there is no economy. When the guarantee is due only its tiers are left.
   */
  Odds odds(PlayerData.Opens opens, boolean economy) {
    List<Reward> open = rewards.stream()
        .filter(r -> r.config().limit() == 0 || opens.wins.getOrDefault(r.id(), 0) < r.config().limit())
        .filter(r -> economy || r.config().money().isBlank())
        .toList();
    if (guarantees() && guaranteedIn(opens) == 1) {
      List<Reward> top = open.stream().filter(r -> r.rank() >= guaranteeRank).toList();
      if (!top.isEmpty()) return Odds.of(top);
    }
    return Odds.of(open);
  }
}
