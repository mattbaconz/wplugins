package dev.pluglabs.w.rewards;

import java.util.List;
import org.bukkit.inventory.ItemStack;

/**
 * A crate reward ready to show and give.
 *
 * @param rank its rarity's place in the list of tiers, 0 for the most common
 * @param icon what menus show; never handed out
 * @param items what the winner gets; clone before handing out
 */
record Reward(String id, CratesConfig.Reward config, CratesConfig.Rarity rarity, int rank, ItemStack icon, List<ItemStack> items) {

  double weight() {
    return config.weight();
  }
}
