package dev.pluglabs.w.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.kernel.WKernelPlugin;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.EconomyResponse.ResponseType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class VaultEconomyTest {

  ServerMock server;
  Ledger ledger;
  VaultEconomy vault;
  PlayerMock alex;

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    MockBukkit.load(WKernelPlugin.class);
    ledger = MockBukkit.load(WEconomyPlugin.class).ledger();
    vault = new VaultEconomy(ledger, "w-economy");
    alex = server.addPlayer("Alex");
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  @Test
  void depositsAndWithdrawalsMoveMoneyThroughTheWorld() {
    EconomyResponse in = vault.depositPlayer(alex, 12.345);
    assertEquals(ResponseType.SUCCESS, in.type);
    assertEquals(12.35, in.amount, "rounded half up to 2 decimals");
    assertEquals(12.35, in.balance);
    assertEquals(-1235, ledger.balance(Account.WORLD, ledger.currency()), "the world paid it");

    assertTrue(vault.has(alex, 12.35));
    assertFalse(vault.has(alex, 12.36));
    EconomyResponse broke = vault.withdrawPlayer(alex, 20);
    assertEquals(ResponseType.FAILURE, broke.type);
    assertEquals("Insufficient funds", broke.errorMessage);
    assertEquals(12.35, broke.balance);

    EconomyResponse out = vault.withdrawPlayer("Alex", 2.35);
    assertEquals(ResponseType.SUCCESS, out.type, "a cached name works");
    assertEquals(10.0, vault.getBalance(alex));
    assertEquals(10.0, vault.getBalance("Alex", "world"));

    for (double bad : new double[] {-1, Double.NaN, Double.POSITIVE_INFINITY, 1e30}) {
      assertEquals(ResponseType.FAILURE, vault.depositPlayer(alex, bad).type, "amount " + bad);
    }
    assertEquals(ResponseType.SUCCESS, vault.depositPlayer(alex, 0.001).type, "rounds to nothing, moves nothing");
    assertEquals(ResponseType.FAILURE, vault.depositPlayer("NeverJoined", 1).type);
    assertFalse(vault.hasAccount("NeverJoined"));
    assertEquals(10.0, vault.getBalance(alex));

    ledger.flush().join();
    JournalService.Entry withdraw = server.getServicesManager().load(JournalService.class)
        .recent("economy.transfer", alex.getUniqueId(), 1).join().getFirst();
    assertEquals(Actor.system("Vault"), withdraw.event().actor(), "no plugin on the stack, so Vault itself");
    assertEquals("Vault withdraw", withdraw.event().cause());
  }

  @Test
  void describesTheCurrency() {
    assertEquals(2, vault.fractionalDigits());
    assertEquals("1.00 coin", vault.format(1));
    assertEquals("2.50 coins", vault.format(2.5));
    assertEquals(ResponseType.NOT_IMPLEMENTED, vault.createBank("bank", alex).type);
    assertFalse(vault.hasBankSupport());
  }
}
