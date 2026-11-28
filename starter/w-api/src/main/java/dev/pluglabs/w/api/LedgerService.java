package dev.pluglabs.w.api;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.JournalEvent.Actor;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The record behind {@link EconomyService}: every transfer ever made, never changed or deleted.
 * Registered with Bukkit's ServicesManager by W Economy, for audits and incident tools.
 */
public interface LedgerService {

  /**
   * An account's transfers, newest first. Includes only transfers already in the database; call
   * {@link EconomyService#flush()} first to see the latest.
   *
   * @param limit how many, from 1 to 1000
   */
  CompletableFuture<List<Transaction>> history(Account account, int limit);

  /** One transfer. {@code currency} is the currency id. */
  record Transaction(long id, Instant at, Account from, Account to, String currency, long amount, Actor actor, String cause) {}
}
