package dev.pluglabs.w.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Status;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.LedgerService;
import dev.pluglabs.w.kernel.WKernelPlugin;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class WEconomyPluginTest {

  @Test
  void registersTheLedgerAndJournalsAPayment() {
    ServerMock server = MockBukkit.mock();
    try {
      MockBukkit.load(WKernelPlugin.class);
      WEconomyPlugin plugin = MockBukkit.load(WEconomyPlugin.class);
      EconomyService economy = server.getServicesManager().load(EconomyService.class);
      assertSame(plugin.ledger(), economy);
      assertSame(plugin.ledger(), server.getServicesManager().load(LedgerService.class));

      PlayerMock alex = server.addPlayer("Alex");
      Account account = Account.player(alex.getUniqueId());
      assertEquals(Status.OK, economy.transfer(Account.WORLD, account, economy.currency(), 1_000, Actor.system("CONSOLE"),
          "/eco give Alex 10").status());
      economy.flush().join();
      JournalService.Entry entry = server.getServicesManager().load(JournalService.class)
          .recent("economy.transfer", alex.getUniqueId(), 1).join().getFirst();
      assertEquals("w-economy", entry.module());
      assertEquals(Actor.player(alex), entry.event().subject(), "the name comes from the server");
    } finally {
      MockBukkit.unmock();
    }
  }
}
