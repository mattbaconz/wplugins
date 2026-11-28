package dev.pluglabs.w.rules;

import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Currency;
import dev.pluglabs.w.api.EconomyService.Status;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.rules.RulesConfig.KeepMode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/** Keep-inventory and the death penalty. */
final class Deaths implements Listener {

  static final String KEEP_PERMISSION = "w.rules.keep-inventory";
  /** Inventory slots the equipment mode keeps: the hotbar (0 to 8), armour (36 to 39) and the off hand (40). */
  private static final int HOTBAR = 9;

  private final Supplier<RulesConfig> config;
  private final Supplier<EconomyService> economy;

  /** @param economy the registered economy, or null when there is none */
  Deaths(Supplier<RulesConfig> config, Supplier<EconomyService> economy) {
    this.config = config;
    this.economy = economy;
  }

  /** The keep-inventory mode that applies to the player. */
  KeepMode keepMode(Player player) {
    return player.hasPermission(KEEP_PERMISSION) ? KeepMode.EVERYTHING : config.get().keepInventory().mode();
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onDeath(PlayerDeathEvent event) {
    Player player = event.getPlayer();
    KeepMode mode = keepMode(player);
    // Vanilla drops 7 experience points a level, at most 100.
    int vanillaExp = Math.min(player.getLevel() * 7, 100);
    switch (mode) {
      case VANILLA -> { }
      case EVERYTHING -> {
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.setKeepLevel(true);
        event.setDroppedExp(0);
      }
      case ITEMS -> {
        event.setKeepInventory(true);
        event.getDrops().clear();
        dropExperience(event, vanillaExp);
      }
      case EQUIPMENT -> {
        // Keep the inventory and take out the rest ourselves, so this works whatever the game rule says and the drops
        // stay in the event for plugins such as gravestones.
        event.setKeepInventory(true);
        List<ItemStack> drops = event.getDrops();
        drops.clear();
        PlayerInventory inventory = player.getInventory();
        for (int slot = HOTBAR; slot < 36; slot++) {
          ItemStack item = inventory.getItem(slot);
          if (item != null && !item.isEmpty()) {
            if (!item.containsEnchantment(Enchantment.VANISHING_CURSE)) {
              drops.add(item);
            }
            inventory.setItem(slot, null);
          }
        }
        dropExperience(event, vanillaExp);
      }
    }
    charge(player);
  }

  private static void dropExperience(PlayerDeathEvent event, int exp) {
    event.setKeepLevel(false);
    event.setShouldDropExperience(true);
    event.setDroppedExp(exp);
    event.setNewExp(0);
    event.setNewLevel(0);
    event.setNewTotalExp(0);
  }

  /** Takes the death penalty, if there is one, and tells the player. */
  private void charge(Player player) {
    RulesConfig.DeathPenalty penalty = config.get().deathPenalty();
    EconomyService eco = penalty.moneyPercent() == 0 ? null : economy.get();
    if (eco == null) {
      return;
    }
    Currency currency = eco.currency();
    Account account = Account.player(player.getUniqueId());
    long amount = cost(eco.balance(account, currency), penalty, currency);
    if (amount <= 0) {
      return;
    }
    EconomyService.Result paid = eco.transfer(account, Account.WORLD, currency, amount, Actor.system("w-rules"), "died");
    if (paid.status() == Status.OK) {
      player.sendMessage(Component.translatable("w-rules.death.charged", Argument.string("amount", currency.format(amount)),
          Argument.string("balance", currency.format(paid.fromBalance()))));
    }
  }

  /** What a death costs with this balance, in minor units: the percentage rounded down, at most the limit. */
  static long cost(long balance, RulesConfig.DeathPenalty penalty, Currency currency) {
    if (balance <= 0) {
      return 0;
    }
    long amount = BigDecimal.valueOf(balance).multiply(BigDecimal.valueOf(penalty.moneyPercent()))
        .divide(BigDecimal.valueOf(100), 0, RoundingMode.DOWN).longValueExact();
    long max = max(penalty, currency);
    return max > 0 ? Math.min(amount, max) : amount;
  }

  /** The limit in minor units, rounded half up to the currency's decimals; 0 for none. */
  static long max(RulesConfig.DeathPenalty penalty, Currency currency) {
    return new BigDecimal(penalty.moneyMax()).movePointRight(currency.decimals()).setScale(0, RoundingMode.HALF_UP).longValueExact();
  }
}
