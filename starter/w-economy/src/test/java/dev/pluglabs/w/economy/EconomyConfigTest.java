package dev.pluglabs.w.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.kernel.WKernelPlugin;
import dev.pluglabs.w.kernel.text.Messages;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class EconomyConfigTest {

  ServerMock server;
  WEconomyPlugin economy;
  Path configFile;

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    MockBukkit.load(WKernelPlugin.class);
    economy = MockBukkit.load(WEconomyPlugin.class);
    configFile = economy.getDataFolder().toPath().resolve("config.yml");
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  long balance(PlayerMock player) {
    return economy.ledger().balance(Account.player(player.getUniqueId()), economy.ledger().currency());
  }

  /**
   * Runs /wplugins reload as an op and returns what it printed, ending with the summary key. Not from
   * the console: MockBukkit's console flattens a translatable to its key and drops the problem text.
   */
  List<String> reload() throws InterruptedException {
    PlayerMock console = server.getPlayerExact("Ops") instanceof PlayerMock ops ? ops : server.addPlayer("Ops");
    console.setOp(true);
    while (console.nextComponentMessage() != null) {
      // drop earlier output
    }
    console.performCommand("wplugins reload");
    List<String> lines = new ArrayList<>();
    long end = System.nanoTime() + 5_000_000_000L;
    while (System.nanoTime() < end) {
      if (console.nextComponentMessage() instanceof Component c) {
        String line = c instanceof TranslatableComponent t ? t.key() : PlainTextComponentSerializer.plainText().serialize(c);
        if (line.equals("w-kernel.reload.error") || line.equals("w-kernel.reload.warning")) {
          line = Messages.plain(c);
        }
        lines.add(line);
        if (line.equals("w-kernel.reload.done") || line.equals("w-kernel.reload.failed")) {
          return lines;
        }
        continue;
      }
      server.getScheduler().performOneTick();
      server.getScheduler().waitAsyncTasksFinished();
      Thread.sleep(10);
    }
    throw new AssertionError("no reload summary within 5 s: " + lines);
  }

  @Test
  void defaultsAreWrittenAndGiveNothing() throws Exception {
    String yaml = Files.readString(configFile);
    assertTrue(yaml.contains("starting-balance: \"0\"") || yaml.contains("starting-balance: '0'") || yaml.contains("starting-balance: 0"), yaml);
    assertTrue(Files.exists(configFile.resolveSibling("config.schema.json")));

    PlayerMock alex = server.addPlayer("Alex");
    assertEquals(0, balance(alex));
    assertNull(alex.nextComponentMessage());
  }

  @Test
  void newPlayersGetTheStartingBalanceOnce() throws Exception {
    PlayerMock broke = server.addPlayer("Broke");
    server.dispatchCommand(server.getConsoleSender(), "eco give Broke 3");
    server.dispatchCommand(server.getConsoleSender(), "eco take Broke 3");
    assertEquals(0, balance(broke));

    Files.writeString(configFile, "starting-balance: 25\n");
    // Module tests share one classpath, so the kernel also warns about this module's lang file; a server doesn't.
    assertEquals("w-kernel.reload.done", reload().getLast());
    assertEquals("25", economy.config().get().startingBalance());

    PlayerMock cara = server.addPlayer("Cara");
    assertEquals(2500, balance(cara));
    assertEquals("w-economy.welcome", EconomyCommandsTest.key(cara));
    assertEquals(-2500, economy.ledger().balance(Account.WORLD, economy.ledger().currency()), "the grant comes from the world account");

    cara.disconnect();
    cara.reconnect();
    assertEquals(2500, balance(cara), "a reconnect doesn't pay again");
    assertNull(cara.nextComponentMessage());

    broke.disconnect();
    broke.reconnect();
    assertEquals(0, balance(broke), "a player W already moved money for gets nothing, even at 0");
  }

  @Test
  void currencyNamesAndFormatComeFromConfigAndReload() throws Exception {
    assertTrue(Files.readString(configFile).contains("plural: \"coins\""), Files.readString(configFile));
    PlayerMock alex = server.addPlayer("Alex");
    VaultEconomy vault = new VaultEconomy(economy.ledger(), "w-economy");
    assertEquals("12.50 coins", economy.ledger().currency().format(1250));

    Files.writeString(configFile, """
        starting-balance: 1
        currency:
          name: dollar
          plural: dollars
          format: "${amount}"
        """);
    assertEquals("w-kernel.reload.done", reload().getLast());
    assertEquals("$12.50", economy.ledger().currency().format(1250));
    assertEquals("$2.50", vault.format(2.5));
    assertEquals("dollar", vault.currencyNameSingular());
    assertEquals("dollars", vault.currencyNamePlural());
    assertEquals(EconomyService.Status.OK, economy.ledger().transfer(Account.WORLD, Account.player(alex.getUniqueId()), Ledger.COINS, 100,
        Actor.system("test"), "test").status(), "a Currency from before the rename is still the same money");
    assertEquals(100, balance(alex));

    server.dispatchCommand(server.getConsoleSender(), "eco give Alex 1");
    assertTrue(alex.performCommand("balance"));
    assertEquals("You have $2.00.", EconomyCommandsTest.said(alex.nextComponentMessage()));

    Files.writeString(configFile, "currency:\n  name: dollar\n  plural: dollars\n  format: dollars\n");
    List<String> lines = reload();
    assertEquals("w-kernel.reload.failed", lines.getLast(), lines.toString());
    assertTrue(lines.stream().anyMatch(l -> l.contains("currency format must contain {amount}")), lines.toString());
    assertEquals("$12.50", economy.ledger().currency().format(1250), "the previous names stay live");
  }

  @Test
  void aBadValueKeepsThePreviousOne() throws Exception {
    Files.writeString(configFile, "starting-balance: 10\n");
    reload();
    Files.writeString(configFile, "starting-balance: lots\n");
    List<String> lines = reload();
    assertEquals("w-kernel.reload.failed", lines.getLast(), lines.toString());
    assertTrue(lines.stream().anyMatch(l -> l.contains("w-economy/config.yml") && l.contains("starting-balance must be an amount")), lines.toString());
    assertEquals("10", economy.config().get().startingBalance());
    assertEquals(1000, balance(server.addPlayer("Dana")));
  }

  @Test
  void decimalsComeFromConfigUntilMoneyMoves() throws Exception {
    assertTrue(Files.readString(configFile).contains("decimals: 2"), Files.readString(configFile));
    PlayerMock alex = server.addPlayer("Alex");
    server.addPlayer("Cy");
    assertTrue(alex.performCommand("pay Cy 1.234"));
    assertEquals("1.234 isn't an amount. Use a positive number with up to 2 decimals, like 12.50.",
        EconomyCommandsTest.said(alex.nextComponentMessage()));
    Files.writeString(configFile, "starting-balance: 3\ncurrency:\n  decimals: 0\n");
    assertEquals("w-kernel.reload.done", reload().getLast());
    server.dispatchCommand(server.getConsoleSender(), "eco give Alex 1.5");
    assertEquals(0, balance(alex), "whole coins only");
    server.dispatchCommand(server.getConsoleSender(), "eco give Alex 5");
    assertEquals(5, balance(alex));
    assertEquals(3, balance(server.addPlayer("Bea")), "the starting balance is in whole coins too");

    Files.writeString(configFile, "currency:\n  decimals: 2\n");
    assertEquals("w-kernel.reload.done", reload().getLast());
    assertEquals(0, economy.ledger().currency().decimals(), "money has moved, so the decimals stay");
    while (alex.nextComponentMessage() != null) {
      // drop the /eco messages
    }
    assertTrue(alex.performCommand("balance"));
    assertEquals("You have 5 coins.", EconomyCommandsTest.said(alex.nextComponentMessage()));
    assertTrue(alex.performCommand("pay Bea 0.5"));
    assertEquals("0.5 isn't an amount. Use a positive whole number, like 12.", EconomyCommandsTest.said(alex.nextComponentMessage()));

    Files.writeString(configFile, "starting-balance: 1.5\ncurrency:\n  decimals: 0\n");
    List<String> lines = reload();
    assertEquals("w-kernel.reload.failed", lines.getLast(), lines.toString());
    assertTrue(lines.stream().anyMatch(l -> l.contains("with at most 0 decimals")), lines.toString());
  }
}
