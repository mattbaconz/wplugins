package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.config.Doc;
import dev.pluglabs.w.api.config.Range;

/** Rewards settings. The crates themselves are in {@code crates.yml} beside this file. */
public record RewardsConfig(
    @Doc("Settings for every crate. The crates themselves are in crates.yml, or use /crates edit in game.") Crates crates,
    @Doc("""
        The resource pack with the 3D crates and keys. A copy is in WPlugins-pack.zip beside this file, to
        merge into a pack your server already sends.""") Pack pack) {

  public record Crates(
      @Doc("How fast opening animations run. 2 is twice as fast.") @Range(min = 0.25, max = 5) double animationSpeed,
      @Doc("How many keys one sneak + right-click, or /crates open <crate> all, uses at most. 1 turns opening many at once off.")
          @Range(min = 1, max = 256) int massOpen,
      @Doc("How hard a player without a key is pushed back from a placed crate. 0 for not at all.")
          @Range(min = 0, max = 2) double knockback,
      @Doc("The item that fills empty menu slots.") String menuFiller) {

    public Crates {
      Items.check(menuFiller);
    }
  }

  public record Pack(
      @Doc("Sends the pack to players when they join. Turn it off when your own pack has the crate models in it.") boolean send,
      @Doc("Kicks players who turn the pack down.") boolean required,
      @Doc("Where players download it from. Leave it empty for the copy on GitHub that matches this version.") String url) {

    public Pack {
      if (!url.isBlank() && !url.startsWith("https://") && !url.startsWith("http://")) {
        throw new IllegalArgumentException("url must be a web address starting with https://, got \"" + url + "\"");
      }
    }
  }

  public static final RewardsConfig DEFAULTS = new RewardsConfig(new Crates(1, 64, 0.6, "minecraft:gray_stained_glass_pane"),
      new Pack(true, false, ""));
}
