package dev.pluglabs.w.claims;

import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.api.RegionService.Region;
import dev.pluglabs.w.api.WScheduler;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Removes the claims of players who haven't been online for {@code inactive-days}, as GriefPrevention
 * does. A claim is also kept until it has been in W that long, so imported and restored claims get the
 * same time. Server claims never expire. A claim's subclaims go and come back with it. Each removal is journalled with the claim's
 * trust, and {@link Claims#restore} undoes it.
 */
final class InactiveClaims {

  static final long DAY = 86_400_000L;
  /** How far past the next check {@code /claim inactive} looks. */
  static final long SOON = 7 * DAY;
  /** A minute after the server starts, then twice a day. */
  static final long FIRST_CHECK_TICKS = 1_200;
  static final long CHECK_EVERY_TICKS = 12 * 72_000;
  static final Actor ACTOR = Actor.system("W Claims");

  /**
   * @param lastSeen when the owner was last online, in epoch ms, or 0 for never on this server
   * @param claims sorted by id
   */
  record Owner(UUID owner, long lastSeen, List<Region> claims) {}

  /**
   * @param due claims a check at that time removes, longest-gone owners first
   * @param soon claims it would remove within {@link #SOON} after that
   */
  record Plan(int days, List<Owner> due, List<Owner> soon) {}

  private final Claims claims;
  private final Supplier<ClaimsConfig> config;
  private final Clock clock;
  private final ToLongFunction<UUID> lastSeen;
  private final Function<UUID, String> names;
  private final Logger log;
  private volatile long nextCheck;
  private volatile boolean stopped;

  /** @param lastSeen when a player was last online, now for one who is, or 0 for never. May read player files. */
  InactiveClaims(Claims claims, Supplier<ClaimsConfig> config, Clock clock, ToLongFunction<UUID> lastSeen, Function<UUID, String> names,
      Logger log) {
    this.claims = claims;
    this.config = config;
    this.clock = clock;
    this.lastSeen = lastSeen;
    this.names = names;
    this.log = log;
  }

  /** What a check at {@code at} (epoch ms) removes, and what it would soon after. Blocking: call it off the tick threads. */
  Plan plan(long at) {
    int days = config.get().inactiveDays();
    if (days == 0) {
      return new Plan(0, List.of(), List.of());
    }
    long keep = days * DAY;
    Map<UUID, List<Region>> byOwner = claims.all().stream().filter(r -> !r.subclaim() && !r.owner().equals(Region.SERVER))
        .collect(Collectors.groupingBy(Region::owner));
    List<Owner> due = new ArrayList<>();
    List<Owner> soon = new ArrayList<>();
    byOwner.forEach((owner, owned) -> {
      long seen = lastSeen.applyAsLong(owner);
      Map<Boolean, List<Region>> split = new HashMap<>();
      for (Region r : owned) {
        long until = Math.max(seen, claims.createdAt(r.id())) + keep;
        if (until <= at + SOON) {
          split.computeIfAbsent(until <= at, k -> new ArrayList<>()).add(r);
        }
      }
      split.forEach((now, regions) -> {
        regions.sort(Comparator.comparingLong(Region::id));
        (now ? due : soon).add(new Owner(owner, seen, regions));
      });
    });
    Comparator<Owner> longestGone = Comparator.comparingLong(Owner::lastSeen).thenComparing(Owner::owner);
    due.sort(longestGone);
    soon.sort(longestGone);
    return new Plan(days, due, soon);
  }

  /** What the next scheduled check removes. */
  Plan plan() {
    return plan(nextCheck);
  }

  /** When the next check runs, in epoch ms. */
  long nextCheck() {
    return nextCheck;
  }

  /** Removes every claim that is due now. Blocking: call it off the tick threads. @return how many it removed */
  int sweep() {
    long at = clock.millis();
    Plan plan = plan(at);
    int removed = 0;
    for (Owner o : plan.due()) {
      long away = (at - o.lastSeen()) / DAY;
      String gone = o.lastSeen() == 0 ? "never online on this server" : "not online for " + away + (away == 1 ? " day" : " days");
      List<Long> ids = new ArrayList<>();
      for (Region r : o.claims()) {
        claims.expire(r.id(), ACTOR, gone + "; inactive-days is " + plan.days()).ifPresent(x -> ids.add(r.id()));
      }
      if (!ids.isEmpty()) {
        String name = names.apply(o.owner());
        String who = name == null ? o.owner().toString() : name;
        log.info("Removed " + ids.size() + (ids.size() == 1 ? " claim" : " claims") + " of " + who + " (" + ids.stream().map(String::valueOf)
            .collect(Collectors.joining(", ")) + "), " + gone + ". /claim restore " + who + " brings them back.");
        removed += ids.size();
      }
    }
    return removed;
  }

  // ponytail: counts ticks, so a lagging server checks later than nextCheck says; use wall-clock async delays if that matters.
  /** Checks a minute after the server starts and twice a day after that, until {@link #stop}. */
  void start(WScheduler scheduler) {
    schedule(scheduler, FIRST_CHECK_TICKS);
  }

  void stop() {
    stopped = true;
  }

  private void schedule(WScheduler scheduler, long ticks) {
    nextCheck = clock.millis() + ticks * 50;
    scheduler.runGlobalLater(() -> scheduler.runAsync(() -> {
      if (stopped) {
        return;
      }
      try {
        sweep();
      } catch (RuntimeException e) {
        log.log(Level.SEVERE, "Could not check for inactive claims; trying again in 12 hours", e);
      }
      schedule(scheduler, CHECK_EVERY_TICKS);
    }), ticks);
  }
}
