package dev.pluglabs.w.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.kernel.WKernelPlugin;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import net.milkbowl.vault2.economy.EconomyResponse;
import net.milkbowl.vault2.economy.EconomyResponse.ResponseType;
import net.milkbowl.vault2.economy.MultiEconomyResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;

class VaultUnlockedEconomyTest {

  ServerMock server;
  Ledger ledger;
  VaultUnlockedEconomy vault;
  UUID alex;
  UUID steve;

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    MockBukkit.load(WKernelPlugin.class);
    ledger = MockBukkit.load(WEconomyPlugin.class).ledger();
    // MockBukkit invents a name for any UUID; a real server knows only players who joined.
    vault = new VaultUnlockedEconomy(ledger, uuid -> server.getPlayer(uuid) == null ? null : server.getPlayer(uuid).getName());
    alex = server.addPlayer("Alex").getUniqueId();
    steve = server.addPlayer("Steve").getUniqueId();
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  static BigDecimal d(String value) {
    return new BigDecimal(value);
  }

  JournalService.Entry last(UUID player) {
    ledger.flush().join();
    return server.getServicesManager().load(JournalService.class).recent("economy.transfer", player, 1).join().getFirst();
  }

  @Test
  void depositsAndWithdrawalsAreExactAndNameTheCallingPlugin() {
    EconomyResponse in = vault.deposit("Shop", alex, d("12.345"));
    assertEquals(ResponseType.SUCCESS, in.type);
    assertEquals(d("12.35"), in.amount, "rounded half up to 2 decimals");
    assertEquals(d("12.35"), in.balance);
    assertEquals(-1235, ledger.balance(Account.WORLD, ledger.currency()), "the world paid it");
    assertEquals(Actor.system("Shop"), last(alex).event().actor());
    assertEquals("VaultUnlocked deposit", last(alex).event().cause());

    assertTrue(vault.has("Shop", alex, d("12.35")));
    assertFalse(vault.has("Shop", alex, d("12.36")));
    EconomyResponse broke = vault.withdraw("Shop", alex, "world", d("20"));
    assertEquals(ResponseType.FAILURE, broke.type);
    assertEquals("Insufficient funds", broke.errorMessage);
    assertEquals(d("12.35"), broke.balance);
    assertEquals(ResponseType.SUCCESS, vault.withdraw("", alex, d("2.35")).type);
    assertEquals(Actor.system("VaultUnlocked"), last(alex).event().actor(), "a blank plugin name falls back");
    assertEquals(d("10.00"), vault.getBalance("Shop", alex));
    assertEquals(d("10.00"), vault.balance("Shop", alex, "world_nether", "COINS"), "any world, the id in any case");

    assertEquals(ResponseType.FAILURE, vault.deposit("Shop", alex, d("-1")).type);
    assertEquals(ResponseType.FAILURE, vault.deposit("Shop", alex, d("1e30")).type);
    assertEquals(ResponseType.SUCCESS, vault.deposit("Shop", alex, d("0.001")).type, "rounds to nothing, moves nothing");
    EconomyResponse gems = vault.deposit("Shop", alex, "world", "gems", d("1"));
    assertEquals(ResponseType.FAILURE, gems.type);
    assertEquals("Unknown currency gems", gems.errorMessage);
    assertEquals(d("10.00"), vault.getBalance("Shop", alex));
  }

  @Test
  void setAndTransferAreOneJournalledMoveEach() {
    vault.deposit("Shop", alex, d("10"));
    EconomyResponse set = vault.set("Admin", alex, d("4.50"));
    assertEquals(ResponseType.SUCCESS, set.type);
    assertEquals(d("5.50"), set.amount, "the difference");
    assertEquals(d("4.50"), set.balance);
    assertEquals("VaultUnlocked set", last(alex).event().cause());
    assertEquals(ResponseType.SUCCESS, vault.set("Admin", alex, d("4.50")).type, "already there, nothing moves");

    MultiEconomyResponse paid = vault.transfer("Market", alex, steve, d("1.25"));
    assertEquals(ResponseType.SUCCESS, paid.type());
    assertEquals(d("3.25"), paid.balance(alex).orElseThrow());
    assertEquals(d("1.25"), paid.balance(steve).orElseThrow());
    assertEquals(-450, ledger.balance(Account.WORLD, ledger.currency()), "player to player, the world is not involved");
    assertEquals("VaultUnlocked transfer", last(steve).event().cause());
    assertEquals(Actor.system("Market"), last(steve).event().actor());

    assertEquals(ResponseType.FAILURE, vault.transfer("Market", alex, steve, d("100")).type());
    assertEquals(ResponseType.FAILURE, vault.transfer("Market", alex, alex, d("1")).type());
    assertEquals(d("3.25"), vault.getBalance("Market", alex));
  }

  @Test
  void checksBeforeMovingMoney() {
    vault.deposit("Shop", alex, d("5"));
    assertEquals(ResponseType.SUCCESS, vault.canWithdraw("Shop", alex, d("5")).type);
    assertEquals(ResponseType.FAILURE, vault.canWithdraw("Shop", alex, d("5.01")).type);
    assertEquals(ResponseType.SUCCESS, vault.canDeposit("Shop", alex, d("1")).type);
    assertEquals(ResponseType.FAILURE, vault.canDeposit("Shop", alex, d("92233720368547758")).type, "past the balance limit");
    assertEquals(d("5.00"), vault.getBalance("Shop", alex), "checks move nothing");
  }

  @Test
  void describesOneCurrencyAndImplicitAccounts() {
    assertEquals("W Economy", vault.getName());
    assertFalse(vault.hasMultiCurrencySupport());
    assertFalse(vault.hasSharedAccountSupport());
    assertEquals(2, vault.fractionalDigits("Shop"));
    assertEquals("coins", vault.getDefaultCurrency("Shop"));
    assertEquals(List.of("coins"), List.copyOf(vault.currencies()));
    assertTrue(vault.hasCurrency("Coins"));
    assertFalse(vault.hasCurrency("gems"));
    assertEquals("2.50 coins", vault.format("Shop", d("2.5")));
    assertEquals("1.00 coin", vault.format(d("1"), "coins"));

    UUID town = UUID.randomUUID();
    assertTrue(vault.hasAccount(town), "every UUID has an account");
    assertTrue(vault.createAccount(town, "Town", false));
    assertEquals(ResponseType.SUCCESS, vault.deposit("Towny", town, d("3")).type);
    assertEquals("Alex", vault.getAccountName(alex).orElseThrow());
    vault.deposit("Shop", alex, d("1"));
    assertEquals(List.of(town, alex), List.copyOf(vault.getUUIDNameMap().keySet()), "accounts with money, richest first");
    assertEquals(town.toString(), vault.getUUIDNameMap().get(town), "no name, so the UUID");
    assertFalse(vault.createSharedAccount("Towny", UUID.randomUUID(), "Bank", alex));
  }
}
