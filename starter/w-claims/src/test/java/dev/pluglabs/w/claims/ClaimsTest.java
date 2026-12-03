package dev.pluglabs.w.claims;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.GroupService.Group;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService.Entry;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.RegionService.Trust;
import dev.pluglabs.w.api.WStorage;
import dev.pluglabs.w.claims.Claims.GroupStatus;
import dev.pluglabs.w.claims.Claims.Outcome;
import dev.pluglabs.w.claims.Claims.Status;
import dev.pluglabs.w.kernel.journal.Journal;
import dev.pluglabs.w.kernel.storage.SqliteStorage;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.world.WorldMock;

class ClaimsTest {

  static final Instant T0 = Instant.parse("2026-11-20T12:00:00Z");
  static final Plugin MODULE = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[] {Plugin.class},
      (proxy, method, args) -> method.getName().equals("getName") ? "w-claims" : null);
  static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-00000000a1e5");
  static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-000000000b0b");
  static final Actor CONSOLE = Actor.system("CONSOLE");

  @TempDir Path dir;
  SqliteStorage storage;
  Journal journal;
  WorldMock world;
  UUID w;

  @BeforeEach
  void open() {
    // Materials in ClaimsConfig need a server.
    world = MockBukkit.mock().addSimpleWorld("world");
    w = world.getUID();
    storage = new SqliteStorage(dir.resolve("w.db"), Logger.getLogger("w-test"));
    journal = new Journal(storage, Clock.fixed(T0, ZoneOffset.UTC));
    journal.ready().join();
  }

  @AfterEach
  void close() {
    storage.close();
    MockBukkit.unmock();
  }

  Claims claims(WStorage on) {
    Claims claims = new Claims(MODULE, on, journal, Clock.fixed(T0, ZoneOffset.UTC),
        uuid -> uuid.equals(ALEX) ? "Alex" : uuid.equals(BOB) ? "Bob" : null, Logger.getLogger("w-test"), () -> ClaimsConfig.DEFAULTS);
    claims.load().join();
    return claims;
  }

  Outcome claim(Claims claims, UUID owner, int x1, int z1, int x2, int z2, long allowance) {
    return claims.create(owner, w, x1, z1, x2, z2, allowance, CONSOLE, "test");
  }

  static long scalar(Connection c, String sql) throws SQLException {
    try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  @Test
  void claimsAreFoundAcrossChunksAndBelowZero() {
    Claims claims = claims(storage);
    Outcome made = claim(claims, ALEX, 20, 20, -20, -20, 10_000);
    assertEquals(Status.OK, made.status());
    assertEquals(41 * 41, made.region().area());
    assertEquals(10_000 - 41 * 41, made.free());
    for (int[] in : new int[][] {{-20, -20}, {20, 20}, {-1, -1}, {0, 0}, {-20, 20}}) {
      assertTrue(claims.regionAt(w, in[0], in[1]).isPresent(), in[0] + "," + in[1]);
    }
    for (int[] out : new int[][] {{21, 0}, {0, -21}, {-21, -21}, {100, 100}}) {
      assertTrue(claims.regionAt(w, out[0], out[1]).isEmpty(), out[0] + "," + out[1]);
    }
    assertTrue(claims.regionAt(UUID.randomUUID(), 0, 0).isEmpty(), "another world");
    assertEquals(List.of(made.region()), claims.regionsOf(ALEX));
    assertEquals(41 * 41, claims.used(ALEX));
    assertTrue(claims.regionAt(new Location(world, -0.5, 70, 19.9)).isPresent());
  }

  @Test
  void refusesNarrowSmallOverlappingAndUnaffordableClaims() {
    Claims claims = claims(storage);
    Outcome narrow = claim(claims, ALEX, 0, 0, 3, 100, 1_000);
    assertEquals(Status.TOO_NARROW, narrow.status());
    assertEquals(5, narrow.needed());
    Outcome small = claim(claims, ALEX, 0, 0, 8, 8, 1_000);
    assertEquals(Status.TOO_SMALL, small.status());
    assertEquals(100, small.needed());

    Region alex = claim(claims, ALEX, 0, 0, 9, 9, 1_000).region();
    Outcome overlap = claim(claims, BOB, 9, 9, 20, 20, 1_000);
    assertEquals(Status.OVERLAPS, overlap.status());
    assertEquals(alex, overlap.conflict());
    Outcome poor = claim(claims, BOB, 100, 100, 120, 120, 400);
    assertEquals(Status.NOT_ENOUGH_BLOCKS, poor.status());
    assertEquals(441, poor.needed());
    assertEquals(400, poor.free());

    assertEquals(Status.OK, claim(claims, BOB, 10, 0, 19, 9, 1_000).status(), "claims may touch");
    assertEquals(Status.NOT_ENOUGH_BLOCKS, claim(claims, ALEX, 50, 50, 80, 80, 1_000).status(),
        "Alex's first claim counts against the allowance");
  }

  @Test
  void resizingPaysOnlyForGrowth() {
    Claims claims = claims(storage);
    long id = claim(claims, ALEX, 0, 0, 9, 9, 200).region().id();
    claim(claims, BOB, 40, 0, 49, 9, 200);

    Outcome grown = claims.resize(id, 0, 0, 19, 9, 200, CONSOLE, "test");
    assertEquals(Status.OK, grown.status());
    assertEquals(100, grown.needed());
    assertEquals(0, grown.free());
    assertEquals(Status.NOT_ENOUGH_BLOCKS, claims.resize(id, 0, 0, 29, 9, 200, CONSOLE, "test").status());

    Outcome shrunk = claims.resize(id, 0, 0, 9, 9, 200, CONSOLE, "test");
    assertEquals(-100, shrunk.needed());
    assertEquals(100, shrunk.free());
    assertTrue(claims.regionAt(w, 15, 5).isEmpty(), "the old edge is free again");

    assertEquals(Status.OVERLAPS, claims.resize(id, 0, 0, 40, 4, 10_000, CONSOLE, "test").status());
    assertEquals(Status.GONE, claims.resize(999, 0, 0, 9, 9, 200, CONSOLE, "test").status());
  }

  @Test
  void trustLevelsCoverTheOnesBelowThem() {
    Claims claims = claims(storage);
    long id = claim(claims, ALEX, 0, 0, 9, 9, 1_000).region().id();
    UUID carol = UUID.randomUUID();
    claims.trust(id, BOB, Trust.CONTAINERS, CONSOLE, "test");
    Region r = claims.byId(id).orElseThrow();
    assertTrue(claims.allows(BOB, r, Trust.ACCESS));
    assertTrue(claims.allows(BOB, r, Trust.CONTAINERS));
    assertFalse(claims.allows(BOB, r, Trust.BUILD));
    assertTrue(claims.allows(ALEX, r, Trust.MANAGE), "owners manage");
    assertFalse(claims.allows(carol, r, Trust.ACCESS));

    claims.trust(id, Region.PUBLIC, Trust.ACCESS, CONSOLE, "test");
    r = claims.byId(id).orElseThrow();
    assertTrue(claims.allows(carol, r, Trust.ACCESS), "public trust is for everyone");
    assertEquals(Trust.CONTAINERS, claims.trustOf(BOB, r), "the higher of a player's and public trust");

    Location inside = new Location(world, 5, 64, 5);
    assertFalse(claims.allows(carol, inside, Trust.BUILD));
    assertTrue(claims.allows(carol, new Location(world, 50, 64, 50), Trust.BUILD), "the wild is open");
    assertTrue(claims.toggleIgnore(carol));
    assertTrue(claims.allows(carol, inside, Trust.BUILD), "/claim ignore");
    assertFalse(claims.toggleIgnore(carol));

    claims.trust(id, BOB, null, CONSOLE, "test");
    assertFalse(claims.allows(BOB, claims.byId(id).orElseThrow(), Trust.CONTAINERS));
  }

  @Test
  void groupMembersShareTheGroupsTrustInTheOwnersClaims() {
    Claims claims = claims(storage);
    long id = claim(claims, ALEX, 0, 0, 9, 9, 1_000).region().id();
    UUID carol = UUID.randomUUID();
    Group crew = claims.createGroup(ALEX, "crew", CONSOLE, "test").group();
    claims.member(crew.id(), BOB, true, CONSOLE, "test");
    claims.trust(id, crew.id(), Trust.BUILD, CONSOLE, "test");
    Region r = claims.byId(id).orElseThrow();
    assertEquals(Trust.BUILD, claims.trustOf(BOB, r));
    assertNull(claims.trustOf(carol, r));

    claims.member(crew.id(), carol, true, CONSOLE, "test");
    assertEquals(Trust.BUILD, claims.trustOf(carol, r), "a member added later is trusted at once");
    assertTrue(claims.allows(carol, new Location(world, 5, 64, 5), Trust.BUILD));
    claims.trust(id, carol, Trust.ACCESS, CONSOLE, "test");
    assertEquals(Trust.BUILD, claims.trustOf(carol, claims.byId(id).orElseThrow()), "the higher of a player's and a group's trust");
    claims.member(crew.id(), BOB, false, CONSOLE, "test");
    assertNull(claims.trustOf(BOB, claims.byId(id).orElseThrow()));

    Group bobs = claims.createGroup(BOB, "crew", CONSOLE, "test").group();
    UUID dave = UUID.randomUUID();
    claims.member(bobs.id(), dave, true, CONSOLE, "test");
    claims.trust(id, bobs.id(), Trust.BUILD, CONSOLE, "test");
    assertNull(claims.trustOf(dave, claims.byId(id).orElseThrow()), "only the owner's groups count");

    long other = claim(claims, BOB, 20, 0, 29, 9, 1_000).region().id();
    claims.trust(other, crew.id(), Trust.ACCESS, CONSOLE, "test");
    assertTrue(claims.deleteGroup(crew.id(), CONSOLE, "test").isPresent());
    assertFalse(claims.byId(id).orElseThrow().trust().containsKey(crew.id()), "deleting a group takes its trust everywhere");
    assertFalse(claims.byId(other).orElseThrow().trust().containsKey(crew.id()));
    assertEquals(Trust.ACCESS, claims.trustOf(carol, claims.byId(id).orElseThrow()), "her own trust stays");
    assertTrue(claims.group(crew.id()).isEmpty());
    assertTrue(claims.deleteGroup(crew.id(), CONSOLE, "test").isEmpty());
  }

  @Test
  void groupNamesAndSizesHaveLimits() {
    Claims claims = claims(storage);
    assertEquals(GroupStatus.OK, claims.createGroup(ALEX, "Crew", CONSOLE, "test").status());
    assertEquals(GroupStatus.TAKEN, claims.createGroup(ALEX, "crew", CONSOLE, "test").status(), "names ignore case");
    assertEquals(GroupStatus.OK, claims.createGroup(BOB, "crew", CONSOLE, "test").status(), "names are per owner");
    assertEquals("Crew", claims.group(ALEX, "CREW").orElseThrow().name());
    assertThrows(IllegalArgumentException.class, () -> claims.createGroup(ALEX, "has space", CONSOLE, "test"));
    assertThrows(IllegalArgumentException.class, () -> claims.createGroup(ALEX, "a".repeat(17), CONSOLE, "test"));
    for (int i = 1; i < Claims.MAX_GROUPS; i++) {
      assertEquals(GroupStatus.OK, claims.createGroup(ALEX, "g" + i, CONSOLE, "test").status());
    }
    assertEquals(GroupStatus.LIMIT, claims.createGroup(ALEX, "one-more", CONSOLE, "test").status());
    assertEquals(List.of("Crew", "g1", "g10"), claims.groupsOf(ALEX).stream().limit(3).map(Group::name).toList(), "sorted by name");

    UUID crew = claims.group(ALEX, "crew").orElseThrow().id();
    for (int i = 0; i < Claims.MAX_MEMBERS; i++) {
      assertEquals(GroupStatus.OK, claims.member(crew, UUID.randomUUID(), true, CONSOLE, "test").status());
    }
    assertEquals(GroupStatus.LIMIT, claims.member(crew, BOB, true, CONSOLE, "test").status());
    UUID someone = claims.group(crew).orElseThrow().members().iterator().next();
    assertEquals(GroupStatus.UNCHANGED, claims.member(crew, someone, true, CONSOLE, "test").status());
    assertEquals(GroupStatus.UNCHANGED, claims.member(crew, BOB, false, CONSOLE, "test").status());
    assertEquals(GroupStatus.GONE, claims.member(UUID.randomUUID(), BOB, true, CONSOLE, "test").status());
  }

  @Test
  void groupsSurviveARestartWithTheirJournal() {
    Claims claims = claims(storage);
    long id = claim(claims, ALEX, 0, 0, 9, 9, 1_000).region().id();
    Group crew = claims.createGroup(ALEX, "crew", Actor.system("Alex"), "/group create crew").group();
    claims.member(crew.id(), BOB, true, Actor.system("Alex"), "/group add crew Bob");
    claims.trust(id, crew.id(), Trust.CONTAINERS, Actor.system("Alex"), "/trust group crew containers");
    claims.flush().join();

    Claims restarted = claims(storage);
    Group loaded = restarted.group(ALEX, "crew").orElseThrow();
    assertEquals(crew.id(), loaded.id());
    assertEquals(Set.of(BOB), loaded.members());
    assertEquals(Trust.CONTAINERS, restarted.trustOf(BOB, restarted.byId(id).orElseThrow()));
    assertEquals(loaded, restarted.group(crew.id()).orElseThrow());

    restarted.deleteGroup(crew.id(), Actor.system("Alex"), "/group delete crew");
    restarted.flush().join();
    Claims again = claims(storage);
    assertTrue(again.groupsOf(ALEX).isEmpty());
    assertTrue(again.byId(id).orElseThrow().trust().isEmpty());

    List<String> types = journal.recent("group", ALEX, 10).join().stream().map(e -> e.event().type()).toList();
    assertEquals(List.of("group.delete", "group.create"), types);
    Entry added = journal.recent("group.member", BOB, 1).join().getFirst();
    assertEquals("{\"group\":\"" + crew.id() + "\",\"name\":\"crew\",\"player\":\"" + BOB + "\",\"member\":true}", added.event().after());
    Entry deleted = journal.recent("group.delete", ALEX, 1).join().getFirst();
    assertEquals("{\"id\":\"" + crew.id() + "\",\"name\":\"crew\",\"members\":[\"" + BOB + "\"],\"claims\":[" + id + "]}",
        deleted.event().before());
    Entry trusted = journal.recent("claim.trust", null, 1).join().getFirst();
    assertEquals("{\"claim\":" + id + ",\"player\":\"group:" + crew.id() + "\",\"level\":\"containers\"}", trusted.event().after());
    assertNull(trusted.event().subject(), "a group is not a player");
  }

  @Test
  void everythingSurvivesARestartWithItsJournal() {
    Claims claims = claims(storage);
    long kept = claim(claims, ALEX, 0, 0, 9, 9, 1_000).region().id();
    long gone = claim(claims, ALEX, 20, 0, 29, 9, 1_000).region().id();
    claims.trust(kept, BOB, Trust.BUILD, Actor.system("Alex"), "/trust Bob build");
    claims.trust(kept, Region.PUBLIC, Trust.ACCESS, CONSOLE, "/trust public access");
    assertEquals(OptionalLong.of(50), claims.addBonus(ALEX, 50, CONSOLE, "/claim give-blocks Alex 50"));
    claims.delete(gone, CONSOLE, "/claim delete");
    claims.flush().join();

    Claims restarted = claims(storage);
    Region r = restarted.regionAt(w, 5, 5).orElseThrow();
    assertEquals(kept, r.id());
    assertEquals(Map.of(BOB, Trust.BUILD, Region.PUBLIC, Trust.ACCESS), r.trust());
    assertTrue(restarted.regionAt(w, 25, 5).isEmpty());
    assertEquals(50, restarted.bonus(ALEX));
    long next = claim(restarted, BOB, 100, 100, 109, 109, 1_000).region().id();
    assertTrue(next > gone, "ids are never reused");

    List<String> types = journal.recent("claim", ALEX, 20).join().stream().map(e -> e.event().type()).toList();
    assertEquals(List.of("claim.delete", "claim.blocks", "claim.create", "claim.create"), types);
    Entry trusted = journal.recent("claim.trust", BOB, 5).join().getFirst();
    assertEquals("/trust Bob build", trusted.event().cause());
    assertEquals("{\"claim\":" + kept + ",\"player\":\"" + BOB + "\",\"level\":\"build\"}", trusted.event().after());
    assertEquals(2, journal.recent("claim.trust", null, 10).join().size(), "public trust is journalled without a subject");
  }

  @Test
  void adoptedClaimsSkipTheSizeAndBlockChecksButNotOverlapsAndSurviveARestart() {
    Claims claims = claims(storage);
    long bobs = claim(claims, BOB, 100, 0, 109, 9, 1_000).region().id();
    Map<UUID, Trust> trust = Map.of(BOB, Trust.BUILD, Region.PUBLIC, Trust.ACCESS);
    // 2 wide and 2,000 long with no claim blocks: another plugin allowed it, so W keeps it.
    List<Outcome> adopted = claims.adopt(List.of(
        new Claims.Adopted("ClaimData/12.yml", w, ALEX, 0, 0, 1, 1_999, trust),
        new Claims.Adopted("ClaimData/13.yml", w, ALEX, 1, 500, 9, 509, Map.of()),
        new Claims.Adopted("ClaimData/14.yml", w, ALEX, 105, 5, 120, 20, Map.of()),
        new Claims.Adopted("ClaimData/15.yml", w, BOB, 50, 50, 59, 59, Map.of())), "claim.import", CONSOLE, "/claim import griefprevention");
    assertEquals(List.of(Status.OK, Status.OVERLAPS, Status.OVERLAPS, Status.OK), adopted.stream().map(Outcome::status).toList());
    assertEquals(adopted.getFirst().region(), adopted.get(1).conflict(), "an earlier claim in the same import");
    assertEquals(bobs, adopted.get(2).conflict().id());
    assertEquals(BOB, claims.regionAt(w, 55, 55).orElseThrow().owner(), "visible before it is saved");
    claims.flush().join();

    Claims restarted = claims(storage);
    Region back = restarted.regionAt(w, 1, 1_000).orElseThrow();
    assertEquals(ALEX, back.owner());
    assertEquals(trust, back.trust());
    assertEquals(2 * 2_000, restarted.used(ALEX));
    assertEquals(BOB, restarted.regionAt(w, 55, 55).orElseThrow().owner());
    List<Entry> imported = journal.recent("claim.import", null, 5).join();
    assertEquals(2, imported.size(), "one event per adopted claim");
    Entry alex = journal.recent("claim.import", ALEX, 5).join().getFirst();
    assertEquals("/claim import griefprevention", alex.event().cause());
    assertEquals(("{\"id\":%d,\"world\":\"%s\",\"min_x\":0,\"min_z\":0,\"max_x\":1,\"max_z\":1999,\"area\":4000,"
        + "\"trust\":{\"%s\":\"build\",\"public\":\"access\"},\"from\":\"ClaimData/12.yml\"}").formatted(back.id(), w, BOB),
        alex.event().after());
    assertTrue(claims.adopt(List.of(), "claim.import", CONSOLE, "nothing").isEmpty());
  }

  @Test
  void subclaimsStayInsideTheirClaimCostNothingAndShareItsTrustUnlessRestricted() {
    Claims claims = claims(storage);
    Region home = claim(claims, ALEX, 0, 0, 19, 19, 1_000).region();
    claims.trust(home.id(), BOB, Trust.CONTAINERS, CONSOLE, "test");
    claims.trust(home.id(), Region.PUBLIC, Trust.ACCESS, CONSOLE, "test");

    // 2x2: subclaims have no minimum size.
    Outcome shop = claims.subdivide(home.id(), 3, 3, 2, 2, CONSOLE, "test");
    assertEquals(Status.OK, shop.status());
    Region sub = shop.region();
    assertEquals(List.of(home.id(), ALEX, 2, 2, 3, 3), List.of(sub.parent(), sub.owner(), sub.minX(), sub.minZ(), sub.maxX(), sub.maxZ()));
    assertFalse(sub.restricted());
    assertEquals(sub, claims.regionAt(w, 2, 3).orElseThrow(), "the subclaim, not the claim around it");
    assertEquals(home.id(), claims.regionAt(w, 4, 4).orElseThrow().id());
    assertEquals(400, claims.used(ALEX), "subclaims cost no claim blocks");
    assertEquals(List.of(home.id()), claims.regionsOf(ALEX).stream().map(Region::id).toList(), "subclaims aren't listed");
    assertEquals(List.of(sub), claims.subclaimsOf(claims.byId(home.id()).orElseThrow()));

    Outcome outside = claims.subdivide(home.id(), 15, 15, 25, 18, CONSOLE, "test");
    assertEquals(Status.OUTSIDE, outside.status());
    assertEquals(home.id(), outside.conflict().id());
    Outcome overlap = claims.subdivide(home.id(), 3, 3, 6, 6, CONSOLE, "test");
    assertEquals(Status.OVERLAPS, overlap.status());
    assertEquals(sub, overlap.conflict());
    assertEquals(Status.OK, claims.subdivide(home.id(), 4, 2, 6, 3, CONSOLE, "test").status(), "siblings may touch");
    assertEquals(Status.GONE, claims.subdivide(sub.id(), 2, 2, 3, 3, CONSOLE, "test").status(), "no subclaims in subclaims");
    assertEquals(Status.GONE, claims.subdivide(999, 2, 2, 3, 3, CONSOLE, "test").status());

    assertEquals(Trust.CONTAINERS, claims.trustOf(BOB, sub), "trust in the claim counts in its subclaims");
    assertEquals(Trust.ACCESS, claims.trustOf(UUID.randomUUID(), sub));
    assertEquals(Trust.MANAGE, claims.trustOf(ALEX, sub));
    claims.trust(sub.id(), BOB, Trust.BUILD, CONSOLE, "test");
    assertEquals(Trust.BUILD, claims.trustOf(BOB, claims.regionAt(w, 2, 2).orElseThrow()), "the higher of the two");
    assertEquals(Trust.CONTAINERS, claims.trustOf(BOB, claims.byId(home.id()).orElseThrow()), "trust in a subclaim stays in it");

    Region restricted = claims.restrict(sub.id(), true, CONSOLE, "/claim restrict").orElseThrow();
    assertTrue(restricted.restricted());
    assertEquals(Trust.BUILD, claims.trustOf(BOB, restricted), "its own trust still counts");
    assertNull(claims.trustOf(UUID.randomUUID(), restricted), "the claim's public trust stops at its edge");
    assertEquals(Trust.MANAGE, claims.trustOf(ALEX, restricted));
    claims.trust(sub.id(), BOB, null, CONSOLE, "test");
    assertNull(claims.trustOf(BOB, claims.byId(sub.id()).orElseThrow()));
    assertTrue(claims.restrict(home.id(), true, CONSOLE, "test").isEmpty(), "only subclaims are restricted");
    assertThrows(IllegalArgumentException.class, () -> new Region(1, w, ALEX, 0, 0, 1, 1, Map.of(), 0, true));

    Outcome cut = claims.resize(home.id(), 19, 19, 3, 0, 1_000, CONSOLE, "test");
    assertEquals(Status.CUTS_SUBCLAIM, cut.status());
    assertEquals(sub.id(), cut.conflict().id());
    assertEquals(Status.OUTSIDE, claims.resize(sub.id(), 2, 2, 25, 3, 0, CONSOLE, "test").status());
    assertEquals(Status.OVERLAPS, claims.resize(sub.id(), 2, 2, 4, 3, 0, CONSOLE, "test").status());
    Outcome moved = claims.resize(sub.id(), 2, 2, 3, 10, 0, CONSOLE, "test");
    assertEquals(Status.OK, moved.status(), "a subclaim's resize needs no claim blocks");
    assertTrue(moved.region().restricted());
    assertEquals(400, claims.used(ALEX));
    assertEquals(Status.OK, claims.resize(home.id(), 19, 19, 0, 0, 1_000, CONSOLE, "a resize that keeps them inside").status());
    claims.flush().join();

    Claims restarted = claims(storage);
    Region back = restarted.regionAt(w, 2, 10).orElseThrow();
    assertEquals(List.of(sub.id(), home.id(), true), List.of(back.id(), back.parent(), back.restricted()));
    assertEquals(2, restarted.subclaimsOf(restarted.byId(home.id()).orElseThrow()).size());
    List<Entry> restricts = journal.recent("claim.restrict", ALEX, 5).join();
    assertEquals("{\"claim\":" + sub.id() + ",\"restricted\":true}", restricts.getFirst().event().after());
  }

  @Test
  void aClaimsSubclaimsGoWithItAndComeBackWithIt() {
    Claims claims = claims(storage);
    Region home = claim(claims, ALEX, 0, 0, 19, 19, 1_000).region();
    Region sub = claims.subdivide(home.id(), 2, 2, 5, 5, CONSOLE, "test").region();
    claims.trust(sub.id(), BOB, Trust.BUILD, CONSOLE, "test");
    claims.restrict(sub.id(), true, CONSOLE, "test");
    Region other = claims.subdivide(home.id(), 10, 10, 12, 12, CONSOLE, "test").region();

    assertTrue(claims.delete(other.id(), CONSOLE, "/claim abandon").isPresent());
    assertEquals(home.id(), claims.regionAt(w, 11, 11).orElseThrow().id(), "removing a subclaim leaves the claim");

    claims.expire(home.id(), InactiveClaims.ACTOR, "test").orElseThrow();
    assertTrue(claims.regionAt(w, 3, 3).isEmpty());
    assertTrue(claims.all().isEmpty(), "its subclaim went with it");
    claims.flush().join();
    storage.read(c -> {
      assertEquals(0, scalar(c, "SELECT COUNT(*) FROM claims_claims"));
      assertEquals(0, scalar(c, "SELECT COUNT(*) FROM claims_trust"), "the subclaim's trust went too");
      return null;
    }).join();

    Claims.Restore restore = claims.restore(ALEX, CONSOLE, "/claim restore Alex").join();
    assertEquals(1, restore.restored());
    Region back = claims.regionAt(w, 3, 3).orElseThrow();
    assertTrue(back.subclaim() && back.restricted());
    assertEquals(Map.of(BOB, Trust.BUILD), back.trust());
    assertEquals(claims.regionAt(w, 15, 15).orElseThrow().id(), back.parent());
    assertFalse(claims.regionAt(w, 11, 11).orElseThrow().subclaim(), "the abandoned subclaim stays gone");
  }

  @Test
  void bonusBlocksNeverGoBelowZeroOrOverflow() {
    Claims claims = claims(storage);
    assertEquals(OptionalLong.of(10), claims.addBonus(ALEX, 10, CONSOLE, "test"));
    assertEquals(OptionalLong.empty(), claims.addBonus(ALEX, -11, CONSOLE, "test"));
    assertEquals(OptionalLong.of(0), claims.addBonus(ALEX, -10, CONSOLE, "test"));
    assertEquals(OptionalLong.of(Long.MAX_VALUE), claims.addBonus(ALEX, Long.MAX_VALUE, CONSOLE, "test"));
    assertEquals(OptionalLong.empty(), claims.addBonus(ALEX, 1, CONSOLE, "test"));
  }

  @Test
  void aFailedWriteKeepsItsChangesForTheNextOne() {
    AtomicBoolean failNext = new AtomicBoolean();
    WStorage flaky = new WStorage() {
      public CompletableFuture<Integer> migrate(String module, List<String> migrations) {
        return storage.migrate(module, migrations);
      }

      public <T> CompletableFuture<T> read(SqlWork<T> work) {
        return storage.read(work);
      }

      public <T> CompletableFuture<T> write(SqlWork<T> work) {
        return storage.write(c -> {
          T result = work.run(c);
          if (failNext.getAndSet(false)) {
            throw new SQLException("disk full");
          }
          return result;
        });
      }
    };
    Claims claims = claims(flaky);
    claim(claims, ALEX, 0, 0, 9, 9, 1_000);
    claims.flush().join();
    failNext.set(true);
    claim(claims, ALEX, 20, 0, 29, 9, 1_000);
    claims.flush().join();
    assertFalse(failNext.get(), "the write queued by that claim failed, and this flush saved it");
    claim(claims, ALEX, 40, 0, 49, 9, 1_000);
    claims.flush().join();

    storage.read(c -> {
      assertEquals(3, scalar(c, "SELECT COUNT(*) FROM claims_claims"));
      assertEquals(3, scalar(c, "SELECT COUNT(*) FROM w_journal WHERE type = 'claim.create'"), "the rolled-back event is written once");
      return null;
    }).join();
  }

  @Test
  void borderPointsFollowTheEdgesNearThePlayer() {
    Region r = new Region(1, w, ALEX, 0, 0, 9, 9, Map.of());
    assertEquals(40, Border.points(r, 5, 5, 24).size(), "11 along north and south, 9 along west and east");
    assertEquals(0, Border.points(r, 100, 100, 24).size());
    List<double[]> west = Border.points(r, 1, 5, 3);
    assertEquals(7, west.size());
    assertTrue(west.stream().allMatch(p -> p[0] == 0), "only the west edge is within 3 blocks");
  }

  @Test
  void configRejectsWhatItCannotUse() {
    assertThrows(IllegalArgumentException.class, () -> new ClaimsConfig("air", 100, 100, 80_000, "1", 5, 100, List.of(), 60, ClaimsConfig.Flags.DEFAULTS, true));
    assertThrows(IllegalArgumentException.class, () -> new ClaimsConfig("no_such_item", 100, 100, 80_000, "1", 5, 100, List.of(), 60, ClaimsConfig.Flags.DEFAULTS, true));
    for (String price : new String[] {"-1", "1.23456", "", "1e3", "ten"}) {
      assertThrows(IllegalArgumentException.class, () -> new ClaimsConfig("stick", 100, 100, 80_000, price, 5, 100, List.of(), 60, ClaimsConfig.Flags.DEFAULTS, true), price);
    }
    assertTrue(new ClaimsConfig("stick", 100, 100, 80_000, "0.00", 5, 100, List.of(), 60, ClaimsConfig.Flags.DEFAULTS, true).buyingOff());
    assertFalse(new ClaimsConfig("stick", 100, 100, 80_000, "0.5", 5, 100, List.of(), 60, ClaimsConfig.Flags.DEFAULTS, true).buyingOff());
    ClaimsConfig noClaims = new ClaimsConfig("stick", 100, 100, 80_000, "1", 5, 100, List.of(world.getKey().toString()), 60, ClaimsConfig.Flags.DEFAULTS, true);
    assertTrue(noClaims.claimsOff(world));
    assertFalse(ClaimsConfig.DEFAULTS.claimsOff(world));
  }

  @Test
  void namesAndFlagsSurviveARestartAndSubclaimsUseTheirClaimsFlags() {
    Claims claims = claims(storage);
    Region home = claim(claims, ALEX, 0, 0, 9, 9, 1_000).region();
    Region barn = claims.subdivide(home.id(), 1, 1, 3, 3, CONSOLE, "test").region();
    assertTrue(claims.rename(home.id(), "Alex's Farm", CONSOLE, "/claim name Alex's Farm").isPresent());
    assertTrue(claims.rename(barn.id(), "Barn", CONSOLE, "test").isPresent());
    assertTrue(claims.setFlag(home.id(), Claims.Flag.PVP, false, CONSOLE, "/claim flag pvp off").isPresent());
    assertTrue(claims.setFlag(home.id(), Claims.Flag.FIRE, true, CONSOLE, "test").isPresent());
    assertTrue(claims.setFlag(barn.id(), Claims.Flag.PVP, true, CONSOLE, "test").isEmpty(), "a subclaim has no flags of its own");
    assertThrows(IllegalArgumentException.class, () -> claims.rename(home.id(), " starts with a space", CONSOLE, "test"));
    claims.flush().join();

    Claims restarted = claims(storage);
    assertEquals("Alex's Farm", restarted.claimName(home.id()));
    assertEquals("Barn", restarted.claimName(barn.id()));
    Region loaded = restarted.byId(home.id()).orElseThrow();
    assertFalse(restarted.flag(loaded, Claims.Flag.PVP));
    assertFalse(restarted.flag(restarted.byId(barn.id()).orElseThrow(), Claims.Flag.PVP), "the barn follows the farm");
    assertTrue(restarted.flag(loaded, Claims.Flag.FIRE));
    assertTrue(restarted.flag(loaded, Claims.Flag.MOBS), "the server default");
    assertFalse(restarted.flag(loaded, Claims.Flag.EXPLOSIONS), "the server default");
    assertEquals(Boolean.FALSE, restarted.flagSet(home.id(), Claims.Flag.PVP));
    assertNull(restarted.flagSet(home.id(), Claims.Flag.MOBS));

    restarted.setFlag(home.id(), Claims.Flag.PVP, null, CONSOLE, "/claim flag pvp default");
    restarted.rename(home.id(), null, CONSOLE, "/claim name off");
    restarted.flush().join();
    Claims again = claims(storage);
    assertNull(again.claimName(home.id()));
    assertNull(again.flagSet(home.id(), Claims.Flag.PVP));
    assertTrue(again.flag(again.byId(home.id()).orElseThrow(), Claims.Flag.PVP));
    assertEquals(Boolean.TRUE, again.flagSet(home.id(), Claims.Flag.FIRE));
  }

  @Test
  void flagsAreStoredAsTextAndNamesAreChecked() {
    Map<Claims.Flag, Boolean> flags = Map.of(Claims.Flag.PVP, false, Claims.Flag.FIRE, true);
    assertEquals(flags, Claims.flags(Claims.flagsText(new java.util.EnumMap<>(flags))));
    assertEquals("pvp=off,fire=on", Claims.flagsText(new java.util.EnumMap<>(flags)));
    assertEquals(Map.of(Claims.Flag.MOBS, true), Claims.flags("mobs=on,floods=off,junk"), "unknown flags are skipped");
    assertEquals(Map.of(), Claims.flags(null));
    for (String ok : List.of("Spawn", "Alex's Farm", "B&B", "1st base", "Église", "a")) {
      assertTrue(Claims.CLAIM_NAME.matcher(ok).matches(), ok);
    }
    for (String bad : List.of("", " Spawn", "<red>Spawn", "§cSpawn", "x".repeat(33), "name\nnext")) {
      assertFalse(Claims.CLAIM_NAME.matcher(bad).matches(), bad);
    }
  }
}
