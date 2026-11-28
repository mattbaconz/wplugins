package dev.pluglabs.w.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService.Currency;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.kernel.WKernelPlugin;
import dev.pluglabs.w.kernel.text.Messages;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.translation.GlobalTranslator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.command.MessageTarget;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class EconomyCommandsTest {

  ServerMock server;
  Ledger ledger;
  PlayerMock alex;
  PlayerMock bob;

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    MockBukkit.load(WKernelPlugin.class);
    ledger = MockBukkit.load(WEconomyPlugin.class).ledger();
    alex = server.addPlayer("Alex");
    bob = server.addPlayer("Bob");
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  long balance(PlayerMock player) {
    return ledger.balance(Account.player(player.getUniqueId()), ledger.currency());
  }

  static final String PREFIX = "Economy » ";

  /** The message as plain English, without the chat prefix. */
  static String said(Component message) {
    String plain = Messages.plain(message);
    return plain.startsWith(PREFIX) ? plain.substring(PREFIX.length()) : plain;
  }

  static List<String> heard(PlayerMock player) {
    return player.getHeardSounds().stream().map(s -> s.getSound()).toList();
  }

  /** Every click payload in the rendered message, depth first. */
  static List<String> clicks(Component message) {
    List<String> out = new ArrayList<>();
    collect(GlobalTranslator.render(message, Locale.US), out);
    return out;
  }

  private static void collect(Component c, List<String> out) {
    if (c.clickEvent() != null) out.add(((ClickEvent.Payload.Text) c.clickEvent().payload()).value());
    c.children().forEach(child -> collect(child, out));
  }

  static String key(MessageTarget target) {
    Component message = target.nextComponentMessage();
    // MockBukkit's console flattens a translatable message to its key.
    return message instanceof TranslatableComponent t ? t.key()
        : message instanceof TextComponent text ? text.content() : String.valueOf(message);
  }

  @Test
  void amountsParseAndFormatInMinorUnits() {
    Currency coins = ledger.currency();
    assertEquals(OptionalLong.of(1250), coins.parse("12.5"));
    assertEquals(OptionalLong.of(1200), coins.parse("12"));
    assertEquals(OptionalLong.of(0), coins.parse("0"));
    for (String bad : new String[] {"12.345", "-1", "1e3", "+5", "", " 5", "1,000", "abc", "99999999999999999999", null}) {
      assertEquals(OptionalLong.empty(), coins.parse(bad), "\"" + bad + "\"");
    }
    assertEquals("1.00 coin", coins.format(100));
    assertEquals("0.50 coins", coins.format(50));
    assertEquals("-12.50 coins", coins.format(-1250));
    assertEquals("1,234,567.89 coins", coins.format(123456789));
    assertEquals("-1,250.00 coins", coins.format(-125000));
    assertEquals("999.00 coins", coins.format(99900));
    Currency euro = new Currency("euro", 2, "euro", "euros", "{amount} {name}", ".");
    assertEquals("1.234,50 euros", euro.format(123450));
    assertEquals("1234.50 euros", new Currency("euro", 2, "euro", "euros", "{amount} {name}", "").format(123450));
    Currency gems = new Currency("gems", 0, "gem", "gems");
    assertEquals("12,000 gems", gems.format(12000));
    assertEquals(OptionalLong.empty(), gems.parse("1.5"));
    assertEquals("1 gem", gems.format(1));
  }

  @Test
  void payMovesMoneyBetweenPlayersThroughBrigadier() throws Exception {
    server.dispatchCommand(server.getConsoleSender(), "eco give Alex 10");
    assertEquals("w-economy.eco.done", key(server.getConsoleSender()));
    assertEquals(1000, balance(alex));

    assertTrue(alex.performCommand("pay Bob 2.5"));
    Component sent = alex.nextComponentMessage();
    assertTrue(Messages.plain(sent).startsWith(PREFIX));
    assertEquals("Sent 2.50 coins to Bob. You have 7.50 coins left.", said(sent));
    assertEquals("w-economy.pay.received", key(bob));
    assertEquals(List.of("minecraft:entity.experience_orb.pickup"), heard(alex));
    assertEquals(List.of("minecraft:block.amethyst_block.chime"), heard(bob));
    assertEquals(750, balance(alex));
    assertEquals(250, balance(bob));

    alex.performCommand("pay Bob 100");
    assertEquals("w-economy.pay.insufficient", key(alex));
    assertEquals("minecraft:block.note_block.bass", heard(alex).getLast());
    alex.performCommand("pay Alex 1");
    assertEquals("w-economy.pay.self", key(alex));
    alex.performCommand("pay NeverJoined 1");
    assertEquals("w-economy.unknown-player", key(alex));
    for (String bad : new String[] {"0", "1.234", "-5"}) {
      alex.performCommand("pay Bob " + bad);
      assertEquals("w-economy.bad-amount", key(alex), bad);
    }
    server.dispatchCommand(server.getConsoleSender(), "pay Bob 1");
    assertEquals("w-economy.pay.players-only", key(server.getConsoleSender()));
    assertEquals(750, balance(alex));
    assertEquals(250, balance(bob));

    alex.performCommand("bal");
    assertEquals("You have 7.50 coins.", said(alex.nextComponentMessage()));
    alex.performCommand("balance Bob");
    assertEquals("Bob has 2.50 coins.", said(alex.nextComponentMessage()));

    ledger.flush().join();
    JournalService.Entry pay = server.getServicesManager().load(JournalService.class)
        .recent("economy.transfer", bob.getUniqueId(), 1).join().getFirst();
    assertEquals(Actor.sender(alex), pay.event().actor());
    assertEquals("/pay Bob 2.5", pay.event().cause());
  }

  @Test
  void ecoNeedsOpAndKeepsPlayersAtOrAboveZero() {
    alex.performCommand("eco give Alex 1000");
    assertEquals(0, balance(alex), "not an op");

    var console = server.getConsoleSender();
    server.dispatchCommand(console, "eco set Bob 5");
    assertEquals("w-economy.eco.done", key(console));
    assertEquals(500, balance(bob));
    server.dispatchCommand(console, "eco set Bob 0");
    key(console);
    assertEquals(0, balance(bob));
    server.dispatchCommand(console, "eco take Bob 1");
    assertEquals("w-economy.eco.insufficient", key(console));
    server.dispatchCommand(console, "eco give Bob 3");
    key(console);
    server.dispatchCommand(console, "eco take Bob 1");
    key(console);
    assertEquals(200, balance(bob));
    assertEquals(-200, ledger.balance(Account.WORLD, ledger.currency()), "the world holds the other side");
  }

  @Test
  void baltopPagesTheRichestPlayers() {
    // An op player, because the console's messages arrive untranslated.
    PlayerMock console = server.addPlayer("Admin");
    console.setOp(true);
    console.performCommand("baltop");
    assertEquals("w-economy.baltop.empty", key(console));
    for (int i = 0; i < 12; i++) {
      server.addPlayer("P" + i);
      console.performCommand("eco give P" + i + " " + (i + 1));
      key(console);
    }
    console.performCommand("baltop");
    assertEquals("Richest players (page 1 of 2)", said(console.nextComponentMessage()));
    Component first = console.nextComponentMessage();
    assertEquals("1. P11 · 12.00 coins", said(first));
    assertEquals(List.of("/pay P11 "), clicks(first), "the name fills in /pay");
    for (int i = 0; i < EconomyCommands.PAGE - 1; i++) {
      console.nextComponentMessage();
    }
    Component turn = console.nextComponentMessage();
    assertEquals("Page 2 »", said(turn));
    assertEquals(List.of("/baltop 2"), clicks(turn));
    assertNull(console.nextComponentMessage());
    console.performCommand("baltop 9");
    assertEquals("Richest players (page 2 of 2)", said(console.nextComponentMessage()));
    assertEquals("11. P1 · 2.00 coins", said(console.nextComponentMessage()));
    assertEquals("12. P0 · 1.00 coin", said(console.nextComponentMessage()));
    Component back = console.nextComponentMessage();
    assertEquals("« Page 1", said(back));
    assertEquals(List.of("/baltop 1"), clicks(back));
    assertNull(console.nextComponentMessage());
  }
}
