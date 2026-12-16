package dev.pluglabs.w.rewards;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.inventory.ItemStack;

/**
 * One open (or several at once) that is paid for and rolled, from that moment until its player's
 * saved inventory is known to hold the items. See {@link Grants} for how it survives a crash.
 */
final class Grant {

  // What has happened outside the player's inventory, as bits of the state column.
  static final int KEYS = 1;
  static final int MONEY_STARTED = 2;
  static final int MONEY = 4;
  static final int COMMANDS_STARTED = 8;
  static final int COMMANDS = 16;
  static final int CLOSED = 32;

  final String id;
  final UUID player;
  final String crate;
  /** How many physical keys it cost. They are gone from the inventory, which is saved apart from the database. */
  final int keysTaken;
  /** What to hand over, in order and in normal stacks. Null when the saved items can't be read. */
  final List<ItemStack> items;
  final long money;
  final String currency;
  final Map<String, Integer> keys;
  final List<String> commands;

  int state;
  /** Completes when the open is in the database. Nothing is handed over before that. */
  final CompletableFuture<Void> saved;
  /** An opening animation is showing it, and will hand it over when it ends. */
  boolean held;
  /** Whether this run knows what the player's inventory holds of it: from the start for a new open, else since they joined. */
  boolean settled;
  /** Commands that are marked as started but haven't been run yet. */
  boolean commandsQueued;

  Grant(String id, UUID player, String crate, int keysTaken, List<ItemStack> items, long money, String currency,
      Map<String, Integer> keys, List<String> commands, int state, CompletableFuture<Void> saved) {
    this.id = id;
    this.player = player;
    this.crate = crate;
    this.keysTaken = keysTaken;
    this.items = items;
    this.money = money;
    this.currency = currency;
    this.keys = keys;
    this.commands = commands;
    this.state = state;
    this.saved = saved;
  }

  boolean has(int bit) {
    return (state & bit) != 0;
  }

  /** How many single items it holds. */
  int size() {
    return items == null ? 0 : items.stream().mapToInt(ItemStack::getAmount).sum();
  }

  /** Whether everything but the items has been handed over. */
  boolean paid() {
    return (keys.isEmpty() || has(KEYS)) && (money == 0 || has(MONEY)) && (commands.isEmpty() || has(COMMANDS));
  }

  boolean isSaved() {
    return saved.isDone() && !saved.isCompletedExceptionally();
  }

  /** {@code items} with equal ones stacked together and nothing over its normal stack size. */
  static List<ItemStack> stacked(List<ItemStack> items) {
    List<ItemStack> sums = new ArrayList<>();
    for (ItemStack item : items) {
      ItemStack same = null;
      for (ItemStack sum : sums) if (sum.isSimilar(item)) same = sum;
      if (same == null) sums.add(item.clone());
      else same.setAmount(same.getAmount() + item.getAmount());
    }
    List<ItemStack> out = new ArrayList<>();
    for (ItemStack sum : sums) {
      for (int left = sum.getAmount(); left > 0; left -= sum.getMaxStackSize()) {
        ItemStack stack = sum.clone();
        stack.setAmount(Math.min(left, sum.getMaxStackSize()));
        out.add(stack);
      }
    }
    return List.copyOf(out);
  }
}
