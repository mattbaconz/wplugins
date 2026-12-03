package dev.pluglabs.w.claims;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.PlaceholderService;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.RegionService.Trust;
import dev.pluglabs.w.kernel.WKernelPlugin;
import dev.pluglabs.w.kernel.placeholder.Placeholders;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

class ClaimsPlaceholdersTest {

  ServerMock server;
  WorldMock world;
  WClaimsPlugin plugin;
  Placeholders placeholders;

  @BeforeEach
  void setUp() {
    server = MockBukkit.mock();
    world = server.addSimpleWorld("world");
    MockBukkit.load(WKernelPlugin.class);
    plugin = MockBukkit.load(WClaimsPlugin.class);
    placeholders = (Placeholders) server.getServicesManager().load(PlaceholderService.class);
  }

  @AfterEach
  void tearDown() {
    MockBukkit.unmock();
  }

  @Test
  void claimsBlocksAndTheClaimAPlayerStandsIn() {
    PlayerMock alex = server.addPlayer("Alex");
    PlayerMock bob = server.addPlayer("Bob");
    // 100 starting blocks and 2 hours at 100 an hour.
    alex.setStatistic(Statistic.PLAY_ONE_MINUTE, 2 * 72_000);
    Region home = plugin.claims().create(alex.getUniqueId(), world.getUID(), 0, 0, 9, 9, 1_000, Actor.player(alex), "test").region();
    plugin.claims().create(alex.getUniqueId(), world.getUID(), 20, 0, 29, 9, 1_000, Actor.player(alex), "test");
    plugin.claims().subdivide(home.id(), 1, 1, 3, 3, Actor.player(alex), "test");

    assertEquals("2", placeholders.resolve(alex, "claims_claims"), "subclaims aren't claims");
    assertEquals("200", placeholders.resolve(alex, "claims_blocks_used"), "subclaims cost nothing");
    assertEquals("300", placeholders.resolve(alex, "claims_blocks_total"));
    assertEquals("100", placeholders.resolve(alex, "claims_blocks_free"));
    assertEquals("0", placeholders.resolve(bob, "claims_claims"));

    bob.teleport(new Location(world, 5.5, 65, 5.5));
    assertEquals("Alex", placeholders.resolve(bob, "claims_here_owner"));
    assertEquals("none", placeholders.resolve(bob, "claims_here_trust"));
    plugin.claims().trust(home.id(), bob.getUniqueId(), Trust.CONTAINERS, Actor.player(alex), "test");
    assertEquals("containers", placeholders.resolve(bob, "claims_here_trust"));
    bob.teleport(new Location(world, 2.5, 65, 2.5));
    assertEquals("containers", placeholders.resolve(bob, "claims_here_trust"), "the claim's trust counts in its subclaim");
    assertEquals("", placeholders.resolve(bob, "claims_here_name"), "an unnamed claim");
    plugin.claims().rename(home.id(), "Alex's Farm", Actor.player(alex), "test");
    assertEquals("Alex's Farm", placeholders.resolve(bob, "claims_here_name"), "an unnamed subclaim shows its claim's name");
    long barn = plugin.claims().regionAt(new Location(world, 2.5, 65, 2.5)).orElseThrow().id();
    plugin.claims().rename(barn, "Barn", Actor.player(alex), "test");
    assertEquals("Barn", placeholders.resolve(bob, "claims_here_name"));
    bob.teleport(new Location(world, 50.5, 65, 50.5));
    assertEquals("", placeholders.resolve(bob, "claims_here_owner"), "the wild is empty");
    assertEquals("", placeholders.resolve(bob, "claims_here_trust"));
    assertEquals("", placeholders.resolve(bob, "claims_here_name"));

    alex.teleport(new Location(world, 5.5, 65, 5.5));
    assertEquals("manage", placeholders.resolve(alex, "claims_here_trust"));
    plugin.claims().create(Region.SERVER, world.getUID(), 40, 40, 49, 49, Long.MAX_VALUE, Actor.player(alex), "test");
    alex.teleport(new Location(world, 45.5, 65, 45.5));
    assertEquals("the server", placeholders.resolve(alex, "claims_here_owner"));

    assertNull(placeholders.resolve(null, "claims_claims"), "no player, no claims");
    OfflinePlayer gone = server.getOfflinePlayer(java.util.UUID.randomUUID());
    assertEquals("0", placeholders.resolve(gone, "claims_blocks_used"), "used blocks work for players who are offline");
    assertNull(placeholders.resolve(gone, "claims_blocks_free"), "free blocks need the player online for their play time");
  }
}
