package dev.pluglabs.w.rewards;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;

/**
 * Crate models from the W resource pack. Items carry the model's name in their custom model data, and the
 * pack picks the model by it, so players without the pack see the plain item instead of a missing one.
 */
final class Models {

  /** A placed crate shows this item model, which is empty without the pack. The pack's {@code items/air.json} picks the crate. */
  static final NamespacedKey EMPTY = NamespacedKey.minecraft("air");

  private Models() {}

  /** Marks a crate's key or icon with {@code model}, unless there is none or the item already picks its own model. */
  static ItemStack mark(ItemStack item, String model) {
    if (model.isBlank()) return item;
    ItemMeta meta = item.getItemMeta();
    if (meta == null || meta.hasItemModel() || meta.hasCustomModelDataComponent()) return item;
    CustomModelDataComponent data = meta.getCustomModelDataComponent();
    data.setStrings(List.of(model));
    meta.setCustomModelDataComponent(data);
    item.setItemMeta(meta);
    return item;
  }

  /** What a placed crate's display shows: {@code model}, with the lid up while it opens. */
  static ItemStack placed(String model, boolean open) {
    ItemStack item = new ItemStack(Material.PAPER);
    ItemMeta meta = item.getItemMeta();
    meta.setItemModel(EMPTY);
    CustomModelDataComponent data = meta.getCustomModelDataComponent();
    data.setStrings(List.of(model));
    data.setFlags(List.of(open));
    meta.setCustomModelDataComponent(data);
    item.setItemMeta(meta);
    return item;
  }
}
