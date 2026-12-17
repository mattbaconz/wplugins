package dev.pluglabs.w.rewards;

import com.google.gson.JsonObject;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.WScheduler;
import dev.pluglabs.w.rewards.CratesConfig.Animation;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * {@code /crates edit}: everything in crates.yml, from menus. Each change is written to the file at
 * once, after reading it again, so an edit made on disk in the meantime is kept, and a change the
 * file wouldn't accept is refused with the reason.
 */
final class Editor {

  /** Items one reward can hold: two rows. */
  static final int MAX_ITEMS = 18;

  private final Catalog catalog;
  private final Browse browse;
  private final Keys keys;
  private final CrateBlocks blocks;
  private final RewardsStore store;
  private final WScheduler scheduler;
  private final Feedback say;
  /** Tests swap it. */
  Prompt prompt;
  /** Admins whose last change is still being written. */
  /** Who has an edit on its way to the file. */
  final Set<UUID> saving = ConcurrentHashMap.newKeySet();

  Editor(Catalog catalog, Browse browse, Keys keys, CrateBlocks blocks, RewardsStore store, WScheduler scheduler, Feedback say, Prompt prompt) {
    this.catalog = catalog;
    this.browse = browse;
    this.keys = keys;
    this.blocks = blocks;
    this.store = store;
    this.scheduler = scheduler;
    this.say = say;
    this.prompt = prompt;
  }

  void list(Player player) {
    new CrateList(player).show();
  }

  void edit(Player player, String crate) {
    if (known(player, crate)) new CratePage(player, crate).show();
  }

  private boolean known(Player player, String crate) {
    if (catalog.get(crate) != null) return true;
    say.no(player, Component.translatable("w-rewards.unknown-crate", Argument.string("crate", crate)));
    return false;
  }

  // ---- changes

  /** Creates an empty crate called after its id and opens its page. */
  void create(Player player, String typed) {
    String id = typed.toLowerCase(Locale.ROOT).replace(' ', '-');
    if (!CratesConfig.ID.matcher(id).matches()) {
      say.no(player, Component.translatable("w-rewards.edit.bad-id", Argument.string("crate", typed)));
      return;
    }
    save(player, id, "created crate " + id, config -> {
      if (config.crates().containsKey(id)) throw new IllegalArgumentException("there already is a crate called " + id);
      return put(config, id, CratesConfig.Crate.DEFAULTS.withName(title(id) + " Crate"));
    }, () -> edit(player, id));
  }

  /** {@code spring-event} as {@code Spring Event}. */
  private static String title(String id) {
    StringBuilder out = new StringBuilder();
    for (String word : id.split("[-_]+")) {
      if (word.isEmpty()) continue;
      if (!out.isEmpty()) out.append(' ');
      out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
    }
    return out.isEmpty() ? id : out.toString();
  }

  /** Deletes a crate and its placed blocks. Keys players have for it stay, for when it comes back. */
  void delete(Player player, String id, Runnable then) {
    save(player, id, "deleted crate " + id, config -> {
      Map<String, CratesConfig.Crate> crates = new LinkedHashMap<>(config.crates());
      crates.remove(id);
      return config.withCrates(crates);
    }, () -> {
      if (catalog.get(id) == null) {
        blocks.removeAll(id);
        say.ok(player, Component.translatable("w-rewards.edit.deleted", Argument.string("crate", id)));
      }
      then.run();
    });
  }

  private void change(Player player, String id, String what, UnaryOperator<CratesConfig.Crate> change, Runnable then) {
    save(player, id, "crate " + id + ": " + what, config -> {
      CratesConfig.Crate crate = config.crates().get(id);
      if (crate == null) throw new IllegalArgumentException("the crate " + id + " is gone");
      return put(config, id, change.apply(crate));
    }, then);
  }

  private static CratesConfig put(CratesConfig config, String id, CratesConfig.Crate crate) {
    Map<String, CratesConfig.Crate> crates = new LinkedHashMap<>(config.crates());
    crates.put(id, crate);
    return config.withCrates(crates);
  }

  /** Writes {@code change} to crates.yml off the tick threads, then runs {@code then}, also when it was refused. */
  private void save(Player player, String crate, String cause, UnaryOperator<CratesConfig> change, Runnable then) {
    if (!saving.add(player.getUniqueId())) return;
    Actor who = Actor.player(player);
    scheduler.runAsync(() -> {
      String problem = null;
      try {
        catalog.file().update(change);
        catalog.crates();
        JsonObject after = new JsonObject();
        after.addProperty("crate", crate);
        store.journal("crate.edit", who, who, cause, after.toString());
      } catch (IOException | RuntimeException e) {
        problem = e.getMessage() == null ? e.toString() : e.getMessage();
      }
      String refused = problem;
      scheduler.runFor(player, () -> {
        if (refused != null) say.no(player, Component.translatable("w-rewards.edit.refused", Argument.string("problem", refused)));
        then.run();
      });
      saving.remove(player.getUniqueId());
    });
  }

  // ---- what admins type

  /** {@code typed} as a whole number from 0 up, with nothing as 0. */
  private static int whole(String typed) {
    if (typed.isBlank()) return 0;
    if (!typed.matches("\\d{1,6}")) throw new IllegalArgumentException("\"" + typed + "\" is not a whole number");
    return Integer.parseInt(typed);
  }

  /** {@code typed} as a number, with or without a % sign. */
  private static double number(String typed) {
    String plain = typed.replace("%", "").replace(',', '.').trim();
    if (!plain.matches("\\d{1,7}(\\.\\d{1,9})?")) throw new IllegalArgumentException("\"" + typed + "\" is not a number");
    return Double.parseDouble(plain);
  }

  private static double round(double weight) {
    return new BigDecimal(weight).round(new MathContext(6)).doubleValue();
  }

  /** The weight that gives a reward {@code percent} next to others that add up to {@code others}. */
  static double weight(double percent, double others) {
    if (others <= 0) throw new IllegalArgumentException("the only reward of a crate is always won; add another one first");
    if (!(percent > 0) || percent >= 100) throw new IllegalArgumentException("a chance is between 0 and 100, without those two");
    return round(percent / (100 - percent) * others);
  }

  /** {@code vote 2} lines as a map. A line without a number means 1. */
  static Map<String, Integer> keys(String typed) {
    Map<String, Integer> out = new LinkedHashMap<>();
    for (String l : typed.lines().map(String::trim).filter(l -> !l.isEmpty()).toList()) {
      String[] parts = l.split("\\s+");
      if (parts.length > 2 || parts.length == 2 && !parts[1].matches("\\d{1,4}")) {
        throw new IllegalArgumentException("\"" + l + "\" should be a crate and a number, like vote 2");
      }
      out.merge(parts[0], parts.length == 1 ? 1 : Integer.parseInt(parts[1]), Integer::sum);
    }
    return out;
  }

  /** One command per line, with or without a slash. */
  static List<String> commands(String typed) {
    return typed.lines().map(String::trim).map(c -> c.startsWith("/") ? c.substring(1) : c).filter(c -> !c.isBlank()).toList();
  }

  // ---- pages

  private static Component line(String key) {
    return Component.translatable("w-rewards.edit." + key);
  }

  private static Component now(Component value) {
    return Component.translatable("w-rewards.edit.now", Argument.component("value", value));
  }

  private static Component now(String value) {
    return value.isBlank() ? now(line("nothing")) : now(Component.text(value));
  }

  private static Component now(boolean value) {
    return now(line(value ? "yes" : "no"));
  }

  private static Component now(int value) {
    return now(value == 0 ? "" : Integer.toString(value));
  }

  private static void problem(Crate crate, List<Component> lore) {
    if (crate.problem() != null) {
      lore.add(Component.translatable("w-rewards.menu.problem", Argument.string("problem", crate.problem())));
    } else if (crate.rewards().isEmpty()) {
      lore.add(Component.translatable("w-rewards.menu.problem", Argument.component("problem", Component.translatable("w-rewards.open.empty"))));
    }
  }

  private List<String> tiers() {
    return List.copyOf(catalog.file().get().rarities().keySet());
  }

  /** The tier after {@code id}, going back to the first one after the last. */
  private String next(String id) {
    List<String> tiers = tiers();
    return tiers.get((tiers.indexOf(id) + 1) % tiers.size());
  }

  private Component tier(String id) {
    CratesConfig.Rarity rarity = catalog.file().get().rarities().get(id);
    return rarity == null ? Component.text(id) : Text.mini(rarity.name());
  }

  /** A page of the editor. It reads the crates again each time it is drawn. */
  private abstract class Page extends Menu {

    /** The button that has to be clicked again, or -1. */
    private int sure = -1;

    Page(Player player, int rows, Component title) {
      super(player, rows, title);
    }

    abstract void draw();

    final void show() {
      redraw();
      open();
    }

    final void redraw() {
      clear();
      draw();
      fill(0, browse.filler());
    }

    /** After a change: shows it, unless the player has moved on. */
    final void changed() {
      if (isOpen()) redraw();
    }

    @Override
    final boolean clicked() {
      return !saving.contains(viewer.getUniqueId());
    }

    /** A button called {@code key}, with its explanation and {@code lore} under that. */
    final void button(int slot, ItemStack icon, String key, List<Component> lore, Runnable click) {
      List<Component> lines = new ArrayList<>();
      lines.add(line(key + ".about"));
      lines.addAll(lore);
      set(slot, Text.item(viewer, icon, line(key), lines), () -> {
        sure = -1;
        say.sounds().play(viewer, "click");
        click.run();
      });
    }

    final void button(int slot, Material icon, String key, List<Component> lore, Runnable click) {
      button(slot, new ItemStack(icon), key, lore, click);
    }

    /** A button that asks for a second click. */
    final void danger(int slot, String key, Runnable click) {
      boolean asked = sure == slot;
      set(slot, Text.item(viewer, new ItemStack(asked ? Material.TNT : Material.BARRIER), line(asked ? "sure" : key), List.of(line(key + ".about"))), () -> {
        say.sounds().play(viewer, "click");
        if (asked) {
          click.run();
        } else {
          sure = slot;
          redraw();
        }
      });
    }

    /** A button that asks for text. {@code then} has to end by showing a page. */
    final void text(int slot, Material icon, String key, String value, boolean multiline, List<Component> lore, Consumer<String> then) {
      button(slot, icon, key, lore, () -> prompt.ask(viewer, line(key), line(key + ".ask"), value, multiline, then, this::show));
    }
  }

  private final class CrateList extends Page {

    private int page;

    CrateList(Player player) {
      super(player, Math.min(6, catalog.crates().size() / 9 + 2), line("list"));
    }

    @Override
    void draw() {
      List<Crate> crates = List.copyOf(catalog.crates().values());
      int slots = getInventory().getSize() - 9;
      for (int i = 0; i < slots && page * slots + i < crates.size(); i++) {
        Crate crate = crates.get(page * slots + i);
        List<Component> lore = new ArrayList<>();
        lore.add(Component.translatable("w-rewards.edit.rewards", Argument.numeric("count", crate.rewards().size())));
        problem(crate, lore);
        lore.add(Component.empty());
        lore.add(line("click"));
        set(i, Text.item(viewer, crate.icon(), Text.crate(crate), lore), () -> edit(viewer, crate.id()));
      }
      Browse.pages(this, page, (crates.size() - 1) / slots, p -> {
        page = p;
        redraw();
      });
      text(slots + 4, Material.LIME_DYE, "create", "", false, List.of(), typed -> create(viewer, typed));
    }
  }

  /** A page about one crate. */
  private abstract class CrateEdit extends Page {

    final String id;

    CrateEdit(Player player, int rows, String id, String title) {
      super(player, rows, Component.translatable("w-rewards.edit." + title, Argument.component("crate", Text.crate(catalog.get(id)))));
      this.id = id;
    }

    abstract void draw(Crate crate);

    @Override
    final void draw() {
      Crate crate = catalog.get(id);
      if (crate != null) draw(crate);
      else scheduler.runFor(viewer, () -> list(viewer)); // deleted on disk, or by someone else
    }
  }

  /** The rewards of a crate, and what can be done with it. */
  private final class CratePage extends CrateEdit {

    private int page;

    CratePage(Player player, String id) {
      super(player, 6, id, "crate");
    }

    @Override
    void draw(Crate crate) {
      Odds odds = Odds.of(crate.rewards());
      int slots = Browse.PAGE;
      List<Reward> rewards = crate.rewards();
      for (int i = 0; i < slots && page * slots + i < rewards.size(); i++) {
        Reward reward = rewards.get(page * slots + i);
        set(i, Text.item(viewer, reward.icon(), Text.reward(catalog, reward), List.of(Component.empty(),
            Component.translatable("w-rewards.menu.chance", Argument.string("chance", Odds.percent(odds.chance(reward)))),
            Component.translatable("w-rewards.menu.rarity", Argument.component("rarity", Text.mini(reward.rarity().name()))),
            Component.empty(), line("click"))), () -> new RewardPage(viewer, id, reward.id()).show());
      }
      button(slots, Material.OAK_DOOR, "back", List.of(), () -> list(viewer));
      button(slots + 1, Material.COMPARATOR, "settings", List.of(), () -> new SettingsPage(viewer, id).show());
      button(slots + 2, Material.SPYGLASS, "preview", List.of(), () -> browse.preview(viewer, crate, null, () -> edit(viewer, id)));
      Browse.pages(this, page, (rewards.size() - 1) / slots, p -> {
        page = p;
        redraw();
      });
      List<Component> help = new ArrayList<>(List.of(line("add.about")));
      problem(crate, help);
      set(slots + 4, Text.item(viewer, new ItemStack(Material.HOPPER), line("add"), help), null);
      button(slots + 6, crate.key(), "get-key", List.of(), () -> {
        if (keys.give(viewer, crate, 1) > 0) {
          say.no(viewer, line("full"));
          return;
        }
        JsonObject after = new JsonObject();
        after.addProperty("crate", id);
        after.addProperty("physical_keys", 1);
        store.journal("crate.key.give", Actor.player(viewer), Actor.player(viewer), "from the crate editor", after.toString());
      });
      button(slots + 7, Material.GRASS_BLOCK, "place", List.of(), () -> {
        viewer.closeInventory();
        blocks.startPlacing(viewer, crate);
      });
      danger(slots + 8, "delete-crate", () -> delete(viewer, id, () -> list(viewer)));
    }

    /** Adds a copy of the clicked item as a reward, as likely as the others are on average, and opens its page. */
    @Override
    void picked(ItemStack item) {
      if (!clicked()) return;
      String keyOf = Keys.crate(item);
      CratesConfig.Reward gives = keyOf == null
          ? CratesConfig.Reward.DEFAULTS.withItems(List.of(Items.write(item)))
          : CratesConfig.Reward.DEFAULTS.withKeys(Map.of(keyOf, item.getAmount()));
      String type = item.getType().getKey().getKey();
      String base = type.length() > 28 ? type.substring(0, 28) : type;
      String[] added = new String[1];
      change(viewer, id, "added " + type, crate -> {
        Map<String, CratesConfig.Reward> rewards = new LinkedHashMap<>(crate.rewards());
        added[0] = base;
        for (int n = 2; rewards.containsKey(added[0]); n++) added[0] = base + "-" + n;
        double weight = rewards.values().stream().mapToDouble(CratesConfig.Reward::weight).average().orElse(100);
        rewards.put(added[0], gives.withWeight(round(weight)).withRarity(tiers().getFirst()));
        return crate.withRewards(rewards);
      }, () -> {
        Crate now = catalog.get(id);
        if (isOpen() && now != null && now.config().rewards().containsKey(added[0])) new RewardPage(viewer, id, added[0]).show();
      });
    }
  }

  private final class SettingsPage extends CrateEdit {

    private String picking = "";

    SettingsPage(Player player, String id) {
      super(player, 5, id, "crate-settings");
    }

    @Override
    void draw(Crate crate) {
      CratesConfig.Crate c = crate.config();
      ask(10, Material.NAME_TAG, "name", c.name(), false, List.of(now(Text.crate(crate))), (x, v) -> v.isBlank() ? x : x.withName(v));
      pick(11, crate.icon(), "icon");
      pick(12, crate.key(), "key-item");
      ask(13, Material.TRIPWIRE_HOOK, "key-name", c.keyName(), false, List.of(now(catalog.keyName(id))), (x, v) -> x.withKey(x.keyItem(), v));
      ask(14, Material.OAK_HANGING_SIGN, "hologram", String.join("\n", c.hologram()), true,
          c.hologram().stream().map(l -> Text.mini(l.replace("{name}", c.name()))).toList(), (x, v) -> x.withHologram(v.lines().toList()));
      Animation next = Animation.values()[(c.animation().ordinal() + 1) % Animation.values().length];
      toggle(15, Material.FIREWORK_ROCKET, "animation", now(line("animation." + c.animation().name().toLowerCase(Locale.ROOT))), x -> x.withAnimation(next));
      ask(16, Material.ARMOR_STAND, "model", c.model(), false, List.of(now(c.model())), (x, v) -> x.withModel(v.strip()));

      toggle(19, Material.TRIAL_KEY, "needs-key", now(c.needsKey()), x -> x.withAccess(!c.needsKey(), x.remote(), x.restricted()));
      toggle(20, Material.ENDER_EYE, "remote", now(c.remote()), x -> x.withAccess(x.needsKey(), !c.remote(), x.restricted()));
      toggle(21, Material.IRON_BARS, "restricted", now(c.restricted() ? RewardsModule.USE + "." + id : ""),
          x -> x.withAccess(x.needsKey(), x.remote(), !c.restricted()));
      ask(22, Material.CLOCK, "cooldown", c.cooldown(), false, List.of(now(c.cooldown())), (x, v) -> x.withCooldown(v));
      ask(23, Material.GOLDEN_APPLE, "guarantee", c.guaranteeAfter() == 0 ? "" : Integer.toString(c.guaranteeAfter()), false,
          List.of(now(c.guaranteeAfter())), (x, v) -> x.withGuarantee(whole(v), tiers().contains(x.guaranteeRarity()) ? x.guaranteeRarity() : tiers().getLast()));
      if (c.guaranteeAfter() > 0) {
        toggle(24, Material.AMETHYST_SHARD, "guarantee-rarity", now(tier(c.guaranteeRarity())), x -> x.withGuarantee(x.guaranteeAfter(), next(c.guaranteeRarity())));
      }
      button(36, Material.OAK_DOOR, "back", List.of(), () -> edit(viewer, id));
    }

    private void ask(int slot, Material icon, String key, String value, boolean multiline, List<Component> lore, Change<CratesConfig.Crate> change) {
      text(slot, icon, key, value, multiline, lore, typed -> change(viewer, id, key + " " + typed, x -> change.apply(x, typed), () -> {
        if (known(viewer, id)) new SettingsPage(viewer, id).show();
      }));
    }

    private void toggle(int slot, Material icon, String key, Component now, UnaryOperator<CratesConfig.Crate> change) {
      button(slot, icon, key, List.of(now), () -> change(viewer, id, "changed " + key, change, this::changed));
    }

    private void pick(int slot, ItemStack icon, String key) {
      button(slot, icon, key, picking.equals(key) ? List.of(line("pick")) : List.of(), () -> {
        picking = picking.equals(key) ? "" : key;
        redraw();
      });
    }

    @Override
    void picked(ItemStack item) {
      if (picking.isEmpty() || !clicked()) return;
      boolean icon = picking.equals("icon");
      String text = Items.write(item.asOne());
      picking = "";
      change(viewer, id, icon ? "changed icon" : "changed key-item", x -> icon ? x.withIcon(text) : x.withKey(text, x.keyName()), this::changed);
    }
  }

  /** A change made from what an admin typed. It throws {@link IllegalArgumentException} with the reason when that makes no sense. */
  private interface Change<T> {
    T apply(T old, String typed);
  }

  private final class RewardPage extends CrateEdit {

    private static final int FIRST_ITEM = 27;

    private final String reward;
    private boolean picking;

    RewardPage(Player player, String crate, String reward) {
      super(player, 6, crate, "reward");
      this.reward = reward;
    }

    @Override
    void draw(Crate crate) {
      Reward shown = crate.rewards().stream().filter(r -> r.id().equals(reward)).findFirst().orElse(null);
      if (shown == null) {
        scheduler.runFor(viewer, () -> edit(viewer, id));
        return;
      }
      CratesConfig.Reward r = shown.config();
      String chance = Odds.percent(Odds.of(crate.rewards()).chance(shown));
      List<Component> about = new ArrayList<>(List.of(Component.empty(),
          Component.translatable("w-rewards.menu.chance", Argument.string("chance", chance)),
          Component.translatable("w-rewards.menu.rarity", Argument.component("rarity", Text.mini(shown.rarity().name())))));
      problem(crate, about);
      set(4, Text.item(viewer, shown.icon(), Text.reward(catalog, shown), about), null);

      toggle(9, Material.REDSTONE, "half", now(chance), x -> x.withWeight(round(x.weight() / 2)));
      text(10, Material.TARGET, "chance", chance, false, List.of(now(chance)), typed ->
          change(viewer, id, reward + ": chance " + typed, x -> {
            double others = x.rewards().entrySet().stream().filter(e -> !e.getKey().equals(reward)).mapToDouble(e -> e.getValue().weight()).sum();
            return with(x, y -> y.withWeight(weight(number(typed), others)));
          }, this::again));
      toggle(11, Material.GLOWSTONE_DUST, "double", now(chance), x -> x.withWeight(round(x.weight() * 2)));
      String weight = BigDecimal.valueOf(r.weight()).stripTrailingZeros().toPlainString();
      ask(12, Material.ANVIL, "weight", weight, false, List.of(now(weight)), (x, v) -> x.withWeight(number(v)));
      String next = next(r.rarity());
      button(13, Items.parse(shown.rarity().glass()), "rarity", List.of(now(tier(r.rarity()))),
          () -> change(viewer, id, reward + ": rarity " + next, x -> with(x, y -> y.withRarity(next)), this::changed));
      ask(14, Material.REPEATER, "limit", r.limit() == 0 ? "" : Integer.toString(r.limit()), false, List.of(now(r.limit())), (x, v) -> x.withLimit(whole(v)));
      ask(15, Material.NAME_TAG, "reward-name", r.name(), false, List.of(now(Text.reward(catalog, shown))), (x, v) -> x.withLook(v, x.icon()));
      button(16, shown.icon(), "reward-icon", picking ? List.of(line("pick"), line("pick-none")) : List.of(), () -> {
        picking = !picking;
        if (!picking && !r.icon().isBlank()) {
          change(viewer, id, reward + ": no icon", x -> with(x, y -> y.withLook(y.name(), "")), this::changed);
        } else {
          redraw();
        }
      });

      ask(20, Material.GOLD_INGOT, "money", r.money(), false, List.of(now(r.money().isBlank() ? "" : Text.money(r.money()))), (x, v) -> x.withMoney(v));
      List<String> keyLines = r.keys().entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList();
      ask(22, Material.TRIAL_KEY, "keys", String.join("\n", keyLines), true, keyLines.isEmpty() ? List.of(now("")) : keyLines.stream().map(Editor::now).toList(),
          (x, v) -> x.withKeys(keys(v)));
      ask(24, Material.COMMAND_BLOCK, "commands", String.join("\n", r.commands()), true,
          r.commands().isEmpty() ? List.of(now("")) : r.commands().stream().map(Editor::now).toList(), (x, v) -> x.withCommands(commands(v)));

      for (int i = 0; i < MAX_ITEMS; i++) {
        if (i < r.items().size()) {
          item(i, r.items().get(i));
        } else {
          set(FIRST_ITEM + i, Text.item(viewer, new ItemStack(Material.WHITE_STAINED_GLASS_PANE), line("add-item"), List.of(line("add-item.about"))), null);
        }
      }
      button(45, Material.OAK_DOOR, "back", List.of(), () -> edit(viewer, id));
      danger(53, "delete-reward", () -> change(viewer, id, "deleted reward " + reward, x -> {
        Map<String, CratesConfig.Reward> rewards = new LinkedHashMap<>(x.rewards());
        rewards.remove(reward);
        return x.withRewards(rewards);
      }, () -> edit(viewer, id)));
    }

    /** An item of the reward. A click takes it out. */
    private void item(int index, String text) {
      ItemStack item;
      try {
        item = Items.parse(text);
      } catch (IllegalArgumentException e) {
        item = new ItemStack(Material.BARRIER);
      }
      int amount = item.getAmount();
      Component name = Component.translatable("w-rewards.reward.item", Argument.numeric("count", amount), Argument.component("item", Paper.itemName.apply(item)));
      item.setAmount(Math.min(amount, item.getMaxStackSize()));
      set(FIRST_ITEM + index, Text.item(viewer, item, name, List.of(Component.empty(), line("remove-item"))),
          () -> change(viewer, id, reward + ": removed " + name(text), x -> with(x, y -> {
            List<String> items = new ArrayList<>(y.items());
            if (index < items.size() && items.get(index).equals(text)) items.remove(index);
            return y.withItems(items);
          }), this::changed));
    }

    /** The item behind base64 text is too long for the journal. */
    private static String name(String item) {
      return item.length() > 60 ? "an item" : item;
    }

    @Override
    void picked(ItemStack item) {
      if (!clicked()) return;
      if (picking) {
        picking = false;
        String icon = Items.write(item.asOne());
        change(viewer, id, reward + ": changed icon", x -> with(x, y -> y.withLook(y.name(), icon)), this::changed);
        return;
      }
      String text = Items.write(item);
      change(viewer, id, reward + ": added " + name(text), x -> with(x, y -> {
        if (y.items().size() >= MAX_ITEMS) throw new IllegalArgumentException("a reward holds up to " + MAX_ITEMS + " items");
        List<String> items = new ArrayList<>(y.items());
        items.add(text);
        return y.withItems(items);
      }), this::changed);
    }

    private CratesConfig.Crate with(CratesConfig.Crate crate, UnaryOperator<CratesConfig.Reward> change) {
      Map<String, CratesConfig.Reward> rewards = new LinkedHashMap<>(crate.rewards());
      CratesConfig.Reward old = rewards.get(reward);
      if (old == null) throw new IllegalArgumentException("the reward " + reward + " is gone");
      rewards.put(reward, change.apply(old));
      return crate.withRewards(rewards);
    }

    private void ask(int slot, Material icon, String key, String value, boolean multiline, List<Component> lore, Change<CratesConfig.Reward> change) {
      text(slot, icon, key, value, multiline, lore,
          typed -> change(viewer, id, reward + ": " + key + " " + typed, x -> with(x, y -> change.apply(y, typed)), this::again));
    }

    private void toggle(int slot, Material icon, String key, Component now, UnaryOperator<CratesConfig.Reward> change) {
      button(slot, icon, key, List.of(now), () -> change(viewer, id, reward + ": " + key, x -> with(x, change), this::changed));
    }

    private void again() {
      if (known(viewer, id)) new RewardPage(viewer, id, reward).show();
    }
  }
}
