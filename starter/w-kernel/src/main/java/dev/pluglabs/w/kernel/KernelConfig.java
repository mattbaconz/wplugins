package dev.pluglabs.w.kernel;

import dev.pluglabs.w.api.config.Doc;
import dev.pluglabs.w.api.config.Privileged;
import dev.pluglabs.w.api.config.Range;

/** {@code plugins/w-kernel/config.yml}. */
public record KernelConfig(
    @Doc("""
        Catches plugins that block a tick thread or touch the world from the wrong region.
        off: never check. warn: log each problem once, with a stack trace.
        fail: throw an error, for test servers and CI.""")
    @Privileged(reason = "Debug guard controls runtime safety checks and can only be edited on disk.")
        DebugGuard.Mode debugGuard,
    @Doc("The event journal in w.db: who did what, when and why, for audits.")
        JournalSettings journal) {

  public static final KernelConfig DEFAULTS = new KernelConfig(DebugGuard.Mode.OFF, new JournalSettings(90));

  public record JournalSettings(
      @Doc("""
          Days to keep events. Older ones are deleted once a day; 0 keeps them forever.
          Player events are personal data, so keep them only as long as you need them.""")
          @Range(min = 0, max = 36500)
          int keepDays) {}
}
