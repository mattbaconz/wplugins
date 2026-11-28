package dev.pluglabs.w.kernel;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;

/**
 * Catches blocking work on a tick thread and world access from the wrong region. Inactive until
 * {@link #arm()}, because startup runs on the main thread by design.
 */
public final class DebugGuard {

  public enum Mode {
    /** Never check. */
    OFF,
    /** Log each distinct problem once, with a stack trace. */
    WARN,
    /** Throw, for test servers and CI. */
    FAIL
  }

  private final Supplier<Mode> mode;
  private final Logger logger;
  private final BooleanSupplier onTickThread;
  private final Predicate<Location> ownsRegion;
  private final Set<String> warned = ConcurrentHashMap.newKeySet();
  private volatile boolean armed;

  /** Uses the server's checks. On Folia, {@code isPrimaryThread} is true on every tick thread. */
  public DebugGuard(Supplier<Mode> mode, Logger logger) {
    this(mode, logger, Bukkit::isPrimaryThread, Bukkit::isOwnedByCurrentRegion);
  }

  DebugGuard(Supplier<Mode> mode, Logger logger, BooleanSupplier onTickThread, Predicate<Location> ownsRegion) {
    this.mode = mode;
    this.logger = logger;
    this.onTickThread = onTickThread;
    this.ownsRegion = ownsRegion;
  }

  public void arm() {
    armed = true;
  }

  public void assertOffTickThread(String what) {
    if (active() && onTickThread.getAsBoolean()) {
      trip(what + " is blocking a tick thread", "run it with WScheduler.runAsync");
    }
  }

  public void assertOwns(Location location, String what) {
    if (active() && !ownsRegion.test(location)) {
      String where = (location.getWorld() == null ? "?" : location.getWorld().getName())
          + " " + location.getBlockX() + "," + location.getBlockY() + "," + location.getBlockZ();
      trip(what + " touched " + where + " from a thread that does not own it", "run it with WScheduler.runAt");
    }
  }

  private boolean active() {
    return armed && mode.get() != Mode.OFF;
  }

  private void trip(String problem, String fix) {
    String message = "Debug guard: " + problem + "; " + fix + ".";
    if (mode.get() == Mode.FAIL) throw new IllegalStateException(message);
    if (warned.add(problem)) logger.log(Level.WARNING, message, new Throwable("called from"));
  }
}
