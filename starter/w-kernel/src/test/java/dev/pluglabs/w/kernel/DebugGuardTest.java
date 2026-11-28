package dev.pluglabs.w.kernel;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.pluglabs.w.kernel.config.ConfigHandle;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;

class DebugGuardTest {

  @BeforeEach
  void mock() {
    MockBukkit.mock();
  }

  @AfterEach
  void unmock() {
    MockBukkit.unmock();
  }

  /** The acceptance case: blocking file I/O on the main thread trips the real server check. */
  @Test
  void configReadOnTheMainThreadTrips(@TempDir Path dir) throws Exception {
    DebugGuard guard = new DebugGuard(() -> DebugGuard.Mode.FAIL, Logger.getAnonymousLogger());
    ConfigHandle<KernelConfig> config = new ConfigHandle<>(dir.resolve("config.yml"), KernelConfig.DEFAULTS, guard);

    assertEquals(List.of(), config.reload(), "startup, before arm(), may block");
    guard.arm();
    IllegalStateException e = assertThrows(IllegalStateException.class, config::reload);
    assertEquals("Debug guard: reading config.yml is blocking a tick thread; run it with WScheduler.runAsync.",
        e.getMessage());
    assertEquals(List.of(), CompletableFuture.supplyAsync(config::reload).get(), "off the main thread");
  }

  @Test
  void warnLogsEachProblemOnce() {
    Logger logger = Logger.getAnonymousLogger();
    logger.setUseParentHandlers(false);
    List<LogRecord> records = new ArrayList<>();
    logger.addHandler(new Handler() {
      @Override public void publish(LogRecord r) { records.add(r); }
      @Override public void flush() {}
      @Override public void close() {}
    });
    DebugGuard guard = new DebugGuard(() -> DebugGuard.Mode.WARN, logger);
    guard.arm();
    guard.assertOffTickThread("saving balances");
    guard.assertOffTickThread("saving balances");
    assertEquals(1, records.size());
    assertEquals("Debug guard: saving balances is blocking a tick thread; run it with WScheduler.runAsync.",
        records.get(0).getMessage());
  }

  @Test
  void offAndUnarmedNeverCheck() {
    DebugGuard off = new DebugGuard(() -> DebugGuard.Mode.OFF, Logger.getAnonymousLogger());
    off.arm();
    assertDoesNotThrow(() -> off.assertOffTickThread("x"));
    DebugGuard unarmed = new DebugGuard(() -> DebugGuard.Mode.FAIL, Logger.getAnonymousLogger());
    assertDoesNotThrow(() -> unarmed.assertOffTickThread("x"));
  }

  @Test
  void wrongRegionTrips() {
    DebugGuard guard = new DebugGuard(() -> DebugGuard.Mode.FAIL, Logger.getAnonymousLogger(), () -> false, l -> false);
    guard.arm();
    IllegalStateException e = assertThrows(IllegalStateException.class,
        () -> guard.assertOwns(new Location(null, 10.5, 64, -3.2), "breaking a block"));
    assertEquals("Debug guard: breaking a block touched ? 10,64,-4 from a thread that does not own it; "
        + "run it with WScheduler.runAt.", e.getMessage());
  }
}
