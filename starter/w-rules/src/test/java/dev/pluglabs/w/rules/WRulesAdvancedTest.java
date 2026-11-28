package dev.pluglabs.w.rules;

import static org.junit.jupiter.api.Assertions.*;

import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.kernel.WKernelPlugin;
import dev.pluglabs.w.rules.RulesConfig.Bans;
import dev.pluglabs.w.rules.RulesConfig.Caps;
import dev.pluglabs.w.rules.RulesConfig.CombatTag;
import dev.pluglabs.w.rules.RulesConfig.EliminationMode;
import dev.pluglabs.w.rules.RulesConfig.JoinMessages;
import dev.pluglabs.w.rules.RulesConfig.Lifesteal;
import dev.pluglabs.w.rules.RulesConfig.SpawnProtection;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.EntityType;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

class WRulesAdvancedTest {

  ServerMock server;
  WorldMock world;
  WKernelPlugin kernel;
  WRulesPlugin plugin;
  PlayerMock alex;
  PlayerMock bob;

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    world = server.addSimpleWorld("world");
    kernel = MockBukkit.load(WKernelPlugin.class);
    plugin = MockBukkit.load(WRulesPlugin.class);
    alex = server.addPlayer("Alex");
    bob = server.addPlayer("Bob");
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  @Test
  void combatTagBlocksCommandsElytraChorusAndKillsOnLogout() {
    AtomicLong clock = new AtomicLong(TimeUnit.HOURS.toNanos(1));
    RulesConfig cfg = new RulesConfig(
        RulesConfig.DEFAULTS.pvp(), RulesConfig.DEFAULTS.keepInventory(), RulesConfig.DEFAULTS.deathPenalty(),
        new CombatTag(true, 15, true, true, true, true, List.of("spawn", "home"), true, false),
        RulesConfig.DEFAULTS.lifesteal(), RulesConfig.DEFAULTS.bans(), RulesConfig.DEFAULTS.caps(),
        RulesConfig.DEFAULTS.messages(), RulesConfig.DEFAULTS.spawnProtection());
    // MockBukkit can't cancel an entity scheduler task. Exercise expiry with the test clock.
    dev.pluglabs.w.rules.CombatTag ct = new dev.pluglabs.w.rules.CombatTag(null, () -> cfg, kernel.journal(), clock::get, dev.pluglabs.w.api.SoundService.NONE);

    // Tag both fighters on PvP damage.
    DamageSource src = DamageSource.builder(DamageType.PLAYER_ATTACK).withDirectEntity(alex).withCausingEntity(alex).build();
    ct.onPvpDamage(new EntityDamageByEntityEvent(alex, bob, DamageCause.ENTITY_ATTACK, src, 4.0));
    assertTrue(ct.inCombat(alex.getUniqueId()));
    assertTrue(ct.inCombat(bob.getUniqueId()));
    assertEquals(alex.getUniqueId(), ct.lastAttacker(bob.getUniqueId()));
    assertEquals(15, ct.remainingSeconds(alex.getUniqueId()));

    // Blocked command is cancelled; unblocked command passes.
    PlayerCommandPreprocessEvent blocked = new PlayerCommandPreprocessEvent(alex, "/spawn");
    ct.onCommand(blocked);
    assertTrue(blocked.isCancelled());
    PlayerCommandPreprocessEvent ok = new PlayerCommandPreprocessEvent(alex, "/rules");
    ct.onCommand(ok);
    assertFalse(ok.isCancelled());

    // Elytra & chorus blocked while in combat.
    EntityToggleGlideEvent glide = new EntityToggleGlideEvent(alex, true);
    ct.onElytra(glide);
    assertTrue(glide.isCancelled());
    PlayerItemConsumeEvent chorus = new PlayerItemConsumeEvent(alex, new ItemStack(Material.CHORUS_FRUIT), EquipmentSlot.HAND);
    ct.onChorus(chorus);
    assertTrue(chorus.isCancelled());

    // Logout kills tagged player.
    ct.onQuit(new PlayerQuitEvent(bob, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
    assertEquals(0.0, bob.getHealth());
    assertFalse(ct.inCombat(bob.getUniqueId()));

    // Server shutdown (disable) must NEVER kill players who are still combat-tagged.
    ct.disable();
    alex.setHealth(20.0);
    ct.onQuit(new PlayerQuitEvent(alex, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
    assertEquals(20.0, alex.getHealth(), "shutdown disconnect must never kill combat-tagged players");

    // Fresh instance expires cleanly after 15 seconds.
    dev.pluglabs.w.rules.CombatTag ct2 = new dev.pluglabs.w.rules.CombatTag(null, () -> cfg, kernel.journal(), clock::get, dev.pluglabs.w.api.SoundService.NONE);
    ct2.tag(alex, bob.getUniqueId());
    clock.addAndGet(TimeUnit.SECONDS.toNanos(16));
    assertFalse(ct2.inCombat(alex.getUniqueId()));
    assertEquals(0, ct2.remainingSeconds(alex.getUniqueId()));
  }

  @Test
  void combatCountsDownInABossBarAndSaysWhenItEnds() {
    AtomicLong clock = new AtomicLong(TimeUnit.HOURS.toNanos(1));
    RulesConfig cfg = new RulesConfig(
        RulesConfig.DEFAULTS.pvp(), RulesConfig.DEFAULTS.keepInventory(), RulesConfig.DEFAULTS.deathPenalty(),
        new CombatTag(true, 3, true, false, false, false, List.of(), false, true),
        RulesConfig.DEFAULTS.lifesteal(), RulesConfig.DEFAULTS.bans(), RulesConfig.DEFAULTS.caps(),
        RulesConfig.DEFAULTS.messages(), RulesConfig.DEFAULTS.spawnProtection());
    dev.pluglabs.w.rules.CombatTag ct = new dev.pluglabs.w.rules.CombatTag(plugin, () -> cfg, kernel.journal(), clock::get, kernel.sounds());

    ct.tag(alex, bob.getUniqueId());
    assertEquals(1, alex.getBossBars().size());
    BossBar bar = alex.getBossBars().iterator().next();
    assertEquals("In combat · 3s · don't log out", plain(bar.name()));
    assertEquals(1f, bar.progress());
    assertEquals(BossBar.Color.RED, bar.color());
    assertEquals(List.of("minecraft:item.armor.equip_chain"), heard(alex));

    clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
    server.getScheduler().performTicks(20);
    assertEquals("In combat · 2s · don't log out", plain(bar.name()));
    assertEquals(2f / 3, bar.progress(), 1e-6);

    // Another hit refills the same bar without a second start sound.
    ct.tag(alex, bob.getUniqueId());
    assertEquals(Set.of(bar), alex.getBossBars());
    assertEquals("In combat · 3s · don't log out", plain(bar.name()));
    assertEquals(1, heard(alex).size());

    clock.addAndGet(TimeUnit.SECONDS.toNanos(3));
    server.getScheduler().performTicks(20);
    assertTrue(alex.getBossBars().isEmpty(), "the bar goes when the fight ends");
    assertEquals("You are no longer in combat.", plain(alex.nextActionBar()));
    assertEquals("minecraft:block.note_block.chime", heard(alex).getLast());

    // Dying mid-fight drops the bar with no all-clear.
    ct.tag(bob, alex.getUniqueId());
    assertEquals(1, bob.getBossBars().size());
    ct.untag(bob.getUniqueId());
    assertTrue(bob.getBossBars().isEmpty());
    server.getScheduler().performTicks(40);
    assertNull(bob.nextActionBar());
  }

  static String plain(Component message) {
    return dev.pluglabs.w.kernel.text.Messages.plain(message);
  }

  static List<String> heard(PlayerMock player) {
    return player.getHeardSounds().stream().map(s -> s.getSound()).toList();
  }

  @Test
  void lifestealStealsWithdrawsConsumesEliminatesAndRevives() {
    RulesConfig cfg = new RulesConfig(
        RulesConfig.DEFAULTS.pvp(), RulesConfig.DEFAULTS.keepInventory(), RulesConfig.DEFAULTS.deathPenalty(),
        RulesConfig.DEFAULTS.combatTag(),
        new Lifesteal(true, 10, 0, 12, 1, false, EliminationMode.SPECTATOR, true),
        RulesConfig.DEFAULTS.bans(), RulesConfig.DEFAULTS.caps(),
        RulesConfig.DEFAULTS.messages(), RulesConfig.DEFAULTS.spawnProtection());
    dev.pluglabs.w.rules.Lifesteal ls = new dev.pluglabs.w.rules.Lifesteal(
        plugin, () -> cfg, null, kernel.journal(), new NamespacedKey(plugin, "heart"),
        id -> id.equals(bob.getUniqueId()) ? alex.getUniqueId() : null);

    // Combat-log death with null victim.getKiller() still credits lastAttacker via combatKiller!
    bob.setKiller(null);
    ls.onDeath(new PlayerDeathEvent(bob, DamageSource.builder(DamageType.GENERIC).build(),
        new ArrayList<>(), 0, Component.empty(), false));
    assertEquals(11, ls.hearts(alex.getUniqueId()));
    assertEquals(9, ls.hearts(bob.getUniqueId()));
    assertEquals(22.0, alex.getAttribute(Attribute.MAX_HEALTH).getBaseValue());

    // Withdraw 1 heart into physical item & verify it cannot be crafted into a Beacon!
    assertNull(ls.withdraw(alex, 1));
    assertEquals(10, ls.hearts(alex.getUniqueId()));
    ItemStack heart = alex.getInventory().getItem(0);
    assertTrue(ls.isHeartItem(heart));
    org.bukkit.inventory.CraftingInventory craftInv = WRulesPluginTest.fake(org.bukkit.inventory.CraftingInventory.class,
        java.util.Map.of("getMatrix", new ItemStack[] {heart}));
    org.bukkit.inventory.InventoryView view = WRulesPluginTest.fake(org.bukkit.inventory.InventoryView.class,
        java.util.Map.of("getTopInventory", craftInv, "convertSlot", 0));
    org.bukkit.event.inventory.CraftItemEvent craftEv = new org.bukkit.event.inventory.CraftItemEvent(
        new org.bukkit.inventory.ShapelessRecipe(new NamespacedKey(plugin, "beacon_test"), new ItemStack(Material.BEACON)),
        view, org.bukkit.event.inventory.InventoryType.SlotType.RESULT, 0,
        org.bukkit.event.inventory.ClickType.LEFT, org.bukkit.event.inventory.InventoryAction.PICKUP_ALL);
    ls.onCraft(craftEv);
    assertTrue(craftEv.isCancelled(), "Heart item must never be usable as a Nether Star crafting ingredient");

    // Right-click consumes heart item back.
    PlayerInteractEvent use = new PlayerInteractEvent(alex, Action.RIGHT_CLICK_AIR, heart, null, null, EquipmentSlot.HAND);
    ls.onInteract(use);
    assertTrue(use.isCancelled());
    assertEquals(11, ls.hearts(alex.getUniqueId()));

    // Drop Bob to 0 hearts -> eliminated into Spectator, then /revive restores to 10 hearts + Survival.
    ls.setHearts(bob, 1, false);
    bob.setKiller(alex);
    ls.onDeath(new PlayerDeathEvent(bob, DamageSource.builder(DamageType.PLAYER_ATTACK).build(),
        new ArrayList<>(), 0, Component.empty(), false));
    assertTrue(ls.isEliminated(bob.getUniqueId()));
    assertEquals(GameMode.SPECTATOR, bob.getGameMode());

    ls.revive(bob.getUniqueId(), bob.getName(), Actor.system("CONSOLE")).join();
    assertFalse(ls.isEliminated(bob.getUniqueId()));
    assertEquals(10, ls.hearts(bob.getUniqueId()));
    assertEquals(GameMode.SURVIVAL, bob.getGameMode());
  }

  @Test
  void bansCapsSpawnProtectionAndPresetsWork() {
    RulesConfig cfg = new RulesConfig(
        RulesConfig.DEFAULTS.pvp(), RulesConfig.DEFAULTS.keepInventory(), RulesConfig.DEFAULTS.deathPenalty(),
        RulesConfig.DEFAULTS.combatTag(), RulesConfig.DEFAULTS.lifesteal(),
        new Bans(true, true, true, true, true, true, true),
        new Caps(2, 1),
        new JoinMessages(true, "<green>+</green> <player>", "<gold>Hi <player></gold>", "<red>-</red> <player>"),
        new SpawnProtection(16));

    // Mace ban stops melee attack with mace.
    BansAndCaps bc = new BansAndCaps(() -> cfg);
    alex.getInventory().setItemInMainHand(new ItemStack(Material.MACE));
    DamageSource src = DamageSource.builder(DamageType.PLAYER_ATTACK).withDirectEntity(alex).build();
    EntityDamageByEntityEvent hit = new EntityDamageByEntityEvent(alex, bob, DamageCause.ENTITY_ATTACK, src, 6.0);
    bc.onDamageByEntity(hit);
    assertTrue(hit.isCancelled());

    // Entity cap cancels spawn once chunk reaches maxEntitiesPerChunk.
    Location spot = new Location(world, 50, 64, 50);
    world.spawnEntity(spot, EntityType.COW);
    world.spawnEntity(spot, EntityType.COW);
    var extraCow = world.spawnEntity(spot, EntityType.COW);
    CreatureSpawnEvent spawnEv = new CreatureSpawnEvent((org.bukkit.entity.LivingEntity) extraCow, CreatureSpawnEvent.SpawnReason.NATURAL);
    bc.onSpawn(spawnEv);
    assertTrue(spawnEv.isCancelled());

    // Spawn protection blocks breaking blocks within radius of spawn, allows outside.
    MessagesAndSpawn ms = new MessagesAndSpawn(() -> cfg, () -> null);
    Location spawn = world.getSpawnLocation();
    BlockBreakEvent inside = new BlockBreakEvent(world.getBlockAt(spawn.getBlockX() + 5, 64, spawn.getBlockZ()), alex);
    ms.onBreak(inside);
    assertTrue(inside.isCancelled());
    BlockBreakEvent outside = new BlockBreakEvent(world.getBlockAt(spawn.getBlockX() + 40, 64, spawn.getBlockZ()), alex);
    ms.onBreak(outside);
    assertFalse(outside.isCancelled());

    // Curated presets exist and validate cleanly.
    assertTrue(RulesPresets.get("cozy").isPresent());
    assertTrue(RulesPresets.get("economy-smp").isPresent());
    assertTrue(RulesPresets.get("lifesteal").isPresent());
    assertTrue(RulesPresets.get("lifesteal").get().lifesteal().enabled());
    assertTrue(RulesPresets.get("economy-smp").get().combatTag().enabled());
  }
}
