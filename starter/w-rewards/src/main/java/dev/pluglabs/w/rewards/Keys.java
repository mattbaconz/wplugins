package dev.pluglabs.w.rewards;

import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Physical keys. What makes an item a key is hidden data that only the server can write, so a
 * renamed item is never one. Keys of a crate are identical, whoever got them, so they stack.
 */
final class Keys implements Listener {

  private static final NamespacedKey KEY = new NamespacedKey(RewardsModule.MODULE_NAME, "key");
  /** One language for everyone, or keys given to players with different ones wouldn't stack. */
  private static final Locale SHARED = Locale.US;

  private final Catalog catalog;

  Keys(Catalog catalog) {
    this.catalog = catalog;
  }

  ItemStack item(Crate crate, int amount) {
    ItemStack item = crate.key().clone();
    ItemMeta meta = item.getItemMeta();
    meta.displayName(Text.plain(Text.render(SHARED, catalog.keyName(crate.id()))));
    meta.lore(List.of(Text.plain(Text.render(SHARED,
        Component.translatable("w-rewards.key.lore", Argument.component("crate", Text.crate(crate)))))));
    meta.setEnchantmentGlintOverride(true);
    meta.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, crate.id());
    item.setItemMeta(meta);
    item.setAmount(amount);
    return item;
  }

  /** The crate {@code item} is a key for, or null. */
  static String crate(ItemStack item) {
    return item == null || !item.hasItemMeta() ? null : item.getItemMeta().getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
  }

  static int count(Player player, String crate) {
    int count = 0;
    for (ItemStack item : player.getInventory().getContents()) {
      if (crate.equals(crate(item))) count += item.getAmount();
    }
    return count;
  }

  /** Takes {@code amount} keys. Check {@link #count} first. */
  static void take(Player player, String crate, int amount) {
    PlayerInventory inventory = player.getInventory();
    ItemStack[] contents = inventory.getContents();
    int left = amount;
    for (int slot = 0; slot < contents.length && left > 0; slot++) {
      ItemStack item = contents[slot];
      if (!crate.equals(crate(item))) continue;
      int taken = Math.min(left, item.getAmount());
      left -= taken;
      if (taken == item.getAmount()) {
        inventory.setItem(slot, null);
      } else {
        item = item.clone();
        item.setAmount(item.getAmount() - taken);
        inventory.setItem(slot, item);
      }
    }
    if (left > 0) throw new IllegalStateException(player.getName() + " is " + left + " " + crate + " keys short");
  }

  /** Puts up to {@code amount} keys in the inventory and returns how many didn't fit. */
  int give(Player player, Crate crate, int amount) {
    int left = amount;
    while (left > 0) {
      ItemStack stack = item(crate, Math.min(left, crate.key().getMaxStackSize()));
      int over = player.getInventory().addItem(stack).values().stream().mapToInt(ItemStack::getAmount).sum();
      left -= stack.getAmount() - over;
      if (over > 0) break;
    }
    return left;
  }

  // A key is only for its crate: it can't be placed, eaten, fed to a mob or crafted away.

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onPlace(BlockPlaceEvent event) {
    if (crate(event.getItemInHand()) != null) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onConsume(PlayerItemConsumeEvent event) {
    if (crate(event.getItem()) != null) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onUseOnEntity(PlayerInteractEntityEvent event) {
    if (crate(event.getPlayer().getInventory().getItem(event.getHand())) != null) event.setCancelled(true);
  }

  @EventHandler
  void onCraft(PrepareItemCraftEvent event) {
    for (ItemStack item : event.getInventory().getMatrix()) {
      if (crate(item) != null) {
        event.getInventory().setResult(null);
        return;
      }
    }
  }
}
