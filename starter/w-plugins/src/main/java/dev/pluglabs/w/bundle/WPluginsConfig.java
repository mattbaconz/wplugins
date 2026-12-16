package dev.pluglabs.w.bundle;

import dev.pluglabs.w.api.config.Doc;
import dev.pluglabs.w.api.config.Privileged;
import dev.pluglabs.w.kernel.DebugGuard;
import dev.pluglabs.w.kernel.KernelConfig.JournalSettings;

/** {@code plugins/WPlugins/config.yml}: core settings plus one toggle per bundled module. */
public record WPluginsConfig(
    @Doc("""
        Catches plugins that block a tick thread or touch the world from the wrong region.
        off: never check. warn: log each problem once, with a stack trace.
        fail: throw an error, for test servers and CI.""")
    @Privileged(reason = "Debug guard controls runtime safety checks and can only be edited on disk.")
        DebugGuard.Mode debugGuard,
    @Doc("The event journal in w.db: who did what, when and why, for audits.")
        JournalSettings journal,
    @Doc("Turn bundled modules on or off. Changing these takes effect on the next server restart.")
    @Privileged(reason = "Enabling or disabling loaded modules requires editing config.yml directly and restarting.")
        Modules modules) {

  public static final WPluginsConfig DEFAULTS = new WPluginsConfig(
      DebugGuard.Mode.OFF, new JournalSettings(90), new Modules(true, true, true, true, true));

  public record Modules(
      @Doc("W Economy: double-entry ledger, Vault/VaultUnlocked provider, /bal, /pay, /baltop, /eco.")
          boolean economy,
      @Doc("W Claims: golden-shovel land claims, trust groups, subclaims, web map markers, Bedrock Dialog UI.")
          boolean claims,
      @Doc("W Rules: PvP modes, combat tag, Lifesteal, item/dimension bans, farm caps, death penalties.")
          boolean rules,
      @Doc("W Essentials: Folia-native homes, warps, spawn, TPA, RTP, /back, Dialog UI, EssentialsX importer.")
          boolean essentials,
      @Doc("W Rewards: crates with virtual and physical keys, real odds, and an in-game editor.")
          boolean rewards) {}

  /** These settings with W Rewards off, for servers that were here before it. */
  WPluginsConfig withoutRewards() {
    return new WPluginsConfig(debugGuard, journal,
        new Modules(modules.economy(), modules.claims(), modules.rules(), modules.essentials(), false));
  }
}
