package dev.pluglabs.w.claims;

import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.RegionService.Trust;
import dev.pluglabs.w.api.SoundService;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Vehicle;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.CauldronLevelChangeEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityInteractEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Merchant;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.projectiles.ProjectileSource;

/**
 * Keeps claims safe: players need trust for what they do inside one, and nothing from outside a
 * claim (fluids, pistons, dispensers, fire, explosions, griefing mobs) reaches into it. Each claim's
 * flags decide PvP, monster spawning, and whether its own explosions and fire break its blocks.
 * Every check reads the in-memory index, so it is safe on any region thread.
 */
final class Protection implements Listener {

  /** How long a player waits between two "that's someone's claim" messages. */
  static final long QUIET_NANOS = 3_000_000_000L;

  /** Workstations anyone may use: they change nothing in the claim. */
  private static final Set<Material> FREE = Set.of(Material.CRAFTING_TABLE, Material.ENCHANTING_TABLE, Material.STONECUTTER,
      Material.LOOM, Material.CARTOGRAPHY_TABLE, Material.SMITHING_TABLE, Material.GRINDSTONE, Material.ENDER_CHEST);

  /** Mobs that pick up, break or eat blocks. Sheep eating grass and villagers farming are left alone. */
  private static final Set<EntityType> GRIEFERS = Set.of(EntityType.ENDERMAN, EntityType.WITHER, EntityType.WITHER_SKULL,
      EntityType.RAVAGER, EntityType.SILVERFISH, EntityType.ZOMBIE, EntityType.ZOMBIE_VILLAGER, EntityType.HUSK, EntityType.VINDICATOR,
      EntityType.ENDER_DRAGON);

  private final Claims claims;
  private final Function<UUID, String> names;
  private final LongSupplier nanos;
  private final SoundService sounds;
  private final Map<UUID, Long> lastWarned = new ConcurrentHashMap<>();

  Protection(Claims claims, Function<UUID, String> names, LongSupplier nanos, SoundService sounds) {
    this.claims = claims;
    this.names = names;
    this.nanos = nanos;
    this.sounds = sounds;
  }

  private Region at(Block block) {
    return claims.regionAt(block.getWorld().getUID(), block.getX(), block.getZ()).orElse(null);
  }

  private Region at(Location location) {
    return claims.regionAt(location).orElse(null);
  }

  private Region at(BlockState state) {
    return claims.regionAt(state.getWorld().getUID(), state.getX(), state.getZ()).orElse(null);
  }

  /** Whether {@code player} lacks {@code level} in the claim at {@code region}; tells them once in a while. */
  private boolean denied(Player player, Region region, Trust level) {
    return denied(player, region, level, "w-claims.denied." + Claims.name(level));
  }

  private boolean denied(Player player, Region region, Trust level, String message) {
    if (region == null || claims.allows(player.getUniqueId(), region, level)) {
      return false;
    }
    String name = names.apply(region.owner());
    warn(player, Component.translatable(message, Argument.string("owner", name == null ? region.owner().toString() : name)));
    return true;
  }

  /** Tells the player {@code message} with the error sound, unless they were told something in the last few seconds. */
  private void warn(Player player, Component message) {
    long now = nanos.getAsLong();
    Long last = lastWarned.get(player.getUniqueId());
    if (last == null || now - last >= QUIET_NANOS) {
      lastWarned.put(player.getUniqueId(), now);
      player.sendMessage(message);
      sounds.play(player, "error");
    }
  }

  /** Whether PvP is off in a claim either player stands in; tells the attacker once in a while. */
  private boolean noPvp(Player attacker, Player target) {
    Region region = at(target.getLocation());
    if (region == null || claims.flag(region, Claims.Flag.PVP)) {
      region = at(attacker.getLocation());
      if (region == null || claims.flag(region, Claims.Flag.PVP)) {
        return false;
      }
    }
    warn(attacker, Component.translatable("w-claims.denied.pvp"));
    return true;
  }

  private void check(Cancellable event, Player player, Region region, Trust level) {
    if (denied(player, region, level)) {
      event.setCancelled(true);
    }
  }

  /** The player behind an attacker: the attacker itself, or whoever shot it. */
  private static Player player(Entity attacker) {
    if (attacker instanceof Player p) {
      return p;
    }
    if (attacker instanceof Projectile projectile) {
      ProjectileSource shooter = projectile.getShooter();
      return shooter instanceof Player p ? p : null;
    }
    return null;
  }

  /**
   * Whether what happens in {@code from} (null for the wild) may change {@code to}: the same claim,
   * the wild, or a subclaim of {@code from} that lets in its trust. Anyone trusted in such a
   * subclaim's claim is trusted in it too, so nothing reaches land they couldn't change themselves.
   */
  static boolean reaches(Region from, Region to) {
    return to == null || from != null && (from.id() == to.id() || to.parent() == from.id() && !to.restricted());
  }

  /** Whether something from {@code from} may not change {@code to}. */
  private boolean crosses(Block from, Block to) {
    return !reaches(at(from), at(to));
  }

  /** Drops the grown or spread blocks that would land where {@code from} doesn't {@link #reaches reach}. */
  private void keepOut(Region from, List<BlockState> blocks) {
    blocks.removeIf(state -> !reaches(from, at(state)));
  }

  // Players

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onBreak(BlockBreakEvent event) {
    check(event, event.getPlayer(), at(event.getBlock()), Trust.BUILD);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onPlace(BlockPlaceEvent event) {
    check(event, event.getPlayer(), at(event.getBlock()), Trust.BUILD);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onBucketEmpty(PlayerBucketEmptyEvent event) {
    check(event, event.getPlayer(), at(event.getBlock()), Trust.BUILD);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onBucketFill(PlayerBucketFillEvent event) {
    check(event, event.getPlayer(), at(event.getBlock()), Trust.BUILD);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onBucketEntity(PlayerBucketEntityEvent event) {
    check(event, event.getPlayer(), at(event.getEntity().getLocation()), Trust.CONTAINERS);
  }

  @EventHandler(priority = EventPriority.LOW)
  public void onInteract(PlayerInteractEvent event) {
    Block block = event.getClickedBlock();
    if (block == null || event.useInteractedBlock() == org.bukkit.event.Event.Result.DENY) {
      return;
    }
    if (event.getAction() == Action.RIGHT_CLICK_BLOCK && spawnEgg(event.getItem())) {
      // An egg spawns a mob on the clicked face, or retypes a spawner.
      Player player = event.getPlayer();
      if (denied(player, at(block), Trust.BUILD) || denied(player, at(block.getRelative(event.getBlockFace())), Trust.BUILD)) {
        event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
        return;
      }
    }
    Trust needed;
    if (event.getAction() == Action.PHYSICAL) {
      Material type = block.getType();
      needed = Tag.PRESSURE_PLATES.isTagged(type) || type == Material.TRIPWIRE ? Trust.ACCESS : Trust.BUILD;
    } else if (event.getAction() == Action.RIGHT_CLICK_BLOCK) {
      needed = needed(block);
    } else {
      return;
    }
    if (needed != null && denied(event.getPlayer(), at(block), needed)) {
      event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
      if (event.getAction() == Action.PHYSICAL) {
        event.setCancelled(true);
      }
    }
  }

  static boolean spawnEgg(ItemStack item) {
    return item != null && item.getType().name().endsWith("_SPAWN_EGG");
  }

  /** What right-clicking this block needs, or null when anyone may. */
  // isInteractable is deprecated for missing state, such as an unlit candle, but covers every block type.
  @SuppressWarnings("deprecation")
  static Trust needed(Block block) {
    Material type = block.getType();
    if (FREE.contains(type)) {
      return null;
    }
    if (Tag.DOORS.isTagged(type) || Tag.TRAPDOORS.isTagged(type) || Tag.FENCE_GATES.isTagged(type) || Tag.BUTTONS.isTagged(type)
        || Tag.BEDS.isTagged(type) || type == Material.LEVER || type == Material.BELL) {
      return Trust.ACCESS;
    }
    if (block.getState(false) instanceof InventoryHolder) {
      return Trust.CONTAINERS;
    }
    return type.asBlockType().isInteractable() ? Trust.BUILD : null;
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onInteractEntity(PlayerInteractEntityEvent event) {
    Entity entity = event.getRightClicked();
    Trust needed;
    if (entity instanceof Player || entity instanceof ArmorStand) {
      // Armour stands go through PlayerArmorStandManipulateEvent.
      return;
    } else if (entity instanceof Hanging) {
      needed = Trust.BUILD;
    } else if (entity instanceof Merchant) {
      needed = Trust.ACCESS;
    } else if (entity instanceof Vehicle && !(entity instanceof InventoryHolder)) {
      needed = Trust.ACCESS;
    } else {
      needed = Trust.CONTAINERS;
    }
    check(event, event.getPlayer(), at(entity.getLocation()), needed);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onArmorStand(PlayerArmorStandManipulateEvent event) {
    check(event, event.getPlayer(), at(event.getRightClicked().getLocation()), Trust.BUILD);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onDamage(EntityDamageByEntityEvent event) {
    Entity victim = event.getEntity();
    if (victim instanceof Player target) {
      Player attacker = player(event.getDamager());
      if (attacker != null && !attacker.equals(target) && noPvp(attacker, target)) {
        event.setCancelled(true);
      }
      return;
    }
    if (victim instanceof Enemy) {
      return;
    }
    Player attacker = player(event.getDamager());
    if (attacker != null) {
      check(event, attacker, at(victim.getLocation()),
          victim instanceof ArmorStand || victim instanceof Hanging ? Trust.BUILD : Trust.CONTAINERS);
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onVehicleDamage(VehicleDamageEvent event) {
    Player attacker = event.getAttacker() == null ? null : player(event.getAttacker());
    if (attacker != null) {
      check(event, attacker, at(event.getVehicle().getLocation()), Trust.BUILD);
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onHangingBreak(HangingBreakEvent event) {
    Region region = at(event.getEntity().getLocation());
    if (region == null) {
      return;
    }
    if (event instanceof HangingBreakByEntityEvent byEntity && byEntity.getRemover() != null) {
      Player remover = player(byEntity.getRemover());
      if (remover != null) {
        check(event, remover, region, Trust.BUILD);
        return;
      }
    }
    if (event.getCause() == HangingBreakEvent.RemoveCause.EXPLOSION && !claims.flag(region, Claims.Flag.EXPLOSIONS)
        || event.getCause() == HangingBreakEvent.RemoveCause.ENTITY) {
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onHangingPlace(HangingPlaceEvent event) {
    if (event.getPlayer() != null) {
      check(event, event.getPlayer(), at(event.getBlock().getRelative(event.getBlockFace())), Trust.BUILD);
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onEntityPlace(EntityPlaceEvent event) {
    if (event.getPlayer() != null) {
      check(event, event.getPlayer(), at(event.getEntity().getLocation()), Trust.BUILD);
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onSign(SignChangeEvent event) {
    check(event, event.getPlayer(), at(event.getBlock()), Trust.BUILD);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onFertilize(BlockFertilizeEvent event) {
    if (event.getPlayer() != null) {
      check(event, event.getPlayer(), at(event.getBlock()), Trust.BUILD);
    }
    keepOut(at(event.getBlock()), event.getBlocks());
  }

  /**
   * An ender pearl stops where it lands without access trust there. Folia teleports pearls without a
   * {@link PlayerTeleportEvent}, so this is the check that holds on both.
   */
  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onPearl(ProjectileHitEvent event) {
    if (event.getEntity() instanceof EnderPearl pearl && pearl.getShooter() instanceof Player thrower
        && denied(thrower, at(pearl.getLocation()), Trust.ACCESS, "w-claims.denied.teleport")) {
      event.setCancelled(true);
      pearl.remove();
    }
  }

  /** Ender pearls and chorus fruit need access trust where they land; walking in needs none. */
  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onTeleport(PlayerTeleportEvent event) {
    TeleportCause cause = event.getCause();
    if (cause == TeleportCause.ENDER_PEARL || cause == TeleportCause.CONSUMABLE_EFFECT) {
      if (denied(event.getPlayer(), at(event.getTo()), Trust.ACCESS, "w-claims.denied.teleport")) {
        event.setCancelled(true);
      }
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onSplash(PotionSplashEvent event) {
    Player thrower = player(event.getPotion());
    boolean harmful = event.getAffectedEntities().stream().anyMatch(e -> e instanceof Player) && harmful(event.getPotion().getEffects());
    for (LivingEntity target : event.getAffectedEntities()) {
      if (shielded(thrower, target, harmful)) {
        event.setIntensity(target, 0);
      }
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onCloud(AreaEffectCloudApplyEvent event) {
    Player thrower = event.getEntity().getSource() instanceof Player p ? p : null;
    boolean harmful = event.getAffectedEntities().stream().anyMatch(e -> e instanceof Player) && harmful(effects(event.getEntity()));
    event.getAffectedEntities().removeIf(target -> shielded(thrower, target, harmful));
  }

  private static List<PotionEffect> effects(AreaEffectCloud cloud) {
    List<PotionEffect> effects = new ArrayList<>(cloud.getCustomEffects());
    if (cloud.getBasePotionType() != null) {
      effects.addAll(cloud.getBasePotionType().getPotionEffects());
    }
    return effects;
  }

  private static boolean harmful(Collection<PotionEffect> effects) {
    return effects.stream().anyMatch(e -> e.getType().getEffectCategory() == PotionEffectType.Category.HARMFUL);
  }

  /**
   * Whether a player's potion must not touch {@code target}: an animal or villager in a claim they lack
   * containers trust in, or another player where PvP is off when the potion is harmful.
   */
  private boolean shielded(Player thrower, LivingEntity target, boolean harmful) {
    if (thrower == null || target instanceof Enemy) {
      return false;
    }
    if (target instanceof Player other) {
      return harmful && !other.equals(thrower) && noPvp(thrower, other);
    }
    return denied(thrower, at(target.getLocation()), Trust.CONTAINERS);
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onCauldron(CauldronLevelChangeEvent event) {
    if (event.getEntity() instanceof Player player) {
      check(event, player, at(event.getBlock()), Trust.BUILD);
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onChangeBlock(EntityChangeBlockEvent event) {
    Region region = at(event.getBlock());
    if (region == null) {
      return;
    }
    Entity entity = event.getEntity();
    Player player = player(entity);
    if (player != null) {
      // Stripping logs, tilling, flattening paths and waxing, or a player's arrow breaking a pot.
      check(event, player, region, Trust.BUILD);
    } else if (GRIEFERS.contains(event.getEntityType()) || entity instanceof Projectile) {
      event.setCancelled(true);
    } else if (entity instanceof FallingBlock && event.getTo() != Material.AIR) {
      // Sand, gravel or an anvil landing: only from inside the same claim.
      Location origin = entity.getOrigin();
      if (origin == null || !region.equals(at(origin))) {
        event.setCancelled(true);
      }
    }
  }

  /** Mobs and ridden animals trample nothing in a claim; a player's arrow needs access trust for a plate or button. */
  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onEntityInteract(EntityInteractEvent event) {
    Block block = event.getBlock();
    Region region = at(block);
    if (region == null) {
      return;
    }
    Player player = player(event.getEntity());
    if (player != null) {
      check(event, player, region, Trust.ACCESS);
    } else if (block.getType() == Material.FARMLAND || block.getType() == Material.TURTLE_EGG) {
      event.setCancelled(true);
    }
  }

  // The world

  // ponytail: CreatureSpawnEvent builds the mob first; switch to Paper's PreCreatureSpawnEvent if spark shows it.
  /** With mobs off, monsters don't spawn naturally in the claim. Spawners, eggs and raids still work. */
  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onSpawn(CreatureSpawnEvent event) {
    SpawnReason reason = event.getSpawnReason();
    if (event.getEntity() instanceof Enemy && (reason == SpawnReason.NATURAL || reason == SpawnReason.PATROL || reason == SpawnReason.REINFORCEMENTS)) {
      Region region = at(event.getLocation());
      if (region != null && !claims.flag(region, Claims.Flag.MOBS)) {
        event.setCancelled(true);
      }
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onEntityExplode(EntityExplodeEvent event) {
    keepBlocks(at(event.getLocation()), event.blockList());
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onBlockExplode(BlockExplodeEvent event) {
    keepBlocks(at(event.getBlock()), event.blockList());
  }

  /** Claimed blocks survive an explosion unless it started in their claim and explosions are on there. */
  private void keepBlocks(Region from, List<Block> blocks) {
    blocks.removeIf(b -> {
      Region to = at(b);
      return to != null && !(reaches(from, to) && claims.flag(to, Claims.Flag.EXPLOSIONS));
    });
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onExplosionDamage(EntityDamageEvent event) {
    EntityDamageEvent.DamageCause cause = event.getCause();
    if ((cause == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION || cause == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION)
        && !(event.getEntity() instanceof Player) && !(event.getEntity() instanceof Enemy)) {
      Region region = at(event.getEntity().getLocation());
      if (region != null && !claims.flag(region, Claims.Flag.EXPLOSIONS)) {
        event.setCancelled(true);
      }
    }
  }

  /** Blocks in a claim burn only with fire on there, and only from fire inside it. */
  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onBurn(BlockBurnEvent event) {
    Region region = at(event.getBlock());
    if (region != null && !(claims.flag(region, Claims.Flag.FIRE)
        && (event.getIgnitingBlock() == null || reaches(at(event.getIgnitingBlock()), region)))) {
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onIgnite(BlockIgniteEvent event) {
    Region region = at(event.getBlock());
    if (region == null) {
      return;
    }
    Player player = event.getPlayer() != null ? event.getPlayer()
        : event.getIgnitingEntity() == null ? null : player(event.getIgnitingEntity());
    if (player != null) {
      check(event, player, region, Trust.BUILD);
    } else if (event.getIgnitingBlock() == null ? !claims.flag(region, Claims.Flag.FIRE) : !reaches(at(event.getIgnitingBlock()), region)) {
      // Spread and lava from outside, and lightning and fireballs unless fire is on. Fire the claim lit
      // itself, such as a campfire or a dispenser inside, is the owner's business.
      event.setCancelled(true);
    }
  }

  /** Fire, sculk, vines, mushrooms and grass stop at a claim's border. */
  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onSpread(BlockSpreadEvent event) {
    if (crosses(event.getSource(), event.getBlock())) {
      event.setCancelled(true);
    }
  }

  /** Trees and huge mushrooms keep out of other claims; the part on their own land still grows. */
  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onGrow(StructureGrowEvent event) {
    keepOut(at(event.getLocation()), event.getBlocks());
  }

  /**
   * A portal needs build trust everywhere it would appear, so nobody arrives through one into a
   * claim. A portal the claim's own fire lit is the owner's; end platforms are left alone.
   */
  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onPortal(PortalCreateEvent event) {
    if (event.getReason() == PortalCreateEvent.CreateReason.END_PLATFORM) {
      return;
    }
    Player player = event.getEntity() instanceof Player p ? p : null;
    if (player == null && event.getReason() == PortalCreateEvent.CreateReason.FIRE) {
      return;
    }
    for (BlockState state : event.getBlocks()) {
      Region region = at(state);
      if (region != null && (player == null || denied(player, region, Trust.BUILD))) {
        event.setCancelled(true);
        return;
      }
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onFlow(BlockFromToEvent event) {
    if (crosses(event.getBlock(), event.getToBlock())) {
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onPistonExtend(BlockPistonExtendEvent event) {
    if (pistonCrosses(event.getBlock(), event.getBlocks(), event.getDirection())) {
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onPistonRetract(BlockPistonRetractEvent event) {
    if (pistonCrosses(event.getBlock(), event.getBlocks(), event.getDirection())) {
      event.setCancelled(true);
    }
  }

  /**
   * Whether a piston would move a block out of, into or within another claim. Both neighbours along
   * the axis count, which only ever refuses a move between two touching claims.
   */
  private boolean pistonCrosses(Block piston, List<Block> moved, BlockFace direction) {
    if (crosses(piston, piston.getRelative(direction))) {
      return true;
    }
    for (Block b : moved) {
      if (crosses(piston, b) || crosses(piston, b.getRelative(direction)) || crosses(piston, b.getRelative(direction.getOppositeFace()))) {
        return true;
      }
    }
    return false;
  }

  @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
  public void onDispense(BlockDispenseEvent event) {
    Block dispenser = event.getBlock();
    if (dispenser.getBlockData() instanceof Directional facing && crosses(dispenser, dispenser.getRelative(facing.getFacing()))) {
      event.setCancelled(true);
    }
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    lastWarned.remove(event.getPlayer().getUniqueId());
  }
}
