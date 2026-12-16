package dev.pluglabs.w.rewards;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

/**
 * Notes on a player about their {@link Grant}s: which physical keys were taken and how many items
 * were handed over. They are stored with the player's inventory, in the same file and the same
 * save, so after a crash they say what that inventory holds.
 */
final class Marks {

  private static final NamespacedKey KEY = new NamespacedKey(RewardsModule.MODULE_NAME, "grants");

  /**
   * @param keys physical keys taken for it, or 0 once its items are handed over
   * @param given how many single items were handed over
   */
  record Mark(String crate, int keys, int given) {}

  private Marks() {}

  static Map<String, Mark> read(Player player) {
    Map<String, Mark> out = new LinkedHashMap<>();
    String text = player.getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
    if (text == null || text.isEmpty()) return out;
    for (String entry : text.split(";")) {
      String[] part = entry.split(",");
      out.put(part[0], new Mark(part[1], Integer.parseInt(part[2]), Integer.parseInt(part[3])));
    }
    return out;
  }

  static void write(Player player, Map<String, Mark> marks) {
    if (marks.isEmpty()) {
      player.getPersistentDataContainer().remove(KEY);
      return;
    }
    StringBuilder text = new StringBuilder();
    marks.forEach((id, m) -> text.append(text.isEmpty() ? "" : ";")
        .append(id).append(',').append(m.crate()).append(',').append(m.keys()).append(',').append(m.given()));
    player.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, text.toString());
  }
}
