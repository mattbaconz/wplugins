package dev.pluglabs.w.claims;

import dev.pluglabs.w.api.config.Doc;
import dev.pluglabs.w.api.config.Range;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.World;

/** {@code plugins/w-claims/config.yml}. */
public record ClaimsConfig(
    @Doc("The item players right-click corners with, such as golden_shovel or stick.") String tool,
    @Doc("Claim blocks every player starts with. A claim costs its width times its length.")
    @Range(min = 0, max = 100_000_000) int startingBlocks,
    @Doc("Claim blocks earned for each hour of play, counted from the player's vanilla play time.")
    @Range(min = 0, max = 1_000_000) int blocksPerHour,
    @Doc("The most claim blocks play time can earn. Bought and granted blocks come on top.")
    @Range(min = 0, max = 100_000_000) int maxPlaytimeBlocks,
    @Doc("What one claim block costs with /claim buy, such as 1 or 0.5, in the server's currency. 0 turns buying off."
        + " Buying needs an economy plugin such as W Economy.") String pricePerBlock,
    @Doc("The narrowest a claim may be, in blocks.") @Range(min = 1, max = 10_000) int minWidth,
    @Doc("The smallest area a claim may have, in blocks.") @Range(min = 1, max = 100_000_000) int minArea,
    @Doc("Worlds where players can't claim, by key, such as minecraft:the_end. A world folder called"
        + " resources has the key minecraft:resources.") List<String> disabledWorlds,
    @Doc("Remove a player's claims once they haven't been online for this many days, as GriefPrevention does. 0 keeps"
        + " claims forever. A claim is also kept until it has been in W this long, so imported claims get the same time."
        + " /claim inactive shows what the next check removes, and /claim restore brings a player's claims back for as"
        + " long as the W journal keeps them (journal.keep-days in the W Kernel config).")
    @Range(min = 0, max = 36_500) int inactiveDays,
    @Doc("What happens inside claims unless their owner changes it with /claim flag or the claim menu.") Flags flags,
    @Doc("Show a claim's name as a title when a player walks into it. Owners name claims with /claim name.")
    boolean entryTitles) {

  public static final ClaimsConfig DEFAULTS =
      new ClaimsConfig("golden_shovel", 100, 100, 80_000, "1", 5, 100, List.of(), 60, Flags.DEFAULTS, true);

  /** The flags every claim starts with. */
  public record Flags(
      @Doc("Players can hurt each other in claims, where the world allows PvP.") Rule pvp,
      @Doc("Monsters spawn naturally in claims. Spawners and spawn eggs work either way.") Rule mobs,
      @Doc("Explosions that start inside a claim break its blocks. Explosions from outside never do.") Rule explosions,
      @Doc("Fire burns blocks inside claims, and lightning can light them. Fire from outside never crosses the border.") Rule fire) {

    public static final Flags DEFAULTS = new Flags(new Rule(true, true), new Rule(true, true), new Rule(false, true), new Rule(false, true));
  }

  /**
   * @param enabled whether the flag is on in a claim whose owner hasn't changed it
   * @param ownersCanChange whether owners may change it; admins always can
   */
  public record Rule(@Doc("On in every claim whose owner hasn't changed it.") boolean enabled,
      @Doc("Owners can turn it on or off in their own claims. Admins always can.") boolean ownersCanChange) {}

  public ClaimsConfig {
    Material item = tool == null ? null : Material.matchMaterial(tool);
    if (item == null || !item.isItem() || item.isAir()) {
      throw new IllegalArgumentException("tool must be an item, such as golden_shovel, got \"" + tool + "\"");
    }
    if (pricePerBlock == null || !pricePerBlock.matches("\\d{1,9}(\\.\\d{1,4})?")) {
      throw new IllegalArgumentException("price-per-block must be an amount like 1 or 0.5, got \"" + pricePerBlock + "\"");
    }
    disabledWorlds = List.copyOf(disabledWorlds);
  }

  Material toolItem() {
    return Material.matchMaterial(tool);
  }

  boolean claimsOff(World world) {
    return disabledWorlds.contains(world.getKey().toString());
  }

  boolean buyingOff() {
    return pricePerBlock.matches("0+(\\.0+)?");
  }
}
