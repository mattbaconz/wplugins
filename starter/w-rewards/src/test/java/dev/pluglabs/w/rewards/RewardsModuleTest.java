package dev.pluglabs.w.rewards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.pluglabs.w.api.PlaceholderService;
import dev.pluglabs.w.kernel.WKernelPlugin;
import dev.pluglabs.w.kernel.placeholder.Placeholders;
import dev.pluglabs.w.kernel.text.Messages;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.ExplosionResult;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

/** Crates the way players and owners use them: clicks, commands, menus and the editor, on a whole W Rewards. */
class RewardsModuleTest {

  private ServerMock server;
  /** What the server says while plugins are disabled at shutdown. */
  private boolean stopping;
  private WorldMock world;
  private WKernelPlugin kernel;
  private WRewardsPlugin plugin;
  private RewardsModule rewards;
  private PlayerMock alex;
  private final AtomicLong now = new AtomicLong(1_800_000_000_000L);
  /** What the editor's text fields get, in order. */
  private final Deque<String> typed = new ArrayDeque<>();

  @BeforeEach
  void start() {
    server = MockBukkit.mock(new ServerMock() {
      @Override
      public boolean isStopping() {
        return stopping;
      }
    });
    world = server.addSimpleWorld("world");
    kernel = MockBukkit.load(WKernelPlugin.class);
    plugin = MockBukkit.load(WRewardsPlugin.class);
    rewards = plugin.module();
    rewards.clock = now::get;
    // What MockBukkit can't do. GrantsCrashTest covers the save.
    rewards.grants().savePlayer = player -> {};
    Paper.itemName = item -> Component.translatable(item.translationKey());
    Paper.holder = inventory -> inventory == null ? null : inventory.getHolder(); // null without a menu
    Paper.billboard = (display, billboard) -> {};
    rewards.editor().prompt = (player, title, about, initial, multiline, then, cancel) -> {
      player.closeInventory();
      then.accept(typed.remove());
    };
    rewards.store().loaded().join();
    alex = server.addPlayer("Alex");
    settle();
    // One reward each, so that what a key is worth is known.
    crates(c -> c.withCrates(Map.of(
        "test", crate().withAnimation(CratesConfig.Animation.INSTANT),
        "spin", crate(),
        "rise", crate().withAnimation(CratesConfig.Animation.RISE))));
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  private static CratesConfig.Crate crate() {
    return CratesConfig.Crate.DEFAULTS.withAccess(true, true, false)
        .withRewards(Map.of("diamond", CratesConfig.Reward.of(1, "legendary", "minecraft:diamond")));
  }

  private void crates(UnaryOperator<CratesConfig> change) {
    try {
      rewards.catalog().file().update(change);
    } catch (IOException e) {
      throw new AssertionError(e);
    }
    settle();
  }

  private void crate(String id, UnaryOperator<CratesConfig.Crate> change) {
    crates(c -> {
      Map<String, CratesConfig.Crate> all = new HashMap<>(c.crates());
      all.put(id, change.apply(all.getOrDefault(id, crate())));
      return c.withCrates(all);
    });
  }

  /**
   * Lets the database, the async work and the next ticks catch up with each other. Not with
   * waitAsyncTasksFinished: the Kernel's daily journal prune is a repeating async task, so it never returns.
   */
  private void settle() {
    for (int i = 0; i < 6; i++) {
      kernel.storage().write(c -> null).join();
      long end = System.nanoTime() + 5_000_000_000L;
      while (!rewards.editor().saving.isEmpty()) {
        if (System.nanoTime() > end) throw new AssertionError("an edit never ends");
        Thread.onSpinWait();
      }
      server.getScheduler().performOneTick();
    }
  }

  private void ticks(int ticks) {
    for (int i = 0; i < ticks; i++) {
      server.getScheduler().performOneTick();
      if (i % 20 == 0) settle();
    }
    settle();
  }

  private static int count(Player player, Material type) {
    return Arrays.stream(player.getInventory().getContents()).filter(i -> i != null && i.getType() == type).mapToInt(ItemStack::getAmount).sum();
  }

  private void give(Player player, String crate, int amount) {
    assertEquals(0, rewards.keys().give(player, rewards.catalog().get(crate), amount));
  }

  private int virtual(Player player, String crate) {
    return rewards.grants().virtualKeys(player.getUniqueId(), crate);
  }

  private void console(String command) {
    server.dispatchCommand(server.getConsoleSender(), command);
    settle();
  }

  private void run(PlayerMock player, String command) {
    assertTrue(player.performCommand(command), command);
    settle();
  }

  private static List<String> heard(PlayerMock player) {
    List<String> out = new ArrayList<>();
    for (Component m = player.nextComponentMessage(); m != null; m = player.nextComponentMessage()) out.add(Messages.plain(m));
    return out;
  }

  // ---- menus, clicked like a client does

  private static Inventory top(Player player) {
    return player.getOpenInventory().getTopInventory();
  }

  private static boolean inMenu(Player player) {
    return Menu.of(player.getOpenInventory()) != null;
  }

  private InventoryClickEvent click(Player player, int raw, ClickType click, InventoryAction action) {
    InventoryClickEvent event = new InventoryClickEvent(player.getOpenInventory(), InventoryType.SlotType.CONTAINER, raw, click, action, 0);
    server.getPluginManager().callEvent(event);
    return event;
  }

  private void press(Player player, int slot) {
    assertTrue(click(player, slot, ClickType.LEFT, InventoryAction.PICKUP_ALL).isCancelled());
    settle();
  }

  /** Clicks the slot of the player's own inventory that holds {@code type}. */
  private void pick(Player player, Material type) {
    InventoryView view = player.getOpenInventory();
    int top = view.getTopInventory().getSize();
    for (int raw = top; raw < top + 36; raw++) {
      ItemStack item = view.getItem(raw);
      if (item != null && item.getType() == type) {
        press(player, raw);
        return;
      }
    }
    fail("no " + type + " to click");
  }

  private static String name(ItemStack item) {
    return item == null || !item.hasItemMeta() || item.getItemMeta().displayName() == null ? "" : Messages.plain(item.getItemMeta().displayName());
  }

  private static String lore(ItemStack item) {
    List<Component> lore = item.getItemMeta().lore();
    return lore == null ? "" : String.join("\n", lore.stream().map(Messages::plain).toList());
  }

  private static int slot(Player player, String name) {
    Inventory menu = top(player);
    for (int i = 0; i < menu.getSize(); i++) if (name(menu.getItem(i)).equals(name)) return i;
    List<String> names = Arrays.stream(menu.getContents()).map(RewardsModuleTest::name).filter(n -> !n.isEmpty()).toList();
    return fail("no button called " + name + " in " + names);
  }

  private void press(Player player, String name) {
    press(player, slot(player, name));
  }

  // ---- placed crates

  private Block place(String crate) {
    Block block = world.getBlockAt(5, 70, 5);
    block.setType(Material.CHEST);
    rewards.store().saveBlock(RewardsStore.Spot.of(block), "minecraft:world", crate);
    settle();
    return block;
  }

  private PlayerInteractEvent use(Player player, Block block, Action action) {
    PlayerInteractEvent event = new PlayerInteractEvent(player, action, player.getInventory().getItemInMainHand(), block, BlockFace.UP, EquipmentSlot.HAND);
    server.getPluginManager().callEvent(event);
    return event;
  }

  @Test
  void aPlacedCrateTakesOneKeyAndGivesOneReward() {
    Block block = place("test");
    give(alex, "test", 3);
    PlayerInteractEvent event = use(alex, block, Action.RIGHT_CLICK_BLOCK);
    assertEquals(Event.Result.DENY, event.useInteractedBlock(), "the chest itself stays shut");
    assertEquals(Event.Result.DENY, event.useItemInHand());
    settle();
    assertEquals(1, count(alex, Material.DIAMOND));
    assertEquals(2, Keys.count(alex, "test"));
  }

  @Test
  void aStoppingServerLeavesTheFloatingNamesToTheirChunks() {
    Block block = place("test");
    server.getPluginManager().callEvent(new ChunkLoadEvent(block.getChunk(), false));
    settle();
    TextDisplay name = world.getEntitiesByClass(TextDisplay.class).stream().findFirst().orElseThrow();
    assertFalse(name.isPersistent(), "never saved with the world, so it goes with its chunk");
    stopping = true;
    // Folia disables plugins on a thread that can't remove entities: trying threw, and the modules
    // after W Rewards were never shut down.
    rewards.disable();
    assertTrue(name.isValid(), "left alone while the server stops");
  }

  @Test
  void theCrateListIsOneRowWithTheCratesInTheMiddle() {
    int crates = rewards.catalog().crates().size();
    assertTrue(crates > 0 && crates < 9, "the default crates fit one row");
    run(alex, "crates");
    assertEquals(9, top(alex).getSize(), "no empty row under the crates");
    int first = (9 - crates) / 2;
    for (int slot = 0; slot < 9; slot++) {
      boolean crate = !name(top(alex).getItem(slot)).isEmpty();
      assertEquals(slot >= first && slot < first + crates, crate, "slot " + slot);
    }
  }

  @Test
  void aCrateWithAModelShowsItOverTheBlockUntilTheModelGoes() {
    // MockBukkit keeps neither item models nor custom model data, so the lab checks what the display and keys show.
    crate("rise", c -> c.withModel("wplugins:vote_crate"));
    Block block = place("rise");
    server.getPluginManager().callEvent(new ChunkLoadEvent(block.getChunk(), false));
    settle();
    ItemDisplay model = world.getEntitiesByClass(ItemDisplay.class).stream().findFirst().orElseThrow();
    assertFalse(model.isPersistent(), "never saved with the world, so it goes with its chunk");
    assertTrue(rewards.blocks().hide(RewardsStore.Spot.of(block)));
    settle();
    assertTrue(model.isValid(), "the lid goes up on the same display");
    assertEquals(1, world.getEntitiesByClass(ItemDisplay.class).size());
    rewards.blocks().show(RewardsStore.Spot.of(block));
    crate("rise", c -> c.withModel(""));
    ticks(45); // placed crates notice changed crates every 2 seconds
    assertFalse(model.isValid(), "gone with the model");
  }

  @Test
  void playersGetThePackForThisVersionAndOwnersACopy() throws Exception {
    String version = plugin.getPluginMeta().getVersion();
    crates(c -> c.withCrates(c.crates().entrySet().stream()
        .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, e -> e.getValue().withModel("")))));
    assertNull(rewards.pack().request(Component.empty()), "no prompt while no crate has a model, as after an update");
    crates(c -> c.withCrates(Map.of("rise", crate().withModel("wplugins:vote_crate"))));
    var info = rewards.pack().request(Component.empty()).packs().getFirst();
    assertEquals("https://github.com/mattbaconz/wplugins/releases/download/wplugins-v" + version + "/WPlugins-pack-" + version + ".zip",
        info.uri().toString());
    byte[] copy = Files.readAllBytes(plugin.getDataFolder().toPath().resolve(Pack.FILE));
    assertEquals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-1").digest(copy)), info.hash(),
        "the hash of the copy, which is the file on GitHub");
    rewards.config().update(c -> new RewardsConfig(c.crates(), new RewardsConfig.Pack(true, true, "https://example.com/pack.zip")));
    info = rewards.pack().request(Component.empty()).packs().getFirst();
    assertEquals("", info.hash(), "someone else's file has its own hash");
    rewards.config().update(c -> new RewardsConfig(c.crates(), new RewardsConfig.Pack(false, false, "")));
    assertNull(rewards.pack().request(Component.empty()));
  }

  @Test
  void aDoubleClickOrAHeldButtonOpensOne() {
    Block block = place("test");
    give(alex, "test", 3);
    for (int i = 0; i < 5; i++) use(alex, block, Action.RIGHT_CLICK_BLOCK);
    settle();
    assertEquals(1, count(alex, Material.DIAMOND));
    assertEquals(2, Keys.count(alex, "test"));
  }

  @Test
  void twoPlayersAtOneCrateEachPayForTheirOwn() {
    PlayerMock bob = server.addPlayer("Bob");
    settle();
    Block block = place("rise");
    give(alex, "rise", 1);
    give(bob, "rise", 1);
    use(alex, block, Action.RIGHT_CLICK_BLOCK);
    use(bob, block, Action.RIGHT_CLICK_BLOCK);
    ticks(220);
    for (PlayerMock player : List.of(alex, bob)) {
      assertEquals(1, count(player, Material.DIAMOND), player.getName());
      assertEquals(0, Keys.count(player, "rise"), player.getName());
    }
    assertTrue(world.getEntities().stream().noneMatch(e -> e instanceof ItemDisplay), "the show cleans up after itself");
  }

  @Test
  void aRenamedItemIsNoKey() {
    Block block = place("test");
    ItemStack real = rewards.keys().item(rewards.catalog().get("test"), 1);
    ItemStack fake = new ItemStack(real.getType(), 5);
    ItemMeta meta = fake.getItemMeta();
    meta.displayName(real.getItemMeta().displayName());
    meta.lore(real.getItemMeta().lore());
    fake.setItemMeta(meta);
    alex.getInventory().setItemInMainHand(fake);
    heard(alex);
    use(alex, block, Action.RIGHT_CLICK_BLOCK);
    settle();
    assertEquals(0, count(alex, Material.DIAMOND));
    assertEquals(5, count(alex, real.getType()));
    assertTrue(heard(alex).getLast().startsWith("Rewards » You need a "));
  }

  @Test
  void sneakingOpensManyButNeverMoreThanTheKeys() {
    Block block = place("test");
    give(alex, "test", 5);
    console("crates key give Alex test 4");
    alex.setSneaking(true);
    heard(alex);
    use(alex, block, Action.RIGHT_CLICK_BLOCK);
    settle();
    assertEquals(9, count(alex, Material.DIAMOND));
    assertEquals(0, Keys.count(alex, "test") + virtual(alex, "test"));
    List<String> said = heard(alex);
    assertEquals(2, said.size(), said.toString());
    assertTrue(said.getFirst().contains(" 9 times and won:"), said.toString());
    assertTrue(said.getLast().startsWith("- 9x "), said.toString());
  }

  @Test
  void nobodyBreaksOrMovesAPlacedCrate() {
    Block block = place("test");
    BlockBreakEvent broken = new BlockBreakEvent(block, alex);
    server.getPluginManager().callEvent(broken);
    assertTrue(broken.isCancelled());

    List<Block> blown = new ArrayList<>(List.of(block, world.getBlockAt(6, 70, 5)));
    EntityExplodeEvent explosion = new EntityExplodeEvent(alex, block.getLocation(), blown, 1, ExplosionResult.DESTROY);
    server.getPluginManager().callEvent(explosion);
    assertEquals(1, explosion.blockList().size());

    BlockPistonExtendEvent piston = new BlockPistonExtendEvent(world.getBlockAt(4, 70, 5), List.of(block), BlockFace.EAST);
    server.getPluginManager().callEvent(piston);
    assertTrue(piston.isCancelled());

    alex.setOp(true);
    alex.setSneaking(true);
    BlockBreakEvent removed = new BlockBreakEvent(block, alex);
    server.getPluginManager().callEvent(removed);
    settle();
    assertNull(rewards.blocks().at(block), "a sneaking admin turns it back into a block");
  }

  @Test
  void aLongSessionDoesNotPileUpNotes() {
    console("crates key give Alex test 300");
    for (int i = 0; i < 300; i++) {
      alex.performCommand("crates open test");
      if (i % 5 == 0) settle();
    }
    settle();
    assertEquals(300, count(alex, Material.DIAMOND));
    assertTrue(Marks.read(alex).size() <= rewards.grants().kept + 10, Marks.read(alex).size() + " notes");
    assertTrue(rewards.store().player(alex.getUniqueId()).grants.size() <= rewards.grants().kept + 10);
  }

  // ---- animations

  @Test
  void quittingMidAnimationPaysOnTheNextJoin() {
    give(alex, "spin", 1);
    run(alex, "crates open spin");
    ticks(10);
    assertTrue(inMenu(alex));
    assertEquals(0, count(alex, Material.DIAMOND), "not before it stops");
    assertEquals(0, Keys.count(alex, "spin"));
    alex.disconnect();
    ticks(200);
    alex.reconnect();
    settle();
    assertEquals(1, count(alex, Material.DIAMOND));
    alex.disconnect();
    settle();
    alex.reconnect();
    settle();
    assertEquals(1, count(alex, Material.DIAMOND), "once");
  }

  @Test
  void closingOrSkippingAnAnimationPaysAtOnceAndOnce() {
    give(alex, "spin", 2);
    run(alex, "crates open spin");
    ticks(5);
    alex.closeInventory();
    settle();
    assertEquals(1, count(alex, Material.DIAMOND));
    ticks(200);
    assertEquals(1, count(alex, Material.DIAMOND));

    run(alex, "crates open spin");
    ticks(5);
    press(alex, 13);
    assertEquals(2, count(alex, Material.DIAMOND));
    ticks(200);
    assertEquals(2, count(alex, Material.DIAMOND));
  }

  @Test
  void openingAgainDuringAnAnimationLosesNothing() {
    give(alex, "spin", 3);
    run(alex, "crates open spin");
    ticks(3);
    alex.performCommand("crates open spin");
    alex.performCommand("crates open spin");
    ticks(250);
    assertEquals(3, count(alex, Material.DIAMOND) + Keys.count(alex, "spin"), "every key is either there or a diamond");
  }

  @Test
  void theSpinLandsOnWhatWasWon() {
    List<Material> all = List.of(Material.STICK, Material.COAL, Material.IRON_INGOT, Material.EMERALD);
    crate("spin", c -> {
      Map<String, CratesConfig.Reward> many = new HashMap<>();
      for (Material m : all) many.put(m.getKey().getKey(), CratesConfig.Reward.of(1, "common", m.getKey().toString()));
      return c.withRewards(many);
    });
    give(alex, "spin", 10);
    for (int i = 0; i < 10; i++) {
      run(alex, "crates open spin");
      press(alex, 13);
      Material shown = top(alex).getItem(13).getType();
      alex.closeInventory();
      settle();
      assertEquals(List.of(shown), all.stream().filter(m -> count(alex, m) == 1).toList());
      alex.getInventory().remove(shown);
    }
  }

  // ---- full inventories

  @Test
  void whatDoesNotFitWaits() {
    give(alex, "test", 2); // in one stack, so using one frees no slot
    for (int slot = 0; slot < alex.getInventory().getSize(); slot++) {
      if (alex.getInventory().getItem(slot) == null) alex.getInventory().setItem(slot, new ItemStack(Material.DIRT, 64));
    }
    run(alex, "crates open test");
    assertEquals(0, count(alex, Material.DIAMOND));
    assertEquals(1, rewards.grants().waiting(alex));
    assertTrue(world.getEntities().stream().noneMatch(e -> e instanceof Item), "nothing is dropped on the ground");
    alex.getInventory().setItem(20, null);
    run(alex, "crates claim");
    assertEquals(1, count(alex, Material.DIAMOND));
    run(alex, "crates claim");
    assertEquals(1, count(alex, Material.DIAMOND));
    assertEquals(0, rewards.grants().waiting(alex));
  }

  @Test
  void theDeadGetTheirsAfterRespawning() {
    give(alex, "spin", 1);
    run(alex, "crates open spin");
    alex.setHealth(0);
    alex.getInventory().clear();
    ticks(120);
    assertEquals(0, count(alex, Material.DIAMOND));
    alex.respawn();
    ticks(40);
    assertEquals(1, count(alex, Material.DIAMOND));
  }

  // ---- nothing leaves a menu

  @Test
  void noClickTakesAnythingOutOfAnyMenu() {
    alex.setOp(true);
    alex.getInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
    alex.getInventory().setItem(9, new ItemStack(Material.WHITE_STAINED_GLASS_PANE, 7));
    console("crates key give Alex spin 2");
    Map<String, Runnable> menus = Map.of(
        "list", () -> run(alex, "crates"),
        "preview", () -> run(alex, "crates preview test"),
        "spin", () -> run(alex, "crates open spin"),
        "editor", () -> run(alex, "crates edit"),
        "crate page", () -> run(alex, "crates edit test"),
        "settings", () -> {
          run(alex, "crates edit test");
          press(alex, "Settings");
        });
    menus.forEach((what, open) -> {
      open.run();
      assertTrue(inMenu(alex), what);
      List<ItemStack> before = Arrays.stream(alex.getInventory().getContents()).map(i -> i == null ? null : i.clone()).toList();
      int slots = top(alex).getSize() + 36;
      for (ClickType type : ClickType.values()) {
        for (int raw = 0; raw < slots; raw++) {
          assertTrue(click(alex, raw, type, InventoryAction.MOVE_TO_OTHER_INVENTORY).isCancelled(), what + ": " + type + " on " + raw);
        }
      }
      InventoryDragEvent drag = new InventoryDragEvent(alex.getOpenInventory(), null, new ItemStack(Material.DIAMOND), false, Map.of(0, new ItemStack(Material.DIAMOND)));
      server.getPluginManager().callEvent(drag);
      assertTrue(drag.isCancelled(), what);
      assertEquals(before, Arrays.asList(alex.getInventory().getContents()), what);
      server.getScheduler().cancelTasks(plugin); // what those clicks would do is another test
      alex.closeInventory();
    });
  }

  // ---- what the menus say

  @Test
  void thePreviewShowsEveryRewardWithTheOddsItIsRolledWith() {
    crates(c -> CratesConfig.DEFAULTS);
    for (String id : List.of("vote", "treasure")) {
      Crate crate = rewards.catalog().get(id);
      assertNull(crate.problem());
      run(alex, "crates preview " + id);
      Odds odds = rewards.grants().odds(alex.getUniqueId(), crate);
      Map<String, String> shown = new HashMap<>();
      for (ItemStack item : top(alex).getContents()) {
        if (item == null || !item.hasItemMeta()) continue;
        Matcher chance = Pattern.compile("Chance: (\\S+)").matcher(lore(item));
        if (chance.find()) shown.put(name(item), chance.group(1));
      }
      assertEquals(crate.rewards().size(), shown.size(), shown.toString());
      for (Reward reward : crate.rewards()) {
        String name = Messages.plain(GlobalTranslator.render(Text.reward(rewards.catalog(), reward), Locale.US));
        assertEquals(Odds.percent(odds.chance(reward)), shown.get(name), name + " in " + shown);
      }
    }
  }

  @Test
  void aCooldownALimitAndAPermissionHold() {
    crate("test", c -> c.withAccess(false, true, false).withCooldown("30m")
        .withRewards(Map.of("diamond", c.rewards().get("diamond").withLimit(2))));
    run(alex, "crates open test all");
    assertEquals(1, count(alex, Material.DIAMOND), "free crates open one at a time");
    heard(alex);
    run(alex, "crates open test");
    assertTrue(heard(alex).getLast().endsWith("again in 30m."));
    now.addAndGet(30 * 60_000);
    run(alex, "crates open test");
    now.addAndGet(30 * 60_000);
    run(alex, "crates open test");
    assertEquals(2, count(alex, Material.DIAMOND));
    assertTrue(heard(alex).getLast().contains("already won everything"));

    crate("spin", c -> c.withAccess(true, true, true));
    give(alex, "spin", 1);
    run(alex, "crates open spin");
    assertEquals(1, Keys.count(alex, "spin"));
    alex.addAttachment(plugin, "w.rewards.crates.spin", true);
    run(alex, "crates open spin");
    assertEquals(0, Keys.count(alex, "spin"));
  }

  // ---- keys

  @Test
  void keysAreGivenAndTakenByCommand() {
    console("crates key give Alex test 3");
    assertEquals(3, virtual(alex, "test"));
    console("crates key give Alex test 2 physical");
    assertEquals(2, Keys.count(alex, "test"));
    console("crates key take Alex test 10");
    assertEquals(0, virtual(alex, "test"), "never below none");
    assertEquals(2, Keys.count(alex, "test"));
    console("crates key give * test");
    assertEquals(1, virtual(alex, "test"));
    console("crates key give Alex nothing 3");
    assertEquals(0, virtual(alex, "nothing"));

    alex.disconnect();
    console("crates key give Alex test 4");
    assertEquals(5, virtual(alex, "test"), "a vote counts while its player is offline");
  }

  @Test
  void physicalKeysThatDoNotFitGoOnTheAccount() {
    // MockBukkit also adds items to the armour and other slots.
    for (int slot = 0; slot < alex.getInventory().getSize(); slot++) alex.getInventory().setItem(slot, new ItemStack(Material.DIRT, 64));
    alex.getInventory().setItem(3, null);
    console("crates key give Alex test 100 physical");
    assertEquals(64, Keys.count(alex, "test"));
    assertEquals(36, virtual(alex, "test"));
  }

  @Test
  void aKeyCantBePlacedAsABlock() {
    crate("test", c -> c.withKey("minecraft:chest", ""));
    give(alex, "test", 1);
    ItemStack key = alex.getInventory().getItem(0);
    assertEquals("test", Keys.crate(key));
    Block floor = world.getBlockAt(8, 70, 8);
    BlockPlaceEvent placed = new BlockPlaceEvent(floor, floor.getState(), floor.getRelative(BlockFace.DOWN), key, alex, true, EquipmentSlot.HAND);
    server.getPluginManager().callEvent(placed);
    assertTrue(placed.isCancelled());
  }

  @Test
  void noKeyIsLostWhenTheSaveFails() {
    give(alex, "test", 1);
    console("crates key give Alex test 1");
    kernel.storage().write(c -> c.createStatement().executeUpdate("ALTER TABLE w_rewards_grants RENAME TO gone")).join();
    heard(alex);
    run(alex, "crates open test 2");
    assertEquals(0, count(alex, Material.DIAMOND));
    assertEquals(1, Keys.count(alex, "test"));
    assertEquals(1, virtual(alex, "test"));
    assertTrue(heard(alex).getLast().contains("couldn't save that"));
    kernel.storage().write(c -> c.createStatement().executeUpdate("ALTER TABLE gone RENAME TO w_rewards_grants")).join();
    run(alex, "crates open test 2");
    assertEquals(2, count(alex, Material.DIAMOND));
    assertEquals(0, Keys.count(alex, "test") + virtual(alex, "test"));
  }

  // ---- the editor

  @Test
  void anOwnerMakesAndPlacesACrateWithoutTouchingYaml() throws IOException {
    alex.setOp(true);
    ItemStack sword = new ItemStack(Material.DIAMOND_SWORD);
    ItemMeta meta = sword.getItemMeta();
    meta.displayName(Component.text("Excalibur"));
    sword.setItemMeta(meta);
    alex.getInventory().setItem(0, sword);
    alex.getInventory().setItem(1, new ItemStack(Material.BREAD, 16));

    run(alex, "crates edit");
    typed.add("Spring Event");
    press(alex, "New crate");
    Crate made = rewards.catalog().get("spring-event");
    assertNotNull(made);
    assertTrue(made.rewards().isEmpty());

    pick(alex, Material.BREAD);
    press(alex, "Back");
    pick(alex, Material.DIAMOND_SWORD);
    typed.add("5%");
    press(alex, "Chance");
    typed.add("/say {player} won\n\n give {player} apple");
    press(alex, "Commands");
    press(alex, "Back");

    made = rewards.catalog().get("spring-event");
    assertNull(made.problem());
    assertEquals(2, made.rewards().size());
    Reward won = made.rewards().stream().filter(r -> !r.config().commands().isEmpty()).findFirst().orElseThrow();
    assertEquals("5%", Odds.percent(rewards.grants().odds(alex.getUniqueId(), made).chance(won)));
    assertEquals(List.of("say {player} won", "give {player} apple"), won.config().commands());
    assertEquals(sword, won.items().getFirst(), "the item keeps everything it had");
    assertEquals(sword, alex.getInventory().getItem(0), "and the owner keeps the item");

    press(alex, "Place it");
    assertFalse(inMenu(alex));
    Block block = world.getBlockAt(5, 70, 5);
    block.setType(Material.ENDER_CHEST);
    use(alex, block, Action.RIGHT_CLICK_BLOCK);
    settle();
    assertEquals("spring-event", rewards.blocks().at(block).id());
    String yaml = Files.readString(plugin.getDataFolder().toPath().resolve("crates.yml"));
    assertTrue(yaml.contains("spring-event:"), yaml);

    run(alex, "crates edit spring-event");
    press(alex, "Delete this crate");
    assertNotNull(rewards.catalog().get("spring-event"), "one click is not enough");
    press(alex, "Click again if you are sure");
    assertNull(rewards.catalog().get("spring-event"));
    assertNull(rewards.blocks().at(block));
  }

  @Test
  void theEditorSaysWhyAChangeIsRefused() {
    alex.setOp(true);
    run(alex, "crates edit test");
    Crate test = rewards.catalog().get("test");
    press(alex, Messages.plain(GlobalTranslator.render(Text.reward(rewards.catalog(), test.rewards().getFirst()), Locale.US)));
    for (List<String> bad : List.of(List.of("Chance", "50"), List.of("Weight", "-3"), List.of("Weight", "0"), List.of("Weight", "lots"))) {
      heard(alex);
      typed.add(bad.getLast());
      press(alex, bad.getFirst());
      List<String> said = heard(alex);
      assertTrue(!said.isEmpty() && said.getLast().startsWith("Rewards » Not saved: "), bad + " said " + said);
      assertEquals(1, rewards.catalog().get("test").rewards().getFirst().weight());
      assertTrue(inMenu(alex), "back on the page");
    }
  }

  @Test
  void everySettingCanBeChangedInGame() {
    alex.setOp(true);
    alex.getInventory().setItem(0, new ItemStack(Material.BEACON));
    run(alex, "crates edit test");
    press(alex, "Settings");
    typed.add("<gold>Gold Crate");
    press(alex, "Name");
    press(alex, "Icon");
    pick(alex, Material.BEACON);
    press(alex, "Key item");
    pick(alex, Material.BEACON);
    typed.add("Golden Key");
    press(alex, "Key name");
    typed.add("{name}\nline two");
    press(alex, "Text above it");
    CratesConfig.Animation animation = rewards.catalog().get("test").config().animation();
    press(alex, "Animation");
    press(alex, "Needs a key");
    press(alex, "Opens from /crates");
    press(alex, "Needs a permission");
    typed.add("1d");
    press(alex, "Cooldown");
    typed.add("25");
    press(alex, "Guaranteed win");
    CratesConfig.Crate c = rewards.catalog().get("test").config();
    assertEquals("<gold>Gold Crate", c.name());
    // Not the text itself: MockBukkit says every item has meta, so it is written out in full there.
    assertEquals(new ItemStack(Material.BEACON), Items.parse(c.icon()));
    assertEquals(new ItemStack(Material.BEACON), Items.parse(c.keyItem()));
    assertEquals("Golden Key", c.keyName());
    assertEquals(List.of("{name}", "line two"), c.hologram());
    assertTrue(c.animation() != animation);
    assertFalse(c.needsKey());
    assertFalse(c.remote());
    assertTrue(c.restricted());
    assertEquals("1d", c.cooldown());
    assertEquals(25, c.guaranteeAfter());
    assertNull(rewards.catalog().get("test").problem());
  }

  @Test
  void onlyAdminsEdit() {
    alex.performCommand("crates edit test");
    alex.performCommand("crates create mine");
    alex.performCommand("crates key give Alex test 64");
    settle();
    assertFalse(inMenu(alex));
    assertNull(rewards.catalog().get("mine"));
    assertEquals(0, virtual(alex, "test"));
  }

  // ---- text and defaults

  @Test
  void placeholdersFollowAPlayersCrates() {
    crate("test", c -> c.withGuarantee(10, "legendary").withRewards(Map.of("stick", CratesConfig.Reward.of(1, "common", "minecraft:stick"),
        "diamond", CratesConfig.Reward.of(0.000001, "legendary", "minecraft:diamond"))));
    console("crates key give Alex test 5");
    run(alex, "crates open test 3");
    Placeholders placeholders = (Placeholders) server.getServicesManager().load(PlaceholderService.class);
    assertEquals("2", placeholders.resolve(alex, "rewards_keys_test"));
    assertEquals("3", placeholders.resolve(alex, "rewards_opens_test"));
    assertEquals("7", placeholders.resolve(alex, "rewards_guaranteed_in_test"));
  }

  @Test
  void everyLineTheCodeSaysIsInTheLangFileAndTheOtherWayRound() throws IOException {
    Properties lang = new Properties();
    try (var in = Files.newBufferedReader(Path.of("src/main/resources/lang/en_us.properties"))) {
      lang.load(in);
    }
    StringBuilder code = new StringBuilder();
    try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
      for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) code.append(Files.readString(file));
    }
    Set<String> missing = new TreeSet<>();
    Matcher whole = Pattern.compile("\"(w-rewards\\.[a-z.-]+[a-z])\"").matcher(code);
    while (whole.find()) if (!lang.containsKey(whole.group(1))) missing.add(whole.group(1));
    // The editor builds its keys: w-rewards.edit.<button>, with .about and .ask.
    Set<String> words = new TreeSet<>();
    Matcher quoted = Pattern.compile("\"([a-z.-]+)\"").matcher(code);
    while (quoted.find()) words.add(quoted.group(1));
    Set<String> unused = new TreeSet<>();
    for (String key : lang.stringPropertyNames()) {
      if (code.indexOf('"' + key + '"') >= 0) continue;
      String word = key.replaceFirst("^w-rewards\\.edit\\.", "").replaceFirst("\\.(about|ask|roulette|rise|instant)$", "");
      if (!words.contains(word)) unused.add(key);
    }
    assertEquals(Set.of(), missing);
    assertEquals(Set.of(), unused);
  }

  @Test
  void theExampleCratesWorkAsShipped() {
    crates(c -> CratesConfig.DEFAULTS);
    for (Crate crate : rewards.catalog().crates().values()) {
      assertNull(crate.problem(), crate.id());
      assertEquals(1000, crate.rewards().stream().mapToDouble(Reward::weight).sum(), crate.id() + " adds up to a round number");
    }
    console("crates key give Alex vote 60");
    run(alex, "crates open vote all");
    assertEquals(0, virtual(alex, "vote"));
  }
}
