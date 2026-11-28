package dev.pluglabs.w.kernel.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.kernel.DebugGuard;
import dev.pluglabs.w.kernel.KernelConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigHandleTest {

  @TempDir Path dir;

  final DebugGuard off = new DebugGuard(() -> DebugGuard.Mode.OFF, Logger.getAnonymousLogger());

  @Test
  void writesCommentedDefaultsAndSchema() throws IOException {
    ConfigHandle<KernelConfig> h = new ConfigHandle<>(dir.resolve("config.yml"), KernelConfig.DEFAULTS, off);
    assertEquals(List.of(), h.reload());
    String yaml = Files.readString(dir.resolve("config.yml"));
    assertTrue(yaml.startsWith("# yaml-language-server: $schema=config.schema.json\n"), yaml);
    assertTrue(yaml.contains("# off: never check."), yaml);
    assertTrue(Files.readString(dir.resolve("config.schema.json")).contains("\"debug-guard\""));
  }

  @Test
  void aBadReloadKeepsThePreviousValue() throws IOException {
    Path file = dir.resolve("config.yml");
    ConfigHandle<KernelConfig> h = new ConfigHandle<>(file, KernelConfig.DEFAULTS, off);

    Files.writeString(file, "debug-guard: warn\n");
    assertEquals(List.of(), h.reload());
    assertEquals(DebugGuard.Mode.WARN, h.get().debugGuard());

    Files.writeString(file, "debug-guard: loud\n");
    List<Problem> problems = h.reload();
    assertEquals(1, problems.size());
    assertEquals("config.yml:1:14: error: debug-guard must be one of off, warn, fail, got \"loud\"",
        problems.get(0).toString());
    assertEquals(DebugGuard.Mode.WARN, h.get().debugGuard());

    Files.writeString(file, "debug-guard: fail\n");
    assertEquals(List.of(), h.reload());
    assertEquals(DebugGuard.Mode.FAIL, h.get().debugGuard());
  }
}
