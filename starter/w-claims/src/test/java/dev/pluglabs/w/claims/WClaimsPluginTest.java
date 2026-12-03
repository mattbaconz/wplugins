package dev.pluglabs.w.claims;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.GroupService;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.RegionService.Trust;
import dev.pluglabs.w.api.RegionService;
import dev.pluglabs.w.economy.WEconomyPlugin;
import dev.pluglabs.w.kernel.WKernelPlugin;
import dev.pluglabs.w.kernel.text.Messages;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.ExplosionResult;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.TreeType;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Cow;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.entity.Zombie;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent.IgniteCause;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

class WClaimsPluginTest {

  static final int Y = 64;

  ServerMock server;
  WorldMock world;
  WClaimsPlugin plugin;
  PlayerMock alex;
  PlayerMock bob;

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    world = server.addSimpleWorld("world");
    MockBukkit.load(WKernelPlugin.class);
  }

  void loadClaims() {
    plugin = MockBukkit.load(WClaimsPlugin.class);
    alex = server.addPlayer("Alex");
    bob = server.addPlayer("Bob");
    alex.teleport(new Location(world, 5.5, Y + 1, 5.5));
    bob.teleport(new Location(world, 5.5, Y + 1, 5.5));
    alex.setStatistic(Statistic.PLAY_ONE_MINUTE, 2 * 72_000);
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  Block at(int x, int z) {
    return world.getBlockAt(x, Y, z);
  }

  PlayerInteractEvent click(PlayerMock player, int x, int z) {
    ItemStack shovel = new ItemStack(Material.GOLDEN_SHOVEL);
    player.getInventory().setItemInMainHand(shovel);
    PlayerInteractEvent event = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, shovel, at(x, z), BlockFace.UP, EquipmentSlot.HAND);
    server.getPluginManager().callEvent(event);
    return event;
  }

  PlayerInteractEvent use(PlayerMock player, Block block) {
    PlayerInteractEvent event = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, null, block, BlockFace.UP, EquipmentSlot.HAND);
    server.getPluginManager().callEvent(event);
    return event;
  }

  boolean breaks(PlayerMock player, int x, int z) {
    BlockBreakEvent event = new BlockBreakEvent(at(x, z), player);
    server.getPluginManager().callEvent(event);
    return !event.isCancelled();
  }

  static final String PREFIX = "Claims » ";
  static final String PICKUP = "minecraft:entity.experience_orb.pickup";
  static final String BASS = "minecraft:block.note_block.bass";

  static String said(PlayerMock player) {
    return plain(player.nextComponentMessage());
  }

  /** The message as plain English, without the chat prefix. */
  static String plain(Component message) {
    String plain = Messages.plain(message);
    return plain.startsWith(PREFIX) ? plain.substring(PREFIX.length()) : plain;
  }

  static List<String> heard(PlayerMock player) {
    return player.getHeardSounds().stream().map(s -> s.getSound()).toList();
  }

  Region alexClaim() {
    return plugin.claims().create(alex.getUniqueId(), world.getUID(), 0, 0, 9, 9, 1_000, Actor.player(alex), "test").region();
  }

  @Test
  void registersTheRegionService() {
    loadClaims();
    assertSame(plugin.claims(), server.getServicesManager().load(RegionService.class));
    assertSame(plugin.claims(), server.getServicesManager().load(GroupService.class));
  }

  @Test
  void groupsTrustEveryMemberAtOnce() {
    loadClaims();
    alexClaim();
    assertTrue(alex.performCommand("group"));
    assertEquals("You have no groups yet. Make one with /group create and a name.", said(alex));
    alex.performCommand("group create bad.name");
    assertEquals("Group names are 1 to 16 letters, digits, _ or -.", said(alex));
    assertTrue(alex.performCommand("group create crew"));
    assertEquals("Made the group crew. Add players with /group add crew and a name, then stand in your claim and run /trust group crew.",
        said(alex));
    alex.performCommand("group create Crew");
    assertEquals("You already have a group called crew.", said(alex));
    alex.performCommand("group add crew Alex");
    assertEquals("You always have full trust in your own claims, so you don't need to join your own group.", said(alex));
    alex.performCommand("group add nope Bob");
    assertEquals("You have no group called nope. See yours with /group list.", said(alex));

    assertTrue(alex.performCommand("group add crew Bob"));
    assertEquals("Added Bob to crew. They now have the group's trust in your claims.", said(alex));
    alex.performCommand("group add crew Bob");
    assertEquals("Bob is already in crew.", said(alex));
    assertTrue(alex.performCommand("group list"));
    assertEquals("Your groups:", said(alex));
    assertEquals("▸ crew (1): Bob", said(alex));

    assertFalse(breaks(bob, 5, 5));
    said(bob);
    assertTrue(alex.performCommand("trust group crew"));
    assertEquals("Group crew can now build in this claim.", said(alex));
    assertTrue(breaks(bob, 5, 5));
    assertTrue(alex.performCommand("claim trusted"));
    assertEquals("Trusted in Alex's claim:", said(alex));
    assertEquals("▸ Group crew: build", said(alex));

    bob.performCommand("group create crew");
    said(bob);
    bob.performCommand("trust group crew");
    assertEquals("Only Alex or someone they trust to manage can change trust here.", said(bob));

    assertTrue(alex.performCommand("group remove crew Bob"));
    assertEquals("Removed Bob from crew.", said(alex));
    assertFalse(breaks(bob, 6, 6));
    assertTrue(alex.performCommand("group add crew Bob"));
    said(alex);
    assertTrue(alex.performCommand("untrust group crew"));
    assertEquals("Group crew is no longer trusted in this claim.", said(alex));
    assertFalse(breaks(bob, 7, 7));

    assertTrue(alex.performCommand("trust group crew access"));
    said(alex);
    assertTrue(alex.performCommand("group delete crew"));
    assertEquals("Deleted the group crew. Its members lost the trust it gave them.", said(alex));
    assertTrue(plugin.claims().regionAt(world.getUID(), 5, 5).orElseThrow().trust().isEmpty());
    assertTrue(alex.performCommand("claim trusted"));
    assertEquals("Nobody else is trusted in this claim. Trust a player with /trust and their name, or a group with /trust group.", said(alex));
    alex.performCommand("trust group crew");
    assertEquals("You have no group called crew. See yours with /group list.", said(alex));
    assertTrue(alex.performCommand("trust Bob manage"));
    said(alex);
    bob.performCommand("trust group crew");
    assertEquals("Alex has no group called crew.", said(bob), "a manager trusts the owner's groups, not their own");
  }

  @Test
  void theToolClaimsResizesAndShowsWhoseClaimItIs() {
    loadClaims();
    PlayerInteractEvent first = click(alex, 0, 0);
    assertEquals(Event.Result.DENY, first.useInteractedBlock(), "a corner click never flattens a path");
    Component corner = alex.nextComponentMessage();
    assertTrue(Messages.plain(corner).startsWith(PREFIX), "chat lines carry the module prefix");
    assertEquals("First corner set at 0, 0. Now right-click the opposite corner. (300 claim blocks free)", plain(corner));
    assertNotNull(plugin.tool().pick(alex.getUniqueId()));
    click(alex, 9, 9);
    assertEquals("Claimed 10×10 (100 blocks). You have 200 claim blocks left.", said(alex));
    Region made = plugin.claims().regionAt(world.getUID(), 5, 5).orElseThrow();
    assertEquals(alex.getUniqueId(), made.owner());

    click(alex, 9, 9);
    assertEquals("Resizing this claim. Right-click where this corner should go.", said(alex));
    click(alex, 19, 9);
    assertEquals("Resized your claim to 20×10 (200 blocks). You have 100 claim blocks left.", said(alex));
    assertEquals(List.of(PICKUP, PICKUP), heard(alex), "a claim made or resized chimes; corner picks are silent");

    click(bob, 5, 5);
    assertEquals("This is Alex's claim, 20×10. You can't build or open anything here.", said(bob));
    click(bob, 25, 0);
    assertEquals("First corner set at 25, 0. Now right-click the opposite corner. (100 claim blocks free)", said(bob));
    click(bob, 15, 9);
    assertEquals("That would overlap Alex's claim, shown in magenta. Pick another corner.", said(bob));
    assertNotNull(plugin.tool().pick(bob.getUniqueId()), "the first corner stays for another try");
    click(bob, 34, 9);
    assertEquals("Claimed 10×10 (100 blocks). You have 0 claim blocks left.", said(bob));
    click(bob, 40, 0);
    said(bob);
    click(bob, 49, 9);
    assertEquals("That needs 100 claim blocks and you have 0 free. You earn more as you play.", said(bob));
    assertEquals(List.of(BASS, PICKUP, BASS), heard(bob), "each refusal sounds; describing a claim doesn't");
  }

  @Test
  void aGuardKeepsClaimsOffLandItProtects() {
    loadClaims();
    // A protected strip at x 20..29, as WorldGuard's spawn region would be, where Bob can't build and Alex can.
    List<String> asked = new ArrayList<>();
    plugin.tool().guard((player, w, minX, minZ, maxX, maxZ) -> {
      asked.add(player.getName() + " " + minX + "," + minZ + " " + maxX + "," + maxZ);
      return player.equals(bob) && maxX >= 20 && minX <= 29 ? "spawn" : null;
    });
    click(bob, 10, 0);
    said(bob);
    click(bob, 20, 9);
    assertEquals("That would overlap spawn, a protected area where you can't build. Pick another corner.", said(bob));
    assertEquals(List.of("Bob 10,0 20,9"), asked);
    assertTrue(plugin.claims().regionAt(world.getUID(), 15, 5).isEmpty());
    assertNotNull(plugin.tool().pick(bob.getUniqueId()), "the first corner stays for another try");
    click(bob, 19, 9);
    assertEquals("Claimed 10×10 (100 blocks). You have 0 claim blocks left.", said(bob));

    click(bob, 19, 9);
    said(bob);
    click(bob, 25, 9);
    assertEquals("That would overlap spawn, a protected area where you can't build. Pick another corner.", said(bob));
    assertEquals("Bob 10,0 25,9", asked.getLast(), "a resize asks about the claim's new size");
    assertEquals(10, plugin.claims().regionAt(world.getUID(), 15, 5).orElseThrow().width());

    assertTrue(bob.performCommand("claim subdivide"));
    said(bob);
    int before = asked.size();
    click(bob, 11, 1);
    said(bob);
    click(bob, 13, 3);
    assertEquals("Made a 3×3 subclaim. It costs no claim blocks. Stand in it and use /trust to let players use only this part.", said(bob));
    assertEquals(before, asked.size(), "a subclaim stays inside a claim that was checked");

    click(alex, 20, 20);
    said(alex);
    click(alex, 29, 29);
    assertEquals("Claimed 10×10 (100 blocks). You have 200 claim blocks left.", said(alex), "someone allowed to build there may claim it");
  }

  @Test
  void strangersCannotBuildOrOpenButTrustedPlayersCan() {
    loadClaims();
    alexClaim();
    assertFalse(breaks(bob, 5, 5));
    assertEquals("You can't build in Alex's claim.", said(bob));
    assertFalse(breaks(bob, 6, 6));
    assertNull(bob.nextComponentMessage(), "the warning is not repeated every block");
    assertEquals(List.of(BASS), heard(bob), "nor its sound");
    assertTrue(breaks(bob, 20, 20), "the wild is open");
    assertTrue(breaks(alex, 5, 5));

    Block door = at(3, 3);
    door.setType(Material.OAK_DOOR);
    Block chest = at(4, 4);
    chest.setType(Material.CHEST);
    assertEquals(Trust.ACCESS, Protection.needed(door));
    assertEquals(Trust.CONTAINERS, Protection.needed(chest));
    assertNull(Protection.needed(at(7, 7)), "plain blocks need nothing to click");
    at(8, 8).setType(Material.CRAFTING_TABLE);
    assertNull(Protection.needed(at(8, 8)), "anyone may craft");

    assertTrue(alex.performCommand("trust Bob access"));
    assertEquals("Bob can now use doors, buttons and levers in this claim.", said(alex));
    assertFalse(use(bob, door).useInteractedBlock() == Event.Result.DENY);
    assertTrue(use(bob, chest).useInteractedBlock() == Event.Result.DENY);
    assertFalse(breaks(bob, 5, 5));

    assertTrue(alex.performCommand("trust Bob"));
    assertEquals("Bob can now build in this claim.", said(alex));
    assertTrue(use(bob, chest).useInteractedBlock() != Event.Result.DENY);
    assertTrue(breaks(bob, 5, 5));

    assertTrue(alex.performCommand("untrust Bob"));
    assertEquals("Bob is no longer trusted in this claim.", said(alex));
    assertFalse(breaks(bob, 5, 5));
  }

  @Test
  void nothingFromOutsideReachesIn() {
    loadClaims();
    alexClaim();
    List<Block> blown = new ArrayList<>(List.of(at(5, 5), at(20, 20)));
    server.getPluginManager().callEvent(new EntityExplodeEvent(bob, at(10, 5).getLocation(), blown, 1, ExplosionResult.DESTROY));
    assertEquals(List.of(at(20, 20)), blown, "only the wild block blows up");

    BlockFromToEvent in = new BlockFromToEvent(at(10, 5), at(9, 5));
    server.getPluginManager().callEvent(in);
    assertTrue(in.isCancelled(), "lava from outside");
    BlockFromToEvent out = new BlockFromToEvent(at(9, 5), at(10, 5));
    server.getPluginManager().callEvent(out);
    assertFalse(out.isCancelled(), "a claim may spill into the wild");
    BlockFromToEvent inside = new BlockFromToEvent(at(5, 5), at(6, 5));
    server.getPluginManager().callEvent(inside);
    assertFalse(inside.isCancelled());

    BlockPistonExtendEvent push = new BlockPistonExtendEvent(at(11, 5), List.of(at(10, 5)), BlockFace.WEST);
    server.getPluginManager().callEvent(push);
    assertTrue(push.isCancelled(), "a piston outside pushes a block into the claim");
    BlockPistonExtendEvent own = new BlockPistonExtendEvent(at(5, 5), List.of(at(4, 5)), BlockFace.WEST);
    server.getPluginManager().callEvent(own);
    assertFalse(own.isCancelled());
  }

  /** A stand-in for an entity MockBukkit can't spawn: answers by method name, null otherwise. */
  @SuppressWarnings("unchecked")
  static <T> T fake(Class<T> type, Map<String, Object> answers) {
    return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
      if (answers.containsKey(method.getName())) {
        Object answer = answers.get(method.getName());
        if (answer instanceof Runnable call) {
          call.run();
          return null;
        }
        return answer;
      }
      return switch (method.getName()) {
        case "hashCode" -> System.identityHashCode(proxy);
        case "equals" -> proxy == args[0];
        case "toString" -> type.getSimpleName();
        default -> null;
      };
    });
  }

  Location inside() {
    return new Location(world, 5.5, Y + 1, 5.5);
  }

  @Test
  void pearlsAndChorusFruitNeedAccessWhereTheyLand() {
    loadClaims();
    alexClaim();
    Location wild = new Location(world, 20.5, Y + 1, 20.5);
    PlayerTeleportEvent pearl = new PlayerTeleportEvent(bob, wild, inside(), TeleportCause.ENDER_PEARL);
    server.getPluginManager().callEvent(pearl);
    assertTrue(pearl.isCancelled());
    assertEquals("You can't teleport into Alex's claim.", said(bob));
    PlayerTeleportEvent chorus = new PlayerTeleportEvent(bob, wild, inside(), TeleportCause.CONSUMABLE_EFFECT);
    server.getPluginManager().callEvent(chorus);
    assertTrue(chorus.isCancelled());
    PlayerTeleportEvent command = new PlayerTeleportEvent(bob, wild, inside(), TeleportCause.COMMAND);
    server.getPluginManager().callEvent(command);
    assertFalse(command.isCancelled(), "only pearls and chorus fruit");
    PlayerTeleportEvent out = new PlayerTeleportEvent(bob, inside(), wild, TeleportCause.ENDER_PEARL);
    server.getPluginManager().callEvent(out);
    assertFalse(out.isCancelled(), "pearling out is fine");

    alex.performCommand("trust Bob access");
    PlayerTeleportEvent trusted = new PlayerTeleportEvent(bob, wild, inside(), TeleportCause.ENDER_PEARL);
    server.getPluginManager().callEvent(trusted);
    assertFalse(trusted.isCancelled());
  }

  @Test
  void pearlsStopWhereTheyLandWithoutATeleportEvent() {
    loadClaims();
    alexClaim();
    boolean[] removed = {false};
    Map<String, Object> answers = new HashMap<>(Map.of("getShooter", bob, "getLocation", inside(), "remove", (Runnable) () -> removed[0] = true));
    ProjectileHitEvent in = new ProjectileHitEvent(fake(EnderPearl.class, answers), null, at(5, 5), BlockFace.UP);
    server.getPluginManager().callEvent(in);
    assertTrue(in.isCancelled(), "Folia teleports pearls with no PlayerTeleportEvent");
    assertTrue(removed[0]);
    assertEquals("You can't teleport into Alex's claim.", said(bob));

    removed[0] = false;
    answers.put("getLocation", new Location(world, 20.5, Y + 1, 20.5));
    ProjectileHitEvent wild = new ProjectileHitEvent(fake(EnderPearl.class, answers), null, at(20, 20), BlockFace.UP);
    server.getPluginManager().callEvent(wild);
    assertFalse(wild.isCancelled());
    assertFalse(removed[0]);
    answers.put("getLocation", inside());
    answers.put("getShooter", alex);
    ProjectileHitEvent own = new ProjectileHitEvent(fake(EnderPearl.class, answers), null, at(5, 5), BlockFace.UP);
    server.getPluginManager().callEvent(own);
    assertFalse(own.isCancelled(), "the owner pearls into their own claim");
  }

  @Test
  void growthAndSpreadStopAtTheBorder() {
    loadClaims();
    alexClaim();
    Region bobs = plugin.claims().create(bob.getUniqueId(), world.getUID(), 20, 0, 29, 9, 1_000, Actor.player(bob), "test").region();
    List<BlockState> tree = new ArrayList<>(List.of(at(9, 5).getState(), at(12, 5).getState(), at(13, 5).getState()));
    server.getPluginManager().callEvent(new StructureGrowEvent(at(12, 5).getLocation(), TreeType.TREE, false, null, tree));
    assertEquals(List.of(12, 13), tree.stream().map(BlockState::getX).toList(), "a tree in the wild stays out of the claim");
    List<BlockState> own = new ArrayList<>(List.of(at(5, 5).getState(), at(10, 5).getState(), at(20, 5).getState()));
    server.getPluginManager().callEvent(new StructureGrowEvent(at(5, 5).getLocation(), TreeType.TREE, true, alex, own));
    assertEquals(List.of(5, 10), own.stream().map(BlockState::getX).toList(), "a claim's tree may reach the wild, not Bob's claim");
    assertNotNull(bobs);

    List<BlockState> flowers = new ArrayList<>(List.of(at(9, 6).getState(), at(11, 6).getState()));
    server.getPluginManager().callEvent(new BlockFertilizeEvent(at(11, 5), null, flowers));
    assertEquals(List.of(11), flowers.stream().map(BlockState::getX).toList());

    BlockSpreadEvent vine = new BlockSpreadEvent(at(9, 7), at(10, 7), at(9, 7).getState());
    server.getPluginManager().callEvent(vine);
    assertTrue(vine.isCancelled(), "vines, sculk and grass from the wild");
    BlockSpreadEvent within = new BlockSpreadEvent(at(6, 7), at(5, 7), at(6, 7).getState());
    server.getPluginManager().callEvent(within);
    assertFalse(within.isCancelled());
  }

  @Test
  void portalsNeedBuildTrustWhereTheyAppear() {
    loadClaims();
    alexClaim();
    List<BlockState> frame = List.of(at(9, 5).getState(), at(10, 5).getState());
    PortalCreateEvent bobs = new PortalCreateEvent(frame, world, bob, PortalCreateEvent.CreateReason.NETHER_PAIR);
    server.getPluginManager().callEvent(bobs);
    assertTrue(bobs.isCancelled());
    PortalCreateEvent alexs = new PortalCreateEvent(frame, world, alex, PortalCreateEvent.CreateReason.NETHER_PAIR);
    server.getPluginManager().callEvent(alexs);
    assertFalse(alexs.isCancelled());
    PortalCreateEvent item = new PortalCreateEvent(frame, world, null, PortalCreateEvent.CreateReason.NETHER_PAIR);
    server.getPluginManager().callEvent(item);
    assertTrue(item.isCancelled(), "an item or mob through a portal");
    PortalCreateEvent fire = new PortalCreateEvent(frame, world, null, PortalCreateEvent.CreateReason.FIRE);
    server.getPluginManager().callEvent(fire);
    assertFalse(fire.isCancelled(), "the claim's own fire");
    PortalCreateEvent wild = new PortalCreateEvent(List.of(at(30, 30).getState()), world, bob, PortalCreateEvent.CreateReason.NETHER_PAIR);
    server.getPluginManager().callEvent(wild);
    assertFalse(wild.isCancelled());
  }

  @Test
  void potionsSpawnEggsArrowsAndFallingBlocksNeedTrust() {
    loadClaims();
    alexClaim();
    Cow cow = fake(Cow.class, Map.of("getLocation", inside()));
    Zombie zombie = fake(Zombie.class, Map.of("getLocation", inside()));
    Cow wildCow = fake(Cow.class, Map.of("getLocation", new Location(world, 20, Y + 1, 20)));
    ThrownPotion potion = fake(ThrownPotion.class, Map.of("getShooter", bob));
    PotionSplashEvent splash = new PotionSplashEvent(potion, null, at(5, 5), BlockFace.UP, new HashMap<>(Map.of(cow, 1.0, zombie, 1.0, wildCow, 1.0)));
    server.getPluginManager().callEvent(splash);
    assertEquals(0, splash.getIntensity(cow));
    assertEquals(1, splash.getIntensity(zombie), "monsters are fair game");
    assertEquals(1, splash.getIntensity(wildCow));
    AreaEffectCloud cloud = fake(AreaEffectCloud.class, Map.of("getSource", bob));
    List<LivingEntity> touched = new ArrayList<>(List.of(cow, zombie));
    server.getPluginManager().callEvent(new AreaEffectCloudApplyEvent(cloud, touched));
    assertEquals(List.of(zombie), touched);
    AreaEffectCloud witch = fake(AreaEffectCloud.class, Map.of());
    List<LivingEntity> natural = new ArrayList<>(List.of(cow));
    server.getPluginManager().callEvent(new AreaEffectCloudApplyEvent(witch, natural));
    assertEquals(List.of(cow), natural, "a cloud no player made");

    PlayerInteractEvent egg = new PlayerInteractEvent(bob, Action.RIGHT_CLICK_BLOCK, new ItemStack(Material.CREEPER_SPAWN_EGG), at(5, 5),
        BlockFace.UP, EquipmentSlot.HAND);
    server.getPluginManager().callEvent(egg);
    assertEquals(Event.Result.DENY, egg.useItemInHand());
    PlayerInteractEvent wildEgg = new PlayerInteractEvent(bob, Action.RIGHT_CLICK_BLOCK, new ItemStack(Material.CREEPER_SPAWN_EGG),
        at(20, 20), BlockFace.UP, EquipmentSlot.HAND);
    server.getPluginManager().callEvent(wildEgg);
    assertFalse(wildEgg.useItemInHand() == Event.Result.DENY);

    Arrow arrow = fake(Arrow.class, Map.of("getShooter", bob, "getType", EntityType.ARROW));
    at(4, 5).setType(Material.DECORATED_POT);
    EntityChangeBlockEvent pot = new EntityChangeBlockEvent(arrow, at(4, 5), Material.AIR.createBlockData());
    server.getPluginManager().callEvent(pot);
    assertTrue(pot.isCancelled(), "Bob's arrow breaking a pot");
    at(3, 5).setType(Material.STONE_BUTTON);
    EntityInteractEvent button = new EntityInteractEvent(arrow, at(3, 5));
    server.getPluginManager().callEvent(button);
    assertTrue(button.isCancelled(), "Bob's arrow pressing a button");
    at(2, 5).setType(Material.FARMLAND);
    EntityInteractEvent trample = new EntityInteractEvent(cow, at(2, 5));
    server.getPluginManager().callEvent(trample);
    assertTrue(trample.isCancelled(), "mobs don't trample farmland in a claim");
    at(20, 5).setType(Material.FARMLAND);
    EntityInteractEvent wildTrample = new EntityInteractEvent(cow, at(20, 5));
    server.getPluginManager().callEvent(wildTrample);
    assertFalse(wildTrample.isCancelled());

    FallingBlock sand = fake(FallingBlock.class, Map.of("getOrigin", new Location(world, 12, Y + 20, 5), "getType", EntityType.FALLING_BLOCK));
    EntityChangeBlockEvent landed = new EntityChangeBlockEvent(sand, at(6, 6), Material.SAND.createBlockData());
    server.getPluginManager().callEvent(landed);
    assertTrue(landed.isCancelled(), "sand from outside lands nowhere in the claim");
    FallingBlock own = fake(FallingBlock.class, Map.of("getOrigin", new Location(world, 6, Y + 20, 6), "getType", EntityType.FALLING_BLOCK));
    EntityChangeBlockEvent ownLanded = new EntityChangeBlockEvent(own, at(6, 6), Material.SAND.createBlockData());
    server.getPluginManager().callEvent(ownLanded);
    assertFalse(ownLanded.isCancelled());

    alex.performCommand("trust Bob");
    PotionSplashEvent trusted = new PotionSplashEvent(potion, null, at(5, 5), BlockFace.UP, new HashMap<>(Map.of(cow, 1.0)));
    server.getPluginManager().callEvent(trusted);
    assertEquals(1, trusted.getIntensity(cow));
    EntityInteractEvent pressed = new EntityInteractEvent(arrow, at(3, 5));
    server.getPluginManager().callEvent(pressed);
    assertFalse(pressed.isCancelled());
  }

  @Test
  void commandsListAbandonAndShowTrust() {
    loadClaims();
    alex.teleport(new Location(world, 50, Y + 1, 50));
    assertTrue(alex.performCommand("claim"));
    assertTrue(said(alex).startsWith("Nobody has claimed this land."));
    assertTrue(alex.performCommand("claim list"));
    assertEquals("You have no claims yet, and 300 claim blocks to spend.", said(alex));

    Region claim = alexClaim();
    alex.teleport(new Location(world, 5, Y + 1, 5));
    assertTrue(alex.performCommand("claim list"));
    assertEquals("Your claims use 100 of your 300 claim blocks (200 free):", said(alex));
    assertEquals("▸ world at 4, 4 · 10×10 (100 blocks)", said(alex));

    bob.performCommand("trust Alex");
    assertEquals("Only Alex or someone they trust to manage can change trust here.", said(bob));
    assertTrue(alex.performCommand("trust public access"));
    assertEquals("Everyone can now use doors, buttons and levers in this claim.", said(alex));
    assertTrue(alex.performCommand("trust Bob manage"));
    said(alex);
    bob.performCommand("trust public manage");
    assertEquals("Only Alex can let others manage this claim.", said(bob));
    assertTrue(bob.performCommand("claim trusted"));
    assertEquals("Trusted in Alex's claim:", said(bob));
    assertEquals("▸ Everyone: doors and buttons", said(bob));
    assertEquals("▸ Bob: manage", said(bob));
    bob.performCommand("untrust Bob");
    assertEquals("Only Alex can change a manager's trust.", said(bob));

    plugin.claims().flush().join();
    JournalService.Entry trusted = server.getServicesManager().load(JournalService.class)
        .recent("claim.trust", bob.getUniqueId(), 1).join().getFirst();
    assertEquals("/trust Bob manage", trusted.event().cause());
    assertEquals(Actor.player(alex), trusted.event().actor());

    bob.performCommand("claim abandon");
    assertEquals("Only Alex can abandon this claim.", said(bob));
    assertTrue(alex.performCommand("claim abandon"));
    assertEquals("Abandoned your 10×10 claim. You have 300 claim blocks free.", said(alex));
    assertTrue(plugin.claims().byId(claim.id()).isEmpty());
  }

  @Test
  void adminsDeleteIgnoreAndGiveBlocks() {
    loadClaims();
    alexClaim();
    bob.performCommand("claim ignore");
    assertFalse(plugin.claims().ignoring(bob.getUniqueId()), "admins only");
    while (bob.nextComponentMessage() != null) {
      // Brigadier's unknown-command reply.
    }
    bob.setOp(true);
    assertTrue(bob.performCommand("claim ignore"));
    assertEquals("You now ignore claims. Run /claim ignore again to stop.", said(bob));
    assertTrue(breaks(bob, 5, 5));
    assertTrue(bob.performCommand("claim ignore"));
    said(bob);
    assertFalse(breaks(bob, 5, 5));
    said(bob);

    server.dispatchCommand(server.getConsoleSender(), "claim give-blocks Alex 25");
    assertEquals(25, plugin.claims().bonus(alex.getUniqueId()));
    server.dispatchCommand(server.getConsoleSender(), "claim give-blocks Alex -30");
    assertEquals(25, plugin.claims().bonus(alex.getUniqueId()), "never below zero");

    assertTrue(bob.performCommand("claim delete"));
    assertEquals("Deleted Alex's 10×10 claim.", said(bob));
    assertTrue(plugin.claims().regionAt(world.getUID(), 5, 5).isEmpty());
  }

  @Test
  void subclaimsLetAnOwnerTrustPlayersInPartOfAClaim() {
    loadClaims();
    Region home = plugin.claims().create(alex.getUniqueId(), world.getUID(), 0, 0, 19, 19, 1_000, Actor.player(alex), "test").region();
    plugin.claims().trust(home.id(), bob.getUniqueId(), Trust.CONTAINERS, Actor.player(alex), "test");

    assertTrue(alex.performCommand("claim subdivide"));
    assertTrue(said(alex).startsWith("Subdivide mode on: hold a "));
    click(alex, 50, 50);
    assertEquals("Subclaims go inside a claim. Right-click inside your claim.", said(alex));
    click(alex, 2, 2);
    assertEquals("First corner of a subclaim set at 2, 2. Now right-click the opposite corner inside the same claim.", said(alex));
    click(alex, 6, 6);
    assertEquals("Made a 5×5 subclaim. It costs no claim blocks. Stand in it and use /trust to let players use only this part.", said(alex));
    Region shop = plugin.claims().regionAt(world.getUID(), 4, 4).orElseThrow();
    assertEquals(home.id(), shop.parent());
    assertEquals(400, plugin.claims().used(alex.getUniqueId()));
    click(alex, 6, 6);
    assertEquals("Resizing this subclaim. Right-click where this corner should go, inside the claim.", said(alex));
    click(alex, 8, 6);
    assertEquals("Resized the subclaim to 7×5.", said(alex));
    click(alex, 15, 15);
    said(alex);
    click(alex, 25, 18);
    assertEquals("Subclaims must stay inside their claim, shown in magenta. Pick another corner.", said(alex));
    click(alex, 17, 17);
    assertEquals("Made a 3×3 subclaim. It costs no claim blocks. Stand in it and use /trust to let players use only this part.", said(alex));
    assertTrue(bob.performCommand("claim subdivide"));
    said(bob);
    click(bob, 10, 10);
    assertEquals("This is Alex's claim. Only they can subdivide it.", said(bob));
    assertTrue(bob.performCommand("claim subdivide"));
    assertEquals("Subdivide mode off: the claim tool makes and resizes claims again.", said(bob));

    assertTrue(alex.performCommand("claim subdivide"));
    said(alex);
    click(alex, 2, 2);
    assertEquals("Resizing this subclaim. Right-click where this corner should go, inside the claim.", said(alex), "outside subdivide mode too");
    // Toggling a mode drops the corner picked.
    plugin.tool().toggleSubdivide(alex.getUniqueId());
    plugin.tool().toggleSubdivide(alex.getUniqueId());
    assertNull(plugin.tool().pick(alex.getUniqueId()));
    click(alex, 0, 0);
    assertEquals("Resizing this claim. Right-click where this corner should go.", said(alex));
    click(alex, 5, 0);
    assertEquals("That would leave a subclaim, shown in magenta, outside the claim. Resize or remove the subclaim first.", said(alex));
    plugin.tool().toggleSubdivide(alex.getUniqueId());
    plugin.tool().toggleSubdivide(alex.getUniqueId());

    click(bob, 4, 4);
    assertEquals("This is a subclaim of Alex's claim, 7×5. You can use its doors, open its chests and look after its animals.", said(bob));
    alex.teleport(new Location(world, 4.5, Y + 1, 4.5));
    assertTrue(alex.performCommand("claim"));
    assertEquals("This is a subclaim of your claim: 7×5. Players trusted in the claim have the same trust here.", said(alex));
    assertTrue(alex.performCommand("trust Bob"));
    assertEquals("Bob can now build in this claim.", said(alex));
    assertTrue(breaks(bob, 4, 4));
    assertFalse(breaks(bob, 10, 10), "trust in a subclaim stays in it");
    said(bob);
    assertTrue(alex.performCommand("claim trusted"));
    assertEquals("Trusted in Alex's claim:", said(alex));
    assertEquals("▸ Bob: build", said(alex));
    assertEquals("Players trusted in the claim around this subclaim have the same trust here. /claim restrict stops that.", said(alex));

    BlockFromToEvent in = new BlockFromToEvent(at(9, 4), at(8, 4));
    server.getPluginManager().callEvent(in);
    assertFalse(in.isCancelled(), "the claim may flow into its subclaim");
    BlockFromToEvent out = new BlockFromToEvent(at(8, 4), at(9, 4));
    server.getPluginManager().callEvent(out);
    assertTrue(out.isCancelled(), "a renter's lava stays in the subclaim");

    bob.teleport(new Location(world, 4.5, Y + 1, 4.5));
    bob.performCommand("claim restrict");
    assertEquals("Only Alex can restrict this subclaim.", said(bob));
    assertTrue(alex.performCommand("claim restrict"));
    assertEquals("Restricted this subclaim: trust in the claim around it no longer counts here. Only players trusted in the subclaim"
        + " can use it.", said(alex));
    BlockFromToEvent blocked = new BlockFromToEvent(at(9, 4), at(8, 4));
    server.getPluginManager().callEvent(blocked);
    assertTrue(blocked.isCancelled(), "nothing crosses into a restricted subclaim");
    assertTrue(alex.performCommand("untrust Bob"));
    said(alex);
    // The denial was said a moment ago, so it isn't repeated.
    assertFalse(breaks(bob, 4, 4));
    assertFalse(plugin.claims().allows(bob.getUniqueId(), plugin.claims().regionAt(world.getUID(), 4, 4).orElseThrow(), Trust.CONTAINERS),
        "the claim's containers trust stops at a restricted subclaim");
    assertTrue(alex.performCommand("claim trusted"));
    said(alex);
    assertEquals("This subclaim is restricted: trust in the claim around it doesn't count here. /claim restrict lifts that.", said(alex));

    assertTrue(alex.performCommand("claim abandon"));
    assertEquals("Removed the 7×5 subclaim. The claim around it is still yours.", said(alex));
    assertEquals(home.id(), plugin.claims().regionAt(world.getUID(), 4, 4).orElseThrow().id());
    alex.performCommand("claim restrict");
    assertEquals("Stand in a subclaim first. Make one with /claim subdivide.", said(alex));
    bob.setOp(true);
    bob.teleport(new Location(world, 16.5, Y + 1, 16.5));
    assertTrue(bob.performCommand("claim delete"));
    assertEquals("Deleted a 3×3 subclaim of Alex's claim.", said(bob));
    assertTrue(plugin.claims().subclaimsOf(plugin.claims().byId(home.id()).orElseThrow()).isEmpty());
  }

  @Test
  void serverClaimsCostNothingAdminsManageThemAndTheyNeverExpire() {
    loadClaims();
    bob.performCommand("claim server");
    while (bob.nextComponentMessage() != null) {
      // Brigadier's unknown-command reply: admins only.
    }
    bob.setOp(true);
    assertTrue(bob.performCommand("claim server"));
    assertEquals("Server mode on: the claims you make now belong to the server, cost no claim blocks and never expire. Anyone with"
        + " w.claims.admin can manage them.", said(bob));
    click(bob, 0, 0);
    assertEquals("First corner of a server claim set at 0, 0. Now right-click the opposite corner.", said(bob));
    click(bob, 99, 99);
    assertEquals("Claimed 100×100 (10000 blocks) for the server. Trust players with /trust while you stand in it.", said(bob));
    Region spawn = plugin.claims().regionAt(world.getUID(), 50, 50).orElseThrow();
    assertEquals(Region.SERVER, spawn.owner());
    assertEquals(List.of(spawn), plugin.claims().regionsOf(Region.SERVER));
    assertEquals(0, plugin.claims().used(bob.getUniqueId()), "Bob's own claim blocks are untouched");

    click(bob, 99, 99);
    assertEquals("Resizing this claim. Right-click where this corner should go.", said(bob));
    click(bob, 119, 99);
    assertEquals("Resized the server's claim to 120×100 (12000 blocks).", said(bob));
    assertTrue(breaks(bob, 50, 50), "admins build in server claims");
    assertFalse(breaks(alex, 50, 50));
    assertEquals("You can't build in the server's claim.", said(alex));
    click(alex, 50, 50);
    assertEquals("This is the server's claim, 120×100. You can't build or open anything here.", said(alex));
    assertTrue(bob.performCommand("trust Alex"));
    assertEquals("Alex can now build in this claim.", said(bob));
    assertTrue(breaks(alex, 50, 50));
    assertTrue(bob.performCommand("trust Alex manage"));
    said(bob);
    assertEquals(Trust.MANAGE, plugin.claims().trustOf(alex.getUniqueId(), plugin.claims().byId(spawn.id()).orElseThrow()));

    assertTrue(bob.performCommand("claim server"));
    assertEquals("Server mode off: your new claims are yours again.", said(bob));
    click(bob, 200, 200);
    said(bob);
    click(bob, 209, 209);
    assertEquals(bob.getUniqueId(), plugin.claims().regionAt(world.getUID(), 205, 205).orElseThrow().owner());
    said(bob);
    bob.setOp(false);
    assertFalse(breaks(bob, 60, 60), "only while Bob has w.claims.admin");
    said(bob);
    long years = System.currentTimeMillis() + 3_650 * InactiveClaims.DAY;
    assertTrue(plugin.inactive().plan(years).due().stream().noneMatch(o -> o.owner().equals(Region.SERVER)), "server claims never expire");
    assertEquals(1, plugin.inactive().plan(years).due().size(), "Bob's own claim does");

    alex.performCommand("claim abandon");
    assertEquals("Only the server can abandon this claim.", said(alex));
    bob.setOp(true);
    assertTrue(bob.performCommand("claim abandon"));
    assertEquals("Deleted the server's 120×100 claim.", said(bob));
    assertTrue(plugin.claims().regionsOf(Region.SERVER).isEmpty());
  }

  @Test
  void buyingNeedsAnEconomy() {
    loadClaims();
    alex.performCommand("claim buy 5");
    assertEquals("Buying claim blocks needs an economy plugin, such as W Economy.", said(alex));
  }

  @Test
  void buyingPaysTheWorldAndAddsBonusBlocks() {
    WEconomyPlugin economyPlugin = MockBukkit.load(WEconomyPlugin.class);
    loadClaims();
    // W Economy welcomes new players; start from what the join gave.
    alex.nextComponentMessage();
    EconomyService economy = server.getServicesManager().load(EconomyService.class);
    Account account = Account.player(alex.getUniqueId());
    long start = economy.balance(account, economy.currency());
    economy.transfer(Account.WORLD, account, economy.currency(), 1_000 - start + 1_000, Actor.system("CONSOLE"), "test");
    long before = economy.balance(account, economy.currency());
    assertTrue(alex.performCommand("claim buy 5"));
    assertEquals("Bought 5 claim blocks for 5.00 coins. You have 305 free.", said(alex));
    assertEquals(before - 500, economy.balance(account, economy.currency()));
    assertEquals(5, plugin.claims().bonus(alex.getUniqueId()));

    alex.performCommand("claim buy 1000");
    assertTrue(said(alex).startsWith("That costs 1,000.00 coins and you have"));
    assertEquals(5, plugin.claims().bonus(alex.getUniqueId()));
    assertNotNull(economyPlugin.getName());
  }

  EntityDamageByEntityEvent punch(PlayerMock attacker, PlayerMock target) {
    DamageSource source = DamageSource.builder(DamageType.PLAYER_ATTACK).withDirectEntity(attacker).withCausingEntity(attacker).build();
    EntityDamageByEntityEvent event = new EntityDamageByEntityEvent(attacker, target, DamageCause.ENTITY_ATTACK, source, 1);
    server.getPluginManager().callEvent(event);
    return event;
  }

  PotionSplashEvent splash(PlayerMock thrower, PlayerMock target, PotionEffectType effect) {
    ThrownPotion potion = fake(ThrownPotion.class, Map.of("getShooter", thrower, "getEffects", List.of(new PotionEffect(effect, 100, 0))));
    PotionSplashEvent event = new PotionSplashEvent(potion, null, at(5, 5), BlockFace.UP, new HashMap<>(Map.of(target, 1.0)));
    server.getPluginManager().callEvent(event);
    return event;
  }

  void configure(ClaimsConfig.Flags flags) throws Exception {
    ClaimsConfig d = ClaimsConfig.DEFAULTS;
    plugin.config().saveAndReload(new ClaimsConfig(d.tool(), d.startingBlocks(), d.blocksPerHour(), d.maxPlaytimeBlocks(), d.pricePerBlock(),
        d.minWidth(), d.minArea(), d.disabledWorlds(), d.inactiveDays(), flags, d.entryTitles()));
  }

  @Test
  void ownersTurnPvpOffInTheirClaim() {
    loadClaims();
    alexClaim();
    assertFalse(punch(bob, alex).isCancelled(), "PvP is on in claims unless the owner turns it off");
    bob.performCommand("claim flag pvp off");
    assertEquals("Only Alex can change this claim's flags.", said(bob));
    assertTrue(alex.performCommand("claim flag pvp off"));
    assertEquals("PvP: now off in this claim.", said(alex));
    assertTrue(punch(bob, alex).isCancelled());
    assertEquals("PvP is off here.", said(bob));
    assertEquals(0, splash(bob, alex, PotionEffectType.POISON).getIntensity(alex), "a harmful potion counts as PvP");
    assertEquals(1, splash(bob, alex, PotionEffectType.INSTANT_HEALTH).getIntensity(alex), "a healing potion still lands");

    bob.teleport(new Location(world, 20.5, Y + 1, 20.5));
    assertTrue(punch(bob, alex).isCancelled(), "hitting into the claim from outside");
    assertTrue(punch(alex, bob).isCancelled(), "hitting out of the claim");
    said(alex);
    alex.teleport(new Location(world, 21.5, Y + 1, 20.5));
    assertFalse(punch(bob, alex).isCancelled(), "out in the wild");

    alex.teleport(inside());
    assertTrue(alex.performCommand("claim flag pvp default"));
    assertEquals("PvP: back to the server default, on", said(alex));
    bob.teleport(inside());
    assertFalse(punch(bob, alex).isCancelled());
  }

  @Test
  void flagsLetMonstersExplosionsAndFireIntoAClaim() {
    loadClaims();
    alexClaim();
    Zombie zombie = fake(Zombie.class, Map.of("getLocation", inside()));
    CreatureSpawnEvent spawn = new CreatureSpawnEvent(zombie, SpawnReason.NATURAL);
    server.getPluginManager().callEvent(spawn);
    assertFalse(spawn.isCancelled(), "monsters spawn in claims by default");
    assertTrue(alex.performCommand("claim flag mobs off"));
    assertEquals("Monster spawning: now off in this claim.", said(alex));
    CreatureSpawnEvent night = new CreatureSpawnEvent(zombie, SpawnReason.NATURAL);
    server.getPluginManager().callEvent(night);
    assertTrue(night.isCancelled());
    CreatureSpawnEvent spawner = new CreatureSpawnEvent(zombie, SpawnReason.SPAWNER);
    server.getPluginManager().callEvent(spawner);
    assertFalse(spawner.isCancelled(), "a spawner still works");
    CreatureSpawnEvent cow = new CreatureSpawnEvent(fake(Cow.class, Map.of("getLocation", inside())), SpawnReason.NATURAL);
    server.getPluginManager().callEvent(cow);
    assertFalse(cow.isCancelled(), "animals aren't monsters");

    List<Block> creeper = new ArrayList<>(List.of(at(5, 5), at(6, 6)));
    server.getPluginManager().callEvent(new EntityExplodeEvent(bob, at(4, 4).getLocation(), creeper, 1, ExplosionResult.DESTROY));
    assertEquals(List.of(), creeper, "explosions break no claimed blocks by default");
    assertTrue(alex.performCommand("claim flag explosions on"));
    assertEquals("Explosions break blocks: now on in this claim.", said(alex));
    List<Block> inside = new ArrayList<>(List.of(at(5, 5), at(6, 6), at(20, 20)));
    server.getPluginManager().callEvent(new EntityExplodeEvent(bob, at(4, 4).getLocation(), inside, 1, ExplosionResult.DESTROY));
    assertEquals(List.of(at(5, 5), at(6, 6), at(20, 20)), inside);
    List<Block> outside = new ArrayList<>(List.of(at(9, 5), at(10, 5)));
    server.getPluginManager().callEvent(new EntityExplodeEvent(bob, at(11, 5).getLocation(), outside, 1, ExplosionResult.DESTROY));
    assertEquals(List.of(at(10, 5)), outside, "TNT outside still can't reach in");

    BlockBurnEvent burn = new BlockBurnEvent(at(5, 5), at(5, 6));
    server.getPluginManager().callEvent(burn);
    assertTrue(burn.isCancelled(), "fire burns nothing in claims by default");
    BlockIgniteEvent lightning = new BlockIgniteEvent(at(5, 5), IgniteCause.LIGHTNING, (Entity) null);
    server.getPluginManager().callEvent(lightning);
    assertTrue(lightning.isCancelled());
    assertTrue(alex.performCommand("claim flag fire on"));
    assertEquals("Fire burns blocks: now on in this claim.", said(alex));
    BlockBurnEvent burns = new BlockBurnEvent(at(5, 5), at(5, 6));
    server.getPluginManager().callEvent(burns);
    assertFalse(burns.isCancelled());
    BlockBurnEvent across = new BlockBurnEvent(at(9, 5), at(10, 5));
    server.getPluginManager().callEvent(across);
    assertTrue(across.isCancelled(), "fire outside never crosses the border");
    BlockIgniteEvent strike = new BlockIgniteEvent(at(5, 5), IgniteCause.LIGHTNING, (Entity) null);
    server.getPluginManager().callEvent(strike);
    assertFalse(strike.isCancelled());
  }

  @Test
  void theServerCanLockAFlagAndAdminsStillSetIt() throws Exception {
    loadClaims();
    Region home = alexClaim();
    ClaimsConfig.Flags d = ClaimsConfig.Flags.DEFAULTS;
    configure(new ClaimsConfig.Flags(new ClaimsConfig.Rule(false, false), d.mobs(), d.explosions(), d.fire()));
    assertTrue(punch(bob, alex).isCancelled(), "PvP is off in every claim");
    said(bob);

    assertTrue(alex.performCommand("claim flag"));
    assertEquals("Flags in Alex's claim:", said(alex));
    assertEquals("▸ PvP: off (the server decides)", said(alex));
    assertEquals("▸ Monster spawning: on (server default)", said(alex));
    assertEquals("▸ Explosions break blocks: off (server default)", said(alex));
    assertEquals("▸ Fire burns blocks: off (server default)", said(alex));
    alex.performCommand("claim flag pvp on");
    assertEquals("PvP: the server sets this for every claim.", said(alex));
    assertEquals(List.of("mobs", "explosions", "fire"), new ClaimMenu(plugin.claims(), plugin.tool(), null).flagButtons(alex, home).stream()
        .map(b -> b.key().substring("w-claims.flag.".length())).toList());
    assertEquals("/claim flag mobs off", new ClaimMenu(plugin.claims(), plugin.tool(), null).flagButtons(alex, home).getFirst().command());

    alex.addAttachment(plugin, "w.claims.admin", true);
    assertTrue(alex.performCommand("claim flag pvp on"));
    assertEquals("PvP: now on in this claim.", said(alex));
    assertFalse(punch(bob, alex).isCancelled(), "an admin's setting beats the lock");

    Region barn = plugin.claims().subdivide(home.id(), 1, 1, 3, 3, Actor.player(alex), "test").region();
    alex.teleport(new Location(world, 2.5, Y + 1, 2.5));
    assertTrue(alex.performCommand("claim flag fire on"));
    said(alex);
    assertTrue(plugin.claims().flag(plugin.claims().byId(home.id()).orElseThrow(), Claims.Flag.FIRE), "a subclaim's flags are its claim's");
    assertTrue(plugin.claims().flag(barn, Claims.Flag.FIRE));
  }

  @Test
  void ownersNameClaimsAndVisitorsSeeTheName() {
    loadClaims();
    Region home = alexClaim();
    alex.performCommand("claim name");
    assertEquals("Name the claim you stand in with /claim name and a name. /claim name off removes it.", said(alex));
    bob.performCommand("claim name Bob's Place");
    assertEquals("Only Alex can name this claim.", said(bob));
    alex.performCommand("claim name <red>Evil");
    assertEquals("A name is up to 32 letters, digits, spaces and _ ' & ! . , - and starts with a letter or digit.", said(alex));
    assertNull(plugin.claims().claimName(home.id()));

    assertTrue(alex.performCommand("claim name Alex's Farm"));
    assertEquals("Named it Alex's Farm. Players see the name when they walk in.", said(alex));
    assertEquals("Alex's Farm", plugin.claims().claimName(home.id()));
    assertTrue(alex.performCommand("claim list"));
    said(alex);
    assertEquals("▸ Alex's Farm · world at 4, 4 · 10×10 (100 blocks)", said(alex));
    assertTrue(bob.performCommand("claim"));
    assertTrue(said(bob).startsWith("Alex's Farm · This is Alex's claim"));

    Region barn = plugin.claims().subdivide(home.id(), 1, 1, 3, 3, Actor.player(alex), "test").region();
    plugin.claims().rename(barn.id(), "Barn", Actor.player(alex), "test");
    bob.simulatePlayerMove(new Location(world, 2.5, Y + 1, 2.5));
    assertEquals("Entering Barn", plain(bob.nextActionBar()));

    assertTrue(alex.performCommand("claim name off"));
    assertEquals("Removed its name.", said(alex));
    assertNull(plugin.claims().claimName(home.id()));
  }
}
