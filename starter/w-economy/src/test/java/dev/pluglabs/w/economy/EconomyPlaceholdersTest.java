package dev.pluglabs.w.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Status;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.PlaceholderService;
import dev.pluglabs.w.kernel.WKernelPlugin;
import dev.pluglabs.w.kernel.placeholder.Placeholders;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class EconomyPlaceholdersTest {

  ServerMock server;
  WEconomyPlugin plugin;
  Placeholders placeholders;

  @BeforeEach
  void setUp() {
    server = MockBukkit.mock();
    MockBukkit.load(WKernelPlugin.class);
    plugin = MockBukkit.load(WEconomyPlugin.class);
    placeholders = (Placeholders) server.getServicesManager().load(PlaceholderService.class);
  }

  @AfterEach
  void tearDown() {
    MockBukkit.unmock();
  }

  void give(PlayerMock player, long minor) {
    assertEquals(Status.OK, plugin.ledger().set(Account.player(player.getUniqueId()), plugin.ledger().currency(), minor,
        Actor.system("CONSOLE"), "test").status());
  }

  @Test
  void balancesAndRanksThroughTheKernel() {
    PlayerMock alex = server.addPlayer("Alex");
    PlayerMock steve = server.addPlayer("Steve");
    give(alex, 1_250);
    give(steve, 100);

    assertEquals("12.50 coins", placeholders.resolve(alex, "economy_balance"));
    assertEquals("12.50", placeholders.resolve(alex, "economy_balance_raw"));
    assertNull(placeholders.resolve(null, "economy_balance"), "no player, no balance");
    assertEquals("Alex", placeholders.resolve(steve, "economy_top_name_1"));
    assertEquals("1.00 coin", placeholders.resolve(null, "economy_top_balance_2"));
    assertEquals("", placeholders.resolve(null, "economy_top_name_3"), "an empty rank is blank, not the raw placeholder");
    assertNull(placeholders.resolve(null, "economy_top_name_0"));
    assertNull(placeholders.resolve(null, "economy_top_name_one"));
  }

  @Test
  void theTopListIsRebuiltOnlyWhenItIsFiveSecondsOld() {
    PlayerMock alex = server.addPlayer("Alex");
    PlayerMock steve = server.addPlayer("Steve");
    give(alex, 500);
    long[] now = {0};
    Placeholders local = new Placeholders();
    new EconomyPlaceholders(plugin.ledger(), uuid -> server.getOfflinePlayer(uuid).getName(), () -> now[0]).register(local, plugin);
    assertEquals("Alex", local.resolve(null, "economy_top_name_1"));

    give(steve, 900);
    now[0] = EconomyPlaceholders.TOP_REFRESH_MILLIS - 1;
    assertEquals("Alex", local.resolve(null, "economy_top_name_1"), "still the cached list");
    now[0] = EconomyPlaceholders.TOP_REFRESH_MILLIS;
    assertEquals("Steve", local.resolve(null, "economy_top_name_1"));
    assertEquals("5.00 coins", local.resolve(null, "economy_top_balance_2"));
  }
}
