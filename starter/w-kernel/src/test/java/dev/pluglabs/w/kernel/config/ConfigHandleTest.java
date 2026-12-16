package dev.pluglabs.w.kernel.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.kernel.DebugGuard;
import dev.pluglabs.w.kernel.KernelConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

  public record Prize(int weight, String item, List<String> commands) {
    static final Prize DEFAULTS = new Prize(1, "stick", List.of());

    public Prize {
      if (weight < 1) throw new IllegalArgumentException("weight must be above 0");
    }
  }

  public record Prizes(Map<String, Prize> prizes) {}

  @Test
  void anEditKeepsWhatTheOwnerChangedByHandSinceTheLastReload() throws IOException {
    Path file = dir.resolve("prizes.yml");
    ConfigHandle<Prizes> h = new ConfigHandle<>(file, new Prizes(Map.of()), off);
    h.reload();
    Files.writeString(file, "prizes:\n  by-hand:\n    weight: 5\n");
    h.update(p -> {
      Map<String, Prize> all = new HashMap<>(p.prizes());
      all.put("in-game", new Prize(2, "apple", List.of()));
      return new Prizes(all);
    });
    Map<String, Prize> expected = Map.of("by-hand", new Prize(5, "stick", List.of()), "in-game", new Prize(2, "apple", List.of()));
    assertEquals(expected, h.get().prizes());
    String yaml = Files.readString(file);
    assertFalse(yaml.contains("commands"), "empty settings are left out of entries: " + yaml);
    assertEquals(List.of(), h.reload());
    assertEquals(expected, h.get().prizes());
  }

  @Test
  void anEditNeverOverwritesAFileWithAnErrorOrSavesABadValue() throws IOException {
    Path file = dir.resolve("prizes.yml");
    ConfigHandle<Prizes> h = new ConfigHandle<>(file, new Prizes(Map.of()), off);
    h.reload();
    String broken = "prizes:\n  half-typed:\n    weight: lots\n";
    Files.writeString(file, broken);
    assertThrows(IOException.class, () -> h.update(p -> new Prizes(Map.of())));
    assertEquals(broken, Files.readString(file));

    String good = "prizes:\n  one:\n    weight: 1\n";
    Files.writeString(file, good);
    assertThrows(IllegalArgumentException.class, () -> h.update(p -> new Prizes(Map.of("one", new Prize(0, "stick", List.of())))));
    assertEquals(good, Files.readString(file));
  }
}
