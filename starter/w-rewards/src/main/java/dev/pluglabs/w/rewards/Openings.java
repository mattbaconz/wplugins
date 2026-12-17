package dev.pluglabs.w.rewards;

import dev.pluglabs.w.api.SoundService;
import dev.pluglabs.w.api.WScheduler;
import dev.pluglabs.w.rewards.CratesConfig.Animation;
import dev.pluglabs.w.rewards.Grants.Opened;
import dev.pluglabs.w.rewards.RewardsStore.Spot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.block.Block;
import org.bukkit.block.Lidded;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Shows an open and tells the player what they won. The reward is rolled and saved before any of
 * this starts, so an animation is only a picture: skipping it, closing it or leaving changes nothing.
 */
final class Openings implements Listener {

  private static final int SUMMARY_LINES = 8;

  /** An animation on its way to the reward. */
  private interface Show {
    void skip();
  }

  private final Grants grants;
  private final Catalog catalog;
  private final CrateBlocks blocks;
  private final Supplier<RewardsConfig> config;
  private final WScheduler scheduler;
  private final SoundService sounds;
  private final Map<UUID, Show> shows = new ConcurrentHashMap<>();

  Openings(Grants grants, Catalog catalog, CrateBlocks blocks, Supplier<RewardsConfig> config, WScheduler scheduler, SoundService sounds) {
    this.grants = grants;
    this.catalog = catalog;
    this.blocks = blocks;
    this.config = config;
    this.scheduler = scheduler;
    this.sounds = sounds;
  }

  /**
   * Opens {@code crate} up to {@code wanted} times, with its animation when that is once. While one is
   * still running this skips it instead. Runs on the player's thread.
   *
   * @param block the placed crate, or null from a menu or command
   * @return whether a crate was opened
   */
  boolean open(Player player, Crate crate, int wanted, Block block) {
    Show running = shows.get(player.getUniqueId());
    if (running != null) {
      running.skip();
      return false;
    }
    Opened opened = grants.open(player, crate, wanted);
    if (opened == null) return false;
    Animation animation = wanted > 1 ? Animation.INSTANT : crate.config().animation();
    if (animation == Animation.INSTANT) {
      grants.finish(player, opened.grant(), () -> announce(player, opened));
      return true;
    }
    opened.grant().held = true;
    if (animation == Animation.RISE && block != null && Bukkit.isOwnedByCurrentRegion(block) && blocks.hide(Spot.of(block))) {
      Rise rise = new Rise(player, opened, block);
      shows.put(player.getUniqueId(), rise);
      rise.start();
    } else {
      Roulette roulette = new Roulette(player, opened);
      shows.put(player.getUniqueId(), roulette);
      roulette.start();
    }
    return true;
  }

  /** Ends {@code show} and hands over its reward. Only the first call does anything. */
  private void end(Player player, Show show, Opened opened) {
    if (shows.remove(player.getUniqueId(), show)) {
      grants.finish(player, opened.grant(), () -> announce(player, opened));
    }
  }

  @EventHandler
  void onQuit(PlayerQuitEvent event) {
    shows.remove(event.getPlayer().getUniqueId()); // the next join hands it over
  }

  private double speed() {
    return config.get().crates().animationSpeed();
  }

  /** A row of rewards that spins to a stop in the middle. The ones passing by are drawn with the real odds. */
  private final class Roulette extends Menu implements Show {

    private static final int STEPS = 38;
    private static final int TICKS = 80;
    private static final int LINGER = 40;

    private final Opened opened;
    private final List<ItemStack> strip = new ArrayList<>();
    private final Reward won;
    private double time;
    private int at = -1;
    private boolean landed;
    private int lingered;

    Roulette(Player player, Opened opened) {
      super(player, 3, Text.crate(opened.crate()));
      this.opened = opened;
      this.won = opened.rewards().getFirst();
      for (int i = 0; i < STEPS + 9; i++) {
        strip.add(icon(player, i == STEPS + 4 ? won : opened.odds().roll(ThreadLocalRandom.current())));
      }
    }

    void start() {
      frame(config.get().crates().menuFiller());
      ItemStack pointer = Text.item(viewer, new ItemStack(Material.SPECTRAL_ARROW), Component.translatable("w-rewards.skip"), List.of());
      set(4, pointer, null);
      set(22, pointer, null);
      draw(0);
      open();
      scheduler.runFor(viewer, this::tick);
    }

    private void tick() {
      if (!isOpen()) {
        closed(); // another plugin may have kept it from opening at all
        return;
      }
      if (landed) {
        if (++lingered >= LINGER) viewer.closeInventory();
        else scheduler.runFor(viewer, this::tick);
        return;
      }
      time += speed() / TICKS;
      if (time >= 1) land();
      else draw((int) (STEPS * (1 - Math.pow(1 - time, 3))));
      scheduler.runFor(viewer, this::tick);
    }

    private void draw(int step) {
      if (step == at) return;
      at = step;
      for (int i = 0; i < 9; i++) set(9 + i, strip.get(step + i), null);
      sounds.play(viewer, "crate-tick");
    }

    private void land() {
      landed = true;
      draw(STEPS);
      frame(won.rarity().glass());
      end(viewer, this, opened);
    }

    private void frame(String item) {
      ItemStack glass = Text.blank(Items.parse(item));
      for (int i = 0; i < 9; i++) {
        if (i != 4) {
          set(i, glass, null);
          set(18 + i, glass, null);
        }
      }
    }

    @Override
    public void skip() {
      if (!landed) land();
    }

    @Override
    boolean clicked() {
      if (landed) viewer.closeInventory();
      else land();
      return false;
    }

    @Override
    void closed() {
      landed = true;
      end(viewer, this, opened);
    }
  }

  /** Items rising out of the placed crate, for everyone nearby to see. It runs on the thread of the crate's region. */
  private final class Rise implements Show {

    private static final int STEPS = 14;
    private static final int TICKS = 60;
    private static final int LINGER = 50;
    /** How high the reward rises: over the open lid when the crate has a model, else just out of the block. */
    private final float lift;

    private final Player player;
    private final Opened opened;
    private final Block block;
    private final Reward won;
    private ItemDisplay item;
    private TextDisplay name;
    private double time;
    private int at;
    private int lingered;
    private volatile boolean skipped;
    private volatile boolean removed;

    Rise(Player player, Opened opened, Block block) {
      this.player = player;
      this.opened = opened;
      this.block = block;
      this.won = opened.rewards().getFirst();
      this.lift = opened.crate().config().model().isBlank() ? 0.9f : 1.5f;
    }

    void start() {
      player.closeInventory(); // a preview would cover it
      Location above = block.getLocation().add(0.5, 0.7, 0.5);
      item = block.getWorld().spawn(above, ItemDisplay.class, d -> {
        d.setPersistent(false);
        Paper.billboard.accept(d, Display.Billboard.VERTICAL);
        d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GROUND);
        d.setItemStack(opened.odds().roll(ThreadLocalRandom.current()).icon());
      });
      lid(true);
      scheduler.runFor(item, this::rise);
      // Should the display go first, with its chunk or a /kill, the reward still comes.
      scheduler.runGlobalLater(() -> {
        end(player, this, opened);
        if (!removed) blocks.show(Spot.of(block));
      }, (long) Math.ceil(TICKS / speed()) + LINGER + 20);
    }

    /** The first tick: the display is on screen, so the client can glide it up from here. */
    private void rise() {
      item.setInterpolationDelay(0);
      item.setInterpolationDuration((int) (TICKS / speed()));
      item.setTransformation(new Transformation(new Vector3f(0, lift, 0), new AxisAngle4f(), new Vector3f(1.2f), new AxisAngle4f()));
      tick();
    }

    private void tick() {
      if (name != null) {
        if (++lingered >= LINGER) remove();
        else scheduler.runFor(item, this::tick);
        return;
      }
      time += speed() / TICKS;
      int step = (int) (STEPS * (1 - Math.pow(1 - Math.min(time, 1), 3)));
      if (time >= 1 || skipped) {
        land();
      } else if (step != at) {
        at = step;
        item.setItemStack(opened.odds().roll(ThreadLocalRandom.current()).icon());
        sounds.play(player, "crate-tick");
      }
      scheduler.runFor(item, this::tick);
    }

    private void land() {
      item.setItemStack(won.icon());
      Location top = item.getLocation().add(0, lift + 0.6, 0);
      name = top.getWorld().spawn(top, TextDisplay.class, d -> {
        CrateBlocks.style(d);
        d.text(Text.render(player, Text.reward(catalog, won)).appendNewline().append(Text.mini(won.rarity().name())));
      });
      top.getWorld().spawnParticle(won.rarity().broadcast() ? Particle.TOTEM_OF_UNDYING : Particle.FIREWORK, top.subtract(0, 0.5, 0), 30, 0.2, 0.2, 0.2, 0.15);
      end(player, this, opened);
    }

    private void remove() {
      removed = true;
      item.remove();
      name.remove();
      lid(false);
      blocks.show(Spot.of(block));
    }

    private void lid(boolean open) {
      if (block.getState(false) instanceof Lidded lid) {
        if (open) lid.open();
        else lid.close();
      }
    }

    @Override
    public void skip() {
      skipped = true;
    }
  }

  private ItemStack icon(Player viewer, Reward reward) {
    return Text.item(viewer, reward.icon(), Text.reward(catalog, reward), List.of(Text.mini(reward.rarity().name())));
  }

  // ---- telling people

  private void announce(Player player, Opened opened) {
    Component crate = Text.crate(opened.crate());
    Map<Reward, Integer> won = new LinkedHashMap<>();
    opened.rewards().stream().sorted(Comparator.comparingInt(Reward::rank).reversed()).forEach(r -> won.merge(r, 1, Integer::sum));
    boolean rare = won.keySet().stream().anyMatch(r -> r.rarity().broadcast());
    sounds.play(player, rare ? "crate-rare" : "crate-win");
    if (opened.rewards().size() == 1) {
      Reward reward = opened.rewards().getFirst();
      player.sendMessage(Component.translatable("w-rewards.won.one", Argument.component("reward", Text.reward(catalog, reward)),
          Argument.component("rarity", Text.mini(reward.rarity().name())), Argument.component("crate", crate)));
    } else {
      player.sendMessage(Component.translatable("w-rewards.won.many", Argument.numeric("count", opened.rewards().size()),
          Argument.component("crate", crate)));
      won.entrySet().stream().limit(SUMMARY_LINES).forEach(e -> player.sendMessage(Component.translatable("w-rewards.won.line",
          Argument.numeric("count", e.getValue()), Argument.component("reward", Text.reward(catalog, e.getKey())),
          Argument.component("rarity", Text.mini(e.getKey().rarity().name())))));
      if (won.size() > SUMMARY_LINES) {
        player.sendMessage(Component.translatable("w-rewards.won.more", Argument.numeric("count", won.size() - SUMMARY_LINES)));
      }
    }
    for (Map.Entry<Reward, Integer> e : won.entrySet()) {
      if (!e.getKey().rarity().broadcast()) continue;
      Component news = Component.translatable(e.getValue() == 1 ? "w-rewards.won.broadcast" : "w-rewards.won.broadcast-many",
          Argument.string("player", player.getName()), Argument.numeric("count", e.getValue()),
          Argument.component("reward", Text.reward(catalog, e.getKey())), Argument.component("crate", crate));
      Bukkit.getConsoleSender().sendMessage(news);
      for (Player other : Bukkit.getOnlinePlayers()) if (other != player) other.sendMessage(news);
    }
  }
}
