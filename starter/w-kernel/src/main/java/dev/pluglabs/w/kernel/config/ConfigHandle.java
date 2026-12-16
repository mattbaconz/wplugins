package dev.pluglabs.w.kernel.config;

import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.kernel.DebugGuard;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * A live config file. {@link #get()} is always a complete, valid value: a reload with any error
 * keeps the previous one.
 */
public final class ConfigHandle<R extends Record> implements ConfigService.Config<R> {

  private final Path file;
  private final String name;
  private final R defaults;
  private final DebugGuard guard;
  private final AtomicReference<R> current;

  public ConfigHandle(Path file, R defaults, DebugGuard guard) {
    this(file, file.getFileName().toString(), defaults, guard);
  }

  /** @param name the file as problems name it, such as {@code w-economy/config.yml} */
  public ConfigHandle(Path file, String name, R defaults, DebugGuard guard) {
    this.file = file;
    this.name = name;
    this.defaults = defaults;
    this.guard = guard;
    this.current = new AtomicReference<>(defaults);
  }

  @Override
  public R get() {
    return current.get();
  }

  public Path file() {
    return file;
  }

  public String label() {
    return name;
  }

  public R defaults() {
    return defaults;
  }

  public String schemaJson() {
    return ConfigWriter.schemaJson(defaults, file.getFileName().toString());
  }

  public com.google.gson.JsonElement currentJson() {
    return ConfigWriter.json(get());
  }

  public java.util.Set<String> privilegedPaths() {
    return ConfigWriter.privilegedPaths(defaults.getClass());
  }

  /** Validates candidate YAML against this handle's record schema without modifying live state. */
  public ConfigLoader.Result<R> validateYaml(String yaml) {
    return ConfigLoader.load(name, yaml, defaults);
  }

  /** Formats a validated record value back to commented YAML preserving this handle's schema modeline. */
  public String formatYaml(Record value) {
    String fileName = file.getFileName().toString();
    String schemaFile = fileName.replaceFirst("\\.ya?ml$", "") + ".schema.json";
    return ConfigWriter.defaultsYaml(value, schemaFile);
  }

  @Override
  public synchronized void saveAndReload(R value) throws IOException {
    guard.assertOffTickThread("writing " + file.getFileName());
    String yaml = formatYaml(value);
    ConfigLoader.Result<R> result = validateYaml(yaml);
    if (!result.ok()) {
      throw new IOException("Config failed validation: " + result.problems().stream().filter(Problem::isError).findFirst().orElseThrow());
    }
    Path parent = Files.createDirectories(file.toAbsolutePath().getParent());
    Path pending = Files.createTempFile(parent, ".config-", ".yml");
    try {
      Files.writeString(pending, yaml);
      Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      current.set(result.value());
    } finally {
      Files.deleteIfExists(pending);
    }
  }

  @Override
  public synchronized void update(UnaryOperator<R> change) throws IOException {
    Problem error = reload().stream().filter(Problem::isError).findFirst().orElse(null);
    if (error != null) {
      throw new IOException(error.toString());
    }
    saveAndReload(change.apply(get()));
  }

  /**
   * Writes the commented defaults if the file is missing and refreshes the schema beside it, then
   * reads and validates the file. The new value goes live only when there are no errors.
   *
   * <p>Blocking file I/O: call it off the tick threads (startup excepted).
   */
  public synchronized List<Problem> reload() {
    guard.assertOffTickThread("reading " + file.getFileName());
    String fileName = file.getFileName().toString();
    try {
      Path schema = file.resolveSibling(fileName.replaceFirst("\\.ya?ml$", "") + ".schema.json");
      String schemaJson = ConfigWriter.schemaJson(defaults, fileName);
      Files.createDirectories(file.toAbsolutePath().getParent());
      if (Files.notExists(schema) || !Files.readString(schema).equals(schemaJson)) {
        Files.writeString(schema, schemaJson);
      }
      if (Files.notExists(file)) {
        Files.writeString(file, ConfigWriter.defaultsYaml(defaults, schema.getFileName().toString()));
      }
      ConfigLoader.Result<R> result = ConfigLoader.load(name, Files.readString(file), defaults);
      if (result.ok()) current.set(result.value());
      return result.problems();
    } catch (IOException e) {
      return List.of(
          new Problem(Problem.Severity.ERROR, name, 0, 0, "", "could not be read: " + e, "check that it is UTF-8 text"));
    }
  }
}
