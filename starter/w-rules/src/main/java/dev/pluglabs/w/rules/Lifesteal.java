package dev.pluglabs.w.rules;

import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.WStorage;
import dev.pluglabs.w.rules.RulesConfig.EliminationMode;
import io.papermc.paper.ban.BanListType;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Lifesteal SMP mechanics hardened against real-server exploits:
 * <ul>
 *   <li>Blocks crafting Beacons (or any recipe) using physical Heart items ({@link PrepareItemCraftEvent} + {@link CraftItemEvent}).</li>
 *   <li>Pardons profile bans when {@code /revive} restores an eliminated player in {@code BAN} mode.</li>
 *   <li>Guards against async-join DB read races before allowing {@code /withdraw}.</li>
 *   <li>Credits the last combat attacker on combat-log deaths via {@code combatKiller}.</li>
 * </ul>
 */
final class Lifesteal implements Listener {

  static final List<String> MIGRATIONS = List.of("""
      CREATE TABLE w_rules_lifesteal (
        player_uuid TEXT PRIMARY KEY,
        hearts INTEGER NOT NULL,
        eliminated INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID;
      """);

  private final Plugin host;
  private final Supplier<RulesConfig> config;
  private final WStorage storage;
  private final JournalService journal;
  private final NamespacedKey heartItemKey;
  private final Function<UUID, UUID> combatKiller;
  private final Map<UUID, Integer> heartsCache = new ConcurrentHashMap<>();
  private final Map<UUID, Boolean> eliminatedCache = new ConcurrentHashMap<>();
  private final Set<UUID> loadedFromDb = ConcurrentHashMap.newKeySet();

  Lifesteal(Plugin host, Supplier<RulesConfig> config, WStorage storage,
      JournalService journal, NamespacedKey heartItemKey, Function<UUID, UUID> combatKiller) {
    this.host = host;
    this.config = config;
    this.storage = storage;
    this.journal = journal;
    this.heartItemKey = heartItemKey;
    this.combatKiller = combatKiller == null ? id -> null : combatKiller;
    if (storage != null) {
      storage.migrate(RulesModule.MODULE_NAME, MIGRATIONS);
    }
  }

  int hearts(UUID id) {
    return heartsCache.getOrDefault(id, config.get().lifesteal().startingHearts());
  }

  boolean isEliminated(UUID id) {
    return Boolean.TRUE.equals(eliminatedCache.get(id));
  }

  ItemStack createHeartItem(int amount) {
    ItemStack item = new ItemStack(Material.NETHER_STAR, amount);
    ItemMeta meta = item.getItemMeta();
    if (meta != null) {
      meta.displayName(Component.text("Heart", NamedTextColor.RED).decoration(TextDecoration.ITALIC, false));
      meta.lore(List.of(Component.text("Right-click to gain +1 max heart.", NamedTextColor.GRAY)
          .decoration(TextDecoration.ITALIC, false)));
      meta.getPersistentDataContainer().set(heartItemKey, PersistentDataType.BYTE, (byte) 1);
      item.setItemMeta(meta);
    }
    return item;
  }

  boolean isHeartItem(ItemStack item) {
    if (item == null || item.isEmpty() || !item.hasItemMeta()) {
      return false;
    }
    Byte flag = item.getItemMeta().getPersistentDataContainer().get(heartItemKey, PersistentDataType.BYTE);
    return flag != null && flag == 1;
  }

  String withdraw(Player player, int amount) {
    RulesConfig.Lifesteal cfg = config.get().lifesteal();
    if (!cfg.enabled() || !cfg.allowWithdraw()) {
      return "w-rules.lifesteal.disabled";
    }
    if (storage != null && !loadedFromDb.contains(player.getUniqueId())) {
      return "w-rules.lifesteal.loading";
    }
    if (amount <= 0) {
      return "w-rules.lifesteal.withdraw.invalid";
    }
    int current = hearts(player.getUniqueId());
    int floor = Math.max(1, cfg.minHearts());
    if (current - amount < floor) {
      return "w-rules.lifesteal.withdraw.too-few";
    }
    int next = current - amount;
    setHearts(player, next, false);
    Map<Integer, ItemStack> overflow = player.getInventory().addItem(createHeartItem(amount));
    overflow.values().forEach(drop -> player.getWorld().dropItemNaturally(player.getLocation(), drop));
    recordJournal("rules.lifesteal.withdraw", Actor.player(player), null,
        "/withdraw " + amount, current, next);
    return null;
  }

  CompletableFuture<Void> revive(UUID targetId, String targetName, Actor actor) {
    int start = config.get().lifesteal().startingHearts();
    int before = hearts(targetId);
    heartsCache.put(targetId, start);
    eliminatedCache.put(targetId, false);
    loadedFromDb.add(targetId);

    // Pardon any profile ban applied when eliminated under EliminationMode.BAN.
    try {
      OfflinePlayer offline = Bukkit.getOfflinePlayer(targetId);
      Bukkit.getBanList(BanListType.PROFILE).pardon(offline.getPlayerProfile());
    } catch (RuntimeException ignored) {
      // MockBukkit may not implement BanListType.PROFILE; real Paper/Folia pardons cleanly.
    }

    Player online = Bukkit.getPlayer(targetId);
    if (online != null) {
      applyMaxHealth(online, start);
      if (online.getGameMode() == GameMode.SPECTATOR) {
        online.setGameMode(GameMode.SURVIVAL);
      }
      online.sendMessage(Component.translatable("w-rules.lifesteal.revived", Argument.numeric("hearts", start)));
    }
    recordJournal("rules.lifesteal.revive", actor, new Actor(targetId, targetName), "/revive", before, start);
    return save(targetId, start, false);
  }

  void setHearts(Player player, int newHearts, boolean eliminated) {
    UUID id = player.getUniqueId();
    heartsCache.put(id, newHearts);
    eliminatedCache.put(id, eliminated);
    if (!eliminated) {
      applyMaxHealth(player, Math.max(1, newHearts));
    }
    save(id, newHearts, eliminated);
  }

  static void applyMaxHealth(Player player, int hearts) {
    AttributeInstance attr = player.getAttribute(Attribute.MAX_HEALTH);
    if (attr != null) {
      double maxHp = Math.max(2.0, hearts * 2.0);
      attr.setBaseValue(maxHp);
      if (player.getHealth() > maxHp) {
        player.setHealth(maxHp);
      }
    }
  }

  @EventHandler
  void onJoin(PlayerJoinEvent event) {
    RulesConfig.Lifesteal cfg = config.get().lifesteal();
    if (!cfg.enabled()) {
      return;
    }
    Player player = event.getPlayer();
    UUID id = player.getUniqueId();
    if (storage != null) {
      storage.read(c -> {
        try (PreparedStatement ps = c.prepareStatement(
            "SELECT hearts, eliminated FROM w_rules_lifesteal WHERE player_uuid = ?")) {
          ps.setString(1, id.toString());
          try (ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
              return new int[] {rs.getInt(1), rs.getInt(2)};
            }
            return null;
          }
        }
      }).thenAccept(row -> {
        int h = row != null ? row[0] : cfg.startingHearts();
        boolean elim = row != null && row[1] != 0;
        heartsCache.put(id, h);
        eliminatedCache.put(id, elim);
        loadedFromDb.add(id);
        if (player.isOnline()) {
          try {
            player.getScheduler().run(host, t -> {
              if (elim && cfg.eliminationMode() == EliminationMode.SPECTATOR) {
                player.setGameMode(GameMode.SPECTATOR);
              } else {
                applyMaxHealth(player, Math.max(1, h));
              }
            }, null);
          } catch (RuntimeException ignored) {
            applyMaxHealth(player, Math.max(1, h));
          }
        }
      });
    } else {
      int h = heartsCache.computeIfAbsent(id, k -> cfg.startingHearts());
      loadedFromDb.add(id);
      applyMaxHealth(player, Math.max(1, h));
    }
  }

  @EventHandler
  void onQuit(PlayerQuitEvent event) {
    loadedFromDb.remove(event.getPlayer().getUniqueId());
  }

  /** Stop players from exploiting Heart items (Nether Stars) to craft Beacons or other recipes. */
  @EventHandler(priority = EventPriority.HIGH)
  void onPrepareCraft(PrepareItemCraftEvent event) {
    for (ItemStack item : event.getInventory().getMatrix()) {
      if (isHeartItem(item)) {
        event.getInventory().setResult(null);
        return;
      }
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onCraft(CraftItemEvent event) {
    for (ItemStack item : event.getInventory().getMatrix()) {
      if (isHeartItem(item)) {
        event.setCancelled(true);
        return;
      }
    }
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  void onDeath(PlayerDeathEvent event) {
    RulesConfig.Lifesteal cfg = config.get().lifesteal();
    Player victim = event.getPlayer();
    if (!cfg.enabled() || victim.getGameMode() == GameMode.SPECTATOR) {
      return;
    }
    Player killer = victim.getKiller();
    if (killer == null) {
      UUID taggedBy = combatKiller.apply(victim.getUniqueId());
      if (taggedBy != null) {
        killer = Bukkit.getPlayer(taggedBy);
      }
    }
    if (killer != null && !killer.equals(victim)) {
      int victimBefore = hearts(victim.getUniqueId());
      int delta = Math.min(cfg.heartsPerKill(), Math.max(0, victimBefore - cfg.minHearts()));
      if (delta <= 0) {
        return;
      }
      int victimAfter = victimBefore - delta;
      boolean eliminated = victimAfter <= 0 && cfg.minHearts() == 0;
      setHearts(victim, victimAfter, eliminated);

      int killerBefore = hearts(killer.getUniqueId());
      int killerAfter = Math.min(cfg.maxHearts(), killerBefore + delta);
      int gained = killerAfter - killerBefore;
      if (gained > 0) {
        setHearts(killer, killerAfter, false);
        killer.sendMessage(Component.translatable("w-rules.lifesteal.stole",
            Argument.numeric("hearts", gained), Argument.string("victim", victim.getName()),
            Argument.numeric("total", killerAfter)));
      }
      int overflow = delta - gained;
      if (overflow > 0) {
        Map<Integer, ItemStack> left = killer.getInventory().addItem(createHeartItem(overflow));
        for (ItemStack drop : left.values()) {
          killer.getWorld().dropItemNaturally(killer.getLocation(), drop);
        }
      }
      if (eliminated) {
        eliminate(victim, cfg);
      } else {
        victim.sendMessage(Component.translatable("w-rules.lifesteal.lost",
            Argument.numeric("hearts", delta), Argument.numeric("total", victimAfter)));
      }
      recordJournal("rules.lifesteal.steal", Actor.player(killer),
          Actor.player(victim), "pvp-kill", victimBefore, victimAfter);
    } else if (cfg.loseHeartOnNaturalDeath()) {
      int before = hearts(victim.getUniqueId());
      if (before > cfg.minHearts()) {
        int after = before - 1;
        boolean eliminated = after <= 0 && cfg.minHearts() == 0;
        setHearts(victim, after, eliminated);
        if (eliminated) {
          eliminate(victim, cfg);
        } else {
          victim.sendMessage(Component.translatable("w-rules.lifesteal.lost",
              Argument.numeric("hearts", 1), Argument.numeric("total", after)));
        }
      }
    }
  }

  @EventHandler
  void onInteract(PlayerInteractEvent event) {
    if (event.getHand() != EquipmentSlot.HAND && event.getHand() != EquipmentSlot.OFF_HAND) {
      return;
    }
    Action action = event.getAction();
    if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
      return;
    }
    RulesConfig.Lifesteal cfg = config.get().lifesteal();
    if (!cfg.enabled()) {
      return;
    }
    ItemStack item = event.getItem();
    if (!isHeartItem(item)) {
      return;
    }
    event.setCancelled(true);
    Player player = event.getPlayer();
    int before = hearts(player.getUniqueId());
    if (before >= cfg.maxHearts()) {
      player.sendMessage(Component.translatable("w-rules.lifesteal.max", Argument.numeric("max", cfg.maxHearts())));
      return;
    }
    item.setAmount(item.getAmount() - 1);
    int after = before + 1;
    setHearts(player, after, false);
    player.sendMessage(Component.translatable("w-rules.lifesteal.used", Argument.numeric("total", after)));
    recordJournal("rules.lifesteal.consume", Actor.player(player), null,
        "used-heart-item", before, after);
  }

  private void eliminate(Player victim, RulesConfig.Lifesteal cfg) {
    Bukkit.broadcast(Component.translatable("w-rules.lifesteal.eliminated", Argument.string("player", victim.getName())));
    if (cfg.eliminationMode() == EliminationMode.BAN) {
      victim.ban("You ran out of hearts on this Lifesteal server.", (java.time.Instant) null, "W Rules", true);
    } else {
      victim.setGameMode(GameMode.SPECTATOR);
    }
  }

  private CompletableFuture<Void> save(UUID id, int hearts, boolean eliminated) {
    if (storage == null) {
      return CompletableFuture.completedFuture(null);
    }
    return storage.write(c -> {
      try (PreparedStatement ps = c.prepareStatement("""
          INSERT INTO w_rules_lifesteal (player_uuid, hearts, eliminated) VALUES (?, ?, ?)
          ON CONFLICT (player_uuid) DO UPDATE SET hearts = excluded.hearts, eliminated = excluded.eliminated
          """)) {
        ps.setString(1, id.toString());
        ps.setInt(2, hearts);
        ps.setInt(3, eliminated ? 1 : 0);
        ps.executeUpdate();
        return null;
      }
    });
  }

  private void recordJournal(String type, Actor actor, Actor subject, String cause, int before, int after) {
    if (journal != null) {
      journal.record(RulesModule.MODULE_NAME, new JournalEvent(type, actor, subject, cause,
          "{\"hearts\":" + before + "}", "{\"hearts\":" + after + "}"));
    }
  }
}
