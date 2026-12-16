package dev.pluglabs.w.kernel.text;

import dev.pluglabs.w.api.config.Doc;
import dev.pluglabs.w.api.config.Range;
import java.util.LinkedHashMap;
import java.util.Map;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.key.InvalidKeyException;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;

/**
 * {@code theme.yml}: the colours, prefix and sounds of every W message. The lang files use theme
 * tags such as {@code <prefix>}, {@code <brand>} and {@code <muted>}, which {@link #expand} turns
 * into MiniMessage when the messages load.
 */
public record ThemeConfig(
    @Doc("""
        Colours as #rrggbb or a Minecraft colour name. The lang files use them as tags:
        <text> body text, <muted> hints and labels, <value> amounts, names and numbers,
        <good> success, <bad> errors and refusals, <warn> warnings and countdowns.""")
        String text,
    String muted,
    String value,
    String good,
    String bad,
    String warn,
    @Doc("""
        Starts every chat message whose lang line begins with <prefix>. {module} is the module's
        name below and <brand> its gradient. Write "" for no prefix.""")
        String prefix,
    @Doc("""
        Each module's name in the prefix and the two colours of its <brand> gradient.
        Modules not listed use w-kernel's.""")
        Map<String, ModuleStyle> modules,
    @Doc("""
        Feedback sounds: a Minecraft sound key, volume 0-1 and pitch 0.5-2.
        Write sound: "" to turn one off. Cues that are not listed keep their default.""")
        Map<String, SoundSettings> sounds) {

  public record ModuleStyle(String name, String from, String to) {
    public ModuleStyle {
      color(from, "from");
      color(to, "to");
    }
  }

  public record SoundSettings(String sound, @Range(min = 0, max = 1) double volume, @Range(min = 0.5, max = 2) double pitch) {
    public SoundSettings {
      if (!sound.isEmpty()) {
        try {
          Key.key(sound);
        } catch (InvalidKeyException e) {
          throw new IllegalArgumentException(sound + " is not a sound key; use one like minecraft:block.note_block.pling");
        }
      }
    }
  }

  public static final ThemeConfig DEFAULTS = new ThemeConfig(
      "#cfd6e0", "#8b95a5", "#ffffff", "#7be38a", "#ff6b6b", "#ffc44d",
      "<brand><b>{module}</b></brand> <dark_gray>»</dark_gray> ",
      ordered(
          "w-kernel", new ModuleStyle("WPlugins", "#e8ff9a", "#7be36a"),
          "w-economy", new ModuleStyle("Economy", "#ffe066", "#ffb13d"),
          "w-claims", new ModuleStyle("Claims", "#d4ffc2", "#7fe39a"),
          "w-essentials", new ModuleStyle("Essentials", "#f3e6ff", "#c7aeff"),
          "w-rules", new ModuleStyle("Rules", "#ffd0c2", "#ff8a70"),
          "w-rewards", new ModuleStyle("Rewards", "#c8f7ff", "#6fc8ff")),
      ordered(
          "success", new SoundSettings("minecraft:entity.experience_orb.pickup", 0.5, 1.2),
          "error", new SoundSettings("minecraft:block.note_block.bass", 0.6, 0.6),
          "money", new SoundSettings("minecraft:block.amethyst_block.chime", 0.9, 1.3),
          "request", new SoundSettings("minecraft:block.note_block.pling", 0.6, 1.4),
          "teleport", new SoundSettings("minecraft:entity.enderman.teleport", 0.5, 1.0),
          "countdown", new SoundSettings("minecraft:block.note_block.hat", 0.6, 1.5),
          "cancel", new SoundSettings("minecraft:block.note_block.bass", 0.6, 0.5),
          "combat-start", new SoundSettings("minecraft:item.armor.equip_chain", 0.8, 0.8),
          "combat-end", new SoundSettings("minecraft:block.note_block.chime", 0.6, 1.6),
          "click", new SoundSettings("minecraft:ui.button.click", 0.3, 1.4),
          "crate-tick", new SoundSettings("minecraft:block.note_block.hat", 0.5, 1.8),
          "crate-win", new SoundSettings("minecraft:entity.player.levelup", 0.6, 1.4),
          "crate-rare", new SoundSettings("minecraft:ui.toast.challenge_complete", 0.8, 1.0)));

  private static final String[] COLORS = {"text", "muted", "value", "good", "bad", "warn"};

  public ThemeConfig {
    color(text, "text");
    color(muted, "muted");
    color(value, "value");
    color(good, "good");
    color(bad, "bad");
    color(warn, "warn");
  }

  /** {@code module}'s style, falling back to the default, then to w-kernel's under the module's own name. */
  public ModuleStyle style(String module) {
    ModuleStyle style = modules.get(module);
    if (style == null) style = DEFAULTS.modules.get(module);
    if (style != null) return style;
    ModuleStyle kernel = modules.getOrDefault("w-kernel", DEFAULTS.modules.get("w-kernel"));
    return new ModuleStyle(module, kernel.from(), kernel.to());
  }

  /** Plays {@code cue} to {@code who}, or nothing when it is unknown or turned off. */
  public void play(Audience who, String cue) {
    SoundSettings s = sounds.get(cue);
    if (s == null) s = DEFAULTS.sounds.get(cue);
    if (s == null || s.sound().isEmpty() || s.volume() == 0) return;
    who.playSound(Sound.sound(Key.key(s.sound()), Sound.Source.MASTER, (float) s.volume(), (float) s.pitch()), Sound.Emitter.self());
  }

  /** {@code message} with this theme's tags replaced by MiniMessage for {@code module}. */
  public String expand(String message, String module) {
    if (message.indexOf('<') < 0) return message;
    ModuleStyle style = style(module);
    String out = message.replace("<prefix>", prefix.replace("{module}", style.name()))
        .replace("<brand>", "<gradient:" + style.from() + ":" + style.to() + ">")
        .replace("</brand>", "</gradient>");
    String[] values = {text, muted, value, good, bad, warn};
    for (int i = 0; i < COLORS.length; i++) {
      out = out.replace("<" + COLORS[i] + ">", "<color:" + values[i] + ">").replace("</" + COLORS[i] + ">", "</color>");
    }
    return out;
  }

  private static void color(String value, String field) {
    if (TextColor.fromHexString(value) == null && NamedTextColor.NAMES.value(value) == null) {
      throw new IllegalArgumentException(field + ": " + value + " is not a colour; write #rrggbb or a name like gold");
    }
  }

  @SuppressWarnings("unchecked")
  private static <V> Map<String, V> ordered(Object... pairs) {
    Map<String, V> out = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], (V) pairs[i + 1]);
    return java.util.Collections.unmodifiableMap(out);
  }
}
