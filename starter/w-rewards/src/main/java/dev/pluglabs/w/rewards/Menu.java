package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.WScheduler;
import java.util.HashMap;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/**
 * A chest menu. Its items are pictures: while one is open every click and drag is cancelled, in the
 * player's own inventory too, so nothing can go in or out. Everything works with a plain left click,
 * which is all Bedrock players have.
 */
abstract class Menu implements InventoryHolder {

  private final Inventory inventory;
  private final Map<Integer, Runnable> buttons = new HashMap<>();
  final Player viewer;

  Menu(Player viewer, int rows, Component title) {
    this.viewer = viewer;
    this.inventory = Bukkit.createInventory(this, rows * 9, Text.render(viewer, title));
  }

  /** The menu in {@code view}, or null. */
  static Menu of(InventoryView view) {
    return Paper.holder.apply(view.getTopInventory()) instanceof Menu menu ? menu : null;
  }

  @Override
  public final Inventory getInventory() {
    return inventory;
  }

  final void set(int slot, ItemStack item, Runnable click) {
    inventory.setItem(slot, item);
    if (click == null) buttons.remove(slot);
    else buttons.put(slot, click);
  }

  final void clear() {
    inventory.clear();
    buttons.clear();
  }

  /** Puts {@code item} in every empty slot from {@code from} on. */
  final void fill(int from, ItemStack item) {
    for (int slot = from; slot < inventory.getSize(); slot++) {
      if (inventory.getItem(slot) == null) inventory.setItem(slot, item);
    }
  }

  final void open() {
    viewer.openInventory(inventory);
  }

  final boolean isOpen() {
    return of(viewer.getOpenInventory()) == this;
  }

  /** A click anywhere in the menu, before its button. Returns whether the button may run. */
  boolean clicked() {
    return true;
  }

  /** A click on {@code item} in the player's own inventory while this menu is open. Don't change the item. */
  void picked(ItemStack item) {}

  void closed() {}

  /** Passes what happens in an open menu to it. */
  static final class Events implements Listener {

    private final WScheduler scheduler;

    Events(WScheduler scheduler) {
      this.scheduler = scheduler;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onClick(InventoryClickEvent event) {
      Menu menu = of(event.getView());
      if (menu == null) return;
      event.setCancelled(true);
      // The second click of a double-click already came as its own click.
      if (event.getClick() == ClickType.DOUBLE_CLICK || event.getClickedInventory() == null) return;
      int slot = event.getSlot();
      boolean inMenu = event.getClickedInventory() == event.getView().getTopInventory();
      ItemStack item = event.getCurrentItem();
      // A tick later, because a menu can't be opened or closed inside its own click.
      scheduler.runFor(menu.viewer, () -> {
        if (!menu.isOpen()) return;
        if (!inMenu) {
          if (item != null && !item.isEmpty()) menu.picked(item);
        } else if (menu.clicked()) {
          Runnable button = menu.buttons.get(slot);
          if (button != null) button.run();
        }
      });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    void onDrag(InventoryDragEvent event) {
      if (of(event.getView()) != null) event.setCancelled(true);
    }

    @EventHandler
    void onClose(InventoryCloseEvent event) {
      Menu menu = of(event.getView());
      if (menu != null) menu.closed();
    }
  }
}
