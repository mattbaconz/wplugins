package dev.pluglabs.w.economy;

import dev.pluglabs.w.api.EconomyService.Currency;
import dev.pluglabs.w.api.config.Doc;
import dev.pluglabs.w.api.config.Range;

/** {@code plugins/w-economy/config.yml}. */
public record EconomyConfig(
    @Doc("""
        Money a player gets when they join and W Economy has never moved money for them,
        such as a new player. Write it like 100 or 12.50; 0 gives nothing.""")
        String startingBalance,
    @Doc("""
        How money is named and written everywhere: commands, messages and plugins that use Vault.""")
        CurrencySettings currency) {

  public static final EconomyConfig DEFAULTS = new EconomyConfig("0", new CurrencySettings("coin", "coins", "{amount} {name}", ",", 2));

  public record CurrencySettings(
      @Doc("The name for exactly 1, such as coin or dollar.") String name,
      @Doc("The name for any other amount, such as coins or dollars.") String plural,
      @Doc("""
          How an amount is written. {amount} is the number and {name} is the name or plural,
          so "{amount} {name}" gives 12.50 coins and "${amount}" gives $12.50.""")
          String format,
      @Doc("""
          The character between thousands: "," writes 1,250.00 coins, "." writes 1.250,00 coins
          with a decimal comma, and "" writes 1250.00 coins.""")
          String thousands,
      @Doc("""
          Decimal places, 0 to 4: 2 writes 12.50 coins, 0 allows whole coins only.
          Pick it before money moves. Balances are stored in these units, so once W Economy
          has moved money it keeps the decimals it started with.""")
      @Range(min = 0, max = 4) int decimals) {

    public CurrencySettings {
      if (name.isBlank() || plural.isBlank()) {
        throw new IllegalArgumentException("currency name and plural can't be empty");
      }
      if (!format.contains("{amount}")) {
        throw new IllegalArgumentException("currency format must contain {amount}, got \"" + format + "\"");
      }
      if (thousands.length() > 1 || (thousands.length() == 1 && Character.isDigit(thousands.charAt(0)))) {
        throw new IllegalArgumentException("currency thousands must be one character like , or \"\", got \"" + thousands + "\"");
      }
    }
  }

  public EconomyConfig {
    if (coins(currency).parse(startingBalance).isEmpty()) {
      throw new IllegalArgumentException("starting-balance must be an amount like 100 or 12.50 with at most "
          + currency.decimals() + " decimals, got \"" + startingBalance + "\"");
    }
  }

  /** {@link Ledger#COINS} as this file names and writes it. */
  Currency coins() {
    return coins(currency);
  }

  private static Currency coins(CurrencySettings c) {
    return new Currency(Ledger.COINS.id(), c.decimals(), c.name(), c.plural(), c.format(), c.thousands());
  }
}
