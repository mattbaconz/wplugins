package dev.pluglabs.w.economy;

import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Currency;
import dev.pluglabs.w.api.EconomyService.Result;
import dev.pluglabs.w.api.JournalEvent.Actor;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.EconomyResponse.ResponseType;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;

/**
 * W Economy as a Vault economy, so existing shops and plugins keep working. VaultUnlocked serves it
 * to plugins built for either API. Amounts are rounded half up to the currency's decimals; banks
 * are not supported. The plugin that called Vault is recorded as the actor of the transfer.
 */
// Vault deprecated its name-based methods, but every economy must still implement them.
@SuppressWarnings("deprecation")
final class VaultEconomy implements Economy {

  private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

  private final EconomyService economy;
  private final String self;

  VaultEconomy(EconomyService economy, String self) {
    this.economy = economy;
    this.self = self;
  }

  private Currency currency() {
    return economy.currency();
  }

  /** Whole minor units, or -1 for a negative, non-finite or too large amount. */
  long minor(double amount) {
    if (!Double.isFinite(amount) || amount < 0) {
      return -1;
    }
    try {
      return BigDecimal.valueOf(amount).setScale(currency().decimals(), RoundingMode.HALF_UP).unscaledValue().longValueExact();
    } catch (ArithmeticException e) {
      return -1;
    }
  }

  /** Registers with Vault's ServicesManager. Call only when Vault or VaultUnlocked is installed. */
  static void register(Plugin plugin, EconomyService economy) {
    plugin.getServer().getServicesManager().register(Economy.class, new VaultEconomy(economy, plugin.getName()), plugin,
        ServicePriority.Normal);
  }

  double major(long minor) {
    return BigDecimal.valueOf(minor, currency().decimals()).doubleValue();
  }

  /** The first plugin up the stack that isn't W Economy or Vault itself, as the actor. */
  private Actor caller() {
    Optional<String> name = STACK.walk(frames -> frames
        .map(f -> f.getDeclaringClass().getClassLoader())
        .filter(l -> l instanceof ConfiguredPluginClassLoader)
        .map(l -> ((ConfiguredPluginClassLoader) l).getConfiguration().getName())
        .filter(n -> !n.equals(self) && !n.equals("Vault"))
        .findFirst());
    return Actor.system(name.orElse("Vault"));
  }

  private static OfflinePlayer cached(String name) {
    return name == null ? null : Bukkit.getOfflinePlayerIfCached(name);
  }

  private EconomyResponse move(OfflinePlayer player, double amount, boolean deposit) {
    if (player == null) {
      return new EconomyResponse(0, 0, ResponseType.FAILURE, "Unknown player");
    }
    Account account = Account.player(player.getUniqueId());
    long minor = minor(amount);
    if (minor < 0) {
      return new EconomyResponse(0, getBalance(player), ResponseType.FAILURE, "Amount must be a positive number within the balance limit");
    }
    if (minor == 0) {
      return new EconomyResponse(0, getBalance(player), ResponseType.SUCCESS, null);
    }
    Result r = deposit
        ? economy.transfer(Account.WORLD, account, currency(), minor, caller(), "Vault deposit")
        : economy.transfer(account, Account.WORLD, currency(), minor, caller(), "Vault withdraw");
    return switch (r.status()) {
      case OK -> new EconomyResponse(major(minor), major(deposit ? r.toBalance() : r.fromBalance()), ResponseType.SUCCESS, null);
      case INSUFFICIENT_FUNDS -> new EconomyResponse(0, major(r.fromBalance()), ResponseType.FAILURE, "Insufficient funds");
      case TOO_LARGE -> new EconomyResponse(0, getBalance(player), ResponseType.FAILURE, "Balance limit reached");
    };
  }

  @Override
  public boolean isEnabled() {
    return true;
  }

  @Override
  public String getName() {
    return "W Economy";
  }

  @Override
  public boolean hasBankSupport() {
    return false;
  }

  @Override
  public int fractionalDigits() {
    return currency().decimals();
  }

  @Override
  public String format(double amount) {
    return currency().format(BigDecimal.valueOf(amount));
  }

  @Override
  public String currencyNamePlural() {
    return currency().plural();
  }

  @Override
  public String currencyNameSingular() {
    return currency().singular();
  }

  // Every player has an account, at 0 until money arrives.

  @Override
  public boolean hasAccount(OfflinePlayer player) {
    return player != null;
  }

  @Override
  public boolean hasAccount(String name) {
    return cached(name) != null;
  }

  @Override
  public boolean hasAccount(String name, String world) {
    return hasAccount(name);
  }

  @Override
  public boolean hasAccount(OfflinePlayer player, String world) {
    return hasAccount(player);
  }

  @Override
  public boolean createPlayerAccount(OfflinePlayer player) {
    return player != null;
  }

  @Override
  public boolean createPlayerAccount(String name) {
    return hasAccount(name);
  }

  @Override
  public boolean createPlayerAccount(String name, String world) {
    return hasAccount(name);
  }

  @Override
  public boolean createPlayerAccount(OfflinePlayer player, String world) {
    return hasAccount(player);
  }

  @Override
  public double getBalance(OfflinePlayer player) {
    return player == null ? 0 : major(economy.balance(Account.player(player.getUniqueId()), currency()));
  }

  @Override
  public double getBalance(String name) {
    return getBalance(cached(name));
  }

  @Override
  public double getBalance(String name, String world) {
    return getBalance(cached(name));
  }

  @Override
  public double getBalance(OfflinePlayer player, String world) {
    return getBalance(player);
  }

  @Override
  public boolean has(OfflinePlayer player, double amount) {
    long minor = minor(amount);
    return player != null && minor >= 0 && economy.balance(Account.player(player.getUniqueId()), currency()) >= minor;
  }

  @Override
  public boolean has(String name, double amount) {
    return has(cached(name), amount);
  }

  @Override
  public boolean has(String name, String world, double amount) {
    return has(cached(name), amount);
  }

  @Override
  public boolean has(OfflinePlayer player, String world, double amount) {
    return has(player, amount);
  }

  @Override
  public EconomyResponse withdrawPlayer(OfflinePlayer player, double amount) {
    return move(player, amount, false);
  }

  @Override
  public EconomyResponse withdrawPlayer(String name, double amount) {
    return move(cached(name), amount, false);
  }

  @Override
  public EconomyResponse withdrawPlayer(String name, String world, double amount) {
    return move(cached(name), amount, false);
  }

  @Override
  public EconomyResponse withdrawPlayer(OfflinePlayer player, String world, double amount) {
    return move(player, amount, false);
  }

  @Override
  public EconomyResponse depositPlayer(OfflinePlayer player, double amount) {
    return move(player, amount, true);
  }

  @Override
  public EconomyResponse depositPlayer(String name, double amount) {
    return move(cached(name), amount, true);
  }

  @Override
  public EconomyResponse depositPlayer(String name, String world, double amount) {
    return move(cached(name), amount, true);
  }

  @Override
  public EconomyResponse depositPlayer(OfflinePlayer player, String world, double amount) {
    return move(player, amount, true);
  }

  // Banks: not supported (hasBankSupport is false).

  private static EconomyResponse noBanks() {
    return new EconomyResponse(0, 0, ResponseType.NOT_IMPLEMENTED, "W Economy has no banks");
  }

  @Override
  public EconomyResponse createBank(String name, String player) {
    return noBanks();
  }

  @Override
  public EconomyResponse createBank(String name, OfflinePlayer player) {
    return noBanks();
  }

  @Override
  public EconomyResponse deleteBank(String name) {
    return noBanks();
  }

  @Override
  public EconomyResponse bankBalance(String name) {
    return noBanks();
  }

  @Override
  public EconomyResponse bankHas(String name, double amount) {
    return noBanks();
  }

  @Override
  public EconomyResponse bankWithdraw(String name, double amount) {
    return noBanks();
  }

  @Override
  public EconomyResponse bankDeposit(String name, double amount) {
    return noBanks();
  }

  @Override
  public EconomyResponse isBankOwner(String name, String player) {
    return noBanks();
  }

  @Override
  public EconomyResponse isBankOwner(String name, OfflinePlayer player) {
    return noBanks();
  }

  @Override
  public EconomyResponse isBankMember(String name, String player) {
    return noBanks();
  }

  @Override
  public EconomyResponse isBankMember(String name, OfflinePlayer player) {
    return noBanks();
  }

  @Override
  public List<String> getBanks() {
    return List.of();
  }
}
