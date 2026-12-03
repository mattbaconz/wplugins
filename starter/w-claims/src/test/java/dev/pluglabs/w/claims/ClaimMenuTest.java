package dev.pluglabs.w.claims;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.RegionService.Trust;
import dev.pluglabs.w.claims.ClaimMenu.Button;
import dev.pluglabs.w.claims.ClaimMenu.Form;
import dev.pluglabs.w.kernel.WKernelPlugin;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

/** The buttons. MockBukkit can't build dialogs, so the dialogs themselves are checked on a real server. */
class ClaimMenuTest {

  ServerMock server;
  WorldMock world;
  WClaimsPlugin plugin;
  ClaimMenu menu;

  @BeforeEach
  void setUp() {
    server = MockBukkit.mock();
    world = server.addSimpleWorld("world");
    WKernelPlugin kernel = MockBukkit.load(WKernelPlugin.class);
    plugin = MockBukkit.load(WClaimsPlugin.class);
    menu = new ClaimMenu(plugin.claims(), plugin.tool(), kernel.scheduler());
  }

  @AfterEach
  void tearDown() {
    MockBukkit.unmock();
  }

  static List<String> keys(List<Button> buttons) {
    return buttons.stream().map(b -> b.key().substring("w-claims.menu.".length())).toList();
  }

  @Test
  void buttonsFollowWhatThePlayerMayDoWhereTheyStand() {
    PlayerMock alex = server.addPlayer("Alex");
    PlayerMock bob = server.addPlayer("Bob");
    Region home = plugin.claims().create(alex.getUniqueId(), world.getUID(), 0, 0, 9, 9, 1_000, Actor.player(alex), "test").region();
    Region sub = plugin.claims().subdivide(home.id(), 1, 1, 3, 3, Actor.player(alex), "test").region();

    assertEquals(List.of("list"), keys(menu.buttons(alex, null)), "unclaimed land");
    List<Button> mine = menu.buttons(alex, home);
    assertEquals(List.of("trust", "untrust", "trusted", "name", "flags", "subdivide", "abandon", "list"), keys(mine));
    assertEquals(new Button("w-claims.menu.trust", "/trust $(player) $(level)", Form.TRUST), mine.get(0));
    assertEquals(new Button("w-claims.menu.abandon", "/claim abandon", Form.ABANDON), mine.get(6));
    plugin.tool().toggleSubdivide(alex.getUniqueId());
    assertEquals("subdivide-off", keys(menu.buttons(alex, home)).get(5));
    assertEquals(List.of("trust", "untrust", "trusted", "name", "restrict", "remove-subclaim", "list"), keys(menu.buttons(alex, sub)));
    plugin.claims().restrict(sub.id(), true, Actor.player(alex), "test");
    assertEquals("unrestrict", keys(menu.buttons(alex, plugin.claims().byId(sub.id()).orElseThrow())).get(4));

    assertEquals(List.of("list"), keys(menu.buttons(bob, home)), "a visitor can only see their own claims");
    plugin.claims().trust(home.id(), bob.getUniqueId(), Trust.MANAGE, Actor.player(alex), "test");
    assertEquals(List.of("trust", "untrust", "trusted", "list"), keys(menu.buttons(bob, plugin.claims().byId(home.id()).orElseThrow())),
        "a manager trusts others, but only the owner subdivides or abandons");
  }

  @Test
  void bedrockPlayersAreTheOnesFloodgateGaveAnXboxUuid() {
    PlayerMock steve = new PlayerMock(server, ".Steve", new UUID(0, 2_535_400_000_000_000L));
    server.addPlayer(steve);
    assertTrue(ClaimMenu.bedrock(steve));
    assertFalse(ClaimMenu.bedrock(server.addPlayer("Alex")));
  }
}
