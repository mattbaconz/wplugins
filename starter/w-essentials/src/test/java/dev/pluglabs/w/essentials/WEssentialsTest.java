package dev.pluglabs.w.essentials;

import static org.junit.jupiter.api.Assertions.*;

import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.kernel.WKernelPlugin;
import dev.pluglabs.w.kernel.text.Messages;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.Location;
import org.bukkit.Material;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.sound.AudioExperience;
import org.mockbukkit.mockbukkit.world.WorldMock;

class WEssentialsTest {

  ServerMock server;
  WorldMock world;
  WKernelPlugin kernel;
  WEssentialsPlugin plugin;
  PlayerMock alex;
  PlayerMock bob;

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    world = server.addSimpleWorld("world");
    kernel = MockBukkit.load(WKernelPlugin.class);
    plugin = MockBukkit.load(WEssentialsPlugin.class);
    plugin.store().ready().join();
    plugin.teleporter().teleportFn = (p, loc) -> java.util.concurrent.CompletableFuture.completedFuture(p.teleport(loc));
    alex = server.addPlayer("Alex");
    bob = server.addPlayer("Bob");
    drain(alex);
    drain(bob);
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  private static void drain(PlayerMock p) {
    while (p.nextComponentMessage() != null) {}
  }

  private static final String PREFIX = "Essentials » ";

  /** The next chat line without the theme prefix, which {@link #everyResultLineStartsWithThePrefix} checks. */
  private static String said(PlayerMock p) {
    String line = Messages.plain(p.nextComponentMessage());
    return line.startsWith(PREFIX) ? line.substring(PREFIX.length()) : line;
  }

  private static List<String> heard(PlayerMock p) {
    return p.getHeardSounds().stream().map(AudioExperience::getSound).toList();
  }

  /** The first click event's command in {@code message} as {@code viewer} sees it, depth-first. */
  private static List<String> clicks(Component message) {
    List<String> out = new ArrayList<>();
    collectClicks(GlobalTranslator.render(message, Locale.US), out);
    return out;
  }

  private static void collectClicks(Component c, List<String> out) {
    if (c.clickEvent() != null) out.add(((ClickEvent.Payload.Text) c.clickEvent().payload()).value());
    c.children().forEach(child -> collectClicks(child, out));
  }

  @Test
  void everyResultLineStartsWithThePrefix() {
    assertTrue(alex.performCommand("sethome base"));
    assertEquals("Essentials » Home base saved (1/3).", Messages.plain(alex.nextComponentMessage()));
    assertEquals(List.of("minecraft:entity.experience_orb.pickup"), heard(alex));
    assertTrue(alex.performCommand("home nowhere"));
    assertEquals("Essentials » You don't have a home named nowhere.", Messages.plain(alex.nextComponentMessage()));
    assertEquals("minecraft:block.note_block.bass", heard(alex).get(1));
  }

  @Test
  void tpaButtonsRunTheCommandForTheSender() {
    assertTrue(alex.performCommand("tpa Bob"));
    Component received = bob.nextComponentMessage();
    assertEquals("Essentials » Alex wants to teleport to you. [Accept] [Deny]", Messages.plain(received));
    assertEquals(List.of("/tpaccept Alex", "/tpdeny Alex"), clicks(received));
    assertEquals(List.of("minecraft:block.note_block.pling"), heard(bob));
  }

  /** /homes itself also opens a dialog, which MockBukkit can't build, so this renders its chat line directly. */
  @Test
  void homeListEntriesAreClickable() {
    Component list = Component.translatable("w-essentials.home.list", Argument.numeric("count", 2), Argument.numeric("max", 3),
        Argument.component("list", Feedback.clickList(List.of("base", "farm"), "/home ", "w-essentials.home.list")));
    assertEquals("Essentials » Your homes (2/3): base, farm", Messages.plain(list));
    assertEquals(List.of("/home base", "/home farm"), clicks(list));
  }

  @Test
  void warmupCountsDownAboveTheHotbarAndMovingCancelsIt() {
    Location dest = new Location(world, 300, 70, 300);
    bob.setLocation(new Location(world, 0, 64, 0));
    plugin.teleporter().teleportWithWarmup(bob, dest, 2, Component.translatable("w-essentials.spawn.teleported"));
    assertEquals("Teleporting in 2s · don't move", Messages.plain(bob.nextActionBar()));
    server.getScheduler().performTicks(20);
    assertEquals("Teleporting in 1s · don't move", Messages.plain(bob.nextActionBar()));
    assertEquals(0, bob.getLocation().getBlockX(), "no teleport before the countdown ends");
    server.getScheduler().performTicks(20);
    assertEquals(300, bob.getLocation().getBlockX());
    assertEquals("Teleported to spawn.", said(bob));
    assertEquals(List.of("minecraft:block.note_block.hat", "minecraft:block.note_block.hat", "minecraft:entity.enderman.teleport"), heard(bob));

    bob.getHeardSounds().clear();
    plugin.teleporter().teleportWithWarmup(bob, new Location(world, 0, 64, 0), 3, null);
    bob.simulatePlayerMove(new Location(world, 305, 70, 300));
    assertEquals("Teleport cancelled because you moved or took damage.", said(bob));
    server.getScheduler().performTicks(80);
    assertEquals(305, bob.getLocation().getBlockX(), "a cancelled warmup never teleports");
    assertEquals("minecraft:block.note_block.bass", heard(bob).getLast());
  }

  @Test
  void homesWarpsSpawnAndBackWorkWithLimits() {
    alex.setLocation(new Location(world, 100, 64, 200));
    assertTrue(alex.performCommand("sethome base"));
    assertEquals("Home base saved (1/3).", said(alex));
    assertTrue(alex.performCommand("sethome farm"));
    assertEquals("Home farm saved (2/3).", said(alex));
    assertTrue(alex.performCommand("sethome mine"));
    assertEquals("Home mine saved (3/3).", said(alex));
    assertTrue(alex.performCommand("sethome extra"));
    assertEquals("You already have the maximum of 3 homes. Delete one with /delhome first.", said(alex));

    // Permission override expands home limit.
    alex.addAttachment(plugin, "w.essentials.homes.5", true);
    assertTrue(alex.performCommand("sethome extra"));
    assertEquals("Home extra saved (4/5).", said(alex));

    // Delete home and teleport to remaining home.
    assertTrue(alex.performCommand("delhome mine"));
    assertEquals("Deleted home mine.", said(alex));
    alex.setLocation(new Location(world, 0, 70, 0));
    assertTrue(alex.performCommand("home base"));
    assertEquals("Teleported to home base.", said(alex));
    assertEquals(100, alex.getLocation().getBlockX());

    // /back returns to (0, 70, 0).
    assertTrue(alex.performCommand("back"));
    assertEquals("Returned to your previous location.", said(alex));
    assertEquals(0, alex.getLocation().getBlockX());

    // Warps & spawn with admin perm.
    alex.addAttachment(plugin, "w.essentials.admin", true);
    alex.setLocation(new Location(world, 10, 65, -20));
    assertTrue(alex.performCommand("setwarp shop"));
    assertEquals("Warp shop saved.", said(alex));
    assertTrue(alex.performCommand("setspawn"));
    assertEquals("Server spawn set here.", said(alex));

    bob.setLocation(new Location(world, 500, 80, 500));
    assertTrue(bob.performCommand("warp shop"));
    assertEquals("Teleported to warp shop.", said(bob));
    assertEquals(10, bob.getLocation().getBlockX());

    bob.setLocation(new Location(world, 300, 80, 300));
    assertTrue(bob.performCommand("spawn"));
    assertEquals("Teleported to spawn.", said(bob));
    assertEquals(10, bob.getLocation().getBlockX());
  }

  @Test
  void tpaAcceptDenyAndToggleWork() {
    alex.setLocation(new Location(world, 10, 64, 10));
    bob.setLocation(new Location(world, 80, 70, 80));

    assertTrue(alex.performCommand("tpa Bob"));
    assertTrue(said(alex).contains("Teleport request sent to Bob"));
    assertTrue(said(bob).contains("Alex wants to teleport to you"));

    assertTrue(bob.performCommand("tpaccept"));
    assertEquals("Accepted teleport request from Alex.", said(bob));
    assertEquals("Bob accepted your teleport request.", said(alex));
    assertEquals(80, alex.getLocation().getBlockX());

    // /tptoggle blocks incoming requests.
    assertTrue(bob.performCommand("tptoggle"));
    assertEquals("Teleport requests are now disabled.", said(bob));
    alex.addAttachment(plugin, "w.essentials.admin", true); // skip cooldown for test
    assertTrue(alex.performCommand("tpa Bob"));
    assertEquals("Bob is not accepting teleport requests right now.", said(alex));
  }

  @Test
  void safeLandingRejectsLavaBedrockAndNetherRoof() {
    world.getBlockAt(10, 63, 10).setType(Material.STONE);
    world.getBlockAt(10, 64, 10).setType(Material.AIR);
    world.getBlockAt(10, 65, 10).setType(Material.AIR);
    assertTrue(Teleporter.isSafeLanding(world.getBlockAt(10, 63, 10), world.getBlockAt(10, 64, 10), world.getBlockAt(10, 65, 10)));

    world.getBlockAt(12, 63, 12).setType(Material.LAVA);
    assertFalse(Teleporter.isSafeLanding(world.getBlockAt(12, 63, 12), world.getBlockAt(12, 64, 12), world.getBlockAt(12, 65, 12)));

    world.getBlockAt(14, 63, 14).setType(Material.BEDROCK);
    world.getBlockAt(14, 64, 14).setType(Material.AIR);
    world.getBlockAt(14, 65, 14).setType(Material.AIR);
    assertFalse(Teleporter.isSafeLanding(world.getBlockAt(14, 63, 14), world.getBlockAt(14, 64, 14), world.getBlockAt(14, 65, 14)));

    // Nether RTP cavern scan must find floor below Y=120, never Y=127 Bedrock roof.
    WorldMock nether = new WorldMock(Material.AIR, 0, 128, 0);
    nether.setEnvironment(org.bukkit.World.Environment.NETHER);
    nether.getBlockAt(5, 127, 5).setType(Material.BEDROCK);
    nether.getBlockAt(5, 70, 5).setType(Material.NETHERRACK);
    nether.getBlockAt(5, 71, 5).setType(Material.AIR);
    nether.getBlockAt(5, 72, 5).setType(Material.AIR);
    assertEquals(70, Teleporter.findSafeY(nether, 5, 5), "Nether RTP must land inside cavern, never on Bedrock roof");
  }

  @Test
  void essentialsxImporterReadsHomesAndWarpsInDryRunAndLiveMode() throws Exception {
    Path ess = plugin.getDataFolder().toPath().getParent().resolve("Essentials");
    Files.createDirectories(ess.resolve("userdata"));
    Files.createDirectories(ess.resolve("warps"));
    UUID uid = alex.getUniqueId();
    Files.writeString(ess.resolve("userdata/" + uid + ".yml"), """
        last-account-name: Alex
        homes:
          castle:
            world: %s
            world-name: world
            x: 42.5
            y: 68.0
            z: -12.5
            yaw: 90.0
            pitch: 0.0
        """.formatted(world.getUID()));
    Files.writeString(ess.resolve("warps/market.yml"), """
        world: %s
        world-name: world
        x: 5.0
        y: 64.0
        z: 5.0
        yaw: 0.0
        pitch: 0.0
        """.formatted(world.getUID()));

    EssentialsXImporter.Result dry = EssentialsXImporter.importFrom(ess, plugin.store(), true, Actor.system("CONSOLE"));
    assertEquals(1, dry.homes());
    assertEquals(1, dry.warps());
    assertTrue(plugin.store().home(uid, "castle").isEmpty(), "dry-run must not write");

    EssentialsXImporter.Result live = EssentialsXImporter.importFrom(ess, plugin.store(), false, Actor.system("CONSOLE"));
    assertEquals(1, live.homes());
    assertEquals(1, live.warps());
    assertTrue(plugin.store().home(uid, "castle").isPresent());
    assertTrue(plugin.store().warp("market").isPresent());
  }
}
