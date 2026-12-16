package dev.pluglabs.w.rewards;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * The rewards one player can win from a crate right now, with their weights. The preview shows
 * {@link #chance} and an open calls {@link #roll} on the same object, so the odds players see are the
 * odds they get, limits and guarantees included.
 */
record Odds(List<Reward> rewards, double total) {

  static Odds of(List<Reward> rewards) {
    double total = 0;
    for (Reward r : rewards) total += r.weight();
    return new Odds(List.copyOf(rewards), total);
  }

  boolean isEmpty() {
    return rewards.isEmpty();
  }

  /** The chance of {@code reward}, from 0 to 1. */
  double chance(Reward reward) {
    return rewards.contains(reward) ? reward.weight() / total : 0;
  }

  Reward roll(RandomGenerator random) {
    double at = random.nextDouble() * total;
    for (Reward r : rewards) {
      at -= r.weight();
      if (at < 0) return r;
    }
    return rewards.getLast(); // only when rounding leaves a sliver at the very end
  }

  /** {@code 0.025} as {@code 2.5%}. Small chances keep two digits that matter, so nothing shows as 0%. */
  static String percent(double chance) {
    if (chance >= 1) return "100%";
    if (chance <= 0) return "0%";
    BigDecimal percent = BigDecimal.valueOf(chance * 100);
    BigDecimal shown = percent.compareTo(BigDecimal.ONE) >= 0
        ? percent.setScale(2, RoundingMode.HALF_UP)
        : percent.round(new MathContext(2, RoundingMode.HALF_UP));
    if (shown.compareTo(BigDecimal.valueOf(100)) >= 0) return "99.99%";
    return shown.stripTrailingZeros().toPlainString() + "%";
  }
}
