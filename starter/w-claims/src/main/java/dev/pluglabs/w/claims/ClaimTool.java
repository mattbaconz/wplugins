package dev.pluglabs.w.claims;

import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.SoundService;
import dev.pluglabs.w.claims.Claims.Outcome;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * The claim tool. Right-click a block in the wild for the first corner, then the opposite corner to
 * claim. Right-click a corner of your own claim, then a new spot, to resize it. Right-click inside a
 * claim to see whose it is. After {@code /claim server}, an admin's new claims are the server's: they
 * cost no claim blocks and work in worlds where claiming is off. After {@code /claim subdivide}, two
 * corners inside the player's own claim make a subclaim, and a subclaim's corner resizes it.
 */
final class ClaimTool implements Listener {

  /**
   * A first corner; {@code resizing} is the claim being resized, or 0 for a new one, and
   * {@code claim} the claim a new subclaim goes in, or 0 for a new claim.
   */
  record Pick(UUID world, int x, int z, long resizing, long claim) {}

  /** Another plugin's protection a claim must not cover, such as WorldGuard's regions. */
  interface Guard {

    /** The name of a protected area in the rectangle where {@code player} can't build, or null when there is none. */
    String blocked(Player player, UUID world, int minX, int minZ, int maxX, int maxZ);
  }

  private final Claims claims;
  private final Border border;
  private final Supplier<ClaimsConfig> config;
  private final Function<UUID, String> names;
  private final SoundService sounds;
  private final Map<UUID, Pick> picks = new ConcurrentHashMap<>();
  private final Set<UUID> serverMode = ConcurrentHashMap.newKeySet();
  private final Set<UUID> subdivideMode = ConcurrentHashMap.newKeySet();
  private volatile Guard guard = (player, world, minX, minZ, maxX, maxZ) -> null;

  ClaimTool(Claims claims, Border border, Supplier<ClaimsConfig> config, Function<UUID, String> names, SoundService sounds) {
    this.claims = claims;
    this.border = border;
    this.config = config;
    this.names = names;
    this.sounds = sounds;
  }

  private boolean isTool(ItemStack item) {
    return item != null && item.getType() == config.get().toolItem();
  }

  // Before Protection, which then skips the cancelled click.
  @EventHandler(priority = EventPriority.LOWEST)
  public void onClick(PlayerInteractEvent event) {
    if (event.getHand() != EquipmentSlot.HAND || event.getAction() != Action.RIGHT_CLICK_BLOCK || !isTool(event.getItem())) {
      return;
    }
    Player player = event.getPlayer();
    Block block = event.getClickedBlock();
    if (!player.hasPermission("w.claims.claim")) {
      return;
    }
    // A golden shovel would flatten grass into a path, and a corner click shouldn't open a chest.
    event.setCancelled(true);
    boolean server = serverMode.contains(player.getUniqueId());
    boolean subdividing = subdivideMode.contains(player.getUniqueId());
    // Subclaims go in claims that are already there, as at spawn in a world where claiming is off.
    if (!server && !subdividing && config.get().claimsOff(block.getWorld())) {
      say(player, "error", Component.translatable("w-claims.tool.world-off"));
      return;
    }
    UUID world = block.getWorld().getUID();
    int x = block.getX();
    int z = block.getZ();
    Pick pick = picks.remove(player.getUniqueId());
    if (pick != null && pick.world().equals(world) && (pick.x() != x || pick.z() != z)) {
      finish(player, pick, x, z);
      return;
    }
    Region here = claims.regionAt(world, x, z).orElse(null);
    if (subdividing) {
      subdivideClick(player, world, x, z, here);
      return;
    }
    if (here == null) {
      picks.put(player.getUniqueId(), new Pick(world, x, z, 0, 0));
      player.sendMessage(server ? Component.translatable("w-claims.tool.first-corner-server", Argument.numeric("x", x), Argument.numeric("z", z))
          : Component.translatable("w-claims.tool.first-corner", Argument.numeric("x", x), Argument.numeric("z", z),
              Argument.numeric("free", free(player))));
      return;
    }
    // A subclaim's corner may sit on its claim's; outside subdivide mode the claim's wins.
    Region claim = claimOf(here);
    if (claim != null && owns(player, claim) && corner(claim, x, z)) {
      picks.put(player.getUniqueId(), new Pick(world, x, z, claim.id(), 0));
      player.sendMessage(Component.translatable("w-claims.tool.resize-start"));
      show(player, claim, Border.MINE);
      return;
    }
    if (here.subclaim() && owns(player, here) && corner(here, x, z)) {
      picks.put(player.getUniqueId(), new Pick(world, x, z, here.id(), 0));
      player.sendMessage(Component.translatable("w-claims.tool.resize-start-sub"));
      show(player, here, Border.MINE);
      return;
    }
    describe(player, here);
  }

  private void subdivideClick(Player player, UUID world, int x, int z, Region here) {
    if (here == null) {
      say(player, "error", Component.translatable("w-claims.subclaim.wild"));
      return;
    }
    Region claim = claimOf(here);
    if (claim == null) {
      say(player, "error", Component.translatable("w-claims.gone"));
      return;
    }
    if (!owns(player, claim)) {
      say(player, "error", Component.translatable("w-claims.subclaim.not-yours", Argument.string("owner", owner(claim))));
      show(player, claim, Border.OTHERS);
      return;
    }
    if (here.subclaim() && corner(here, x, z)) {
      picks.put(player.getUniqueId(), new Pick(world, x, z, here.id(), 0));
      player.sendMessage(Component.translatable("w-claims.tool.resize-start-sub"));
    } else {
      picks.put(player.getUniqueId(), new Pick(world, x, z, 0, claim.id()));
      player.sendMessage(Component.translatable("w-claims.tool.first-corner-sub", Argument.numeric("x", x), Argument.numeric("z", z)));
    }
    show(player, claim, Border.MINE);
  }

  /** The claim itself, or the claim a subclaim is in; null when that is gone. */
  private Region claimOf(Region region) {
    return region.subclaim() ? claims.byId(region.parent()).orElse(null) : region;
  }

  private boolean owns(Player player, Region region) {
    return region.owner().equals(player.getUniqueId()) || claims.staff(player.getUniqueId(), region);
  }

  private static boolean corner(Region r, int x, int z) {
    return (x == r.minX() || x == r.maxX()) && (z == r.minZ() || z == r.maxZ());
  }

  /** Shows the claim {@code region} is or is in, with its subclaims. */
  private void show(Player player, Region region, org.bukkit.Color color) {
    Region claim = claimOf(region);
    if (claim != null) {
      border.show(player, claim, color, claims.subclaimsOf(claim));
    }
  }

  private void finish(Player player, Pick pick, int x, int z) {
    Actor actor = Actor.player(player);
    Outcome outcome;
    boolean server;
    boolean sub;
    if (pick.resizing() == 0 && pick.claim() != 0) {
      server = false;
      sub = true;
      outcome = claims.subdivide(pick.claim(), pick.x(), pick.z(), x, z, actor, "claim tool, subdivide mode");
    } else if (pick.resizing() == 0) {
      sub = false;
      server = serverMode.contains(player.getUniqueId());
      if (guarded(player, pick, pick.x(), pick.z(), x, z)) {
        return;
      }
      outcome = claims.create(server ? Region.SERVER : player.getUniqueId(), pick.world(), pick.x(), pick.z(), x, z,
          server ? Long.MAX_VALUE : claims.allowance(player), actor, server ? "claim tool, server mode" : "claim tool");
    } else {
      Region old = claims.byId(pick.resizing()).orElse(null);
      if (old == null) {
        say(player, "error", Component.translatable("w-claims.gone"));
        return;
      }
      // The corner opposite the one picked stays put.
      int keepX = pick.x() == old.minX() ? old.maxX() : old.minX();
      int keepZ = pick.z() == old.minZ() ? old.maxZ() : old.minZ();
      sub = old.subclaim();
      server = !sub && old.owner().equals(Region.SERVER);
      // A subclaim stays inside its claim, which was checked when it was made or resized.
      if (!sub && guarded(player, pick, keepX, keepZ, x, z)) {
        return;
      }
      outcome = claims.resize(old.id(), keepX, keepZ, x, z, server || sub ? Long.MAX_VALUE : claims.allowance(player), actor, "claim tool");
    }
    switch (outcome.status()) {
      case OK -> {
        Region r = outcome.region();
        String key = sub ? (pick.resizing() == 0 ? "w-claims.subclaim.created" : "w-claims.subclaim.resized")
            : (pick.resizing() == 0 ? "w-claims.created" : "w-claims.resized") + (server ? ".server" : "");
        say(player, "success", Component.translatable(key, Argument.numeric("width", r.width()), Argument.numeric("length", r.length()),
            Argument.numeric("area", r.area()), Argument.numeric("free", outcome.free())));
        show(player, r, Border.MINE);
      }
      case GONE -> say(player, "error", Component.translatable("w-claims.gone"));
      default -> {
        // Keep the first corner, so the next click tries another opposite corner.
        picks.put(player.getUniqueId(), pick);
        say(player, "error", refusal(outcome));
        if (outcome.conflict() != null) {
          border.show(player, outcome.conflict(), Border.CONFLICT);
        }
      }
    }
  }

  /** Refuses a claim over land the guard protects from the player, keeping the first corner. */
  private boolean guarded(Player player, Pick pick, int x1, int z1, int x2, int z2) {
    String area = guard.blocked(player, pick.world(), Math.min(x1, x2), Math.min(z1, z2), Math.max(x1, x2), Math.max(z1, z2));
    if (area == null) {
      return false;
    }
    picks.put(player.getUniqueId(), pick);
    say(player, "error", Component.translatable("w-claims.worldguard", Argument.string("region", area)));
    return true;
  }

  /** Checks new claims and resizes with {@code guard}, such as WorldGuard when it is installed. */
  void guard(Guard guard) {
    this.guard = guard;
  }

  Component refusal(Outcome outcome) {
    return switch (outcome.status()) {
      case TOO_NARROW -> Component.translatable("w-claims.too-narrow", Argument.numeric("min", outcome.needed()));
      case TOO_SMALL -> Component.translatable("w-claims.too-small", Argument.numeric("min", outcome.needed()));
      case OVERLAPS -> outcome.conflict().subclaim() ? Component.translatable("w-claims.subclaim.overlaps")
          : Component.translatable("w-claims.overlaps", Argument.string("owner", owner(outcome.conflict())));
      case NOT_ENOUGH_BLOCKS -> Component.translatable("w-claims.not-enough-blocks", Argument.numeric("needed", outcome.needed()),
          Argument.numeric("free", outcome.free()));
      case OUTSIDE -> Component.translatable("w-claims.subclaim.outside");
      case CUTS_SUBCLAIM -> Component.translatable("w-claims.cuts-subclaim");
      case LIMIT -> Component.translatable("w-claims.subclaim.limit", Argument.numeric("max", outcome.needed()));
      case OK, GONE -> Component.translatable("w-claims.gone");
    };
  }

  /** Whose claim this is and what the player may do in it, with its border. */
  void describe(Player player, Region here) {
    player.sendMessage(inChat(description(player, here)));
    show(player, here, here.owner().equals(player.getUniqueId()) || claims.staff(player.getUniqueId(), here) ? Border.MINE : Border.OTHERS);
  }

  /** Whose claim {@code here} is, its size, and what {@code player} may do in it. */
  Component description(Player player, Region here) {
    boolean mine = here.owner().equals(player.getUniqueId());
    var trust = claims.trustOf(player.getUniqueId(), here);
    String kind = here.subclaim() ? (mine ? (here.restricted() ? "sub-mine-restricted" : "sub-mine") : "sub-other") : mine ? "mine" : "other";
    Component about = Component.translatable("w-claims.here." + kind, Argument.string("owner", owner(here)),
        Argument.numeric("width", here.width()), Argument.numeric("length", here.length()), Argument.numeric("area", here.area()),
        Argument.component("trust", trust == null ? Component.translatable("w-claims.trust.none")
            : Component.translatable("w-claims.trust." + Claims.name(trust))));
    String name = claims.claimName(here.id());
    return name == null ? about : Component.translatable("w-claims.here.named", Argument.string("name", name), Argument.component("about", about));
  }

  /** A here line as a chat message, with the prefix the claim menu leaves out. */
  static Component inChat(Component about) {
    return Component.translatable("w-claims.here", Argument.component("about", about));
  }

  private void say(Player player, String cue, Component message) {
    player.sendMessage(message);
    sounds.play(player, cue);
  }

  String owner(Region region) {
    String name = names.apply(region.owner());
    return name == null ? region.owner().toString() : name;
  }

  /** What the player sees with {@code /claim} in unclaimed land. */
  Component wild(Player player) {
    return Component.translatable("w-claims.here.wild",
        Argument.component("tool", Component.translatable(config.get().toolItem().translationKey())), Argument.numeric("free", free(player)));
  }

  boolean subdividing(UUID player) {
    return subdivideMode.contains(player);
  }

  long free(Player player) {
    return claims.allowance(player) - claims.used(player.getUniqueId());
  }

  @EventHandler
  public void onHold(PlayerItemHeldEvent event) {
    Player player = event.getPlayer();
    if (isTool(player.getInventory().getItem(event.getNewSlot()))) {
      if (serverMode.contains(player.getUniqueId())) {
        player.sendMessage(Component.translatable("w-claims.tool.hint-server"));
      } else if (subdivideMode.contains(player.getUniqueId())) {
        player.sendMessage(Component.translatable("w-claims.tool.hint-subdivide"));
      } else if (player.hasPermission("w.claims.claim") && !config.get().claimsOff(player.getWorld())) {
        player.sendMessage(Component.translatable("w-claims.tool.hint", Argument.numeric("free", free(player))));
      }
    } else if (isTool(player.getInventory().getItem(event.getPreviousSlot()))) {
      picks.remove(player.getUniqueId());
    }
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    UUID player = event.getPlayer().getUniqueId();
    picks.remove(player);
    serverMode.remove(player);
    subdivideMode.remove(player);
    border.hide(player);
  }

  /** Turns {@code /claim server} on or off, until the player leaves. @return whether it is now on */
  boolean toggleServer(UUID player) {
    picks.remove(player);
    subdivideMode.remove(player);
    if (serverMode.remove(player)) {
      return false;
    }
    serverMode.add(player);
    return true;
  }

  /** Turns {@code /claim subdivide} on or off, until the player leaves. @return whether it is now on */
  boolean toggleSubdivide(UUID player) {
    picks.remove(player);
    serverMode.remove(player);
    if (subdivideMode.remove(player)) {
      return false;
    }
    subdivideMode.add(player);
    return true;
  }

  Pick pick(UUID player) {
    return picks.get(player);
  }
}
