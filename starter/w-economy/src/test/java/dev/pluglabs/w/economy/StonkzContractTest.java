package dev.pluglabs.w.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.kernel.WKernelPlugin;
import java.util.UUID;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * W Economy as Stonkz and Stonkz Lite use Vault: {@code EconomyBridge.createVault} finds the
 * provider, and {@code VaultEconomyAdapter} calls {@code has}, {@code withdrawPlayer},
 * {@code depositPlayer} and {@code getBalance} with doubles. A buy is has, then withdraw, then a
 * deposit refund if delivery fails; a sale or a shop payout is a deposit, to an offline seller too.
 */
class StonkzContractTest {

  ServerMock server;
  Ledger ledger;
  PlayerMock alex;

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    MockBukkit.createMockPlugin("Vault");
    MockBukkit.load(WKernelPlugin.class);
    ledger = MockBukkit.load(WEconomyPlugin.class).ledger();
    alex = server.addPlayer("Alex");
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  /** As {@code EconomyBridge.createVault} in stonkz-common finds it. */
  Economy stonkzLookup() {
    assertNotNull(server.getPluginManager().getPlugin("Vault"));
    RegisteredServiceProvider<Economy> rsp = server.getServicesManager().getRegistration(Economy.class);
    assertNotNull(rsp, "W Economy registers with Vault when Vault is installed");
    return rsp.getProvider();
  }

  // The three calls exactly as VaultEconomyAdapter makes them.
  static boolean has(Economy economy, OfflinePlayer player, double amount) {
    return player != null && amount >= 0 && economy.has(player, amount);
  }

  static boolean withdraw(Economy economy, OfflinePlayer player, double amount) {
    EconomyResponse response = economy.withdrawPlayer(player, amount);
    return response != null && response.transactionSuccess();
  }

  static boolean deposit(Economy economy, OfflinePlayer player, double amount) {
    EconomyResponse response = economy.depositPlayer(player, amount);
    return response != null && response.transactionSuccess();
  }

  void set(UUID player, long minor) {
    ledger.set(Account.player(player), ledger.currency(), minor, Actor.system("test"), "test");
  }

  @Test
  void stonkzFindsWEconomyThroughVault() {
    Economy economy = stonkzLookup();
    assertInstanceOf(VaultEconomy.class, economy);
    assertTrue(economy.isEnabled());
    assertFalse(economy.hasBankSupport());
  }

  @Test
  void aBuyChecksWithdrawsAndRefunds() {
    Economy economy = stonkzLookup();
    set(alex.getUniqueId(), 2000);

    double total = 0.1 * 3; // 0.30000000000000004, as a price times an amount comes out
    assertTrue(has(economy, alex, total));
    assertTrue(withdraw(economy, alex, total));
    assertEquals(19.7, economy.getBalance(alex));

    double tooMuch = 19.99 * 3;
    assertFalse(has(economy, alex, tooMuch), "Stonkz stops here and buys nothing");
    assertFalse(withdraw(economy, alex, tooMuch), "and a withdraw without has can't overdraw");
    assertEquals(19.7, economy.getBalance(alex));

    assertTrue(withdraw(economy, alex, 4.25));
    assertTrue(deposit(economy, alex, 4.25), "the refund when the items don't fit");
    assertEquals(19.7, economy.getBalance(alex));
    assertEquals(-1970, ledger.balance(Account.WORLD, ledger.currency()), "money only moved between Alex and the world");
  }

  @Test
  void hasAgreesWithWithdrawAtTheRoundingEdge() {
    Economy economy = stonkzLookup();
    for (double amount : new double[] {12.34, 12.344, 12.3449999, 12.345, 12.35, 0.004, 0.005}) {
      set(alex.getUniqueId(), 1234);
      assertEquals(has(economy, alex, amount), withdraw(economy, alex, amount), "amount " + amount);
    }
  }

  @Test
  void aShopPaysAnOfflineSeller() {
    Economy economy = stonkzLookup();
    PlayerMock bob = server.addPlayer("Bob");
    UUID seller = bob.getUniqueId();
    bob.disconnect();

    OfflinePlayer offline = server.getOfflinePlayer(seller); // PlayerShopMenu: Bukkit.getOfflinePlayer(shop.playerUuid())
    assertFalse(offline.isOnline());
    assertTrue(deposit(economy, offline, 5.5));
    assertEquals(5.5, economy.getBalance(offline));
    assertEquals(550, ledger.balance(Account.player(seller), ledger.currency()));

    assertFalse(deposit(economy, offline, -1), "Stonkz never sends a negative, and W refuses one anyway");
    assertFalse(economy.has((OfflinePlayer) null, 1));
  }
}
