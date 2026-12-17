package dev.pluglabs.w.rewards;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** The menus players see: the crates, and the rewards of one with the odds their next open has. */
final class Browse {

  static final int PAGE = 45;

  private final Catalog catalog;
  private final Grants grants;
  private final Openings openings;
  private final CrateBlocks blocks;
  private final Supplier<RewardsConfig> config;

  Browse(Catalog catalog, Grants grants, Openings openings, CrateBlocks blocks, Supplier<RewardsConfig> config) {
    this.catalog = catalog;
    this.grants = grants;
    this.openings = openings;
    this.blocks = blocks;
    this.config = config;
  }

  void list(Player player) {
    new CrateList(player).show();
  }

  /**
   * @param block the placed crate this is for, or null
   * @param back what the back button does, or null for none
   */
  void preview(Player player, Crate crate, Block block, Runnable back) {
    new Preview(player, crate, block, back).show();
  }

  int keys(Player player, Crate crate) {
    return Keys.count(player, crate.id()) + grants.virtualKeys(player.getUniqueId(), crate.id());
  }

  ItemStack filler() {
    return Text.blank(Items.parse(config.get().crates().menuFiller()));
  }

  /** {@code text} as lore: one line, in the menu's text colour. */
  static Component line(String key, ComponentLike... args) {
    return Component.translatable(key, args);
  }

  /** The lines every menu shows under a crate: keys, wait and guarantee. */
  private List<Component> status(Player player, Crate crate) {
    List<Component> lore = new ArrayList<>();
    lore.add(Component.empty());
    if (!Grants.allowed(player, crate)) lore.add(line("w-rewards.menu.locked"));
    lore.add(crate.config().needsKey()
        ? line("w-rewards.menu.keys", Argument.numeric("count", keys(player, crate)))
        : line("w-rewards.menu.free"));
    long wait = grants.wait(player.getUniqueId(), crate);
    if (wait > 0) lore.add(line("w-rewards.menu.cooldown", Argument.string("time", Durations.format(wait))));
    if (crate.guarantees()) {
      lore.add(line("w-rewards.menu.guarantee", Argument.component("rarity", tier(crate)),
          Argument.numeric("count", grants.guaranteedIn(player.getUniqueId(), crate))));
    }
    if (crate.problem() != null && player.hasPermission(RewardsModule.ADMIN)) {
      lore.add(line("w-rewards.menu.problem", Argument.string("problem", crate.problem())));
    }
    return lore;
  }

  private Component tier(Crate crate) {
    return Text.mini(catalog.file().get().rarities().get(crate.config().guaranteeRarity()).name());
  }

  private final class CrateList extends Menu {

    private final List<Crate> crates = List.copyOf(catalog.crates().values());
    private int page;

    CrateList(Player player) {
      // As tall as the crates need; a row of arrows only when they take more than one page.
      super(player, catalog.crates().size() <= 54 ? Math.max(1, (catalog.crates().size() + 8) / 9) : 6,
          Component.translatable("w-rewards.menu.list"));
    }

    void show() {
      draw();
      open();
    }

    private void draw() {
      clear();
      int size = getInventory().getSize();
      int slots = crates.size() <= size ? size : size - 9;
      int from = crates.size() < 9 ? (9 - crates.size()) / 2 : 0; // a short row sits in the middle
      for (int i = 0; i < slots - from && page * slots + i < crates.size(); i++) {
        Crate crate = crates.get(page * slots + i);
        List<Component> lore = status(viewer, crate);
        lore.add(Component.empty());
        lore.add(line("w-rewards.menu.see-rewards"));
        set(from + i, Text.item(viewer, crate.icon(), Text.crate(crate), lore), () -> preview(viewer, crate, null, () -> list(viewer)));
      }
      pages(this, page, (crates.size() - 1) / slots, p -> {
        page = p;
        draw();
      });
      fill(0, filler());
    }
  }

  /** Arrows in the middle of the last row, when there is more than one page. */
  static void pages(Menu menu, int page, int last, IntConsumer go) {
    int row = menu.getInventory().getSize() - 9;
    if (page > 0) {
      menu.set(row + 3, Text.item(menu.viewer, new ItemStack(Material.ARROW), line("w-rewards.menu.previous"), List.of()), () -> go.accept(page - 1));
    }
    if (page < last) {
      menu.set(row + 5, Text.item(menu.viewer, new ItemStack(Material.ARROW), line("w-rewards.menu.next"), List.of()), () -> go.accept(page + 1));
    }
  }

  private final class Preview extends Menu {

    private final Crate crate;
    private final Block block;
    private final Runnable back;
    private int page;

    Preview(Player player, Crate crate, Block block, Runnable back) {
      super(player, Math.min(6, (Math.max(1, crate.rewards().size()) + 8) / 9 + 1), Text.crate(crate));
      this.crate = crate;
      this.block = block;
      this.back = back;
    }

    void show() {
      draw();
      open();
    }

    private void draw() {
      clear();
      Odds odds = grants.odds(viewer.getUniqueId(), crate);
      List<Reward> rewards = crate.rewards().stream()
          .sorted(Comparator.comparingInt(Reward::rank).reversed().thenComparingDouble(Reward::weight)).toList();
      int slots = getInventory().getSize() - 9;
      for (int i = 0; i < slots && page * slots + i < rewards.size(); i++) {
        Reward reward = rewards.get(page * slots + i);
        set(i, Text.item(viewer, reward.icon(), Text.reward(catalog, reward), about(reward, odds)), null);
      }
      if (back != null) {
        set(slots, Text.item(viewer, new ItemStack(Material.OAK_DOOR), line("w-rewards.menu.back"), List.of()), back);
      }
      List<Component> info = status(viewer, crate);
      info.add(Component.empty());
      info.add(line("w-rewards.menu.real-odds"));
      set(slots + 4, Text.item(viewer, crate.icon(), Text.crate(crate), info), null);
      pages(this, page, (rewards.size() - 1) / slots, p -> {
        page = p;
        draw();
      });
      if (crate.config().remote() || block != null) {
        set(slots + 7, Text.item(viewer, crate.key(), line("w-rewards.menu.open-one"), List.of()), () -> start(1));
        int most = config.get().crates().massOpen();
        int many = Math.min(most, keys(viewer, crate));
        if (crate.config().needsKey() && crate.cooldownSeconds() == 0 && many > 1) {
          ItemStack keys = crate.key().clone();
          keys.setAmount(Math.min(many, keys.getMaxStackSize()));
          set(slots + 8, Text.item(viewer, keys, line("w-rewards.menu.open-many", Argument.numeric("count", many)), List.of()), () -> start(many));
        }
      } else {
        set(slots + 7, Text.item(viewer, new ItemStack(Material.COMPASS), line("w-rewards.menu.not-remote"), List.of()), null);
      }
      fill(slots, filler());
    }

    private void start(int wanted) {
      // Someone may have edited or broken the crate while this was open.
      Crate now = catalog.get(crate.id());
      if (now == null || block != null && blocks.at(block) != now) {
        viewer.closeInventory();
        return;
      }
      openings.open(viewer, now, wanted, block);
      if (isOpen()) {
        if (now == crate) draw();
        else preview(viewer, now, block, back);
      }
    }

    private List<Component> about(Reward reward, Odds odds) {
      CratesConfig.Reward gives = reward.config();
      int won = grants.wins(viewer.getUniqueId(), crate, reward);
      double chance = odds.chance(reward);
      List<Component> lore = new ArrayList<>();
      lore.add(Component.empty());
      lore.add(line("w-rewards.menu.chance", Argument.string("chance", Odds.percent(chance))));
      lore.add(line("w-rewards.menu.rarity", Argument.component("rarity", Text.mini(reward.rarity().name()))));
      List<Component> parts = Text.contents(catalog, reward.items(), gives.money().isBlank() ? "" : Text.money(gives.money()), gives.keys());
      if (parts.size() > 1 || !parts.isEmpty() && !gives.name().isBlank()) {
        lore.add(line("w-rewards.menu.contains"));
        for (Component part : parts) lore.add(line("w-rewards.menu.contains-line", Argument.component("item", part)));
      }
      if (gives.limit() > 0) {
        lore.add(line("w-rewards.menu.limit", Argument.numeric("limit", gives.limit()), Argument.numeric("won", won)));
      }
      if (chance == 0) {
        lore.add(gives.limit() > 0 && won >= gives.limit() ? line("w-rewards.menu.limit-reached")
            : !gives.money().isBlank() && Text.economy() == null ? line("w-rewards.menu.no-economy")
            : line("w-rewards.menu.guarantee-next", Argument.component("rarity", tier(crate))));
      }
      return lore;
    }
  }
}
