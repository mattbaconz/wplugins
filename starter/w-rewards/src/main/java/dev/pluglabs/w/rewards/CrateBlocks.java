package dev.pluglabs.w.rewards;

import com.google.gson.JsonObject;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.WScheduler;
import dev.pluglabs.w.rewards.RewardsStore.Spot;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Crates placed in the world: left-click shows the rewards, right-click opens one, sneak + right-click
 * opens many. Any block can be one, and nothing but an admin can break or move it.
 */
final class CrateBlocks implements Listener {

  private static final long PLACE_MILLIS = 60_000;
  /** Holding the button clicks every fifth of a second; that is one click, not a crate each time. */
  private static final long HELD_NANOS = 300_000_000L;
  private static final int REFRESH_TICKS = 40;
  /** Turns a model so that its front, drawn facing north, faces the way the block does. */

  /** What clicks on a placed crate do, so that this class needs neither menus nor animations. */
  interface Clicks {
    void preview(Player player, Crate crate, Block block);

    void open(Player player, Crate crate, boolean many, Block block);
  }

  private record Placing(String crate, long until) {}

  private final RewardsStore store;
  private final Catalog catalog;
  private final Grants grants;
  private final Supplier<RewardsConfig> config;
  private final WScheduler scheduler;
  private final Feedback say;
  Clicks clicks;

  private final Map<Spot, TextDisplay> holograms = new ConcurrentHashMap<>();
  private final Map<Spot, ItemDisplay> models = new ConcurrentHashMap<>();
  /** Crates whose hologram makes way for an opening. */
  private final Set<Spot> hidden = ConcurrentHashMap.newKeySet();
  private final Map<UUID, Placing> placing = new ConcurrentHashMap<>();
  private final Map<UUID, Long> lastClick = new ConcurrentHashMap<>();
  /** The crates the holograms show, to notice when the owner changes them. */
  private volatile Map<String, Crate> shown;
  private volatile boolean stopped;

  CrateBlocks(RewardsStore store, Catalog catalog, Grants grants, Supplier<RewardsConfig> config, WScheduler scheduler, Feedback say) {
    this.store = store;
    this.catalog = catalog;
    this.grants = grants;
    this.config = config;
    this.scheduler = scheduler;
    this.say = say;
  }

  void start() {
    store.loaded().thenRun(() -> scheduler.runGlobal(this::watch));
  }

  private void watch() {
    if (stopped) return;
    Map<String, Crate> now = catalog.crates();
    if (now != shown) {
      shown = now;
      store.blocks().keySet().forEach(this::refresh);
    }
    scheduler.runGlobalLater(this::watch, REFRESH_TICKS);
  }

  void stop() {
    stopped = true;
    // The names are never saved (see style), so at shutdown they go with their chunks. Folia disables
    // plugins on a thread that can't remove entities, and trying would end the rest of the shutdown.
    if (Bukkit.isStopping()) return;
    for (TextDisplay hologram : holograms.values()) if (Bukkit.isOwnedByCurrentRegion(hologram)) hologram.remove();
    for (ItemDisplay model : models.values()) if (Bukkit.isOwnedByCurrentRegion(model)) model.remove();
  }

  Crate at(Block block) {
    String id = crateId(block);
    return id == null ? null : catalog.get(id);
  }

  private String crateId(Block block) {
    return store.blocks().isEmpty() ? null : store.blocks().get(Spot.of(block));
  }

  // ---- clicks

  // First of all plugins, so that a crate in a claim or a protected spawn still opens for visitors.
  @EventHandler(priority = EventPriority.LOWEST)
  void onInteract(PlayerInteractEvent event) {
    Block block = event.getClickedBlock();
    if (block == null || event.getAction() == Action.PHYSICAL) return;
    Player player = event.getPlayer();
    boolean left = event.getAction() == Action.LEFT_CLICK_BLOCK;
    if (!left && !placing.isEmpty() && placing.containsKey(player.getUniqueId())) {
      deny(event);
      if (event.getHand() == EquipmentSlot.HAND) place(player, block);
      return;
    }
    String id = crateId(block);
    if (id == null || left && removing(player)) return;
    deny(event);
    if (event.getHand() != EquipmentSlot.HAND || player.getGameMode() == GameMode.SPECTATOR) return;
    long now = System.nanoTime();
    Long last = lastClick.put(player.getUniqueId(), now);
    if (last != null && now - last < HELD_NANOS) return;

    Crate crate = catalog.get(id);
    if (crate == null) {
      say.no(player, Component.translatable("w-rewards.unknown-crate", Argument.string("crate", id)));
    } else if (left) {
      clicks.preview(player, crate, block);
    } else {
      if (crate.config().needsKey() && keys(player, crate) == 0) push(player, block);
      clicks.open(player, crate, player.isSneaking(), block);
    }
  }

  private int keys(Player player, Crate crate) {
    return Keys.count(player, crate.id()) + grants.virtualKeys(player.getUniqueId(), crate.id());
  }

  private static void deny(PlayerInteractEvent event) {
    event.setUseInteractedBlock(Event.Result.DENY);
    event.setUseItemInHand(Event.Result.DENY);
  }

  private void push(Player player, Block block) {
    double strength = config.get().crates().knockback();
    Vector away = player.getLocation().toVector().subtract(block.getLocation().add(0.5, 0, 0.5).toVector()).setY(0);
    if (strength > 0 && away.lengthSquared() > 0) player.setVelocity(away.normalize().multiply(strength).setY(0.2));
  }

  // ---- placing and removing

  /** Makes the next block {@code player} right-clicks a placed {@code crate}. */
  void startPlacing(Player player, Crate crate) {
    placing.put(player.getUniqueId(), new Placing(crate.id(), System.currentTimeMillis() + PLACE_MILLIS));
    say.send(player, Component.translatable("w-rewards.place.start", Argument.component("crate", Text.crate(crate))), "request");
  }

  private void place(Player player, Block block) {
    Placing request = placing.remove(player.getUniqueId());
    Crate crate = catalog.get(request.crate());
    if (crate == null || System.currentTimeMillis() > request.until() || !store.ready()) {
      say.no(player, Component.translatable("w-rewards.place.expired"));
      return;
    }
    Spot spot = Spot.of(block);
    store.saveBlock(spot, block.getWorld().getKey().toString(), crate.id());
    refresh(spot);
    journal("crate.place", player, crate.id(), spot);
    say.ok(player, Component.translatable("w-rewards.place.done", Argument.component("crate", Text.crate(crate))));
  }

  private static boolean removing(Player player) {
    return player.isSneaking() && player.hasPermission(RewardsModule.ADMIN);
  }

  private void remove(Spot spot) {
    store.deleteBlock(spot);
    refresh(spot);
  }

  /** Removes every placed block of {@code crate}. */
  void removeAll(String crate) {
    List.copyOf(store.blocks().entrySet()).stream().filter(e -> e.getValue().equals(crate)).forEach(e -> remove(e.getKey()));
  }

  private void journal(String type, Player player, String crate, Spot spot) {
    JsonObject after = new JsonObject();
    after.addProperty("crate", crate);
    after.addProperty("world", spot.world().toString());
    after.addProperty("x", spot.x());
    after.addProperty("y", spot.y());
    after.addProperty("z", spot.z());
    Actor who = Actor.player(player);
    store.journal(type, who, who, type.equals("crate.place") ? "placed crate " + crate : "removed crate " + crate, after.toString());
  }

  @EventHandler
  void onQuit(PlayerQuitEvent event) {
    placing.remove(event.getPlayer().getUniqueId());
    lastClick.remove(event.getPlayer().getUniqueId());
  }

  // ---- protection

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onBreak(BlockBreakEvent event) {
    String id = crateId(event.getBlock());
    if (id == null) return;
    Player player = event.getPlayer();
    if (!removing(player)) {
      event.setCancelled(true);
      return;
    }
    Spot spot = Spot.of(event.getBlock());
    remove(spot);
    journal("crate.remove", player, id, spot);
    say.ok(player, Component.translatable("w-rewards.place.removed"));
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onExplode(EntityExplodeEvent event) {
    event.blockList().removeIf(b -> crateId(b) != null);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onExplode(BlockExplodeEvent event) {
    event.blockList().removeIf(b -> crateId(b) != null);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onPiston(BlockPistonExtendEvent event) {
    if (event.getBlocks().stream().anyMatch(b -> crateId(b) != null)) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onPiston(BlockPistonRetractEvent event) {
    if (event.getBlocks().stream().anyMatch(b -> crateId(b) != null)) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onBurn(BlockBurnEvent event) {
    if (crateId(event.getBlock()) != null) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onFade(BlockFadeEvent event) {
    if (crateId(event.getBlock()) != null) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onFlow(BlockFromToEvent event) {
    if (crateId(event.getToBlock()) != null) event.setCancelled(true);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  void onEntityChange(EntityChangeBlockEvent event) {
    if (crateId(event.getBlock()) != null) event.setCancelled(true);
  }

  // ---- holograms

  // ponytail: looks at every placed crate for every chunk; fine for the dozens a server has, index by chunk for thousands
  @EventHandler
  void onChunkLoad(ChunkLoadEvent event) {
    if (store.blocks().isEmpty()) return;
    UUID world = event.getWorld().getUID();
    for (Spot spot : store.blocks().keySet()) {
      if (spot.x() >> 4 == event.getChunk().getX() && spot.z() >> 4 == event.getChunk().getZ() && spot.world().equals(world)) refresh(spot);
    }
  }

  /** Takes the hologram at {@code spot} away and opens its model's lid until {@link #show}. Returns false if it already is. */
  boolean hide(Spot spot) {
    if (!hidden.add(spot)) return false;
    refresh(spot);
    return true;
  }

  void show(Spot spot) {
    if (hidden.remove(spot)) refresh(spot);
  }

  /** Puts the right model and hologram on {@code spot}, or none, if its chunk is loaded. */
  private void refresh(Spot spot) {
    Location at = spot.location();
    if (stopped || at == null || !at.isChunkLoaded()) return;
    scheduler.runAt(at, () -> {
      TextDisplay old = holograms.remove(spot);
      if (old != null && old.isValid()) old.remove();
      String id = store.blocks().get(spot);
      Crate crate = id == null || stopped || !at.isChunkLoaded() ? null : catalog.get(id);
      String model = crate == null ? "" : crate.config().model();
      model(spot, at, model);
      if (crate == null || crate.config().hologram().isEmpty() || hidden.contains(spot)) return;
      List<Component> lines = crate.config().hologram().stream().map(line -> Text.mini(line.replace("{name}", crate.config().name()))).toList();
      // A model's lid stands up to half a block above the block it covers.
      holograms.put(spot, at.getWorld().spawn(at.clone().add(0, model.isBlank() ? 1.25 : 1.7, 0), TextDisplay.class, d -> {
        style(d);
        d.text(Component.join(JoinConfiguration.newlines(), lines));
      }));
    });
  }

  /**
   * Shows {@code model} over the block at {@code spot}, a little bigger so that it covers it, or takes it
   * away when blank. The display stands on top of the block, where the light is, and draws half a block down.
   */
  private void model(Spot spot, Location at, String model) {
    ItemDisplay display = models.get(spot);
    if (display != null && !display.isValid()) display = null; // gone with its chunk
    if (model.isBlank()) {
      if (display != null) display.remove();
      models.remove(spot);
      return;
    }
    ItemStack item = Models.placed(model, hidden.contains(spot));
    if (display != null) {
      display.setItemStack(item);
      return;
    }
    Location top = at.clone().add(0, 1, 0);
    top.setYaw(yaw(at.getBlock()));
    models.put(spot, at.getWorld().spawn(top, ItemDisplay.class, d -> {
      d.setPersistent(false);
      d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
      d.setTransformation(new Transformation(new Vector3f(0, -0.5f, 0), new AxisAngle4f(), new Vector3f(1), new AxisAngle4f()));
      d.setItemStack(item);
    }));
  }

  /** The way a model faces: the way its block does, or south for a block that faces no way. */
  private static float yaw(Block block) {
    BlockFace face = block.getBlockData() instanceof Directional d ? d.getFacing() : BlockFace.SOUTH;
    return switch (face) {
      case WEST -> 90;
      case NORTH -> 180;
      case EAST -> 270;
      default -> 0;
    };
  }

  /** Text that floats without a box, faces whoever looks and is never saved with the world. */
  static void style(TextDisplay display) {
    display.setPersistent(false);
    Paper.billboard.accept(display, Display.Billboard.CENTER);
    display.setBackgroundColor(Color.fromARGB(0, 0, 0, 0));
    display.setShadowed(true);
    display.setLineWidth(1000);
  }
}
