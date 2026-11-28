package dev.pluglabs.w.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.kernel.WKernelPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class EssentialsImportTest {

  ServerMock server;
  WEconomyPlugin plugin;
  Ledger ledger;
  PlayerMock admin;
  Path userdata;

  @BeforeEach
  void start() throws IOException {
    server = MockBukkit.mock();
    MockBukkit.load(WKernelPlugin.class);
    plugin = MockBukkit.load(WEconomyPlugin.class);
    ledger = plugin.ledger();
    // An op player, because the console's messages arrive untranslated.
    admin = server.addPlayer("Admin");
    admin.setOp(true);
    userdata = plugin.getDataFolder().toPath().getParent().resolve("Essentials/userdata");
    if (Files.exists(userdata)) {
      try (Stream<Path> files = Files.walk(userdata)) {
        for (Path f : files.sorted(Comparator.reverseOrder()).toList()) {
          Files.delete(f);
        }
      }
    }
    Files.createDirectories(userdata);
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  void user(UUID uuid, String yaml) throws IOException {
    Files.writeString(userdata.resolve(uuid + ".yml"), yaml);
  }

  long balance(UUID player) {
    return ledger.balance(Account.player(player), ledger.currency());
  }

  List<String> replies() {
    List<String> lines = new ArrayList<>();
    for (Component c; (c = admin.nextComponentMessage()) != null; ) {
      lines.add(EconomyCommandsTest.said(c));
    }
    return lines;
  }

  final UUID alex = UUID.fromString("00000000-0000-0000-0000-00000000000a");
  final UUID bob = UUID.fromString("00000000-0000-0000-0000-00000000000b");
  final UUID cara = UUID.fromString("00000000-0000-0000-0000-00000000000c");

  void essentialsServer() throws IOException {
    user(alex, """
        money: '12.5'
        last-account-name: Alex
        homes:
          base: {world: world, x: 1, y: 64, z: 1}
        timestamps: {login: 1, logout: 2}
        """);
    user(bob, "money: 0.005\nlast-account-name: Bob\ntimestamps: {login: 1}\n");
    user(cara, "money: '1000'\nlast-account-name: Cara\n");
    user(UUID.fromString("00000000-0000-0000-0000-0000000000dd"), "money: '-5'\nlast-account-name: Debt\n");
    user(UUID.fromString("00000000-0000-0000-0000-0000000000ee"), "money: lots\n");
    user(UUID.fromString("00000000-0000-0000-0000-0000000000ff"), "money: '50'\nnpc: true\nlast-account-name: town-bank\n");
    Files.writeString(userdata.resolve("notes.yml"), "money: '9'\n");
    Files.writeString(userdata.resolve("readme.txt"), "not a user file");
  }

  @Test
  void dryRunReportsEveryFieldAndProblemAndChangesNothing() throws IOException {
    essentialsServer();
    ledger.transfer(Account.WORLD, Account.player(cara), ledger.currency(), 700, Actor.system("CONSOLE"), "test");
    replies();

    EssentialsImport.Report report = plugin.commands().importNow(admin, true);

    assertEquals(3, report.rows().size());
    assertEquals(700, balance(cara), "dry run");
    assertEquals(0, balance(alex), "dry run");
    List<String> lines = replies();
    assertEquals(List.of(
        "Dry run, nothing changed. Balances in EssentialsX: 3, 1,012.51 coins in all. 3 would change a W balance, 1 of them replacing money the player already has in W.",
        "Imported fields: money (6). Not imported: homes (1), last-account-name (5), npc (1), timestamps (2).",
        "00000000-0000-0000-0000-00000000000b.yml: money 0.005 rounds to 0.01.",
        "00000000-0000-0000-0000-0000000000dd.yml: money -5 is negative, so it was skipped.",
        "00000000-0000-0000-0000-0000000000ee.yml: money lots is not a number, so it was skipped.",
        "00000000-0000-0000-0000-0000000000ff.yml: an NPC account made by another plugin, so it was skipped.",
        "notes.yml: not named after a player UUID, so it was skipped."), lines);
  }

  @Test
  void importSetsEachBalanceOnceAndJournalsIt() throws IOException {
    essentialsServer();
    ledger.transfer(Account.WORLD, Account.player(cara), ledger.currency(), 700, Actor.system("CONSOLE"), "test");
    replies();

    plugin.commands().importNow(admin, false);
    assertEquals(1250, balance(alex));
    assertEquals(1, balance(bob));
    assertEquals(100_000, balance(cara), "replaced, not added");
    assertTrue(replies().getFirst().startsWith("Imported balances from EssentialsX: 3 changed, 1,012.51 coins in all. 1 replaced money"));

    plugin.commands().importNow(admin, false);
    assertTrue(replies().getFirst().startsWith("Imported balances from EssentialsX: 0 changed"), "running it again changes nothing");
    assertEquals(100_000, balance(cara));
    assertEquals(-(1250 + 1 + 100_000), ledger.balance(Account.WORLD, ledger.currency()));

    ledger.flush().join();
    JournalService.Entry entry = server.getServicesManager().load(JournalService.class)
        .recent("economy.transfer", alex, 1).join().getFirst();
    assertEquals("/eco import essentials", entry.event().cause());
    assertEquals(Actor.sender(admin), entry.event().actor());
  }

  @Test
  void missingFolderSaysWhereItLooked() throws IOException {
    Files.delete(userdata);
    assertNull(plugin.commands().importNow(admin, true));
    String line = replies().getFirst();
    assertTrue(line.startsWith("No EssentialsX balances in ") && line.endsWith("userdata."), line);
  }

  @Test
  void playersSeeTenProblemsAndAPointerToTheConsole() throws IOException {
    for (int i = 0; i < 12; i++) {
      Files.writeString(userdata.resolve("bad" + i + ".yml"), "money: '1'\n");
    }
    plugin.commands().importNow(admin, true);
    List<String> lines = replies();
    assertEquals(2 + 10 + 1, lines.size(), String.join("\n", lines));
    assertEquals("…and 2 more. Run the command from the console to see them all.", lines.getLast());
  }

  @Test
  void ecoImportRunsThroughBrigadierForAdminsOnly() throws IOException, InterruptedException {
    user(alex, "money: '3'\n");
    PlayerMock player = server.addPlayer("Player");
    player.performCommand("eco import essentials");
    admin.performCommand("eco import essentials --dry-run");
    assertTrue(awaitReply().startsWith("Dry run, nothing changed. Balances in EssentialsX: 1,"));
    awaitReply();
    assertEquals(0, balance(alex), "the dry run and the refused player changed nothing");

    admin.performCommand("eco import essentials");
    assertTrue(awaitReply().startsWith("Imported balances from EssentialsX: 1 changed"));
    assertEquals(300, balance(alex));
  }

  /** MockBukkit starts Paper async tasks on a tick, so tick until the reply arrives. */
  String awaitReply() throws InterruptedException {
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
