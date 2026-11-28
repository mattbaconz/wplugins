package dev.pluglabs.w.claims;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.RegionService.Trust;
import dev.pluglabs.w.kernel.WKernelPlugin;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import org.bukkit.Statistic;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

class GriefPreventionImportTest {

  static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-000000000b0b");
  static final UUID DAVE = UUID.fromString("00000000-0000-0000-0000-00000000da7e");

  ServerMock server;
  WorldMock world;
  WClaimsPlugin plugin;
  Claims claims;
  PlayerMock admin;
  PlayerMock alex;
  PlayerMock cara;
  Path data;

  @BeforeEach
  void start() throws IOException {
    server = MockBukkit.mock();
    world = server.addSimpleWorld("world");
    MockBukkit.load(WKernelPlugin.class);
    plugin = MockBukkit.load(WClaimsPlugin.class);
    claims = plugin.claims();
    // An op player, because the console's messages arrive untranslated.
    admin = server.addPlayer("Admin");
    admin.setOp(true);
    alex = server.addPlayer("Alex");
    // Two hours of play earn 200 claim blocks on top of the 100 everyone starts with.
    alex.setStatistic(Statistic.PLAY_ONE_MINUTE, 2 * 72_000);
    cara = server.addPlayer("Cara");
    data = plugin.getDataFolder().toPath().getParent().resolve("GriefPreventionData");
    if (Files.exists(data)) {
      try (Stream<Path> files = Files.walk(data)) {
        for (Path f : files.sorted(Comparator.reverseOrder()).toList()) {
          Files.delete(f);
        }
      }
    }
    Files.createDirectories(data.resolve("ClaimData"));
    Files.createDirectories(data.resolve("PlayerData"));
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  void claimFile(String name, String yaml) throws IOException {
    Files.writeString(data.resolve("ClaimData").resolve(name), yaml);
  }

  void playerFile(String name, String text) throws IOException {
    Files.writeString(data.resolve("PlayerData").resolve(name), text);
  }

  static String claim(String owner, String lesser, String greater, String extra) {
    return """
        Lesser Boundary Corner: %s
        Greater Boundary Corner: %s
        Owner: '%s'
        Parent Claim ID: -1
        inheritNothing: false
        %s""".formatted(lesser, greater, owner, extra);
  }

  static String subdivision(long parent, String lesser, String greater, boolean inheritNothing, String extra) {
    return claim("", lesser, greater, extra).replace("Parent Claim ID: -1", "Parent Claim ID: " + parent)
        .replace("inheritNothing: false", "inheritNothing: " + inheritNothing);
  }

  /** A GriefPrevention server as its FlatFileDataStore writes it, with every case W reports. */
  void griefPreventionServer() throws IOException {
    UUID a = alex.getUniqueId();
    // GriefPrevention matches world names in any case. Alex is in Builders too, which W drops.
    claimFile("1.yml", claim(a.toString(), "World;0;64;0", "World;19;80;9", """
        Builders: [%s, %s]
        Containers: [public]
        Accessors: ['[some.permission]']
        Managers: [%s]
        """.formatted(BOB, a, cara.getUniqueId())));
    // Alex is in Builders and Accessors: the later list wins, as in GriefPrevention.
    claimFile("2.yml", claim(BOB.toString(), "world;100;0;100", "world;119;0;109", """
        Builders: [%s]
        Accessors: [%s]
        """.formatted(a, a)));
    // A restricted subdivision of claim 1. GriefPrevention writes no owner for one; Alex's own trust is dropped.
    claimFile("3.yml", subdivision(1, "world;2;64;2", "world;5;64;5", true, "Builders: [%s, %s]%n".formatted(BOB, a)));
    // An admin claim: no owner. It becomes a server claim, with its trust.
    claimFile("4.yml", claim("", "world;-50;64;-50", "world;-41;64;-41", "Builders: [%s]%n".formatted(cara.getUniqueId())));
    claimFile("5.yml", claim(a.toString(), "world_nether;0;64;0", "world_nether;9;64;9", ""));
    claimFile("6.yml", claim(BOB.toString(), "world;15;64;5", "world;25;64;15", ""));
    claimFile("7.yml", claim(a.toString(), "world;a;64;0", "world;9;64;9", ""));
    claimFile("8.yml", claim(BOB.toString(), "world;205;64;205", "world;214;64;214", ""));
    claimFile("9.yml", "Owner: [unclosed\n");
    claimFile("10.yml", claim(a.toString(), "world;300;64;300", "world;309;64;309", "Managers: [public]\n"));
    claimFile("11.yml", subdivision(99, "world;400;64;400", "world;405;64;405", false, ""));
    claimFile("12.yml", subdivision(2, "world;115;64;105", "world;125;64;108", false, ""));
    claimFile("13.yml", subdivision(1, "world;4;64;4", "world;8;64;8", false, ""));
    claimFile("_nextClaimID", "11");
    claimFile("notes.txt", "not a claim");
    // Line 1 is unused, line 2 the accrued blocks (starting blocks included), line 3 the bonus.
    playerFile(a.toString(), "\n5000\n250\n\n");
    playerFile(BOB.toString(), "\n50\n0\n\n");
    playerFile(DAVE.toString(), "\nlots\n0\n\n");
    playerFile("$vip", "1000\n");
    playerFile("notes", "hello\n");
    // Cara already claimed land in W where Bob's claim 8 is.
    claims.create(cara.getUniqueId(), world.getUID(), 200, 200, 209, 209, 1_000, Actor.player(cara), "claim tool");
  }

  List<String> replies() {
    List<String> lines = new ArrayList<>();
    for (Component c; (c = admin.nextComponentMessage()) != null; ) {
      lines.add(WClaimsPluginTest.plain(c));
    }
    return lines;
  }

  @Test
  void readsClaimsTrustAndBlocksTheWayGriefPreventionDoes() throws IOException {
    griefPreventionServer();
    GriefPreventionImport.Read read = GriefPreventionImport.read(data, Map.of("world", world.getUID()));

    assertEquals(14, read.files(), "the underscore file is GriefPrevention's own");
    assertEquals(List.of("ClaimData/1.yml", "ClaimData/2.yml", "ClaimData/4.yml", "ClaimData/6.yml", "ClaimData/8.yml", "ClaimData/10.yml"),
        read.claims().stream().map(Claims.Adopted::from).toList());
    Claims.Adopted admin = read.claims().get(2);
    assertEquals(Region.SERVER, admin.owner());
    assertEquals(Map.of(cara.getUniqueId(), Trust.BUILD), admin.trust());
    Claims.Adopted first = read.claims().getFirst();
    assertEquals(List.of(0, 0, 19, 9), List.of(first.minX(), first.minZ(), first.maxX(), first.maxZ()));
    assertEquals(Map.of(BOB, Trust.BUILD, Region.PUBLIC, Trust.CONTAINERS, cara.getUniqueId(), Trust.MANAGE), first.trust());
    Claims.Adopted sub = first.subclaims().getFirst();
    assertEquals(1, first.subclaims().size());
    assertEquals(List.of("ClaimData/3.yml", 2, 2, 5, 5), List.of(sub.from(), sub.minX(), sub.minZ(), sub.maxX(), sub.maxZ()));
    assertEquals(alex.getUniqueId(), sub.owner(), "a subdivision is its claim's owner's");
    assertEquals(Map.of(BOB, Trust.BUILD), sub.trust());
    assertTrue(sub.restricted(), "inheritNothing");
    assertTrue(read.claims().stream().skip(1).allMatch(c -> c.subclaims().isEmpty()));
    assertEquals(Map.of(alex.getUniqueId(), Trust.ACCESS), read.claims().get(1).trust());
    assertEquals(Map.of(Region.PUBLIC, Trust.BUILD), read.claims().getLast().trust());
    assertEquals(Map.of(alex.getUniqueId(), 5250L, BOB, 50L), read.blocks());
    assertEquals(List.of(
        "ClaimData/1.yml trust-skipped [some.permission]",
        "ClaimData/5.yml no-world world_nether",
        "ClaimData/7.yml bad-corner ",
        "ClaimData/9.yml bad-yaml ",
        "ClaimData/10.yml public-manage ",
        "ClaimData/11.yml subclaim-orphan 99",
        "ClaimData/12.yml subclaim-outside ClaimData/2.yml",
        "ClaimData/13.yml subclaim-overlaps ClaimData/3.yml",
        "ClaimData/notes.txt not-a-claim ",
        "PlayerData/$vip group-bonus vip",
        "PlayerData/" + DAVE + " bad-player ",
        "PlayerData/notes not-uuid "), read.problems().stream().map(p -> p.file() + " " + p.key() + " " + p.detail()).toList());

    GriefPreventionImport.Plan plan = GriefPreventionImport.plan(read, claims, plugin.tool()::owner);
    assertEquals(List.of("ClaimData/1.yml", "ClaimData/2.yml", "ClaimData/4.yml", "ClaimData/10.yml"), plan.claims().stream().map(Claims.Adopted::from).toList());
    assertEquals(List.of("ClaimData/6.yml overlaps-import ClaimData/1.yml", "ClaimData/8.yml overlaps Cara"),
        plan.problems().stream().map(p -> p.file() + " " + p.key() + " " + p.detail()).toList());
    assertEquals(Set.of(alex.getUniqueId(), BOB), GriefPreventionImport.players(read, plan.claims()), "the server needs no claim blocks");
  }

  @Test
  void dryRunReportsWhatItWouldDoAndChangesNothing() throws IOException {
    griefPreventionServer();
    replies();

    GriefPreventionImport.Plan plan = plugin.commands().importGriefPrevention(admin, true);

    assertEquals(4, plan.claims().size());
    assertTrue(claims.regionAt(world.getUID(), 5, 5).isEmpty(), "dry run");
    assertEquals(0, claims.bonus(alex.getUniqueId()), "dry run");
    List<String> lines = replies();
    // Alex needs 5,250 and has 300; Bob's claim needs 200 and he has 100.
    assertEquals("Dry run, nothing changed. GriefPrevention claim files: 14. Claims to import: 4 (600 blocks). Subclaims: 1."
        + " Trusted players and groups: 7. Players to top up: 2. Bonus claim blocks to give: 5050, so nobody has fewer than in"
        + " GriefPrevention. Already in W: 0. Skipped: 9.", lines.getFirst());
    assertEquals(List.of(
        "ClaimData/1.yml: [some.permission] isn't a player or public, so that trust was not imported.",
        "ClaimData/5.yml: its world world_nether isn't loaded, so it was skipped. Run the import again once the world is loaded.",
        "ClaimData/7.yml: its corners can't be read, so it was skipped.",
        "ClaimData/9.yml: not valid YAML, so it was skipped.",
        "ClaimData/10.yml: everyone could manage this claim, which W doesn't allow, so everyone can build there instead.",
        "ClaimData/11.yml: a subdivision of claim 99, which wasn't imported, so it was skipped.",
        "ClaimData/12.yml: a subdivision that reaches outside its claim in ClaimData/2.yml, so it was skipped.",
        "ClaimData/13.yml: a subdivision that overlaps the one in ClaimData/3.yml, so it was skipped.",
        "ClaimData/notes.txt: not a GriefPrevention claim file, so it was skipped.",
        "PlayerData/$vip: bonus claim blocks for the permission group vip. W has no group bonuses, so they were not imported.",
        "…and 4 more. Run the command from the console to see them all."), lines.subList(1, lines.size()));
  }

  @Test
  void importAdoptsClaimsTopsUpBlocksAndARepeatChangesNothing() throws IOException {
    griefPreventionServer();
    replies();

    plugin.commands().importGriefPrevention(admin, false);

    assertEquals("GriefPrevention import finished. Claims imported: 4 (600 blocks). Subclaims: 1. Trusted players and groups: 7."
        + " Players topped up: 2. Bonus claim blocks given: 5050. Already in W: 0. Skipped: 9.", replies().getFirst());
    Region alexs = claims.regionAt(world.getUID(), 19, 9).orElseThrow();
    assertEquals(alex.getUniqueId(), alexs.owner());
    assertTrue(claims.allows(BOB, alexs, Trust.BUILD));
    assertTrue(claims.allows(cara.getUniqueId(), alexs, Trust.MANAGE));
    assertTrue(claims.allows(UUID.randomUUID(), alexs, Trust.CONTAINERS), "public containers trust");
    Region sub = claims.regionAt(world.getUID(), 3, 3).orElseThrow();
    assertEquals(List.of(alexs.id(), alex.getUniqueId()), List.of(sub.parent(), sub.owner()));
    assertTrue(sub.restricted());
    assertEquals(List.of(sub), claims.subclaimsOf(alexs));
    assertTrue(claims.allows(BOB, sub, Trust.BUILD));
    assertFalse(claims.allows(cara.getUniqueId(), sub, Trust.ACCESS), "restricted: managing the claim doesn't reach in");
    assertFalse(claims.allows(UUID.randomUUID(), sub, Trust.CONTAINERS), "restricted: nor does public trust");
    assertEquals(List.of(alexs), claims.regionsOf(alex.getUniqueId()).stream().filter(r -> r.minX() == 0).toList(), "subclaims aren't listed");
    assertEquals(BOB, claims.regionAt(world.getUID(), 119, 109).orElseThrow().owner());
    assertEquals(cara.getUniqueId(), claims.regionAt(world.getUID(), 205, 205).orElseThrow().owner(), "Cara's claim is untouched");
    Region spawn = claims.regionAt(world.getUID(), -45, -45).orElseThrow();
    assertEquals(Region.SERVER, spawn.owner(), "admin claims become the server's");
    assertTrue(claims.allows(cara.getUniqueId(), spawn, Trust.BUILD));
    assertFalse(claims.allows(alex.getUniqueId(), spawn, Trust.ACCESS), "Alex has no w.claims.admin");
    assertTrue(claims.allows(admin.getUniqueId(), spawn, Trust.MANAGE), "an online admin manages server claims");
    assertEquals(0, claims.bonus(Region.SERVER));
    assertEquals(5250, claims.allowance(alex), "as many claim blocks as in GriefPrevention");
    assertEquals(4950, claims.bonus(alex.getUniqueId()));
    assertEquals(100, claims.bonus(BOB), "enough for the claim Bob owns");

    plugin.commands().importGriefPrevention(admin, false);
    assertEquals("GriefPrevention import finished. Claims imported: 0 (0 blocks). Subclaims: 0. Trusted players and groups: 0."
        + " Players topped up: 0. Bonus claim blocks given: 0. Already in W: 5. Skipped: 9.", replies().getFirst(),
        "running it again changes nothing; the subclaim came with its claim");
    assertEquals(1, claims.subclaimsOf(alexs).size());
    assertEquals(4950, claims.bonus(alex.getUniqueId()));

    claims.flush().join();
    JournalService journal = server.getServicesManager().load(JournalService.class);
    List<JournalService.Entry> imported = journal.recent("claim.import", alex.getUniqueId(), 10).join();
    assertEquals(2, imported.size());
    assertEquals("/claim import griefprevention", imported.getFirst().event().cause());
    assertEquals(Actor.sender(admin), imported.getFirst().event().actor());
    assertTrue(imported.getLast().event().after().endsWith(",\"from\":\"ClaimData/1.yml\"}"), imported.getLast().event().after());
    JournalService.Entry blocks = journal.recent("claim.blocks", BOB, 1).join().getFirst();
    assertEquals("{\"bonus\":100}", blocks.event().after());
  }

  @Test
  void missingFolderAndDatabaseStorageSayWhy() throws IOException {
    Files.writeString(data.resolve("config.yml"), "GriefPrevention:\n  Database:\n    URL: 'jdbc:mysql://localhost/gp'\n");
    assertNull(plugin.commands().importGriefPrevention(admin, true));
    assertTrue(replies().getFirst().startsWith("GriefPrevention keeps its data in a database on this server"));

    Files.writeString(data.resolve("config.yml"), "GriefPrevention:\n  Database:\n    URL: ''\n");
    assertEquals(0, plugin.commands().importGriefPrevention(admin, true).claims().size(), "an empty URL means files");
    replies();

    Files.delete(data.resolve("ClaimData"));
    assertNull(plugin.commands().importGriefPrevention(admin, true));
    String line = replies().getFirst();
    assertTrue(line.startsWith("No GriefPrevention claims in ") && line.endsWith("ClaimData."), line);
  }

  @Test
  void claimImportRunsThroughBrigadierForAdminsOnly() throws IOException, InterruptedException {
    claimFile("1.yml", claim(alex.getUniqueId().toString(), "world;0;64;0", "world;9;64;9", ""));
    alex.performCommand("claim import griefprevention");
    admin.performCommand("claim import griefprevention --dry-run");
    assertTrue(awaitReply().startsWith("Dry run, nothing changed. GriefPrevention claim files: 1. Claims to import: 1 (100 blocks)."));
    assertTrue(claims.regionAt(world.getUID(), 5, 5).isEmpty(), "the dry run and the refused player changed nothing");

    admin.performCommand("claim import griefprevention");
    assertTrue(awaitReply().startsWith("GriefPrevention import finished. Claims imported: 1 (100 blocks)."));
    assertEquals(alex.getUniqueId(), claims.regionAt(world.getUID(), 5, 5).orElseThrow().owner());
  }

  /** MockBukkit starts Paper async tasks on a tick, so tick until the reply arrives. */
  String awaitReply() throws InterruptedException {
    long end = System.nanoTime() + 5_000_000_000L;
    while (System.nanoTime() < end) {
      Component c = admin.nextComponentMessage();
      if (c != null) {
        return WClaimsPluginTest.plain(c);
      }
      server.getScheduler().performOneTick();
      server.getScheduler().waitAsyncTasksFinished();
      Thread.sleep(10);
    }
    throw new AssertionError("no reply within 5 s");
  }
}
