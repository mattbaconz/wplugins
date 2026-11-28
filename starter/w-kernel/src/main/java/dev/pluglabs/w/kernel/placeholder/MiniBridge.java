package dev.pluglabs.w.kernel.placeholder;

import io.github.miniplaceholders.api.Expansion;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.Tag;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * W placeholders as {@code <w_...>} in MiniPlaceholders, with the argument after a colon. An
 * expansion lists its placeholders up front, so it is rebuilt whenever a module adds or removes
 * one. Touch it only when MiniPlaceholders is enabled.
 */
public final class MiniBridge {

  private final Plugin kernel;
  private final Placeholders placeholders;
  private Expansion expansion;

  MiniBridge(Plugin kernel, Placeholders placeholders) {
    this.kernel = kernel;
    this.placeholders = placeholders;
  }

  /** Registers the {@code w} expansion, keeps it current, and returns what unregisters it. */
  public static Runnable register(Plugin kernel, Placeholders placeholders) {
    MiniBridge bridge = new MiniBridge(kernel, placeholders);
    bridge.refresh();
    placeholders.onChange(bridge::refresh);
    return bridge::unregister;
  }

  synchronized void refresh() {
    unregister();
    Expansion.Builder builder = Expansion.builder("w").author("PLUG Labs").version(kernel.getPluginMeta().getVersion());
    // ponytail: player audiences only; add global placeholders if owners want W values in console or server-wide text.
    placeholders.all().forEach((key, placeholder) -> builder.audiencePlaceholder(Player.class, key, (player, args, ctx) -> {
      String value = placeholder.value(player, args.hasNext() ? args.pop().value() : "");
      return value == null ? null : Tag.selfClosingInserting(Component.text(value));
    }));
    expansion = builder.build();
    expansion.register();
  }

  synchronized void unregister() {
    if (expansion != null && expansion.registered()) {
      expansion.unregister();
    }
  }

  synchronized Expansion expansion() {
    return expansion;
  }
}
