package dev.pluglabs.w.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.economy.WEconomyPlugin;
import dev.pluglabs.w.kernel.WKernelPlugin;
import dev.pluglabs.w.kernel.text.Messages;
import dev.pluglabs.w.rules.RulesConfig.DeathPenalty;
import dev.pluglabs.w.rules.RulesConfig.KeepInventory;
import dev.pluglabs.w.rules.RulesConfig.KeepMode;
import dev.pluglabs.w.rules.RulesConfig.PvpMode;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockFace;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.entity.Wolf;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.PotionSplashEvent;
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

class WRulesPluginTest {

  ServerMock server;
  WorldMock world;
  WRulesPlugin plugin;
  PlayerMock alex;
  PlayerMock bob;
  /** The rules the hand-built listeners read; tests change it as /w reload would. */
  final AtomicReference<RulesConfig> rules = new AtomicReference<>(RulesConfig.DEFAULTS);
  final AtomicLong clock = new AtomicLong(TimeUnit.HOURS.toNanos(1));

  @BeforeEach
  void start() {
    server = MockBukkit.mock();
    world = server.addSimpleWorld("world");
    MockBukkit.load(WKernelPlugin.class);
  }

  void load() {
    plugin = MockBukkit.load(WRulesPlugin.class);
    alex = server.addPlayer("Alex");
    bob = server.addPlayer("Bob");
    drain(alex);
    drain(bob);
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  static void drain(PlayerMock player) {
    while (player.nextComponentMessage() != null) {
      // Join messages from other modules.
    }
  }

  /** Runs /w reload, which reads files off the main thread, and waits until {@code done}. */
  void reload(java.util.function.BooleanSupplier done) throws InterruptedException {
    server.dispatchCommand(server.getConsoleSender(), "wplugins reload");
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!done.getAsBoolean()) {
      if (System.nanoTime() > end) {
        throw new AssertionError("the reload didn't apply within 5 s");
      }
      server.getScheduler().performOneTick();
      server.getScheduler().waitAsyncTasksFinished();
      Thread.sleep(10);
    }
  }

  static final String PREFIX = "Rules » ";

  /** The next message as plain English, without the chat prefix. */
  static String said(PlayerMock player) {
    String plain = Messages.plain(player.nextComponentMessage());
    return plain.startsWith(PREFIX) ? plain.substring(PREFIX.length()) : plain;
  }

  @SuppressWarnings("unchecked")
  static <T> T fake(Class<T> type, Map<String, Object> answers) {
    return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
      if (answers.containsKey(method.getName())) {
        return answers.get(method.getName());
      }
      return switch (method.getName()) {
        case "hashCode" -> System.identityHashCode(proxy);
        case "equals" -> proxy == args[0];
        case "toString" -> type.getSimpleName();
        default -> null;
      };
    });
  }

  void pvp(PvpMode mode, boolean onByDefault) {
    RulesConfig c = rules.get();
    rules.set(new RulesConfig(new RulesConfig.Pvp(mode, onByDefault, 30), c.keepInventory(), c.deathPenalty()));
  }

  Pvp newPvp() {
    Pvp pvp = new Pvp(rules::get, new NamespacedKey(plugin, "pvp"), clock::get);
    // MockBukkit doesn't implement PotionEffectType.getCategory().
    pvp.harmfulType = type -> type == PotionEffectType.POISON || type == PotionEffectType.INSTANT_DAMAGE;
    return pvp;
  }

  static EntityDamageByEntityEvent hit(Entity damager, Entity causing, Entity victim) {
    DamageSource.Builder source = DamageSource.builder(DamageType.MOB_ATTACK).withDirectEntity(damager);
    if (causing != null) {
      source.withCausingEntity(causing);
    }
    return new EntityDamageByEntityEvent(damager, victim, DamageCause.ENTITY_ATTACK, source.build(), 4);
  }

  boolean lands(Pvp pvp, Entity damager, Entity causing, Entity victim) {
    EntityDamageByEntityEvent event = hit(damager, causing, victim);
    pvp.onDamage(event);
    return !event.isCancelled();
  }

  @Test
  void writesTheDefaultsAndChangesNothingByDefault() throws Exception {
    load();
    String yaml = Files.readString(plugin.getDataFolder().toPath().resolve("config.yml"));
    assertTrue(yaml.contains("keep-inventory:"), yaml);
    assertTrue(yaml.contains("death-penalty:"), yaml);
    assertTrue(lands(plugin.pvp(), alex, alex, bob));
    assertTrue(alex.performCommand("rules"));
    assertEquals("How this server plays", said(alex));
    assertEquals("▸ PvP: on. Other players can hurt you.", said(alex));
    assertEquals("▸ When you die: you drop your items and experience.", said(alex));
    assertNull(alex.nextComponentMessage(), "no death penalty line");
    alex.performCommand("pvp");
    assertEquals("PvP is always on here, so there's nothing to switch.", said(alex));
  }

  @Test
  void offStopsEveryPlayerHit() {
    load();
    pvp(PvpMode.OFF, false);
    Pvp pvp = newPvp();
    assertFalse(lands(pvp, alex, alex, bob), "melee");
    Arrow arrow = fake(Arrow.class, Map.of("getShooter", alex));
    assertFalse(lands(pvp, arrow, alex, bob), "an arrow alex shot");
    assertTrue(lands(pvp, alex, alex, alex), "hurting yourself");
    Wolf pet = fake(Wolf.class, Map.of("getOwnerUniqueId", alex.getUniqueId()));
    assertFalse(lands(pvp, pet, null, bob), "alex's wolf");
    Wolf stray = fake(Wolf.class, Map.of());
    assertTrue(lands(pvp, stray, null, bob), "a wolf nobody owns");
    assertTrue(lands(pvp, bob, bob, pet), "players can still hit pets; Claims protects them");
  }

  @Test
  void choiceNeedsBothPlayersOnAndKeepsTheirChoice() {
    load();
    pvp(PvpMode.CHOICE, false);
    Pvp pvp = newPvp();
    assertFalse(pvp.on(alex));
    assertFalse(lands(pvp, alex, alex, bob));
    assertEquals(0, pvp.choose(alex, true));
    assertFalse(lands(pvp, alex, alex, bob), "bob still has it off");
    assertFalse(lands(pvp, bob, bob, alex));
    assertEquals(0, pvp.choose(bob, true));
    assertTrue(lands(pvp, alex, alex, bob));

    // A new listener, as after a restart, reads the choice from the player file.
    Pvp restarted = newPvp();
    assertTrue(restarted.on(alex));
    pvp(PvpMode.CHOICE, true);
    PlayerMock cara = server.addPlayer("Cara");
    assertTrue(restarted.on(cara), "new players start with the default");
  }

  @Test
  void switchingWaitsForTheCooldown() {
    load();
    pvp(PvpMode.CHOICE, false);
    Pvp pvp = newPvp();
    assertEquals(0, pvp.choose(alex, true));
    clock.addAndGet(TimeUnit.SECONDS.toNanos(10));
    assertEquals(20, pvp.choose(alex, false));
    assertTrue(pvp.on(alex));
    assertEquals(0, pvp.choose(alex, true), "choosing what you already have never waits");
    clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(19_500));
    assertEquals(1, pvp.choose(alex, false), "half a second rounds up");
    clock.addAndGet(TimeUnit.SECONDS.toNanos(1));
    assertEquals(0, pvp.choose(alex, false));
    assertFalse(pvp.on(alex));
  }

  @Test
  void pvpCommandReplies() throws Exception {
    load();
    Files.writeString(plugin.getDataFolder().toPath().resolve("config.yml"), "pvp:\n  mode: choice\n");
    reload(() -> plugin.config().get().pvp().mode() == PvpMode.CHOICE);
    alex.performCommand("pvp");
    assertEquals("PvP is on. Players with PvP on can hurt you, and you them. /pvp off turns it off.", said(alex));
    alex.performCommand("pvp on");
    assertEquals("Your PvP is already on.", said(alex));
    alex.performCommand("pvp off");
    assertEquals("Wait 30 more seconds before switching PvP again.", said(alex));
    bob.performCommand("pvp off");
    assertEquals("Your PvP is already off.", said(bob), "it starts off");
    bob.performCommand("rules");
    assertEquals("How this server plays", said(bob));
    assertEquals("▸ PvP: your choice, with /pvp. Yours is off, and a hit only lands when both players have it on.", said(bob));
    assertFalse(lands(plugin.pvp(), alex, alex, bob));
  }

  @Test
  void harmfulPotionsSkipPlayersWithPvpOff() {
    load();
    pvp(PvpMode.OFF, false);
    Pvp pvp = newPvp();
    ThrownPotion poison = fake(ThrownPotion.class, Map.of("getShooter", alex,
        "getEffects", List.of(new PotionEffect(PotionEffectType.POISON, 100, 0))));
    PotionSplashEvent splash = new PotionSplashEvent(poison, null, world.getBlockAt(0, 64, 0), BlockFace.UP,
        new HashMap<>(Map.of(alex, 1.0, bob, 1.0)));
    pvp.onSplash(splash);
    assertEquals(0, splash.getIntensity(bob));
    assertEquals(1, splash.getIntensity(alex), "the thrower's own potion");

    ThrownPotion healing = fake(ThrownPotion.class, Map.of("getShooter", alex,
        "getEffects", List.of(new PotionEffect(PotionEffectType.REGENERATION, 100, 0))));
    PotionSplashEvent kind = new PotionSplashEvent(healing, null, world.getBlockAt(0, 64, 0), BlockFace.UP,
        new HashMap<>(Map.of(bob, 1.0)));
    pvp.onSplash(kind);
    assertEquals(1, kind.getIntensity(bob), "helping is always allowed");

    AreaEffectCloud cloud = fake(AreaEffectCloud.class, Map.of("getSource", alex,
        "getCustomEffects", List.of(new PotionEffect(PotionEffectType.INSTANT_DAMAGE, 1, 0))));
    List<LivingEntity> touched = new ArrayList<>(List.of(alex, bob));
    pvp.onCloud(new AreaEffectCloudApplyEvent(cloud, touched));
    assertEquals(List.of(alex), touched);
  }

  PlayerDeathEvent die(PlayerMock player) {
    List<ItemStack> drops = new ArrayList<>();
    for (ItemStack item : player.getInventory().getContents()) {
      if (item != null && !item.isEmpty()) {
        drops.add(item);
      }
    }
    return new PlayerDeathEvent(player, DamageSource.builder(DamageType.GENERIC).build(), drops, 70, Component.empty(), false);
  }

  void stock(PlayerMock player) {
    player.getInventory().clear();
    player.getInventory().setItem(0, new ItemStack(Material.DIAMOND_SWORD));
    player.getInventory().setItem(20, new ItemStack(Material.COBBLESTONE, 32));
    player.getInventory().setHelmet(new ItemStack(Material.IRON_HELMET));
    player.setLevel(10);
  }

  void keep(KeepMode mode) {
    RulesConfig c = rules.get();
    rules.set(new RulesConfig(c.pvp(), new KeepInventory(mode), c.deathPenalty()));
  }

  @Test
  void keepModes() {
    load();
    Deaths deaths = new Deaths(rules::get, () -> null);

    stock(alex);
    PlayerDeathEvent vanilla = die(alex);
    deaths.onDeath(vanilla);
    assertFalse(vanilla.getKeepInventory());
    assertEquals(3, vanilla.getDrops().size());

    keep(KeepMode.EVERYTHING);
    PlayerDeathEvent everything = die(alex);
    deaths.onDeath(everything);
    assertTrue(everything.getKeepInventory());
    assertTrue(everything.getKeepLevel());
    assertTrue(everything.getDrops().isEmpty());
    assertEquals(0, everything.getDroppedExp());

    keep(KeepMode.ITEMS);
    PlayerDeathEvent items = die(alex);
    deaths.onDeath(items);
    assertTrue(items.getKeepInventory());
    assertFalse(items.getKeepLevel());
    assertTrue(items.getDrops().isEmpty());
    assertEquals(70, items.getDroppedExp());
    assertEquals(0, items.getNewLevel());

    keep(KeepMode.EQUIPMENT);
    alex.getInventory().setItem(21, new ItemStack(Material.STONE));
    alex.getInventory().getItem(21).addUnsafeEnchantment(org.bukkit.enchantments.Enchantment.VANISHING_CURSE, 1);
    PlayerDeathEvent equipment = die(alex);
    deaths.onDeath(equipment);
    assertTrue(equipment.getKeepInventory());
    assertEquals(List.of(new ItemStack(Material.COBBLESTONE, 32)), equipment.getDrops(), "the main inventory drops, cursed items vanish");
    assertNull(alex.getInventory().getItem(20));
    assertNull(alex.getInventory().getItem(21));
    assertEquals(Material.DIAMOND_SWORD, alex.getInventory().getItem(0).getType(), "the hotbar stays in place");
    assertEquals(Material.IRON_HELMET, alex.getInventory().getHelmet().getType());
    assertEquals(70, equipment.getDroppedExp());

    keep(KeepMode.VANILLA);
    stock(bob);
    bob.addAttachment(plugin, Deaths.KEEP_PERMISSION, true);
    PlayerDeathEvent kept = die(bob);
    deaths.onDeath(kept);
    assertTrue(kept.getKeepInventory(), "w.rules.keep-inventory keeps everything");
    assertTrue(kept.getDrops().isEmpty());
  }

  @Test
  void dyingCostsAShareOfTheBalance() {
    MockBukkit.load(WEconomyPlugin.class);
    load();
    EconomyService economy = server.getServicesManager().load(EconomyService.class);
    Account account = Account.player(alex.getUniqueId());
    long start = economy.balance(account, economy.currency());
    if (start != 10_000) {
      economy.transfer(start < 10_000 ? Account.WORLD : account, start < 10_000 ? account : Account.WORLD, economy.currency(),
          Math.abs(10_000 - start), Actor.system("CONSOLE"), "test");
    }
    rules.set(new RulesConfig(rules.get().pvp(), rules.get().keepInventory(), new DeathPenalty(10, "5")));
    Deaths deaths = new Deaths(rules::get, () -> economy);

    deaths.onDeath(die(alex));
    assertEquals("Dying cost you 5.00 coins. You have 95.00 coins left.", said(alex), "10% is 10.00, capped at 5.00");
    assertEquals(9_500, economy.balance(account, economy.currency()));

    rules.set(new RulesConfig(rules.get().pvp(), rules.get().keepInventory(), new DeathPenalty(10, "0")));
    deaths.onDeath(die(alex));
    assertEquals("Dying cost you 9.50 coins. You have 85.50 coins left.", said(alex));

    Account broke = Account.player(bob.getUniqueId());
    long left = economy.balance(broke, economy.currency());
    if (left > 0) {
      economy.transfer(broke, Account.WORLD, economy.currency(), left, Actor.system("CONSOLE"), "test");
    }
    deaths.onDeath(die(bob));
    assertNull(bob.nextComponentMessage(), "nothing to take");

    assertEquals(99, Deaths.cost(999, new DeathPenalty(10, "0"), economy.currency()), "rounded down");
    assertEquals(0, Deaths.cost(9, new DeathPenalty(10, "0"), economy.currency()));
  }

  @Test
  void rulesListsThePenaltyWhenThereIsAnEconomy() throws Exception {
    MockBukkit.load(WEconomyPlugin.class);
    load();
    Files.writeString(plugin.getDataFolder().toPath().resolve("config.yml"),
        "keep-inventory:\n  mode: equipment\ndeath-penalty:\n  money-percent: 5\n  money-max: '250'\n");
    reload(() -> plugin.config().get().deathPenalty().moneyPercent() == 5);
    alex.performCommand("rules");
    said(alex);
    said(alex);
    assertEquals("▸ When you die: you keep your armour, off-hand item and hotbar, and drop the rest and your experience.", said(alex));
    assertEquals("▸ Dying costs 5% of your money, at most 250.00 coins.", said(alex));
  }
}
