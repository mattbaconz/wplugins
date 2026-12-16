package dev.pluglabs.w.rewards;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** One player's keys, crate history and undelivered opens. Lock the object for every read and write. */
final class PlayerData {

  /** What a player has done with one crate. */
  static final class Opens {
    int count;
    /** Opens since the last win of the guaranteed tier. */
    int misses;
    long lastAt;
    final Map<String, Integer> wins = new HashMap<>();

    Opens copy() {
      Opens copy = new Opens();
      copy.count = count;
      copy.misses = misses;
      copy.lastAt = lastAt;
      copy.wins.putAll(wins);
      return copy;
    }

    void add(Crate crate, Reward won) {
      count++;
      misses = crate.guarantees() && won.rank() < crate.guaranteeRank() ? misses + 1 : 0;
      wins.merge(won.id(), 1, Integer::sum);
    }
  }

  final Map<String, Integer> keys = new HashMap<>();
  final Map<String, Opens> crates = new HashMap<>();
  /** Opens whose rewards aren't confirmed in the player's saved inventory yet, oldest first. */
  final Map<String, Grant> grants = new LinkedHashMap<>();

  int keys(String crate) {
    return keys.getOrDefault(crate, 0);
  }

  /** Adds {@code amount}, which may be negative. */
  void addKeys(String crate, int amount) {
    if (keys.merge(crate, amount, Integer::sum) == 0) keys.remove(crate);
  }

  Opens opens(String crate) {
    return crates.computeIfAbsent(crate, k -> new Opens());
  }
}
