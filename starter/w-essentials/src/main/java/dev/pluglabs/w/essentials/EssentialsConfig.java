package dev.pluglabs.w.essentials;

import dev.pluglabs.w.api.config.Doc;
import dev.pluglabs.w.api.config.Range;

/** {@code plugins/w-essentials/config.yml} (or {@code plugins/WPlugins/essentials/config.yml}). */
public record EssentialsConfig(
    @Doc("Player homes (/home, /sethome, /delhome, /homes).") Homes homes,
    @Doc("Server warps (/warp, /setwarp, /delwarp, /warps).") Warps warps,
    @Doc("Server spawn (/spawn, /setspawn).") Spawn spawn,
    @Doc("Player-to-player teleport requests (/tpa, /tpahere, /tpaccept, /tpdeny, /tptoggle).") Tpa tpa,
    @Doc("Folia-safe async random teleport (/rtp).") Rtp rtp,
    @Doc("Return to previous location or death point (/back).") Back back,
    @Doc("Optional clean MiniMessage chat format (disabled by default so dedicated chat plugins stay untouched).")
    Chat chat,
    @Doc("Private messages (/msg, /r), /ignore and staff /socialspy.") Messaging messaging,
    @Doc("Nicknames (/nick). Colours and gradients need w.essentials.nick.color.") Nick nick,
    @Doc("Kits saved in game with /createkit, claimed with /kit, plus the first-join starter kit.") Kits kits,
    @Doc("AFK status (/afk), auto-AFK and the optional AFK kick.") Afk afk,
    @Doc("Staff tools: /fly, /heal, /feed, /gm, /vanish, /invsee, /mute, /kick, /ban, /tempban, /unban. Every action goes to the journal.")
    Staff staff) {

  public static final EssentialsConfig DEFAULTS = new EssentialsConfig(
      new Homes(true, 3, 0, 5),
      new Warps(true, 0, 3),
      new Spawn(true, true, false, 0, 3),
      new Tpa(true, 60, 0, 5),
      new Rtp(true, 200, 3000, 0, 120, 24),
      new Back(true, true, 0, 10),
      new Chat(false, "<white><player></white><gray>:</gray> <message>"),
      new Messaging(true),
      new Nick(true, 16, true),
      new Kits(true, "starter"),
      new Afk(true, 300, 0, true),
      new Staff(true));

  public record Homes(
      @Doc("Enable player homes.") boolean enabled,
      @Doc("Default max homes per player (override per-rank with w.essentials.homes.<n>).")
      @Range(min = 1, max = 100) int defaultMax,
      @Doc("Stand-still warmup seconds before teleporting (0 = instant; cancels on movement or damage).")
      @Range(min = 0, max = 30) int warmupSeconds,
      @Doc("Cooldown between /home teleports in seconds.")
      @Range(min = 0, max = 3600) int cooldownSeconds) {}

  public record Warps(
      @Doc("Enable server warps.") boolean enabled,
      @Doc("Stand-still warmup seconds before teleporting (0 = instant).")
      @Range(min = 0, max = 30) int warmupSeconds,
      @Doc("Cooldown between /warp teleports in seconds.")
      @Range(min = 0, max = 3600) int cooldownSeconds) {}

  public record Spawn(
      @Doc("Enable /spawn and /setspawn.") boolean enabled,
      @Doc("Send brand-new players to the configured spawn on first join.") boolean teleportOnFirstJoin,
      @Doc("Send players without a bed/respawn anchor to the configured spawn on respawn.") boolean teleportOnRespawn,
      @Doc("Stand-still warmup seconds before teleporting (0 = instant).")
      @Range(min = 0, max = 30) int warmupSeconds,
      @Doc("Cooldown between /spawn teleports in seconds.")
      @Range(min = 0, max = 3600) int cooldownSeconds) {}

  public record Tpa(
      @Doc("Enable /tpa and /tpahere.") boolean enabled,
      @Doc("Seconds before an unanswered teleport request expires.")
      @Range(min = 5, max = 600) int expireSeconds,
      @Doc("Stand-still warmup seconds after accept before teleporting (0 = instant).")
      @Range(min = 0, max = 30) int warmupSeconds,
      @Doc("Cooldown between sending teleport requests in seconds.")
      @Range(min = 0, max = 600) int cooldownSeconds) {}

  public record Rtp(
      @Doc("Enable Folia-safe async /rtp.") boolean enabled,
      @Doc("Minimum distance from world center/spawn in blocks.")
      @Range(min = 0, max = 100_000) int minRadius,
      @Doc("Maximum distance from world center/spawn in blocks.")
      @Range(min = 50, max = 250_000) int maxRadius,
      @Doc("Stand-still warmup seconds before teleporting (0 = instant).")
      @Range(min = 0, max = 30) int warmupSeconds,
      @Doc("Cooldown between /rtp uses in seconds (only charged on successful teleport).")
      @Range(min = 0, max = 86_400) int cooldownSeconds,
      @Doc("Max async chunk attempts before giving up.")
      @Range(min = 1, max = 64) int maxAttempts) {

    public Rtp {
      if (minRadius >= maxRadius) {
        throw new IllegalArgumentException("rtp min-radius (" + minRadius + ") must be less than max-radius (" + maxRadius + ")");
      }
    }
  }

  public record Back(
      @Doc("Enable /back.") boolean enabled,
      @Doc("Remember the player's death location for /back.") boolean saveOnDeath,
      @Doc("Stand-still warmup seconds before teleporting (0 = instant).")
      @Range(min = 0, max = 30) int warmupSeconds,
      @Doc("Cooldown between /back uses in seconds.")
      @Range(min = 0, max = 3600) int cooldownSeconds) {}

  public record Chat(
      @Doc("Format chat using the MiniMessage template below. Off by default.") boolean enabled,
      @Doc("Chat template (<player> and <message> tags).") String format) {}

  public record Messaging(
      @Doc("Enable /msg, /r, /ignore and /socialspy.") boolean enabled) {}

  public record Nick(
      @Doc("Enable /nick.") boolean enabled,
      @Doc("Longest nickname in visible characters (colour tags don't count).")
      @Range(min = 3, max = 32) int maxLength,
      @Doc("Show nicknames in the tab list too.") boolean tabList) {}

  public record Kits(
      @Doc("Enable /kit.") boolean enabled,
      @Doc("Kit given to brand-new players on their first join. Create it with /createkit starter. Blank = none.")
      String starterKit) {}

  public record Afk(
      @Doc("Enable /afk and AFK status.") boolean enabled,
      @Doc("Seconds without moving, chatting or running a command before a player is marked AFK (0 = only /afk).")
      @Range(min = 0, max = 86_400) int autoAfkSeconds,
      @Doc("Kick players who stay AFK this many seconds (0 = never). w.essentials.afk.kick-exempt skips it.")
      @Range(min = 0, max = 86_400) int kickAfterSeconds,
      @Doc("Tell the server when someone goes AFK or comes back.") boolean broadcast) {}

  public record Staff(
      @Doc("Enable the staff commands.") boolean enabled) {}
}
