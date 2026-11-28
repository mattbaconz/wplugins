package dev.pluglabs.w.rules;

import dev.pluglabs.w.api.config.Doc;
import dev.pluglabs.w.api.config.Range;
import java.util.List;

/**
 * {@code plugins/w-rules/config.yml} (or {@code plugins/WPlugins/rules/config.yml}): one section
 * per gameplay rule. Defaults change nothing about vanilla play; {@code /wplugins reload} applies
 * edits live.
 */
public record RulesConfig(
    @Doc("Whether players can hurt each other, with weapons, arrows and other projectiles, thrown potions and their pets.")
    Pvp pvp,
    @Doc("What players keep when they die.") KeepInventory keepInventory,
    @Doc("What dying costs, on top of what is dropped.") DeathPenalty deathPenalty,
    @Doc("Combat tagging: keeps fighters in combat for a few seconds and punishes combat-logging.")
    CombatTag combatTag,
    @Doc("Lifesteal SMP mechanics: steal max hearts on PvP kills, /withdraw heart items, and /revive.")
    Lifesteal lifesteal,
    @Doc("Toggleable bans for specific PvP metas, items, or dimensions.")
    Bans bans,
    @Doc("Per-chunk entity and villager caps to protect server MSPT from runaway farms.")
    Caps caps,
    @Doc("Clean MiniMessage join, first-join, and quit announcements.")
    JoinMessages messages,
    @Doc("Built-in spawn radius protection (works alongside W Claims).")
    SpawnProtection spawnProtection) {

  public static final RulesConfig DEFAULTS = new RulesConfig(
      new Pvp(PvpMode.ON, false, 30),
      new KeepInventory(KeepMode.VANILLA),
      new DeathPenalty(0, "0"),
      new CombatTag(false, 15, true, false, false, false,
          List.of("spawn", "home", "homes", "tpa", "tpahere", "tpaccept", "warp", "warps", "rtp", "back"), false, true),
      new Lifesteal(false, 10, 1, 20, 1, false, EliminationMode.SPECTATOR, true),
      new Bans(false, false, false, false, false, false, false),
      new Caps(0, 0),
      new JoinMessages(false, "<green>+</green> <white><player></white>",
          "<gold>Welcome <white><player></white> to the server!</gold>",
          "<red>-</red> <gray><player></gray>"),
      new SpawnProtection(0));

  /** Backwards-compatible 3-section constructor keeping defaults for the newer rule sections. */
  public RulesConfig(Pvp pvp, KeepInventory keepInventory, DeathPenalty deathPenalty) {
    this(pvp, keepInventory, deathPenalty, DEFAULTS.combatTag(), DEFAULTS.lifesteal(),
        DEFAULTS.bans(), DEFAULTS.caps(), DEFAULTS.messages(), DEFAULTS.spawnProtection());
  }

  public enum PvpMode { ON, OFF, CHOICE }

  public enum KeepMode { VANILLA, EVERYTHING, ITEMS, EQUIPMENT }

  public enum EliminationMode { SPECTATOR, BAN }

  public record Pvp(
      @Doc("""
          on: players can always hurt each other, as in vanilla (server.properties pvp still applies).
          off: never. choice: each player turns PvP on or off for themselves with /pvp, and a hit
          only lands when both players have it on.""")
      PvpMode mode,
      @Doc("In choice mode, whether PvP is on for a player who never used /pvp.") boolean onByDefault,
      @Doc("Seconds a player waits between /pvp switches, so nobody turns PvP off halfway through a fight.")
      @Range(min = 0, max = 86_400) int cooldownSeconds) {}

  public record KeepInventory(
      @Doc("""
          vanilla: the keepInventory game rule decides. everything: players keep their items and levels.
          items: players keep their items and drop their experience. equipment: players keep their armour,
          off-hand item and hotbar, and drop the rest of their items and their experience.
          Players with the w.rules.keep-inventory permission always keep everything.""")
      KeepMode mode) {}

  public record DeathPenalty(
      @Doc("The share of a player's money they lose when they die, from 0 to 100. 0 turns it off."
          + " It needs an economy plugin such as W Economy.")
      @Range(min = 0, max = 100) int moneyPercent,
      @Doc("The most a death can cost, such as 500 or 12.50, in the server's currency. 0 means no limit.")
      String moneyMax) {

    public DeathPenalty {
      if (moneyMax == null || !moneyMax.matches("\\d{1,12}(\\.\\d{1,4})?")) {
        throw new IllegalArgumentException("money-max must be an amount like 500 or 12.50, got \"" + moneyMax + "\"");
      }
    }
  }

  public record CombatTag(
      @Doc("Turn combat tagging on or off.") boolean enabled,
      @Doc("How many seconds a player stays in combat after PvP damage.")
      @Range(min = 1, max = 300) int durationSeconds,
      @Doc("Kill players who disconnect while combat tagged.") boolean killOnLogout,
      @Doc("Stop players from throwing ender pearls while in combat.") boolean blockEnderPearls,
      @Doc("Stop players from gliding with elytra while in combat.") boolean blockElytra,
      @Doc("Stop players from eating chorus fruit while in combat.") boolean blockChorusFruit,
      @Doc("Commands blocked while in combat (without leading slash, lowercase).") List<String> blockedCommands,
      @Doc("Show the combat countdown above the hotbar.") boolean actionBar,
      @Doc("Show the combat countdown as a red bar at the top of the screen. With both off, entering combat is said once in chat.")
      boolean bossBar) {}

  public record Lifesteal(
      @Doc("Turn Lifesteal heart stealing on or off.") boolean enabled,
      @Doc("Starting max hearts for players (1 heart = 2 health points).")
      @Range(min = 1, max = 40) int startingHearts,
      @Doc("Minimum hearts a player can drop to. Set to 0 to eliminate players who lose their last heart.")
      @Range(min = 0, max = 40) int minHearts,
      @Doc("Maximum hearts a player can hold.")
      @Range(min = 1, max = 40) int maxHearts,
      @Doc("Hearts transferred from victim to killer on a PvP kill.")
      @Range(min = 1, max = 10) int heartsPerKill,
      @Doc("Whether non-PvP deaths also cost 1 heart.") boolean loseHeartOnNaturalDeath,
      @Doc("What happens when a player reaches 0 hearts (only applies when min-hearts is 0): spectator or ban.")
      EliminationMode eliminationMode,
      @Doc("Allow players to turn spare hearts into physical items with /withdraw.") boolean allowWithdraw) {

    public Lifesteal {
      if (minHearts > startingHearts || startingHearts > maxHearts) {
        throw new IllegalArgumentException("lifesteal hearts must satisfy min-hearts <= starting-hearts <= max-hearts");
      }
    }
  }

  public record Bans(
      @Doc("Disable crafting and attacking with the Mace.") boolean mace,
      @Doc("Block End Crystal explosions from damaging players.") boolean endCrystalPvp,
      @Doc("Block Respawn Anchor explosions from damaging players outside the Nether.") boolean respawnAnchorPvp,
      @Doc("Disable elytra gliding in the Nether.") boolean elytraInNether,
      @Doc("Disable elytra gliding in the End.") boolean elytraInEnd,
      @Doc("Block entering The End dimension.") boolean endDimension,
      @Doc("Block upgrading diamond gear to netherite at a smithing table.") boolean netheriteUpgrade) {}

  public record Caps(
      @Doc("Maximum living entities allowed per chunk before new spawns/breeding are blocked. 0 turns it off.")
      @Range(min = 0, max = 500) int maxEntitiesPerChunk,
      @Doc("Maximum villagers allowed per chunk before villager breeding/spawning is blocked. 0 turns it off.")
      @Range(min = 0, max = 100) int maxVillagersPerChunk) {}

  public record JoinMessages(
      @Doc("Replace vanilla join/quit messages with the MiniMessage templates below.") boolean customEnabled,
      @Doc("Join message template (<player> is replaced with the player's name). Leave blank to silence.") String join,
      @Doc("First-join welcome template (<player>). Leave blank to use the normal join message.") String firstJoin,
      @Doc("Quit message template (<player>). Leave blank to silence.") String quit) {}

  public record SpawnProtection(
      @Doc("Block breaking/placing and PvP within this radius (blocks) of each world's spawn. 0 turns it off.")
      @Range(min = 0, max = 512) int radius) {}
}
