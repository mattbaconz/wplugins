package dev.pluglabs.w.claims;

import static dev.pluglabs.w.claims.InactiveClaims.DAY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService.Entry;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.RegionService.Trust;
import dev.pluglabs.w.kernel.WKernelPlugin;
import dev.pluglabs.w.kernel.journal.Journal;
import dev.pluglabs.w.kernel.storage.SqliteStorage;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class InactiveClaimsTest {

  static final long T0 = ClaimsTest.T0.toEpochMilli();
  static final UUID ALEX = ClaimsTest.ALEX;
  static final UUID BOB = ClaimsTest.BOB;
  static final UUID CARA = UUID.fromString("00000000-0000-0000-0000-0000000ca7a0");
  static final Actor CONSOLE = ClaimsTest.CONSOLE;

  /** A clock the test moves. */
  static final class TestClock extends Clock {
    volatile long now = T0;

    @Override
    public long millis() {
      return now;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(now);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }
  }

  @TempDir Path dir;
  ServerMock server;
  UUID w;
  SqliteStorage storage;
  Journal journal;
  final TestClock clock = new TestClock();
  final AtomicReference<ClaimsConfig> config = new AtomicReference<>();
  final Map<UUID, Long> seen = new HashMap<>();
  final List<String> logged = new ArrayList<>();
  final Logger log = Logger.getAnonymousLogger();

  @BeforeEach
  void open() {
    server = MockBukkit.mock();
    w = server.addSimpleWorld("world").getUID();
    // ClaimsConfig checks its tool item against the server, so it can't exist before MockBukkit does.
    config.set(days(60));
    storage = new SqliteStorage(dir.resolve("w.db"), Logger.getLogger("w-test"));
    journal = new Journal(storage, Clock.fixed(ClaimsTest.T0, ZoneOffset.UTC));
    journal.ready().join();
    log.setUseParentHandlers(false);
    log.addHandler(new Handler() {
      public void publish(LogRecord r) {
        logged.add(r.getMessage());
      }

      public void flush() {}

      public void close() {}
    });
  }

  @AfterEach
  void close() {
    storage.close();
    MockBukkit.unmock();
  }

  static ClaimsConfig days(int days) {
    return new ClaimsConfig("golden_shovel", 100, 100, 80_000, "1", 5, 100, List.of(), days, ClaimsConfig.Flags.DEFAULTS, true);
  }

  static String name(UUID player) {
    return player.equals(ALEX) ? "Alex" : player.equals(BOB) ? "Bob" : null;
  }

  Claims claims() {
    Claims claims = new Claims(ClaimsTest.MODULE, storage, journal, clock, InactiveClaimsTest::name, log, config::get);
    claims.load().join();
    return claims;
  }

  InactiveClaims inactive(Claims claims) {
    return new InactiveClaims(claims, config::get, clock, uuid -> seen.getOrDefault(uuid, 0L), InactiveClaimsTest::name, log);
  }

  long claim(Claims claims, UUID owner, int minX, int minZ) {
    return claims.create(owner, w, minX, minZ, minX + 9, minZ + 9, 10_000, CONSOLE, "claim tool").region().id();
  }

  static List<String> describe(List<InactiveClaims.Owner> owners) {
    return owners.stream().map(o -> (o.owner().equals(CARA) ? "Cara" : name(o.owner())) + " "
        + o.claims().stream().map(Region::id).toList()).toList();
  }

  @Test
  void claimsGoOnceTheirOwnerIsAwayLongEnoughButNotBeforeTheyHaveBeenInWThatLong() {
    Claims claims = claims();
    long a1 = claim(claims, ALEX, 0, 0);
    long a2 = claim(claims, ALEX, 20, 0);
    long b = claim(claims, BOB, 100, 0);
    long c = claim(claims, CARA, 200, 0);
    claims.trust(a1, BOB, Trust.BUILD, CONSOLE, "/trust Bob");
    claims.trust(a1, Region.PUBLIC, Trust.ACCESS, CONSOLE, "/trust public access");
    // Alex left long before the claims came to W, as after an import. Cara was never online.
    seen.put(ALEX, T0 - 100 * DAY);
    seen.put(BOB, T0 + 30 * DAY);
    InactiveClaims inactive = inactive(claims);

    InactiveClaims.Plan early = inactive.plan(T0 + 59 * DAY);
    assertEquals(List.of(), early.due(), "no claim has been in W for 60 days");
    assertEquals(List.of("Cara [" + c + "]", "Alex [" + a1 + ", " + a2 + "]"), describe(early.soon()), "longest gone first");
    InactiveClaims.Plan day60 = inactive.plan(T0 + 60 * DAY);
    assertEquals(List.of("Cara [" + c + "]", "Alex [" + a1 + ", " + a2 + "]"), describe(day60.due()));
    assertEquals(List.of(), day60.soon(), "Bob was online on day 30, so his claim is due on day 90");
    assertEquals(List.of("Bob [" + b + "]"), describe(inactive.plan(T0 + 84 * DAY).soon()));

    clock.now = T0 + 61 * DAY;
    assertEquals(3, inactive.sweep());
    assertEquals(List.of(b), claims.all().stream().map(Region::id).toList());
    assertEquals(List.of(
        "Removed 1 claim of " + CARA + " (" + c + "), never online on this server. /claim restore " + CARA + " brings them back.",
        "Removed 2 claims of Alex (" + a1 + ", " + a2 + "), not online for 161 days. /claim restore Alex brings them back."), logged);
    assertEquals(0, inactive.sweep(), "nothing left to remove");

    claims.flush().join();
    List<Entry> alex = journal.recent("claim.expire", ALEX, 5).join();
    assertEquals(2, alex.size());
    Entry first = alex.getLast();
    assertEquals("W Claims", first.event().actor().name());
    assertEquals("Alex", first.event().subject().name());
    assertEquals("not online for 161 days; inactive-days is 60", first.event().cause());
    assertEquals(("{\"id\":%d,\"world\":\"%s\",\"min_x\":0,\"min_z\":0,\"max_x\":9,\"max_z\":9,\"area\":100,"
        + "\"trust\":{\"%s\":\"build\",\"public\":\"access\"}}").formatted(a1, w, BOB), first.event().before());
    assertEquals("never online on this server; inactive-days is 60", journal.recent("claim.expire", CARA, 1).join().getFirst().event().cause());
  }

  @Test
  void zeroDaysKeepsClaimsForeverAndARestartKeepsWhenClaimsCameToW() {
    Claims claims = claims();
    long a = claim(claims, ALEX, 0, 0);
    claims.flush().join();
    config.set(days(0));
    clock.now = T0 + 10_000 * DAY;
    InactiveClaims inactive = inactive(claims);
    assertEquals(new InactiveClaims.Plan(0, List.of(), List.of()), inactive.plan(clock.now));
    assertEquals(0, inactive.sweep());

    Claims restarted = claims();
    assertEquals(T0, restarted.createdAt(a), "read back from the database, not the time of the restart");
    config.set(days(60));
    assertEquals(1, inactive(restarted).sweep());
  }

  @Test
  void restoreBringsClaimsBackWithTheirTrustUnlessTheLandIsClaimedAgain() {
    Claims claims = claims();
    long a1 = claim(claims, ALEX, 0, 0);
    long a2 = claim(claims, ALEX, 20, 0);
    claims.trust(a1, BOB, Trust.BUILD, CONSOLE, "/trust Bob");
    claims.trust(a1, Region.PUBLIC, Trust.ACCESS, CONSOLE, "/trust public access");
    seen.put(ALEX, T0 - 100 * DAY);
    seen.put(BOB, T0 + 1_000 * DAY);
    clock.now = T0 + 61 * DAY;
    InactiveClaims inactive = inactive(claims);
    assertEquals(2, inactive.sweep());
    long bobs = claims.create(BOB, w, 25, 5, 34, 14, 10_000, CONSOLE, "claim tool").region().id();

    Claims.Restore restore = claims.restore(ALEX, CONSOLE, "/claim restore Alex").join();
    assertEquals(1, restore.restored());
    assertEquals(0, restore.already());
    Map.Entry<Claims.Adopted, Region> blocked = restore.blocked().entrySet().iterator().next();
    assertEquals("claim:" + a2, blocked.getKey().from());
    assertEquals(bobs, blocked.getValue().id(), "Bob claimed part of that land");
    Region back = claims.regionAt(w, 5, 5).orElseThrow();
    assertTrue(back.id() > bobs, "a new id");
    assertEquals(ALEX, back.owner());
    assertEquals(Map.of(BOB, Trust.BUILD, Region.PUBLIC, Trust.ACCESS), back.trust());
    assertEquals(clock.now, claims.createdAt(back.id()), "it counts as new, so the next check keeps it");
    assertTrue(inactive.plan(clock.now + DAY).due().isEmpty());

    assertEquals(new Claims.Restore(0, 1, Map.of(blocked.getKey(), blocked.getValue())),
        claims.restore(ALEX, CONSOLE, "/claim restore Alex").join(), "asked again, nothing changes");
    assertEquals(new Claims.Restore(0, 0, Map.of()), claims.restore(BOB, CONSOLE, "/claim restore Bob").join());
    claims.flush().join();
    List<Entry> restored = journal.recent("claim.restore", ALEX, 5).join();
    assertEquals(1, restored.size());
    assertEquals("/claim restore Alex", restored.getFirst().event().cause());
    assertEquals(("{\"id\":%d,\"world\":\"%s\",\"min_x\":0,\"min_z\":0,\"max_x\":9,\"max_z\":9,\"area\":100,"
        + "\"trust\":{\"%s\":\"build\",\"public\":\"access\"},\"from\":\"claim:%d\"}").formatted(back.id(), w, BOB, a1),
        restored.getFirst().event().after());

    // Removed again later: the land is in the journal twice but comes back once.
    clock.now = T0 + 200 * DAY;
    assertEquals(1, inactive.sweep());
    assertEquals(new Claims.Restore(1, 0, Map.of(blocked.getKey(), blocked.getValue())),
        claims.restore(ALEX, CONSOLE, "/claim restore Alex").join());
    assertEquals(1, claims.regionsOf(ALEX).size());

    Region again = claims.regionsOf(ALEX).getFirst();
    claims.flush().join();
    Claims restarted = claims();
    assertEquals(again, restarted.byId(again.id()).orElseThrow());
    assertEquals(clock.now, restarted.createdAt(again.id()));
  }

  @Test
  void inactiveAndRestoreAreAdminCommands() throws InterruptedException {
    MockBukkit.load(WKernelPlugin.class);
    WClaimsPlugin plugin = MockBukkit.load(WClaimsPlugin.class);
    PlayerMock admin = server.addPlayer("Admin");
    admin.setOp(true);
    PlayerMock alex = server.addPlayer("Alex");
    Claims claims = plugin.claims();

    admin.performCommand("claim inactive");
    assertEquals("Days offline before a player's claims are removed: 60. Next check in 0h 1m.", awaitReply(admin));
    assertEquals("No claims are due for removal at the next check or the week after it.", awaitReply(admin));

    Region region = claims.create(alex.getUniqueId(), w, 0, 0, 9, 9, 1_000, Actor.player(alex), "claim tool").region();
    claims.expire(region.id(), InactiveClaims.ACTOR, "test");
    alex.performCommand("claim restore Alex");
    admin.performCommand("claim restore Nobody");
    assertEquals("No player called Nobody has joined this server.", awaitReply(admin));
    admin.performCommand("claim restore Alex");
    assertEquals("Restored Alex's claims removed for inactivity. Brought back: 1. Already back: 0. Still removed because the land is"
        + " claimed again: 0.", awaitReply(admin));
    assertEquals(1, claims.regionsOf(alex.getUniqueId()).size(), "the player's own restore did nothing");
    admin.performCommand("claim restore " + alex.getUniqueId());
    assertTrue(awaitReply(admin).contains("Brought back: 0. Already back: 1."), "a UUID works too");

    plugin.commands().owners(admin, "w-claims.inactive.due", List.of(
        new InactiveClaims.Owner(alex.getUniqueId(), System.currentTimeMillis() - 75 * DAY - 60_000, List.of(region)),
        new InactiveClaims.Owner(CARA, 0, List.of(region))));
    List<String> lines = replies(admin);
    assertEquals(List.of("Claims the next check removes: 2", "▸ Alex, last online 75d ago: claims " + region.id()), lines.subList(0, 2));
    // MockBukkit names unknown UUIDs Player0 and so on, where Paper has no name and the line shows the UUID.
    assertTrue(lines.get(2).endsWith(", never online on this server: claims " + region.id()), lines.get(2));
  }

  static List<String> replies(PlayerMock player) {
    List<String> lines = new ArrayList<>();
    for (Component c; (c = player.nextComponentMessage()) != null; ) {
      lines.add(WClaimsPluginTest.plain(c));
    }
    return lines;
  }

  /** MockBukkit starts Paper async tasks on a tick, so tick until the reply arrives. */
  String awaitReply(PlayerMock player) throws InterruptedException {
    long end = System.nanoTime() + 5_000_000_000L;
    while (System.nanoTime() < end) {
      Component c = player.nextComponentMessage();
      if (c != null) {
        return WClaimsPluginTest.plain(c);
      }
      server.getScheduler().performOneTick();
      // Draining all MockBukkit tasks would advance time to the scheduled inactivity sweep.
      Thread.sleep(10);
    }
    throw new AssertionError("no reply within 5 s");
  }
}
