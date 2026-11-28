package dev.pluglabs.w.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.kernel.WKernelPlugin;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class JsonBalancesTest {

  ServerMock server;
  WEconomyPlugin plugin;
  Ledger ledger;
  PlayerMock admin;
  PlayerMock alex;
  PlayerMock bob;
  Path exports;

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    MockBukkit.load(WKernelPlugin.class);
    plugin = MockBukkit.load(WEconomyPlugin.class);
    ledger = plugin.ledger();
    // An op player, because the console's messages arrive untranslated.
    admin = server.addPlayer("Admin");
    admin.setOp(true);
    alex = server.addPlayer("Alex");
    bob = server.addPlayer("Bob");
    exports = plugin.getDataFolder().toPath().resolve("exports");
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  long balance(PlayerMock player) {
    return ledger.balance(Account.player(player.getUniqueId()), ledger.currency());
  }

  void set(PlayerMock player, long minor) {
    ledger.set(Account.player(player.getUniqueId()), ledger.currency(), minor, Actor.system("test"), "test");
  }

  List<String> replies() {
    List<String> lines = new ArrayList<>();
    for (Component c; (c = admin.nextComponentMessage()) != null; ) {
      lines.add(EconomyCommandsTest.said(c));
    }
    return lines;
  }

  @Test
  void anExportImportsBackToTheSameBalances() throws Exception {
    set(alex, 1250);
    set(bob, 1);
    JsonBalances.Exported exported = plugin.commands().exportNow(admin);
    String name = exported.file().getFileName().toString();
    assertTrue(name.matches("economy-\\d{8}-\\d{6}\\.json"), name);
    assertEquals(List.of("Exported " + exported.file() + ". Balances: 2, 12.51 coins in all. Load them with /eco import json " + name), replies());
    try (var files = Files.list(exports)) {
      assertEquals(List.of(exported.file()), files.toList(), "no partial file is left behind");
    }

    JsonObject json = JsonParser.parseString(Files.readString(exported.file())).getAsJsonObject();
    assertEquals("w-economy/1", json.get("format").getAsString());
    assertEquals("coins", json.get("currency").getAsString());
    assertEquals(2, json.get("decimals").getAsInt());
    JsonObject first = json.getAsJsonArray("balances").get(0).getAsJsonObject();
    assertEquals(alex.getUniqueId().toString(), first.get("player").getAsString());
    assertEquals("Alex", first.get("name").getAsString());
    assertTrue(first.get("balance").getAsJsonPrimitive().isString(), "balances are strings, not doubles");
    assertEquals("12.50", first.get("balance").getAsString());

    set(alex, 0);
    set(bob, 500);
    plugin.commands().importJsonNow(admin, name, true);
    assertEquals(List.of(
        "Dry run, nothing changed. Balances in " + name + ": 2, 12.51 coins in all. 2 would change a W balance, 1 of them replacing money the player already has in W.",
        "Imported fields: balance (2). Not imported: name (2)."), replies());
    assertEquals(0, balance(alex), "dry run");

    plugin.commands().importJsonNow(admin, name, false);
    assertTrue(replies().getFirst().startsWith("Imported balances from " + name + ": 2 changed, 12.51 coins in all."));
    assertEquals(1250, balance(alex));
    assertEquals(1, balance(bob));
    plugin.commands().importJsonNow(admin, name, false);
    assertTrue(replies().getFirst().startsWith("Imported balances from " + name + ": 0 changed"), "running it again changes nothing");

    List<JournalService.Entry> entries = server.getServicesManager().load(JournalService.class)
        .recent("economy", admin.getUniqueId(), 10).join();
    assertEquals("/eco import json " + name, entries.getFirst().event().cause());
  }

  @Test
  void eachBadEntryIsNamedAndSkipped() throws Exception {
    Files.createDirectories(exports);
    UUID cara = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    Files.writeString(exports.resolve("hand.json"), """
        {"format": "w-economy/1", "currency": "coins", "decimals": 2, "balances": [
          {"player": "%s", "balance": 3},
          {"player": "nope", "balance": "1"},
          {"player": "%s", "balance": "-1"},
          {"player": "%s", "balance": "lots"},
          {"player": "%s", "balance": "1.005"},
          {"player": "%s"},
          "junk"
        ]}
        """.formatted(cara, cara, cara, bob.getUniqueId(), alex.getUniqueId()));
    EssentialsImport.Report report = plugin.commands().importJsonNow(admin, "hand.json", false);
    assertEquals(2, report.rows().size());
    assertEquals(List.of(
        "Imported balances from hand.json: 2 changed, 4.01 coins in all. 0 replaced money the player already had in W.",
        "Imported fields: balance (5). Not imported: none.",
        "hand.json entry 2: player nope isn't a UUID, so it was skipped.",
        "hand.json entry 3: balance -1 is negative, so it was skipped.",
        "hand.json entry 4: balance lots is not a number, so it was skipped.",
        "hand.json entry 5: balance 1.005 rounds to 1.01.",
        "hand.json entry 6: has no balance field, so it was skipped.",
        "hand.json entry 7: player null isn't a UUID, so it was skipped."), replies());
    assertEquals(300, ledger.balance(Account.player(cara), ledger.currency()), "a JSON number works too");
    assertEquals(101, balance(bob));
    assertEquals(0, balance(alex));
  }

  @Test
  void aFileThatIsNotAnExportChangesNothing() throws Exception {
    Files.createDirectories(exports);
    Files.writeString(exports.resolve("loose.json"), "{format: 'w-economy/1'}");
    Files.writeString(exports.resolve("other.json"), "{\"format\": \"w-economy/1\", \"currency\": \"gems\", \"balances\": []}");
    Files.writeString(exports.resolve("notes.txt"), "{}");

    assertNull(plugin.commands().importJsonNow(admin, "loose.json", false));
    String line = replies().getFirst();
    assertTrue(line.contains("loose.json: not valid JSON"), line);
    assertNull(plugin.commands().importJsonNow(admin, "other.json", false));
    assertTrue(replies().getFirst().endsWith("its currency is \"gems\", but this server's is \"coins\""));
    assertNull(plugin.commands().importJsonNow(admin, "notes.txt", false));
    assertTrue(replies().getFirst().startsWith("No export called notes.txt in "));
    assertNull(plugin.commands().importJsonNow(admin, "..", false));
    assertTrue(replies().getFirst().startsWith("No export called .. in "));
  }

  @Test
  void exportAndImportRunThroughBrigadierOffTheTickThread() throws Exception {
    set(alex, 700);
    assertTrue(admin.performCommand("eco export"));
    String done = await();
    assertTrue(done.contains(". Balances: 1, 7.00 coins in all."), done);
    String name = done.substring(done.lastIndexOf(' ') + 1);
    set(alex, 0);
    assertTrue(admin.performCommand("eco import json " + name + " --dry-run"));
    assertTrue(await().startsWith("Dry run, nothing changed. Balances in " + name + ": 1,"));
    replies(); // the fields line
    assertEquals(0, balance(alex), "dry run");
    assertTrue(admin.performCommand("eco import json " + name));
    assertTrue(await().startsWith("Imported balances from " + name + ": 1 changed"));
    assertEquals(700, balance(alex));
  }

  /** MockBukkit starts Paper async tasks on a tick, so tick until the reply arrives. */
  String await() throws InterruptedException {
    long end = System.nanoTime() + 5_000_000_000L;
    while (System.nanoTime() < end) {
      Component c = admin.nextComponentMessage();
      if (c != null) {
        return EconomyCommandsTest.said(c);
      }
      server.getScheduler().performOneTick();
      server.getScheduler().waitAsyncTasksFinished();
      Thread.sleep(10);
    }
    throw new AssertionError("no reply within 5 s");
  }
}
