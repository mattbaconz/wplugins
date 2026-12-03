package dev.pluglabs.w.claims;

import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.WScheduler;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;

/**
 * Draws every claim on the web maps the server has installed: BlueMap, squaremap and Dynmap. Player
 * claims are blue and the server's are orange, and each is labelled with its name and owner, so colour is never
 * the only signal. Subclaims aren't drawn. A map catches up within five seconds of a change.
 */
final class ClaimMaps {

  /** A claim's outline in block edges: {@code east} and {@code south} are one past its last block. */
  record Area(String id, UUID world, String label, int west, int north, int east, int south, boolean server) {

    int color() {
      return server ? SERVER_COLOR : CLAIM_COLOR;
    }
  }

  /** One web map. Called on the global region, which is the main thread on Paper. */
  interface Layer {

    /** Shows exactly {@code areas}, removing any claim it showed before that isn't among them. */
    void show(List<Area> areas);

    /** Whether the map dropped the claims, as squaremap does when it reloads, and needs them again. */
    default boolean lost() {
      return false;
    }
  }

  static final int CLAIM_COLOR = 0x3FA9F5;
  static final int SERVER_COLOR = 0xF5A623;
  /** The marker set or layer id on every map. */
  static final String ID = "w-claims";
  private static final long EVERY_TICKS = 100;

  private final Claims claims;
  private final Function<UUID, String> names;
  private final Logger log;
  private final List<Layer> layers = new CopyOnWriteArrayList<>();
  private volatile Object shown;
  private volatile boolean stopped;

  /** @param names a player's last known name, or null */
  ClaimMaps(Claims claims, Function<UUID, String> names, Logger log) {
    this.claims = claims;
    this.names = names;
    this.log = log;
  }

  void add(Layer layer) {
    layers.add(layer);
    redraw();
  }

  boolean any() {
    return !layers.isEmpty();
  }

  /** Draws everything again on the next check, for a map plugin that has just loaded or reloaded. */
  void redraw() {
    shown = null;
  }

  /** Checks for changes every five seconds until {@link #stop}. */
  void start(WScheduler scheduler) {
    scheduler.runGlobalLater(() -> {
      if (stopped) {
        return;
      }
      refresh();
      start(scheduler);
    }, EVERY_TICKS);
  }

  void stop() {
    stopped = true;
  }

  /** Draws the claims on every map if they changed since the last draw, or a map lost them. */
  void refresh() {
    Object version = claims.version();
    if (version == shown && layers.stream().noneMatch(ClaimMaps::lost)) {
      return;
    }
    shown = version;
    List<Area> areas = areas();
    for (Layer layer : layers) {
      try {
        layer.show(areas);
      } catch (RuntimeException | LinkageError e) {
        log.log(Level.WARNING, "Could not draw claims on " + layer, e);
      }
    }
  }

  /** Every claim, oldest first, without subclaims. */
  List<Area> areas() {
    return claims.all().stream().filter(r -> !r.subclaim()).sorted(Comparator.comparingLong(Region::id)).map(this::area).toList();
  }

  private Area area(Region r) {
    String known = names.apply(r.owner());
    var owner = Argument.string("owner", known == null ? r.owner().toString() : known);
    String name = claims.claimName(r.id());
    String label = text(name == null ? Component.translatable("w-claims.map.claim", owner)
        : Component.translatable("w-claims.map.claim-named", Argument.string("name", name), owner));
    return new Area("claim-" + r.id(), r.world(), label, r.minX(), r.minZ(), r.maxX() + 1, r.maxZ() + 1, r.owner().equals(Region.SERVER));
  }

  private static boolean lost(Layer layer) {
    try {
      return layer.lost();
    } catch (RuntimeException | LinkageError e) {
      return false;
    }
  }

  /** The layer's name in the map's layer list. */
  static String layerLabel() {
    return text(Component.translatable("w-claims.map.layer"));
  }

  /** Web maps show text in English, like the console. */
  static String text(Component message) {
    return PlainTextComponentSerializer.plainText().serialize(GlobalTranslator.render(message, Locale.ENGLISH));
  }

  /** {@code text} made safe to put in HTML. */
  static String html(String text) {
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
  }
}
