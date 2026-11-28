package dev.pluglabs.w.essentials;

import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Folia-safe TPA / TPAHere request manager with expiry and per-player /tptoggle. */
final class TpaManager {

  record Request(UUID from, UUID to, boolean here, long expiresAtNanos) {}

  private final Supplier<EssentialsConfig> config;
  private final Teleporter teleporter;
  private final LongSupplier nanos;
  private final Feedback say;
  private final Map<UUID, Map<UUID, Request>> incoming = new ConcurrentHashMap<>();
  private final Set<UUID> disabled = ConcurrentHashMap.newKeySet();

  TpaManager(Supplier<EssentialsConfig> config, Teleporter teleporter, LongSupplier nanos, Feedback say) {
    this.config = config;
    this.teleporter = teleporter;
    this.nanos = nanos;
    this.say = say;
  }

  boolean accepting(UUID player) {
    return !disabled.contains(player);
  }

  boolean toggle(UUID player) {
    if (disabled.remove(player)) {
      return true;
    }
    disabled.add(player);
    return false;
  }

  void send(Player from, Player to, boolean here) {
    EssentialsConfig.Tpa cfg = config.get().tpa();
    if (!cfg.enabled()) {
      say.no(from, Component.translatable("w-essentials.disabled"));
      return;
    }
    if (from.equals(to)) {
      say.no(from, Component.translatable("w-essentials.tpa.self"));
      return;
    }
    if (!accepting(to.getUniqueId())) {
      say.no(from, Component.translatable("w-essentials.tpa.toggled-other", Argument.string("player", to.getName())));
      return;
    }
    long wait = teleporter.checkCooldown(from, "tpa", cfg.cooldownSeconds());
    if (wait > 0) {
      say.no(from, Component.translatable("w-essentials.cooldown", Argument.numeric("seconds", wait)));
      return;
    }
    long expires = nanos.getAsLong() + TimeUnit.SECONDS.toNanos(cfg.expireSeconds());
    incoming.computeIfAbsent(to.getUniqueId(), k -> new ConcurrentHashMap<>())
        .put(from.getUniqueId(), new Request(from.getUniqueId(), to.getUniqueId(), here, expires));
    say.ok(from, Component.translatable("w-essentials.tpa.sent",
        Argument.string("player", to.getName()), Argument.numeric("seconds", cfg.expireSeconds())));
    String name = from.getName();
    say.send(to, Component.translatable(here ? "w-essentials.tpa.received-here" : "w-essentials.tpa.received",
        Argument.string("player", name),
        Argument.tag("accept", Tag.styling(ClickEvent.runCommand("/tpaccept " + name))),
        Argument.tag("deny", Tag.styling(ClickEvent.runCommand("/tpdeny " + name)))), "request");
  }

  Optional<Request> popRequest(Player receiver, String optionalSenderName) {
    Map<UUID, Request> map = incoming.get(receiver.getUniqueId());
    if (map == null || map.isEmpty()) {
      return Optional.empty();
    }
    long now = nanos.getAsLong();
    map.entrySet().removeIf(e -> e.getValue().expiresAtNanos() <= now);
    if (map.isEmpty()) {
      return Optional.empty();
    }
    if (optionalSenderName != null && !optionalSenderName.isBlank()) {
      Player sender = Bukkit.getPlayerExact(optionalSenderName);
      if (sender != null) {
        return Optional.ofNullable(map.remove(sender.getUniqueId()));
      }
      return Optional.empty();
    }
    // Most recently sent (highest expiresAt).
    Request latest = map.values().stream().max(Comparator.comparingLong(Request::expiresAtNanos)).orElse(null);
    if (latest == null) {
      return Optional.empty();
    }
    map.remove(latest.from());
    return Optional.of(latest);
  }

  void accept(Player receiver, String optionalSenderName) {
    Optional<Request> opt = popRequest(receiver, optionalSenderName);
    if (opt.isEmpty()) {
      say.no(receiver, Component.translatable("w-essentials.tpa.none"));
      return;
    }
    Request req = opt.get();
    Player sender = Bukkit.getPlayer(req.from());
    if (sender == null || !sender.isOnline()) {
      say.no(receiver, Component.translatable("w-essentials.tpa.none"));
      return;
    }
    say.ok(receiver, Component.translatable("w-essentials.tpa.accepted", Argument.string("player", sender.getName())));
    say.ok(sender, Component.translatable("w-essentials.tpa.accepted-sender", Argument.string("player", receiver.getName())));
    int warmup = config.get().tpa().warmupSeconds();
    if (req.here()) {
      teleporter.teleportWithWarmup(receiver, sender.getLocation(), warmup, null);
    } else {
      teleporter.teleportWithWarmup(sender, receiver.getLocation(), warmup, null);
    }
  }

  void deny(Player receiver, String optionalSenderName) {
    Optional<Request> opt = popRequest(receiver, optionalSenderName);
    if (opt.isEmpty()) {
      say.no(receiver, Component.translatable("w-essentials.tpa.none"));
      return;
    }
    Player sender = Bukkit.getPlayer(opt.get().from());
    String name = sender != null ? sender.getName() : "player";
    say.send(receiver, Component.translatable("w-essentials.tpa.denied", Argument.string("player", name)), "cancel");
    if (sender != null && sender.isOnline()) {
      say.no(sender, Component.translatable("w-essentials.tpa.denied-sender", Argument.string("player", receiver.getName())));
    }
  }
}
