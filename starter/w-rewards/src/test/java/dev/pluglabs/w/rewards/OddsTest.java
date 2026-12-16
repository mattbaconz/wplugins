package dev.pluglabs.w.rewards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.ConfigService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;

class OddsTest {

  @BeforeEach
  void start() {
    MockBukkit.mock();
  }

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  private static Crate crate(CratesConfig config, String id) {
    ConfigService.Config<CratesConfig> fixed = () -> config;
    return new Catalog(fixed, Logger.getAnonymousLogger()).get(id);
  }

  /** Chi-squared of {@code rolls} opens against the chances the preview shows. */
  private static double chiSquared(Crate crate, int rolls) {
    Odds odds = crate.odds(new PlayerData.Opens(), true);
    Map<Reward, Integer> won = new HashMap<>();
    Random random = new Random(20261216);
    for (int i = 0; i < rolls; i++) won.merge(odds.roll(random), 1, Integer::sum);
    double sum = 0;
    for (Reward reward : crate.rewards()) {
      double expected = odds.chance(reward) * rolls;
      double off = won.getOrDefault(reward, 0) - expected;
      sum += off * off / expected;
    }
    return sum;
  }

  @Test
  void aMillionRollsMatchTheChancesShown() {
    for (String id : List.of("vote", "treasure")) {
      Crate crate = crate(CratesConfig.DEFAULTS, id);
      assertEquals(8, crate.rewards().size());
      double shown = crate.rewards().stream().mapToDouble(r -> crate.odds(new PlayerData.Opens(), true).chance(r)).sum();
      assertEquals(1, shown, 1e-9);
      // 8 rewards are 7 degrees of freedom: fair rolls stay under 24.3 in 999 of 1000 runs.
      double chi = chiSquared(crate, 1_000_000);
      assertTrue(chi < 24.3, id + " rolled off its odds: " + chi);
    }
  }

  @Test
  void theGuaranteeComesByItsCountAndOnlyThen() {
    Crate crate = crate(CratesConfig.DEFAULTS, "treasure");
    PlayerData.Opens opens = new PlayerData.Opens();
    Random random = new Random(7);
    int dry = 0;
    int forced = 0;
    for (int i = 0; i < 100_000; i++) {
      Odds odds = crate.odds(opens, true);
      boolean due = crate.guaranteedIn(opens) == 1;
      assertEquals(due, odds.rewards().stream().allMatch(r -> r.rank() >= crate.guaranteeRank()), "only a due guarantee narrows the odds");
      if (due) forced++;
      Reward won = odds.roll(random);
      opens.add(crate, won);
      opens.wins.clear(); // the limit on the elytra is another test
      dry = won.rank() >= crate.guaranteeRank() ? 0 : dry + 1;
      assertTrue(dry < crate.config().guaranteeAfter(), "a run of " + dry + " without a legendary");
    }
    assertTrue(forced > 100);
  }

  @Test
  void aRewardAtItsLimitLeavesTheOddsAndTheRollAlike() {
    Crate crate = crate(CratesConfig.DEFAULTS, "treasure");
    Reward elytra = crate.rewards().stream().filter(r -> r.id().equals("elytra")).findFirst().orElseThrow();
    PlayerData.Opens opens = new PlayerData.Opens();
    assertEquals(0.015, crate.odds(opens, true).chance(elytra), 1e-9);
    opens.add(crate, elytra);
    Odds after = crate.odds(opens, true);
    assertEquals(0, after.chance(elytra));
    assertEquals(1, after.rewards().stream().mapToDouble(after::chance).sum(), 1e-9);
    Random random = new Random(3);
    for (int i = 0; i < 100_000; i++) assertTrue(after.roll(random) != elytra);
  }

  @Test
  void percentagesKeepTheDigitsThatMatter() {
    assertEquals("25%", Odds.percent(0.25));
    assertEquals("33.33%", Odds.percent(1 / 3.0));
    assertEquals("2.5%", Odds.percent(0.025));
    assertEquals("0.0012%", Odds.percent(0.000012));
    assertEquals("99.99%", Odds.percent(0.999999));
    assertEquals("100%", Odds.percent(1));
    assertEquals("0%", Odds.percent(0));
  }

  @Test
  void theWeightForAChanceGivesThatChance() {
    for (double percent : new double[] {0.01, 0.25, 5, 50, 99}) {
      double weight = Editor.weight(percent, 900);
      assertEquals(percent, weight / (weight + 900) * 100, percent / 10_000);
    }
    for (double bad : new double[] {0, -1, 100, 250, Double.NaN}) {
      assertThrows(IllegalArgumentException.class, () -> Editor.weight(bad, 900));
    }
    assertThrows(IllegalArgumentException.class, () -> Editor.weight(5, 0), "the only reward is always won");
  }

  @Test
  void weightsThatCantWorkAreRejected() {
    for (double bad : new double[] {0, -1, -0.0001, Double.NaN, Double.POSITIVE_INFINITY, 1e9}) {
      assertThrows(IllegalArgumentException.class, () -> CratesConfig.Reward.of(bad, "common", "minecraft:stick"), "weight " + bad);
    }
  }
}
