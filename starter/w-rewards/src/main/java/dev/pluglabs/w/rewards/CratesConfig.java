package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.config.Doc;
import dev.pluglabs.w.api.config.Privileged;
import dev.pluglabs.w.api.config.Range;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.bukkit.NamespacedKey;

/** {@code crates.yml}: every crate and its rewards. The in-game editor writes this file too. */
public record CratesConfig(
    @Doc("""
        Reward tiers, from most common to rarest. name is MiniMessage, glass is the item around the
        reward when it is won, and broadcast tells the whole server about a win.""")
        Map<String, Rarity> rarities,
    @Privileged(reason = "Crate rewards run console commands, so crates can only be edited in game or on disk.")
    @Doc("""
        Crates by name. /crates edit does everything here in game.

        A crate's settings:
          name: shown to players, in MiniMessage
          icon: the item for it in /crates
          needs-key: false lets players open it for free; pair that with a cooldown
          key-item: the item a physical key is made of. Keys carry hidden data, so a renamed item never works
          animation: roulette (a spinning menu), rise (above the placed crate) or instant
          remote: true lets players open it from /crates, not only at a placed crate
          restricted: true needs the permission w.rewards.crates.<crate>
          cooldown: the wait between two opens per player, like 30m or 1d. Leave it out for none
          guarantee-after, guarantee-rarity: win that tier or better at least once every this many opens
          hologram: the lines above a placed crate. {name} is the crate's name
          model: the 3D model a placed crate, its key and its icon show with the W resource pack, like
            wplugins:vote_crate or wplugins:treasure_crate, or one from your own pack. Leave it out for none

        A reward's settings:
          weight: its share of the odds. A reward with weight 10 in a crate that adds up to 200 is won 5% of the time
          rarity: one of the tiers above
          limit: how many times one player can win it. Leave it out for no limit
          name, icon: how it looks. Leave them out to use the first item's
          items: "minecraft:diamond 3", or an item saved by the editor
          money: an amount paid by W Economy
          keys: virtual keys, like {vote: 2}
          commands: console commands; {player} is the winner's name""")
        Map<String, Crate> crates) {

  static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,32}");
  private static final Pattern MONEY = Pattern.compile("\\d{1,12}(\\.\\d{1,4})?");

  public enum Animation { ROULETTE, RISE, INSTANT }

  public record Rarity(String name, String glass, boolean broadcast) {
    static final Rarity DEFAULTS = new Rarity("", "minecraft:white_stained_glass_pane", false);

    public Rarity {
      Items.check(glass);
    }
  }

  public record Crate(
      String name,
      String icon,
      boolean needsKey,
      String keyItem,
      String keyName,
      Animation animation,
      boolean remote,
      boolean restricted,
      String cooldown,
      @Range(min = 0, max = 100_000) int guaranteeAfter,
      String guaranteeRarity,
      List<String> hologram,
      String model,
      Map<String, Reward> rewards) {

    static final Crate DEFAULTS = new Crate("Crate", "minecraft:chest", true, "minecraft:trial_key", "", Animation.ROULETTE, true,
        false, "", 0, "", List.of("{name}", "<gray>Left-click to see the rewards", "<gray>Right-click to open"), "", Map.of());

    public Crate {
      Items.check(icon);
      Items.check(keyItem);
      if (!cooldown.isBlank() && Durations.parseSeconds(cooldown).isEmpty()) {
        throw new IllegalArgumentException("cooldown must be a time like 30m, 12h or 1d, got \"" + cooldown + "\"");
      }
      if (guaranteeAfter < 0) {
        throw new IllegalArgumentException("guarantee-after must be 0 or more, got " + guaranteeAfter);
      }
      if (!model.isBlank() && NamespacedKey.fromString(model) == null) {
        throw new IllegalArgumentException("model must be an item model like wplugins:vote_crate, got \"" + model + "\"");
      }
      ids("reward", rewards);
    }

    Crate withName(String name) {
      return new Crate(name, icon, needsKey, keyItem, keyName, animation, remote, restricted, cooldown, guaranteeAfter, guaranteeRarity,
          hologram, model, rewards);
    }

    Crate withIcon(String icon) {
      return new Crate(name, icon, needsKey, keyItem, keyName, animation, remote, restricted, cooldown, guaranteeAfter, guaranteeRarity,
          hologram, model, rewards);
    }

    Crate withKey(String keyItem, String keyName) {
      return new Crate(name, icon, needsKey, keyItem, keyName, animation, remote, restricted, cooldown, guaranteeAfter, guaranteeRarity,
          hologram, model, rewards);
    }

    Crate withAnimation(Animation animation) {
      return new Crate(name, icon, needsKey, keyItem, keyName, animation, remote, restricted, cooldown, guaranteeAfter, guaranteeRarity,
          hologram, model, rewards);
    }

    Crate withAccess(boolean needsKey, boolean remote, boolean restricted) {
      return new Crate(name, icon, needsKey, keyItem, keyName, animation, remote, restricted, cooldown, guaranteeAfter, guaranteeRarity,
          hologram, model, rewards);
    }

    Crate withCooldown(String cooldown) {
      return new Crate(name, icon, needsKey, keyItem, keyName, animation, remote, restricted, cooldown, guaranteeAfter, guaranteeRarity,
          hologram, model, rewards);
    }

    Crate withGuarantee(int guaranteeAfter, String guaranteeRarity) {
      return new Crate(name, icon, needsKey, keyItem, keyName, animation, remote, restricted, cooldown, guaranteeAfter, guaranteeRarity,
          hologram, model, rewards);
    }

    Crate withHologram(List<String> hologram) {
      return new Crate(name, icon, needsKey, keyItem, keyName, animation, remote, restricted, cooldown, guaranteeAfter, guaranteeRarity,
          hologram, model, rewards);
    }

    Crate withModel(String model) {
      return new Crate(name, icon, needsKey, keyItem, keyName, animation, remote, restricted, cooldown, guaranteeAfter, guaranteeRarity,
          hologram, model, rewards);
    }

    Crate withRewards(Map<String, Reward> rewards) {
      return new Crate(name, icon, needsKey, keyItem, keyName, animation, remote, restricted, cooldown, guaranteeAfter, guaranteeRarity,
          hologram, model, Collections.unmodifiableMap(rewards));
    }
  }

  public record Reward(
      double weight,
      String rarity,
      int limit,
      String name,
      String icon,
      List<String> items,
      String money,
      Map<String, Integer> keys,
      List<String> commands) {

    static final double MAX_WEIGHT = 1_000_000;
    static final Reward DEFAULTS = new Reward(1, "common", 0, "", "", List.of(), "", Map.of(), List.of());

    public Reward {
      if (!(weight > 0) || weight > MAX_WEIGHT) {
        throw new IllegalArgumentException("weight must be above 0 and at most 1000000, got " + weight + "; delete the reward to stop it dropping");
      }
      if (limit < 0) {
        throw new IllegalArgumentException("limit must be 0 (no limit) or more, got " + limit);
      }
      if (!icon.isBlank()) Items.check(icon);
      items.forEach(Items::check);
      if (!money.isBlank() && (!MONEY.matcher(money).matches() || money.matches("[0.]+"))) {
        throw new IllegalArgumentException("money must be an amount above 0 like 100 or 12.50, got \"" + money + "\"");
      }
      keys.forEach((crate, amount) -> {
        if (!ID.matcher(crate).matches()) {
          throw new IllegalArgumentException("keys: \"" + crate + "\" is not a crate name");
        }
        if (amount < 1 || amount > 1000) {
          throw new IllegalArgumentException("keys: " + crate + " needs an amount between 1 and 1000, got " + amount);
        }
      });
      if (commands.stream().anyMatch(c -> c.isBlank() || c.indexOf('\n') >= 0)) {
        throw new IllegalArgumentException("commands needs one console command per line, like \"give {player} apple\"");
      }
    }

    static Reward of(double weight, String rarity, String... items) {
      return new Reward(weight, rarity, 0, "", "", List.of(items), "", Map.of(), List.of());
    }

    /** Whether it gives nothing at all. */
    boolean empty() {
      return items.isEmpty() && money.isBlank() && keys.isEmpty() && commands.isEmpty();
    }

    Reward withWeight(double weight) {
      return new Reward(weight, rarity, limit, name, icon, items, money, keys, commands);
    }

    Reward withRarity(String rarity) {
      return new Reward(weight, rarity, limit, name, icon, items, money, keys, commands);
    }

    Reward withLimit(int limit) {
      return new Reward(weight, rarity, limit, name, icon, items, money, keys, commands);
    }

    Reward withLook(String name, String icon) {
      return new Reward(weight, rarity, limit, name, icon, items, money, keys, commands);
    }

    Reward withItems(List<String> items) {
      return new Reward(weight, rarity, limit, name, icon, items, money, keys, commands);
    }

    Reward withMoney(String money) {
      return new Reward(weight, rarity, limit, name, icon, items, money, keys, commands);
    }

    Reward withKeys(Map<String, Integer> keys) {
      return new Reward(weight, rarity, limit, name, icon, items, money, keys, commands);
    }

    Reward withCommands(List<String> commands) {
      return new Reward(weight, rarity, limit, name, icon, items, money, keys, commands);
    }
  }

  public static final CratesConfig DEFAULTS = new CratesConfig(
      ordered(
          "common", new Rarity("<#cfd6e0>Common", "minecraft:light_gray_stained_glass_pane", false),
          "uncommon", new Rarity("<#7be38a>Uncommon", "minecraft:lime_stained_glass_pane", false),
          "rare", new Rarity("<#6fc8ff>Rare", "minecraft:light_blue_stained_glass_pane", false),
          "epic", new Rarity("<#c78bff>Epic", "minecraft:purple_stained_glass_pane", false),
          "legendary", new Rarity("<gradient:#ffe066:#ff9f43>Legendary</gradient>", "minecraft:orange_stained_glass_pane", true)),
      ordered(
          "vote", new Crate("<gradient:#b8ffd0:#4fd58a>Vote Crate</gradient>", "minecraft:ender_chest", true, "minecraft:trial_key", "",
              Animation.ROULETTE, true, false, "", 0, "", Crate.DEFAULTS.hologram(), "wplugins:vote_crate", ordered(
                  "bread", Reward.of(250, "common", "minecraft:bread 16"),
                  "iron", Reward.of(250, "common", "minecraft:iron_ingot 12"),
                  "torches", Reward.of(200, "common", "minecraft:torch 64"),
                  "gold", Reward.of(120, "uncommon", "minecraft:gold_ingot 10"),
                  "xp", Reward.of(100, "uncommon", "minecraft:experience_bottle 16"),
                  "diamonds", Reward.of(60, "rare", "minecraft:diamond 3"),
                  "golden-apple", Reward.of(15, "epic", "minecraft:golden_apple 4"),
                  "treasure-key", Reward.of(5, "legendary").withKeys(Map.of("treasure", 1)))),
          "treasure", new Crate("<gradient:#ffe066:#ff9f43>Treasure Crate</gradient>", "minecraft:chest", true,
              "minecraft:ominous_trial_key", "", Animation.RISE, true, false, "", 25, "legendary", Crate.DEFAULTS.hologram(), "wplugins:treasure_crate", ordered(
                  "emeralds", Reward.of(300, "uncommon", "minecraft:emerald 24"),
                  "diamonds", Reward.of(250, "uncommon", "minecraft:diamond 8"),
                  "xp", Reward.of(200, "uncommon", "minecraft:experience_bottle 48"),
                  "shulker", Reward.of(120, "rare", "minecraft:shulker_box"),
                  "netherite", Reward.of(80, "epic", "minecraft:netherite_ingot 2"),
                  "totem", Reward.of(30, "epic", "minecraft:totem_of_undying"),
                  "elytra", Reward.of(15, "legendary", "minecraft:elytra").withLimit(1),
                  "beacon", Reward.of(5, "legendary", "minecraft:beacon")))));

  public CratesConfig {
    if (rarities.isEmpty()) {
      throw new IllegalArgumentException("rarities needs at least one tier");
    }
    ids("rarity", rarities);
    ids("crate", crates);
    List<String> tiers = new ArrayList<>(rarities.keySet());
    crates.forEach((id, crate) -> {
      crate.rewards().forEach((rewardId, reward) -> tier(tiers, "crates." + id + ".rewards." + rewardId + ".rarity", reward.rarity()));
      if (crate.guaranteeAfter() > 0) {
        tier(tiers, "crates." + id + ".guarantee-rarity", crate.guaranteeRarity());
      }
    });
  }

  CratesConfig withCrates(Map<String, Crate> crates) {
    return new CratesConfig(rarities, Collections.unmodifiableMap(crates));
  }

  private static void tier(List<String> tiers, String path, String tier) {
    if (!tiers.contains(tier)) {
      throw new IllegalArgumentException(path + ": there is no rarity \"" + tier + "\"; use one of " + String.join(", ", tiers));
    }
  }

  private static void ids(String what, Map<String, ?> map) {
    for (String id : map.keySet()) {
      if (!ID.matcher(id).matches()) {
        throw new IllegalArgumentException(
            what + " name \"" + id + "\" must be 1 to 32 lowercase letters, digits, hyphens or underscores");
      }
    }
  }

  @SuppressWarnings("unchecked")
  private static <V> Map<String, V> ordered(Object... pairs) {
    Map<String, V> out = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], (V) pairs[i + 1]);
    return Collections.unmodifiableMap(out);
  }
}
