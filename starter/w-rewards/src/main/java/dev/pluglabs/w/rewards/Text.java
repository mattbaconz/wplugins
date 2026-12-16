package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.EconomyService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Names and lore: owner text in MiniMessage, W's own text in the viewer's language. */
final class Text {

  private Text() {}

  static Component mini(String text) {
    return MiniMessage.miniMessage().deserialize(text);
  }

  /** {@code message} in the viewer's language, for items and dialogs, which the server can't translate later. */
  static Component render(Player viewer, Component message) {
    return render(viewer.locale(), message);
  }

  static Component render(Locale locale, Component message) {
    return GlobalTranslator.render(message, locale);
  }

  /** A copy of {@code icon} renamed to {@code name} with {@code lore} under its own lines, in the viewer's language. */
  static ItemStack item(Player viewer, ItemStack icon, Component name, List<Component> lore) {
    ItemStack item = icon.clone();
    ItemMeta meta = item.getItemMeta();
    if (meta == null) return item;
    if (name != null) meta.displayName(plain(render(viewer, name)));
    List<Component> lines = new ArrayList<>();
    if (meta.lore() != null) lines.addAll(meta.lore());
    for (Component line : lore) lines.add(plain(render(viewer, line)));
    meta.lore(lines);
    item.setItemMeta(meta);
    return item;
  }

  /** {@code item} with no tooltip, for slots that are only background. */
  static ItemStack blank(ItemStack item) {
    ItemStack blank = item.asOne();
    ItemMeta meta = blank.getItemMeta();
    if (meta == null) return blank;
    meta.setHideTooltip(true);
    blank.setItemMeta(meta);
    return blank;
  }

  /** Not in italics, which is how Minecraft shows renamed items otherwise. */
  static Component plain(Component c) {
    return c.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
  }

  static Component crate(Crate crate) {
    return mini(crate.config().name());
  }

  /** What a reward is called: the owner's name for it, else what is in it. */
  static Component reward(Catalog catalog, Reward reward) {
    CratesConfig.Reward config = reward.config();
    if (!config.name().isBlank()) return mini(config.name());
    List<Component> parts = contents(catalog, reward.items(), config.money().isBlank() ? "" : money(config.money()), config.keys());
    if (parts.isEmpty()) return Component.translatable("w-rewards.reward.other");
    return parts.size() == 1
        ? parts.getFirst()
        : Component.translatable("w-rewards.reward.more", Argument.component("first", parts.getFirst()), Argument.numeric("count", parts.size() - 1));
  }

  /** Everything here that has a name, one entry each. */
  static List<Component> contents(Catalog catalog, List<ItemStack> items, String money, Map<String, Integer> keys) {
    List<Component> parts = new ArrayList<>();
    for (ItemStack item : items) {
      parts.add(Component.translatable("w-rewards.reward.item", Argument.numeric("count", item.getAmount()),
          Argument.component("item", Paper.itemName.apply(item))));
    }
    if (!money.isBlank()) {
      parts.add(Component.translatable("w-rewards.reward.money", Argument.string("amount", money)));
    }
    for (Map.Entry<String, Integer> key : keys.entrySet()) {
      parts.add(Component.translatable("w-rewards.reward.key", Argument.numeric("count", key.getValue()),
          Argument.component("key", catalog.keyName(key.getKey()))));
    }
    return parts;
  }

  static String money(String amount) {
    EconomyService economy = economy();
    if (economy == null) return amount;
    var minor = economy.currency().parse(amount);
    return minor.isPresent() ? economy.currency().format(minor.getAsLong()) : amount;
  }

  static EconomyService economy() {
    return Bukkit.getServicesManager().load(EconomyService.class);
  }
}
