package dev.pluglabs.w.api;

import dev.pluglabs.w.api.JournalEvent.Actor;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * Money on the server, registered with Bukkit's ServicesManager by W Economy.
 *
 * <p>Amounts are whole minor units of a currency (cents when it has 2 decimals), never floating
 * point. Every movement is a transfer between two accounts, so money is never created or destroyed:
 * {@link Account#WORLD} pays out what {@code /eco give} creates and takes in what a shop sink
 * removes, and may go below zero. The balances of one currency always add up to 0.
 *
 * <pre>{@code
 * Result paid = economy.transfer(Account.player(buyer.getUniqueId()), Account.WORLD, economy.currency(),
 *     2_50, Actor.player(buyer), "bought a diamond");
 * if (paid.status() != Status.OK) { ... }
 * }</pre>
 *
 * <p>Calls are safe from any thread and never block: balances are kept in memory and transfers are
 * written to {@link WStorage} in the background, each with an {@code economy.transfer} event in the
 * {@link JournalService}.
 */
public interface EconomyService {

  /** The currency players see by default. */
  Currency currency();

  List<Currency> currencies();

  Optional<Currency> currency(String id);

  /** The balance now, including transfers not yet written to the database. 0 for an unknown account. */
  long balance(Account account, Currency currency);

  /**
   * Moves {@code amount} from one account to another, at once. Player accounts never go below zero;
   * system accounts may.
   *
   * @param actor who did it, such as the paying player, the console or {@code Actor.system("Stonkz")}
   * @param cause why, such as the command line
   * @throws IllegalArgumentException when {@code amount} is not positive, the accounts are the same,
   *     or the currency is not one of {@link #currencies()}
   */
  Result transfer(Account from, Account to, Currency currency, long amount, Actor actor, String cause);

  /** Completes once every transfer made so far is in the database. */
  CompletableFuture<Void> flush();

  /**
   * Who holds money: a player ({@code player:<uuid>}) or a system account ({@code system:<name>}),
   * such as {@link #WORLD} or a plugin's own bank.
   */
  record Account(String id) {

    private static final Pattern SYSTEM = Pattern.compile("[a-z0-9_-]{1,32}");

    /** The world: money enters and leaves the economy through it. */
    public static final Account WORLD = system("world");

    public Account {
      boolean player = id != null && id.startsWith("player:") && parse(id.substring(7)) != null;
      boolean system = id != null && id.startsWith("system:") && SYSTEM.matcher(id.substring(7)).matches();
      if (!player && !system) {
        throw new IllegalArgumentException(
            "account \"" + id + "\" must be player:<uuid> or system:<name> with lowercase letters, digits, _ or -");
      }
    }

    public static Account player(UUID uuid) {
      return new Account("player:" + uuid);
    }

    public static Account system(String name) {
      return new Account("system:" + name);
    }

    /** The player's UUID, or null for a system account. */
    public UUID player() {
      return id.startsWith("player:") ? UUID.fromString(id.substring(7)) : null;
    }

    private static UUID parse(String uuid) {
      try {
        return UUID.fromString(uuid);
      } catch (IllegalArgumentException e) {
        return null;
      }
    }
  }

  /**
   * A currency.
   *
   * @param id lowercase, as stored with every balance and transfer, such as {@code coins}
   * @param decimals how many decimal places one unit has, from 0 to 4
   * @param singular the name for exactly 1, such as {@code coin}
   * @param plural the name for any other amount, such as {@code coins}
   * @param pattern how amounts are written, with {@code {amount}} and optionally {@code {name}},
   *     such as {@code {amount} {name}} or {@code ${amount}}
   * @param thousands the character between thousands, such as {@code ,} for {@code 1,250.00};
   *     {@code .} also makes the decimal mark a comma, as in {@code 1.250,00}; empty for none
   */
  record Currency(String id, int decimals, String singular, String plural, String pattern, String thousands) {

    /** Written as {@code 1,250.50 coins}. */
    public Currency(String id, int decimals, String singular, String plural) {
      this(id, decimals, singular, plural, "{amount} {name}");
    }

    /** Thousands separated by commas. */
    public Currency(String id, int decimals, String singular, String plural, String pattern) {
      this(id, decimals, singular, plural, pattern, ",");
    }

    public Currency {
      if (id == null || !id.matches("[a-z0-9_-]{1,32}")) {
        throw new IllegalArgumentException("currency id \"" + id + "\" must be lowercase letters, digits, _ or -");
      }
      if (decimals < 0 || decimals > 4) {
        throw new IllegalArgumentException("currency " + id + " decimals must be 0 to 4, got " + decimals);
      }
      if (pattern == null || !pattern.contains("{amount}")) {
        throw new IllegalArgumentException("currency " + id + " pattern must contain {amount}, got \"" + pattern + "\"");
      }
      if (thousands == null || thousands.length() > 1 || (thousands.length() == 1 && Character.isDigit(thousands.charAt(0)))) {
        throw new IllegalArgumentException("currency " + id + " thousands must be one character like , or nothing, got \"" + thousands + "\"");
      }
    }

    /** An amount for players, such as {@code 1.00 coin} or {@code 12.50 coins}. */
    public String format(long minor) {
      return format(BigDecimal.valueOf(minor, decimals));
    }

    /** {@code value} rounded half up to {@link #decimals} and written with {@link #pattern}. */
    public String format(BigDecimal value) {
      BigDecimal scaled = value.setScale(decimals, RoundingMode.HALF_UP);
      return pattern.replace("{amount}", grouped(scaled.toPlainString()))
          .replace("{name}", scaled.compareTo(BigDecimal.ONE) == 0 ? singular : plural);
    }

    /** {@code -1234.50} as {@code -1,234.50}, or as {@code -1.234,50} when {@link #thousands} is a dot. */
    private String grouped(String plain) {
      int sign = plain.startsWith("-") ? 1 : 0;
      int dot = plain.indexOf('.');
      StringBuilder out = new StringBuilder(dot < 0 ? plain : plain.substring(0, dot));
      for (int i = out.length() - 3; i > sign; i -= 3) out.insert(i, thousands);
      if (dot >= 0) out.append(thousands.equals(".") ? ',' : '.').append(plain, dot + 1, plain.length());
      return out.toString();
    }

    /**
     * What a player typed, such as {@code 12} or {@code 12.5}, in minor units. Empty unless it is
     * digits with at most {@link #decimals} decimal places and fits a balance.
     */
    public OptionalLong parse(String text) {
      if (text == null || !AMOUNT.matcher(text).matches()) {
        return OptionalLong.empty();
      }
      BigDecimal value = new BigDecimal(text);
      if (value.scale() > decimals) {
        return OptionalLong.empty();
      }
      try {
        return OptionalLong.of(value.movePointRight(decimals).longValueExact());
      } catch (ArithmeticException e) {
        return OptionalLong.empty();
      }
    }

    private static final Pattern AMOUNT = Pattern.compile("\\d{1,19}(\\.\\d{1,4})?");
  }

  /**
   * What a transfer did.
   *
   * @param id the transfer's id, or 0 when it was refused
   * @param fromBalance the payer's balance afterwards (unchanged when refused)
   * @param toBalance the receiver's balance afterwards (unchanged when refused)
   */
  record Result(Status status, long id, long fromBalance, long toBalance) {}

  enum Status {
    OK,
    /** The paying player has less than the amount. */
    INSUFFICIENT_FUNDS,
    /** A balance would pass the largest amount a balance can hold, positive or negative. */
    TOO_LARGE
  }
}
