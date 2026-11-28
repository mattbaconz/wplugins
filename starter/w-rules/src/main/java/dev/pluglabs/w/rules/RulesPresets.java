package dev.pluglabs.w.rules;

import dev.pluglabs.w.rules.RulesConfig.Bans;
import dev.pluglabs.w.rules.RulesConfig.Caps;
import dev.pluglabs.w.rules.RulesConfig.CombatTag;
import dev.pluglabs.w.rules.RulesConfig.DeathPenalty;
import dev.pluglabs.w.rules.RulesConfig.EliminationMode;
import dev.pluglabs.w.rules.RulesConfig.JoinMessages;
import dev.pluglabs.w.rules.RulesConfig.KeepInventory;
import dev.pluglabs.w.rules.RulesConfig.KeepMode;
import dev.pluglabs.w.rules.RulesConfig.Lifesteal;
import dev.pluglabs.w.rules.RulesConfig.Pvp;
import dev.pluglabs.w.rules.RulesConfig.PvpMode;
import dev.pluglabs.w.rules.RulesConfig.SpawnProtection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Curated one-command server archetype presets for {@code /rules preset <name>}. */
public final class RulesPresets {
  private static final List<String> DEFAULT_BLOCKED = List.of(
      "spawn", "home", "homes", "tpa", "tpahere", "tpaccept", "warp", "warps", "rtp", "back");

  private static final Map<String, RulesConfig> PRESETS = Map.of(
      "cozy", new RulesConfig(
          new Pvp(PvpMode.CHOICE, false, 30),
          new KeepInventory(KeepMode.ITEMS),
          new DeathPenalty(0, "0"),
          new CombatTag(false, 15, false, false, false, false, DEFAULT_BLOCKED, false, true),
          new Lifesteal(false, 10, 1, 20, 1, false, EliminationMode.SPECTATOR, true),
          new Bans(false, true, true, false, false, false, false),
          new Caps(80, 16),
          new JoinMessages(true, "<green>+</green> <white><player></white>",
              "<gold>Welcome <white><player></white> to our Cozy SMP!</gold>",
              "<red>-</red> <gray><player></gray>"),
          new SpawnProtection(24)),
      "economy-smp", new RulesConfig(
          new Pvp(PvpMode.ON, true, 30),
          new KeepInventory(KeepMode.EQUIPMENT),
          new DeathPenalty(5, "250"),
          new CombatTag(true, 15, true, false, false, false, DEFAULT_BLOCKED, false, true),
          new Lifesteal(false, 10, 1, 20, 1, false, EliminationMode.SPECTATOR, true),
          new Bans(false, true, true, false, false, false, false),
          new Caps(60, 12),
          new JoinMessages(true, "<green>+</green> <white><player></white>",
              "<gold>Welcome <white><player></white>!</gold>",
              "<red>-</red> <gray><player></gray>"),
          new SpawnProtection(16)),
      "lifesteal", new RulesConfig(
          new Pvp(PvpMode.ON, true, 30),
          new KeepInventory(KeepMode.VANILLA),
          new DeathPenalty(0, "0"),
          new CombatTag(true, 20, true, true, true, true, DEFAULT_BLOCKED, false, true),
          new Lifesteal(true, 10, 0, 20, 1, false, EliminationMode.SPECTATOR, true),
          new Bans(true, true, true, false, false, false, false),
          new Caps(50, 10),
          new JoinMessages(true, "<green>+</green> <white><player></white>",
              "<red>Welcome <white><player></white> to Lifesteal SMP — guard your hearts!</red>",
              "<red>-</red> <gray><player></gray>"),
          new SpawnProtection(16)));

  private RulesPresets() {}

  public static Optional<RulesConfig> get(String name) {
    return name == null ? Optional.empty() : Optional.ofNullable(PRESETS.get(name.toLowerCase(Locale.ROOT)));
  }

  public static List<String> names() {
    return List.of("cozy", "economy-smp", "lifesteal");
  }
}
