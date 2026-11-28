package dev.pluglabs.w.economy;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Currency;
import dev.pluglabs.w.api.EconomyService.Result;
import dev.pluglabs.w.api.JournalEvent.Actor;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.milkbowl.vault2.economy.AccountPermission;
import net.milkbowl.vault2.economy.Economy;
import net.milkbowl.vault2.economy.EconomyResponse;
import net.milkbowl.vault2.economy.EconomyResponse.ResponseType;
import net.milkbowl.vault2.economy.MultiEconomyResponse;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;

/**
 * W Economy as a native VaultUnlocked economy, for plugins built against its {@code vault2} API.
 * Amounts stay exact (rounded half up to the currency's decimals), the plugin that calls names
 * itself as the actor, and set and transfer are one journalled move each. One currency and no
 * shared accounts. Every UUID has an account at 0, as every player does through Vault. Touch this
 * class only when VaultUnlocked is installed.
 */
// vault2 deprecated some of its own methods, but every economy must still implement them.
@SuppressWarnings("deprecation")
final class VaultUnlockedEconomy implements Economy {

  private static final String FALLBACK_ACTOR = "VaultUnlocked";

  private final Ledger ledger;
  private final Function<UUID, String> names;

  /** @param names a player's last known name, or null */
  VaultUnlockedEconomy(Ledger ledger, Function<UUID, String> names) {
    this.ledger = ledger;
    this.names = names;
  }

  static void register(Plugin plugin, Ledger ledger, Function<UUID, String> names) {
    plugin.getServer().getServicesManager().register(Economy.class, new VaultUnlockedEconomy(ledger, names), plugin,
        ServicePriority.Normal);
  }

  /** The currency with this id (any case), the default for null, or null when there is none. */
  private Currency currency(String id) {
    return id == null ? ledger.currency() : ledger.currency(id.toLowerCase(Locale.ROOT)).orElse(null);
  }

  private static BigDecimal major(long minor, Currency currency) {
    return BigDecimal.valueOf(minor, currency.decimals());
  }

  /** Whole minor units, or -1 for a missing, negative or too large amount. */
  static long minor(BigDecimal amount, Currency currency) {
    if (amount == null || amount.signum() < 0) {
      return -1;
    }
    try {
      return amount.setScale(currency.decimals(), RoundingMode.HALF_UP).unscaledValue().longValueExact();
    } catch (ArithmeticException e) {
      return -1;
    }
  }

  private static Actor actor(String plugin) {
    return Actor.system(plugin == null || plugin.isBlank() ? FALLBACK_ACTOR : plugin);
  }

  private static EconomyResponse ok(BigDecimal amount, BigDecimal balance) {
    return new EconomyResponse(amount, balance, ResponseType.SUCCESS, "");
  }

  private static EconomyResponse fail(BigDecimal balance, String why) {
    return new EconomyResponse(BigDecimal.ZERO, balance, ResponseType.FAILURE, why);
  }

  private static EconomyResponse unknown(String currency) {
    return fail(BigDecimal.ZERO, "Unknown currency " + currency);
  }

  private static final String BAD_AMOUNT = "Amount must be a positive number within the balance limit";

  private long balance(UUID account, Currency currency) {
    return ledger.balance(Account.player(account), currency);
  }

  private EconomyResponse move(String plugin, UUID id, String currencyId, BigDecimal amount, boolean deposit) {
    Currency currency = currency(currencyId);
    if (currency == null) {
      return unknown(currencyId);
    }
    Account account = Account.player(id);
    long minor = minor(amount, currency);
    BigDecimal now = major(balance(id, currency), currency);
    if (minor < 0) {
      return fail(now, BAD_AMOUNT);
    }
    if (minor == 0) {
      return ok(BigDecimal.ZERO, now);
    }
    Result r = deposit
        ? ledger.transfer(Account.WORLD, account, currency, minor, actor(plugin), "VaultUnlocked deposit")
        : ledger.transfer(account, Account.WORLD, currency, minor, actor(plugin), "VaultUnlocked withdraw");
    return switch (r.status()) {
      case OK -> ok(major(minor, currency), major(deposit ? r.toBalance() : r.fromBalance(), currency));
      case INSUFFICIENT_FUNDS -> fail(major(r.fromBalance(), currency), "Insufficient funds");
      case TOO_LARGE -> fail(now, "Balance limit reached");
    };
  }

  private EconomyResponse setTo(String plugin, UUID id, String currencyId, BigDecimal amount) {
    Currency currency = currency(currencyId);
    if (currency == null) {
      return unknown(currencyId);
    }
    long before = balance(id, currency);
    long target = minor(amount, currency);
    if (target < 0) {
      return fail(major(before, currency), BAD_AMOUNT);
    }
    Result r = ledger.set(Account.player(id), currency, target, actor(plugin), "VaultUnlocked set");
    return r.status() == dev.pluglabs.w.api.EconomyService.Status.OK
        ? ok(major(Math.abs(target - before), currency), major(target, currency))
        : fail(major(balance(id, currency), currency), "Balance limit reached");
  }

  private MultiEconomyResponse move(String plugin, UUID from, UUID to, String currencyId, BigDecimal amount) {
    Currency currency = currency(currencyId);
    if (currency == null) {
      return new MultiEconomyResponse(BigDecimal.ZERO, ResponseType.FAILURE, "Unknown currency " + currencyId);
    }
    long minor = minor(amount, currency);
    if (minor < 0) {
      return new MultiEconomyResponse(BigDecimal.ZERO, ResponseType.FAILURE, BAD_AMOUNT);
    }
    if (from.equals(to)) {
      return new MultiEconomyResponse(BigDecimal.ZERO, ResponseType.FAILURE, "Cannot transfer to the same account");
    }
    long fromAfter = balance(from, currency);
    long toAfter = balance(to, currency);
    if (minor > 0) {
      Result r = ledger.transfer(Account.player(from), Account.player(to), currency, minor, actor(plugin), "VaultUnlocked transfer");
      switch (r.status()) {
        case OK -> {
          fromAfter = r.fromBalance();
          toAfter = r.toBalance();
        }
        case INSUFFICIENT_FUNDS -> {
          return new MultiEconomyResponse(BigDecimal.ZERO, ResponseType.FAILURE, "Insufficient funds");
        }
        case TOO_LARGE -> {
          return new MultiEconomyResponse(BigDecimal.ZERO, ResponseType.FAILURE, "Balance limit reached");
        }
      }
    }
    MultiEconomyResponse response = new MultiEconomyResponse(major(minor, currency), ResponseType.SUCCESS, "");
    response.addBalance(from, major(fromAfter, currency));
    response.addBalance(to, major(toAfter, currency));
    return response;
  }

  private EconomyResponse check(UUID id, String currencyId, BigDecimal amount, boolean deposit) {
    Currency currency = currency(currencyId);
    if (currency == null) {
      return unknown(currencyId);
    }
    long now = balance(id, currency);
    long minor = minor(amount, currency);
    if (minor < 0) {
      return fail(major(now, currency), BAD_AMOUNT);
    }
    if (!deposit && now < minor) {
      return fail(major(now, currency), "Insufficient funds");
    }
    if (deposit && Long.MAX_VALUE - now < minor) {
      return fail(major(now, currency), "Balance limit reached");
    }
    return ok(major(minor, currency), major(now, currency));
  }

  // The provider.

  @Override
  public boolean isEnabled() {
    return true;
  }

  @Override
  public String getName() {
    return "W Economy";
  }

  @Override
  public boolean hasSharedAccountSupport() {
    return false;
  }

  @Override
  public boolean hasMultiCurrencySupport() {
    return false;
  }

  // Currencies.

  @Override
  public int fractionalDigits(String pluginName) {
    return ledger.currency().decimals();
  }

  @Override
  public int fractionalDigits(String pluginName, String currency) {
    Currency c = currency(currency);
    return (c == null ? ledger.currency() : c).decimals();
  }

  @Override
  public String format(BigDecimal amount) {
    return ledger.currency().format(amount);
  }

  @Override
  public String format(String pluginName, BigDecimal amount) {
    return format(amount);
  }

  @Override
  public String format(BigDecimal amount, String currency) {
    Currency c = currency(currency);
    return (c == null ? ledger.currency() : c).format(amount);
  }

  @Override
  public String format(String pluginName, BigDecimal amount, String currency) {
    return format(amount, currency);
  }

  @Override
  public boolean hasCurrency(String currency) {
    return currency != null && currency(currency) != null;
  }

  @Override
  public String getDefaultCurrency(String pluginName) {
    return ledger.currency().id();
  }

  @Override
  public String defaultCurrencyNamePlural(String pluginName) {
    return ledger.currency().plural();
  }

  @Override
  public String defaultCurrencyNameSingular(String pluginName) {
    return ledger.currency().singular();
  }

  @Override
  public Collection<String> currencies() {
    return ledger.currencies().stream().map(Currency::id).toList();
  }

  // Accounts: every UUID has one, at 0 until money arrives. Names come from the server.

  @Override
  public boolean createAccount(UUID accountID, String name) {
    return true;
  }

  @Override
  public boolean createAccount(UUID accountID, String name, boolean player) {
    return true;
  }

  @Override
  public boolean createAccount(UUID accountID, String name, String worldName) {
    return true;
  }

  @Override
  public boolean createAccount(UUID accountID, String name, String worldName, boolean player) {
    return true;
  }

  /** Every account with money, by UUID, with the player's last known name or the UUID. */
  @Override
  public Map<UUID, String> getUUIDNameMap() {
    Map<UUID, String> map = new LinkedHashMap<>();
    for (Map.Entry<UUID, Long> e : ledger.top(ledger.currency())) {
      String name = names.apply(e.getKey());
      map.put(e.getKey(), name == null ? e.getKey().toString() : name);
    }
    return map;
  }

  @Override
  public Optional<String> getAccountName(UUID accountID) {
    return Optional.ofNullable(names.apply(accountID));
  }

  @Override
  public boolean hasAccount(UUID accountID) {
    return accountID != null;
  }

  @Override
  public boolean hasAccount(UUID accountID, String worldName) {
    return hasAccount(accountID);
  }

  @Override
  public boolean renameAccount(UUID accountID, String name) {
    return false;
  }

  @Override
  public boolean renameAccount(String pluginName, UUID accountID, String name) {
    return false;
  }

  @Override
  public boolean deleteAccount(String pluginName, UUID accountID) {
    return false;
  }

  @Override
  public boolean accountSupportsCurrency(String pluginName, UUID accountID, String currency) {
    return hasCurrency(currency);
  }

  @Override
  public boolean accountSupportsCurrency(String pluginName, UUID accountID, String currency, String world) {
    return hasCurrency(currency);
  }

  // Balances. Worlds share one balance.

  @Override
  public BigDecimal getBalance(String pluginName, UUID accountID) {
    return getBalance(pluginName, accountID, null, null);
  }

  @Override
  public BigDecimal getBalance(String pluginName, UUID accountID, String world) {
    return getBalance(pluginName, accountID, world, null);
  }

  @Override
  public BigDecimal getBalance(String pluginName, UUID accountID, String world, String currency) {
    Currency c = currency(currency);
    return c == null ? BigDecimal.ZERO : major(balance(accountID, c), c);
  }

  @Override
  public boolean has(String pluginName, UUID accountID, BigDecimal amount) {
    return has(pluginName, accountID, null, null, amount);
  }

  @Override
  public boolean has(String pluginName, UUID accountID, String worldName, BigDecimal amount) {
    return has(pluginName, accountID, worldName, null, amount);
  }

  @Override
  public boolean has(String pluginName, UUID accountID, String worldName, String currency, BigDecimal amount) {
    return check(accountID, currency, amount, false).transactionSuccess();
  }

  @Override
  public EconomyResponse withdraw(String pluginName, UUID accountID, BigDecimal amount) {
    return move(pluginName, accountID, null, amount, false);
  }

  @Override
  public EconomyResponse withdraw(String pluginName, UUID accountID, String worldName, BigDecimal amount) {
    return move(pluginName, accountID, null, amount, false);
  }

  @Override
  public EconomyResponse withdraw(String pluginName, UUID accountID, String worldName, String currency, BigDecimal amount) {
    return move(pluginName, accountID, currency, amount, false);
  }

  @Override
  public EconomyResponse deposit(String pluginName, UUID accountID, BigDecimal amount) {
    return move(pluginName, accountID, null, amount, true);
  }

  @Override
  public EconomyResponse deposit(String pluginName, UUID accountID, String worldName, BigDecimal amount) {
    return move(pluginName, accountID, null, amount, true);
  }

  @Override
  public EconomyResponse deposit(String pluginName, UUID accountID, String worldName, String currency, BigDecimal amount) {
    return move(pluginName, accountID, currency, amount, true);
  }

  @Override
  public EconomyResponse set(String pluginName, UUID accountID, BigDecimal amount) {
    return setTo(pluginName, accountID, null, amount);
  }

  @Override
  public EconomyResponse set(String pluginName, UUID accountID, String worldName, BigDecimal amount) {
    return setTo(pluginName, accountID, null, amount);
  }

  @Override
  public EconomyResponse set(String pluginName, UUID accountID, String worldName, String currency, BigDecimal amount) {
    return setTo(pluginName, accountID, currency, amount);
  }

  @Override
  public MultiEconomyResponse transfer(String pluginName, UUID from, UUID to, BigDecimal amount) {
    return move(pluginName, from, to, null, amount);
  }

  @Override
  public MultiEconomyResponse transfer(String pluginName, UUID from, UUID to, String worldName, BigDecimal amount) {
    return move(pluginName, from, to, null, amount);
  }

  @Override
  public MultiEconomyResponse transfer(String pluginName, UUID from, UUID to, String worldName, String currency, BigDecimal amount) {
    return move(pluginName, from, to, currency, amount);
  }

  @Override
  public EconomyResponse canWithdraw(String pluginName, UUID accountID, BigDecimal amount) {
    return check(accountID, null, amount, false);
  }

  @Override
  public EconomyResponse canWithdraw(String pluginName, UUID accountID, String worldName, BigDecimal amount) {
    return check(accountID, null, amount, false);
  }

  @Override
  public EconomyResponse canWithdraw(String pluginName, UUID accountID, String worldName, String currency, BigDecimal amount) {
    return check(accountID, currency, amount, false);
  }

  @Override
  public EconomyResponse canDeposit(String pluginName, UUID accountID, BigDecimal amount) {
    return check(accountID, null, amount, true);
  }

  @Override
  public EconomyResponse canDeposit(String pluginName, UUID accountID, String worldName, BigDecimal amount) {
    return check(accountID, null, amount, true);
  }

  @Override
  public EconomyResponse canDeposit(String pluginName, UUID accountID, String worldName, String currency, BigDecimal amount) {
    return check(accountID, currency, amount, true);
  }

  // Shared accounts: not supported (hasSharedAccountSupport is false).

  @Override
  public boolean createSharedAccount(String pluginName, UUID accountID, String name, UUID owner) {
    return false;
  }

  @Override
  public boolean isAccountOwner(String pluginName, UUID accountID, UUID uuid) {
    return false;
  }

  @Override
  public boolean setOwner(String pluginName, UUID accountID, UUID uuid) {
    return false;
  }

  @Override
  public boolean isAccountMember(String pluginName, UUID accountID, UUID uuid) {
    return false;
  }

  @Override
  public boolean addAccountMember(String pluginName, UUID accountID, UUID uuid) {
    return false;
  }

  @Override
  public boolean addAccountMember(String pluginName, UUID accountID, UUID uuid, AccountPermission... initialPermissions) {
    return false;
  }

  @Override
  public boolean removeAccountMember(String pluginName, UUID accountID, UUID uuid) {
    return false;
  }

  @Override
  public boolean hasAccountPermission(String pluginName, UUID accountID, UUID uuid, AccountPermission permission) {
    return false;
  }

  @Override
  public boolean updateAccountPermission(String pluginName, UUID accountID, UUID uuid, AccountPermission permission,
      boolean value) {
    return false;
  }
}
