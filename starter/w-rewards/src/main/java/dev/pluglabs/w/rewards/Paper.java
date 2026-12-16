package dev.pluglabs.w.rewards;

import java.util.function.BiConsumer;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Display;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/** Calls that MockBukkit doesn't have, in one place so that the tests can bring their own. */
final class Paper {

  private Paper() {}

  /** An item's own name, with the item on hover. */
  static Function<ItemStack, Component> itemName = item -> item.effectiveName().hoverEvent(item.asHoverEvent());

  /** Who an inventory belongs to. Without the {@code false} every click in a chest would copy the chest. */
  static Function<Inventory, InventoryHolder> holder = inventory -> inventory.getHolder(false);

  static BiConsumer<Display, Display.Billboard> billboard = Display::setBillboard;
}
