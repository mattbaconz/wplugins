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
import java.util.concurrent.atomic.AtomicLong;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.inventory.ItemStack;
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
  final AtomicLong now = new AtomicLong(1_800_000_000_000L);

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    world = server.addSimpleWorld("world");
    kernel = MockBukkit.load(WKernelPlugin.class);
    plugin = MockBukkit.load(WEssentialsPlugin.class);
    plugin.store().ready().join();
    plugin.profiles().ready().join();
    plugin.kits().ready().join();
    plugin.clock(now::get);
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

  /** Journal types recorded so far, newest first, after pending storage writes finish. */
  private List<String> journal(String type) {
    plugin.store().storage().write(c -> null).join();
    return kernel.journal().recent(type, null, 50).join().stream().map(e -> e.event().type()).toList();
  }

  @Test
  void privateMessagesReplyIgnoreAndSocialSpy() {
    PlayerMock carol = server.addPlayer("Carol");
    carol.addAttachment(plugin, Messaging.SOCIALSPY, true);
    assertTrue(carol.performCommand("socialspy"));
    assertEquals("Social spy is now on.", said(carol));
    drain(carol);

    assertTrue(alex.performCommand("msg Bob hi there"));
    assertEquals("[me → Bob] hi there", said(alex));
    Component received = bob.nextComponentMessage();
    assertEquals("[Alex → me] hi there", Messages.plain(received));
    assertEquals(List.of("/msg Alex "), clicks(received));
    assertEquals("[Spy] Alex → Bob: hi there", said(carol));

    assertTrue(bob.performCommand("r yo"));
    assertEquals("[me → Alex] yo", said(bob));
    assertEquals("[Bob → me] yo", said(alex));
    drain(carol);

    assertTrue(alex.performCommand("msg Alex hello me"));
    assertEquals("You can't message yourself.", said(alex));

    assertTrue(bob.performCommand("ignore Alex"));
    assertEquals("You are now ignoring Alex.", said(bob));
    assertTrue(alex.performCommand("msg Bob are you there"));
    assertEquals("[me → Bob] are you there", said(alex), "an ignored sender still sees their line");
    assertNull(bob.nextComponentMessage(), "ignored messages never reach the target");
    assertEquals("[Spy] Alex → Bob: are you there", said(carol));

    assertTrue(bob.performCommand("ignore"));
    Component list = bob.nextComponentMessage();
    assertEquals("Essentials » Ignoring: Alex (click a name to unignore)", Messages.plain(list));
    assertEquals(List.of("/ignore Alex"), clicks(list));
    assertTrue(bob.performCommand("ignore Alex"));
    assertEquals("You are no longer ignoring Alex.", said(bob));
    assertTrue(bob.performCommand("ignore Bob"));
    assertEquals("You can't ignore yourself.", said(bob));

    assertTrue(alex.performCommand("msg Nobody hi"));
    assertEquals("Nobody is not online.", said(alex));
  }

  @Test
  void afkByCommandAndIdleTimeWithSeen() {
    assertTrue(alex.performCommand("afk"));
    assertEquals("Alex is now AFK.", said(alex));
    assertEquals("Alex is now AFK.", said(bob));
    assertTrue(plugin.presence().isAfk(alex.getUniqueId()));

    assertTrue(bob.performCommand("msg Alex you there?"));
    drain(alex);
    said(bob);
    assertEquals("Alex is AFK and may not answer right away.", said(bob));

    now.addAndGet(90_000);
    assertTrue(bob.performCommand("seen Alex"));
    assertEquals("Alex is online (AFK for 1m 30s).", said(bob));

    alex.simulatePlayerMove(alex.getLocation().clone().add(1, 0, 0));
    assertEquals("Alex is no longer AFK.", said(bob));
    assertFalse(plugin.presence().isAfk(alex.getUniqueId()));
    drain(alex);

    // Five idle minutes make a player AFK on the next tick; activity in between resets the timer.
    now.addAndGet(299_000);
    plugin.presence().tick();
    assertFalse(plugin.presence().isAfk(bob.getUniqueId()), "Bob ran /msg and /seen, which count as activity");
    now.addAndGet(300_000);
    plugin.presence().tick();
    assertTrue(plugin.presence().isAfk(bob.getUniqueId()));
    assertTrue(plugin.presence().isAfk(alex.getUniqueId()));
    drain(alex);

    assertTrue(alex.performCommand("seen Nobody"));
    assertEquals("Alex is no longer AFK.", said(alex), "any command but /afk counts as activity");
    assertEquals("No player named Nobody has joined this server.", said(alex));
  }

  @Test
  void nicknamesValidateColourPermissionAndImpersonation() {
    assertTrue(alex.performCommand("nick Lexi"));
    assertEquals("Alex's nickname is now Lexi.", said(alex));
    assertEquals("Lexi", Messages.plain(alex.displayName()));
    assertEquals("Lexi", Messages.plain(alex.playerListName()));

    assertTrue(bob.performCommand("nick Lexi"));
    assertEquals("Lexi is already someone's name or nickname.", said(bob));
    assertTrue(bob.performCommand("nick alex"));
    assertEquals("alex is already someone's name or nickname.", said(bob), "a player's real name is reserved");
    assertTrue(bob.performCommand("nick <red>Bobby"));
    assertEquals("You don't have permission to use colours in nicknames.", said(bob));
    assertTrue(bob.performCommand("nick bad-name"));
    assertEquals("Nicknames must be 1 to 16 letters, digits or underscores.", said(bob));
    assertTrue(bob.performCommand("nick ThisNameIsWayTooLong"));
    assertEquals("Nicknames must be 1 to 16 letters, digits or underscores.", said(bob));

    bob.addAttachment(plugin, Nicks.COLOR, true);
    assertTrue(bob.performCommand("nick <gradient:#ff0000:#0000ff>Bobby</gradient>"));
    assertEquals("Bob's nickname is now Bobby.", said(bob));
    assertEquals("Bobby", Messages.plain(bob.displayName()));
    assertTrue(bob.performCommand("nick <click:run_command:'/op Bob'>Bobby"));
    assertEquals("Nicknames must be 1 to 16 letters, digits or underscores.", said(bob), "click tags stay literal text");

    assertTrue(alex.performCommand("nick off"));
    assertEquals("Alex's nickname was removed.", said(alex));
    assertNull(plugin.profiles().get(alex.getUniqueId()).nick(), "Paper shows the real name once the display name is reset");

    alex.addAttachment(plugin, Nicks.OTHERS, true);
    assertTrue(alex.performCommand("nick Bob Robert"));
    assertEquals("Bob's nickname is now Robert.", said(alex));
    assertEquals("Robert", Messages.plain(bob.displayName()));
    assertEquals(List.of("essentials.nick.set", "essentials.nick.set", "essentials.nick.set", "essentials.nick.set"),
        journal("essentials.nick"));
  }

  @Test
  void kitsSaveClaimHonourCooldownsAndGiveTheStarterKitOnce() {
    alex.addAttachment(plugin, Kits.ADMIN, true);
    alex.getInventory().clear();
    alex.getInventory().addItem(new ItemStack(Material.STONE_SWORD), new ItemStack(Material.BREAD, 8));
    assertTrue(alex.performCommand("createkit starter"));
    assertEquals("Kit starter saved with 2 items (cooldown: once, permission: w.essentials.kit).", said(alex));
    assertTrue(alex.performCommand("createkit daily 1d"));
    assertEquals("Kit daily saved with 2 items (cooldown: 1d, permission: w.essentials.kit).", said(alex));
    assertTrue(alex.performCommand("createkit vip 0 restricted"));
    assertEquals("Kit vip saved with 2 items (cooldown: none, permission: w.essentials.kits.vip).", said(alex));
    assertTrue(alex.performCommand("createkit weird soon"));
    assertEquals("soon isn't a cooldown. Use once, 0 or a time like 12h.", said(alex));

    bob.getInventory().clear();
    // /kit also opens a dialog, which MockBukkit can't build; /kit vip below covers the restricted check.
    assertEquals(List.of("daily", "starter", "vip"), plugin.kits().names());
    assertTrue(bob.performCommand("kit daily"));
    assertEquals("You received kit daily.", said(bob));
    assertTrue(bob.getInventory().contains(Material.BREAD, 8));
    assertTrue(bob.performCommand("kit daily"));
    assertEquals("You can claim kit daily again in 1d.", said(bob));
    now.addAndGet(86_400_000);
    assertTrue(bob.performCommand("kit daily"));
    assertEquals("You received kit daily.", said(bob));
    assertTrue(bob.performCommand("kit vip"));
    assertEquals("You can't claim kit vip.", said(bob));
    assertTrue(bob.performCommand("kit starter"));
    assertEquals("You received kit starter.", said(bob));
    assertTrue(bob.performCommand("kit starter"));
    assertEquals("You already claimed kit starter.", said(bob));

    PlayerMock carol = server.addPlayer("Carol");
    assertEquals("Welcome! Here's your starter kit.", said(carol));
    assertTrue(carol.getInventory().contains(Material.STONE_SWORD));
    carol.disconnect();
    carol.reconnect();
    assertEquals(1, carol.getInventory().all(Material.STONE_SWORD).size(), "the starter kit comes once");

    assertTrue(alex.performCommand("delkit vip"));
    assertEquals("Deleted kit vip.", said(alex));
    assertEquals(List.of("essentials.kit.delete", "essentials.kit.create", "essentials.kit.create", "essentials.kit.create"),
        journal("essentials.kit"));
  }

  @Test
  void staffToolsActOnSelfAndOthersAndAreJournaled() {
    for (String perm : List.of("fly", "fly.others", "heal", "heal.others", "feed", "gamemode", "gamemode.others", "vanish")) {
      alex.addAttachment(plugin, "w.essentials." + perm, true);
    }
    assertTrue(alex.performCommand("fly"));
    assertEquals("You can fly now.", said(alex));
    assertTrue(alex.getAllowFlight());
    assertTrue(alex.performCommand("fly Bob"));
    assertEquals("Flight enabled for Bob.", said(alex));
    assertEquals("You can fly now.", said(bob));
    assertTrue(bob.getAllowFlight());

    bob.setHealth(4);
    bob.setFoodLevel(2);
    assertTrue(alex.performCommand("heal Bob"));
    assertEquals("Healed Bob.", said(alex));
    assertEquals("You have been healed.", said(bob));
    assertEquals(20, bob.getHealth());
    assertEquals(20, bob.getFoodLevel());

    assertTrue(alex.performCommand("gmc"));
    assertEquals(GameMode.CREATIVE, alex.getGameMode());
    drain(alex);
    assertTrue(alex.performCommand("gm sp Bob"));
    assertEquals(GameMode.SPECTATOR, bob.getGameMode());
    drain(alex);
    drain(bob);
    assertTrue(alex.performCommand("gm 9"));
    assertEquals("9 isn't a game mode. Use survival, creative, adventure or spectator.", said(alex));

    assertTrue(alex.performCommand("vanish"));
    assertEquals("You are vanished. Players without permission can't see you.", said(alex));
    assertFalse(bob.canSee(alex));
    assertTrue(bob.performCommand("msg Alex hi"));
    assertEquals("Alex is not online.", said(bob), "vanished staff look offline");
    assertTrue(alex.performCommand("vanish"));
    assertEquals("You are visible again.", said(alex));
    assertTrue(bob.canSee(alex));

    assertEquals(List.of("essentials.staff.vanish", "essentials.staff.vanish", "essentials.staff.gamemode", "essentials.staff.gamemode",
        "essentials.staff.heal", "essentials.staff.fly", "essentials.staff.fly"), journal("essentials.staff"));
  }

  @Test
  void muteBlocksChatCommandsUntilItExpiresAndExemptStaffCantBeMuted() {
    alex.addAttachment(plugin, "w.essentials.mute", true);
    assertTrue(alex.performCommand("mute Bob 10m spamming"));
    assertEquals("Alex muted Bob for 10m. Reason: spamming", said(alex));
    assertEquals("You are muted for 10m. Reason: spamming", said(bob));

    assertTrue(bob.performCommand("msg Alex hi"));
    assertEquals("You are muted for 10m. Reason: spamming", said(bob));
    assertNull(alex.nextComponentMessage());
    PlayerCommandPreprocessEvent me = new PlayerCommandPreprocessEvent(bob, "/minecraft:me waves");
    server.getPluginManager().callEvent(me);
    assertTrue(me.isCancelled());
    drain(bob);

    assertTrue(alex.performCommand("unmute Bob"));
    assertEquals("Alex unmuted Bob.", said(alex));
    assertEquals("You can chat again.", said(bob));
    assertTrue(alex.performCommand("unmute Bob"));
    assertEquals("Bob isn't muted.", said(alex));

    assertTrue(alex.performCommand("mute Bob"));
    assertEquals("Alex muted Bob permanently. Reason: No reason given", said(alex));
    drain(bob);
    now.addAndGet(365L * 86_400_000);
    assertTrue(plugin.profiles().get(bob.getUniqueId()).muted(now.get()), "a mute without a time never expires");
    assertTrue(alex.performCommand("unmute Bob"));
    drain(alex);
    drain(bob);

    assertTrue(alex.performCommand("mute Alex"));
    assertEquals("You can't do that to yourself.", said(alex));
    bob.addAttachment(plugin, Staff.EXEMPT, true);
    assertTrue(alex.performCommand("mute Bob 1h"));
    assertEquals("Bob is exempt.", said(alex));
    assertEquals(List.of("essentials.staff.unmute", "essentials.staff.mute", "essentials.staff.unmute", "essentials.staff.mute"),
        journal("essentials.staff"));
  }

  @Test
  void kickDisconnectsWithTheReason() {
    alex.addAttachment(plugin, "w.essentials.kick", true);
    assertTrue(alex.performCommand("kick Bob griefing the spawn"));
    assertEquals("Alex kicked Bob. Reason: griefing the spawn", said(alex));
    assertFalse(bob.isOnline());
    assertEquals(List.of("essentials.staff.kick"), journal("essentials.staff"));
  }

  @Test
  @SuppressWarnings("deprecation")
  void invseeNamesTheWindowAfterThePlayer() {
    alex.addAttachment(plugin, "w.essentials.invsee", true);
    assertTrue(alex.performCommand("invsee Bob"));
    assertEquals("Bob's inventory", alex.getOpenInventory().getTitle());
    alex.closeInventory();
    assertTrue(alex.performCommand("invsee Bob ender"));
    assertEquals("Bob's ender chest", alex.getOpenInventory().getTitle());
  }

  @Test
  void countdownsShowSecondsUnderAnHour() {
    assertEquals("4m 59s", Durations.format(299));
    assertEquals("5m", Durations.format(300));
    assertEquals("45s", Durations.format(45));
    assertEquals("1h 1m", Durations.format(3_661));
  }
}
