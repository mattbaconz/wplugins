package dev.pluglabs.w.claims;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.claims.ClaimMaps.Area;
import dev.pluglabs.w.kernel.WKernelPlugin;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

class ClaimMapsTest {

  ServerMock server;
  WorldMock world;
  WClaimsPlugin plugin;

  @BeforeEach
  void setUp() {
    server = MockBukkit.mock();
    world = server.addSimpleWorld("world");
    MockBukkit.load(WKernelPlugin.class);
    plugin = MockBukkit.load(WClaimsPlugin.class);
  }

  @AfterEach
  void tearDown() {
    MockBukkit.unmock();
  }

  /** A map that remembers what it was told to show. */
  static final class Recorder implements ClaimMaps.Layer {
    final List<List<Area>> shown = new ArrayList<>();
    boolean lost;

    @Override
    public void show(List<Area> areas) {
      shown.add(areas);
      lost = false;
    }

    @Override
    public boolean lost() {
      return lost;
    }

    List<Area> last() {
      return shown.isEmpty() ? null : shown.getLast();
    }
  }

  @Test
  void drawsClaimsOnceEachTimeTheyChange() {
    PlayerMock alex = server.addPlayer("Alex");
    Region home = plugin.claims().create(alex.getUniqueId(), world.getUID(), 0, 0, 9, 19, 1_000, Actor.player(alex), "test").region();
    plugin.claims().subdivide(home.id(), 1, 1, 3, 3, Actor.player(alex), "test");
    Region spawn = plugin.claims().create(Region.SERVER, world.getUID(), -50, -50, -41, -41, Long.MAX_VALUE, Actor.player(alex), "test").region();

    ClaimMaps maps = new ClaimMaps(plugin.claims(), id -> id.equals(Region.SERVER) ? "the server" : server.getOfflinePlayer(id).getName(),
        plugin.getLogger());
    Recorder map = new Recorder();
    maps.add(map);
    maps.refresh();
    assertEquals(List.of(
        new Area("claim-" + home.id(), world.getUID(), "Alex's claim", 0, 0, 10, 20, false),
        new Area("claim-" + spawn.id(), world.getUID(), "the server's claim", -50, -50, -40, -40, true)),
        map.last(), "outlines run along block edges, and subclaims aren't drawn");
    assertEquals(ClaimMaps.CLAIM_COLOR, map.last().get(0).color());
    assertEquals(ClaimMaps.SERVER_COLOR, map.last().get(1).color());

    maps.refresh();
    assertEquals(1, map.shown.size(), "nothing changed, nothing drawn");

    plugin.claims().delete(spawn.id(), Actor.player(alex), "test");
    maps.refresh();
    assertEquals(2, map.shown.size());
    assertEquals(List.of("claim-" + home.id()), map.last().stream().map(Area::id).toList());

    maps.redraw();
    maps.refresh();
    assertEquals(3, map.shown.size(), "a map plugin that reloaded gets every claim again");
    map.lost = true;
    maps.refresh();
    assertEquals(4, map.shown.size(), "so does a map that lost its layer");

    assertEquals("Claims", ClaimMaps.layerLabel());
    assertEquals("&lt;b&gt;Tom &amp; &quot;Jo&quot;", ClaimMaps.html("<b>Tom & \"Jo\""));
    assertFalse(plugin.maps().any(), "no web map plugin is installed, so none is drawn on");
  }
}
