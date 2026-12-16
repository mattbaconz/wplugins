package dev.pluglabs.w.rewards;

import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Items as config text: {@code minecraft:diamond 3}, {@code minecraft:diamond_sword[enchantments={sharpness:5}]}
 * in Minecraft's own item syntax, or {@code base64:...} for an item saved from the game. The editor
 * writes base64 for anything with a name, enchantments or other data, because those bytes carry the
 * Minecraft version they came from and are upgraded with the server; component text is not.
 */
final class Items {

  private static final String BYTES = "base64:";
  private static final Pattern TEXT = Pattern.compile("([a-z0-9_.:-]+)(\\[.*])?(?:\\s+(\\d{1,4}))?", Pattern.DOTALL);
  static final int MAX_AMOUNT = 2304;

  private Items() {}

  /** Rejects text that can't be an item, with a message for the owner. */
  static void check(String text) {
    if (text.startsWith(BYTES)) {
      try {
        Base64.getDecoder().decode(text.substring(BYTES.length()));
      } catch (IllegalArgumentException e) {
        throw new IllegalArgumentException("an item's base64 text is cut off or has been changed; add the item again in game");
      }
      return;
    }
    Matcher m = match(text);
    Material type = Material.matchMaterial(m.group(1));
    if (type == null || type.isAir() || !type.isItem()) {
      throw new IllegalArgumentException("\"" + m.group(1) + "\" is not an item; use one like minecraft:diamond");
    }
    int amount = amount(m);
    if (amount < 1 || amount > MAX_AMOUNT) {
      throw new IllegalArgumentException("\"" + text + "\" needs an amount between 1 and " + MAX_AMOUNT);
    }
  }

  /** The item {@code text} describes. Throws {@link IllegalArgumentException} when it can't be read. */
  static ItemStack parse(String text) {
    check(text);
    if (text.startsWith(BYTES)) {
      try {
        return ItemStack.deserializeBytes(Base64.getDecoder().decode(text.substring(BYTES.length())));
      } catch (RuntimeException e) {
        throw new IllegalArgumentException("an item's base64 text can't be read: " + e.getMessage());
      }
    }
    Matcher m = match(text);
    if (m.group(2) == null) {
      return new ItemStack(Material.matchMaterial(m.group(1)), amount(m));
    }
    ItemStack item = Bukkit.getItemFactory().createItemStack(m.group(1) + m.group(2));
    item.setAmount(amount(m));
    return item;
  }

  static String write(ItemStack item) {
    if (item.hasItemMeta()) {
      return BYTES + Base64.getEncoder().encodeToString(item.serializeAsBytes());
    }
    return item.getType().getKey() + (item.getAmount() == 1 ? "" : " " + item.getAmount());
  }

  private static Matcher match(String text) {
    Matcher m = TEXT.matcher(text.trim());
    if (!m.matches()) {
      throw new IllegalArgumentException("\"" + text + "\" is not an item; write it like minecraft:diamond 3");
    }
    return m;
  }

  private static int amount(Matcher m) {
    return m.group(3) == null ? 1 : Integer.parseInt(m.group(3));
  }
}
