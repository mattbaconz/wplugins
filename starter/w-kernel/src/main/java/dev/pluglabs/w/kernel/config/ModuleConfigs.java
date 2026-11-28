package dev.pluglabs.w.kernel.config;

import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.kernel.DebugGuard;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;
import org.bukkit.plugin.Plugin;

/** The modules' config files, reloaded with the Kernel's by {@code /wplugins reload}. */
public final class ModuleConfigs implements ConfigService {

  public record Entry(String moduleName, ConfigHandle<?> handle) {}

  private record Opened(Plugin owner, String moduleName, ConfigHandle<?> handle) {}

  private final DebugGuard guard;
  private final List<Opened> opened = new CopyOnWriteArrayList<>();

  public ModuleConfigs(DebugGuard guard) {
    this.guard = guard;
  }

  @Override
  public <R extends Record> Config<R> open(Plugin module, String file, R defaults) {
    return open(module, module.getName(), file, defaults);
  }

  @Override
  public <R extends Record> Config<R> open(Plugin owner, String moduleName, String file, R defaults) {
    boolean bundled = !owner.getName().equalsIgnoreCase(moduleName);
    String folder = moduleName.toLowerCase(Locale.ROOT);
    if (folder.startsWith("w-")) {
      folder = folder.substring(2);
    }
    Path target = bundled
        ? owner.getDataFolder().toPath().resolve(folder).resolve(file)
        : owner.getDataFolder().toPath().resolve(file);
    String label = bundled ? owner.getName() + "/" + folder + "/" + file : moduleName + "/" + file;
    ConfigHandle<R> handle = new ConfigHandle<>(target, label, defaults, guard);
    List<Problem> problems = handle.reload();
    problems.forEach(p -> owner.getLogger().log(p.isError() ? Level.SEVERE : Level.WARNING, p.toString()));
    if (problems.stream().anyMatch(Problem::isError)) {
      owner.getLogger().severe(label + " has errors, so " + moduleName + " is using its defaults until they are fixed.");
    }
    opened.add(new Opened(owner, moduleName, handle));
    return handle;
  }

  public List<Entry> entries() {
    return opened.stream().map(o -> new Entry(o.moduleName(), o.handle())).toList();
  }

  /** Reads every open file again. Blocking file I/O. */
  public List<Problem> reloadAll() {
    List<Problem> problems = new ArrayList<>();
    for (Opened o : opened) {
      problems.addAll(o.handle().reload());
    }
    return problems;
  }

  public void unload(Plugin module) {
    opened.removeIf(o -> o.owner() == module);
  }
}
