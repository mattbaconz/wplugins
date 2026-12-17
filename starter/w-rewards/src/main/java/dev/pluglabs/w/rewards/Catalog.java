package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.ConfigService.Config;
import dev.pluglabs.w.api.EconomyService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** The crates of {@code crates.yml} with their items built, rebuilt whenever the file's settings change. */
final class Catalog {

  private record Loaded(CratesConfig source, Map<String, Crate> crates) {}

  private final Config<CratesConfig> file;
  private final Logger log;
  private volatile Loaded loaded = new Loaded(null, Map.of());

  Catalog(Config<CratesConfig> file, Logger log) {
    this.file = file;
    this.log = log;
  }

  Config<CratesConfig> file() {
    return file;
  }

  /** Every crate by name, in file order. The same map until the file changes. */
  Map<String, Crate> crates() {
    CratesConfig now = file.get();
    Loaded current = loaded;
    if (current.source() == now) return current.crates();
    synchronized (this) {
      if (loaded.source() != now) loaded = new Loaded(now, build(now));
      return loaded.crates();
    }
  }

  Crate get(String id) {
    return crates().get(id);
  }

  Component keyName(String crateId) {
    Crate crate = get(crateId);
    if (crate == null) return Component.translatable("w-rewards.key.name", Argument.component("crate", Component.text(crateId)));
    return crate.config().keyName().isBlank()
        ? Component.translatable("w-rewards.key.name", Argument.component("crate", Text.crate(crate)))
        : Text.mini(crate.config().keyName());
  }

  private Map<String, Crate> build(CratesConfig config) {
    Map<String, Crate> out = new LinkedHashMap<>();
    List<String> tiers = new ArrayList<>(config.rarities().keySet());
    config.crates().forEach((id, crate) -> out.put(id, build(id, crate, config, tiers)));
    return Collections.unmodifiableMap(out);
  }

  private Crate build(String id, CratesConfig.Crate crate, CratesConfig config, List<String> tiers) {
    List<String> problems = new ArrayList<>();
    List<Reward> rewards = new ArrayList<>();
    crate.rewards().forEach((rewardId, reward) -> {
      List<ItemStack> items = new ArrayList<>();
      for (String text : reward.items()) {
        ItemStack item = item(text, "reward " + rewardId, problems);
        if (item != null) items.add(item);
      }
      if (reward.empty()) problems.add("reward " + rewardId + " gives nothing; add an item, money, a key or a command");
      String money = moneyProblem(reward.money());
      if (money != null) problems.add("reward " + rewardId + ": " + money);
      for (String key : reward.keys().keySet()) {
        if (!config.crates().containsKey(key)) problems.add("reward " + rewardId + " gives keys for " + key + ", but there is no crate called that");
      }
      ItemStack icon = icon(reward, items, config, "reward " + rewardId, problems);
      rewards.add(new Reward(rewardId, reward, config.rarities().get(reward.rarity()), tiers.indexOf(reward.rarity()), icon, List.copyOf(items)));
    });
    int guaranteeRank = tiers.indexOf(crate.guaranteeRarity());
    if (crate.guaranteeAfter() > 0 && rewards.stream().noneMatch(r -> r.rank() >= guaranteeRank)) {
      problems.add("the guarantee is for " + crate.guaranteeRarity() + ", but no reward has that rarity or better");
    }
    ItemStack icon = item(crate.icon(), "icon", problems);
    ItemStack key = item(crate.keyItem(), "key-item", problems);
    problems.forEach(p -> log.warning("Crate " + id + " can't be opened: " + p));
    icon = Models.mark(icon == null ? new ItemStack(Material.CHEST) : icon.asOne(), crate.model());
    key = Models.mark(key == null ? new ItemStack(Material.TRIAL_KEY) : key.asOne(), crate.model());
    return new Crate(id, crate, icon, key,
        List.copyOf(rewards), guaranteeRank, problems.isEmpty() ? null : problems.getFirst());
  }

  /** The item menus show for {@code reward}: its own icon, else its first item, else one for what it gives. */
  private static ItemStack icon(CratesConfig.Reward reward, List<ItemStack> items, CratesConfig config, String what, List<String> problems) {
    ItemStack icon = reward.icon().isBlank() ? null : item(reward.icon(), what + " icon", problems);
    if (icon != null) return icon;
    if (!items.isEmpty()) {
      ItemStack first = items.getFirst().clone();
      first.setAmount(Math.min(first.getAmount(), first.getMaxStackSize()));
      return first;
    }
    if (!reward.money().isBlank()) return new ItemStack(Material.GOLD_NUGGET);
    if (!reward.keys().isEmpty()) {
      CratesConfig.Crate crate = config.crates().get(reward.keys().keySet().iterator().next());
      ItemStack key = crate == null ? null : item(crate.keyItem(), what + " key", problems);
      return key == null ? new ItemStack(Material.TRIAL_KEY) : key.asOne();
    }
    return new ItemStack(reward.commands().isEmpty() ? Material.BARRIER : Material.PAPER);
  }

  /** Why {@code money} can't be paid as written, or null. No economy is not a problem here: {@link Crate#odds} leaves the reward out. */
  static String moneyProblem(String money) {
    EconomyService economy = money.isBlank() ? null : Text.economy();
    if (economy == null) return null;
    var minor = economy.currency().parse(money);
    return minor.isEmpty() || minor.getAsLong() <= 0
        ? "money " + money + " isn't an amount of " + economy.currency().plural() + ", which have " + economy.currency().decimals() + " decimals"
        : null;
  }

  private static ItemStack item(String text, String what, List<String> problems) {
    try {
      return Items.parse(text);
    } catch (RuntimeException e) {
      problems.add(what + ": " + e.getMessage());
      return null;
    }
  }
}
