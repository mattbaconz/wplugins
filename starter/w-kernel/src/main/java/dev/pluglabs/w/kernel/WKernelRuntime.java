package dev.pluglabs.w.kernel;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.api.ConfigService;
import dev.pluglabs.w.api.IncompatibleModuleException;
import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.MessageService;
import dev.pluglabs.w.api.PlaceholderService;
import dev.pluglabs.w.api.SemVer;
import dev.pluglabs.w.api.SoundService;
import dev.pluglabs.w.api.WKernel;
import dev.pluglabs.w.api.WScheduler;
import dev.pluglabs.w.api.WStorage;
import dev.pluglabs.w.kernel.config.ConfigHandle;
import dev.pluglabs.w.kernel.config.ConfigWriter;
import dev.pluglabs.w.kernel.config.ModuleConfigs;
import dev.pluglabs.w.kernel.config.Problem;
import dev.pluglabs.w.kernel.journal.Journal;
import dev.pluglabs.w.kernel.placeholder.MiniBridge;
import dev.pluglabs.w.kernel.placeholder.PapiBridge;
import dev.pluglabs.w.kernel.placeholder.Placeholders;
import dev.pluglabs.w.kernel.storage.SqliteStorage;
import dev.pluglabs.w.kernel.studio.StudioBridge;
import dev.pluglabs.w.kernel.studio.StudioHttpServer;
import dev.pluglabs.w.kernel.text.Messages;
import dev.pluglabs.w.kernel.text.ThemeConfig;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.translation.Argument;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Shared W Kernel runtime used by both the standalone {@link WKernelPlugin} and the all-in-one
 * {@code WPlugins} bundle.
 */
public final class WKernelRuntime<C extends Record> implements WKernel, Listener {

  public static final SemVer API_VERSION = SemVer.parse("0.1.0");

  private record Module(String name, String version, String apiRange) {}

  private final JavaPlugin host;
  private final String kernelModuleName;
  private final C defaultConfig;
  private final Function<C, DebugGuard.Mode> guardMode;
  private final ToIntFunction<C> keepDays;

  private final Map<String, Module> modules = new ConcurrentSkipListMap<>(String.CASE_INSENSITIVE_ORDER);
  private DebugGuard guard;
  private ConfigHandle<C> config;
  private ConfigHandle<ThemeConfig> theme;
  private final SoundService sounds = (who, cue) -> theme.get().play(who, cue);
  private ModuleConfigs moduleConfigs;
  private WScheduler scheduler;
  private SqliteStorage storage;
  private Messages messages;
  private Journal journal;
  private Placeholders placeholders;
  private StudioBridge studioBridge;
  private StudioHttpServer studioHttp;
  private final List<Runnable> unhooks = new ArrayList<>();
  private final List<LiteralArgumentBuilder<CommandSourceStack>> subcommands = new ArrayList<>();

  public WKernelRuntime(JavaPlugin host, String kernelModuleName, C defaultConfig,
      Function<C, DebugGuard.Mode> guardMode, ToIntFunction<C> keepDays) {
    this.host = host;
    this.kernelModuleName = kernelModuleName;
    this.defaultConfig = defaultConfig;
    this.guardMode = guardMode;
    this.keepDays = keepDays;
  }

  public void enable() {
    guard = new DebugGuard(() -> guardMode.apply(config.get()), host.getLogger());
    config = new ConfigHandle<>(host.getDataFolder().toPath().resolve("config.yml"), defaultConfig, guard);
    moduleConfigs = new ModuleConfigs(guard);
    theme = new ConfigHandle<>(host.getDataFolder().toPath().resolve("theme.yml"), ThemeConfig.DEFAULTS, guard);
    List<Problem> problems = new ArrayList<>(theme.reload());
    messages = new Messages(guard, theme::get);
    messages.load(host, kernelModuleName);
    List<Problem> configProblems = config.reload();
    problems.addAll(configProblems);
    problems.forEach(p -> host.getLogger().log(p.isError() ? java.util.logging.Level.SEVERE : java.util.logging.Level.WARNING, p.toString()));
    if (configProblems.stream().anyMatch(Problem::isError)) {
      host.getLogger().severe(log("w-kernel.config.defaults"));
    }
    scheduler = new PaperWScheduler(host);
    storage = new SqliteStorage(host.getDataFolder().toPath().resolve("w.db"), host.getLogger());
    storage.describe().whenComplete((what, error) -> {
      if (error != null) {
        host.getLogger().log(java.util.logging.Level.SEVERE, log("w-kernel.storage.failed"), error);
      } else {
        host.getLogger().info(log("w-kernel.storage.ready", Argument.string("what", what)));
      }
    });
    journal = new Journal(storage, Clock.systemUTC());
    journal.ready().whenComplete((ran, error) -> {
      if (error != null) {
        host.getLogger().log(java.util.logging.Level.SEVERE, log("w-kernel.journal.failed"), error);
      }
    });
    studioBridge = new StudioBridge(host, kernelModuleName, config, moduleConfigs, storage, journal);
    host.getServer().getAsyncScheduler().runAtFixedRate(host, t -> prune(), 1, TimeUnit.DAYS.toMinutes(1), TimeUnit.MINUTES);
    host.getServer().getServicesManager().register(WKernel.class, this, host, ServicePriority.Normal);
    host.getServer().getServicesManager().register(MessageService.class, messages, host, ServicePriority.Normal);
    host.getServer().getServicesManager().register(JournalService.class, journal, host, ServicePriority.Normal);
    placeholders = new Placeholders();
    host.getServer().getServicesManager().register(PlaceholderService.class, placeholders, host, ServicePriority.Normal);
    if (host.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
      unhooks.add(PapiBridge.register(host, placeholders));
    }
    if (host.getServer().getPluginManager().isPluginEnabled("MiniPlaceholders")) {
      unhooks.add(MiniBridge.register(host, placeholders));
    }
    host.getServer().getPluginManager().registerEvents(this, host);
    host.getLifecycleManager().registerEventHandler(
        LifecycleEvents.COMMANDS, event -> event.registrar().register(command(), "WPlugins version, modules and reload", List.of("wp")));
  }

  public void disable() {
    // Storage closes last and always, because closing it is what flushes queued writes.
    if (studioHttp != null) {
      quietly(studioHttp::stop);
      studioHttp = null;
    }
    unhooks.forEach(this::quietly);
    unhooks.clear();
    if (storage != null) {
      storage.close();
    }
    if (messages != null) {
      messages.close();
    }
  }

  /** Adds a {@code /wplugins} subcommand. Call it from {@code onEnable}, before commands register. */
  public void addSubcommand(LiteralArgumentBuilder<CommandSourceStack> subcommand) {
    subcommands.add(subcommand);
  }

  public C hostConfig() {
    return config.get();
  }

  private void prune() {
    int days = keepDays.applyAsInt(config.get());
    if (days == 0) {
      return;
    }
    journal.prune(Duration.ofDays(days)).whenComplete((deleted, error) -> {
      if (error != null) {
        host.getLogger().log(java.util.logging.Level.SEVERE, log("w-kernel.journal.prune-failed"), error);
      } else if (deleted > 0) {
        host.getLogger().info(log("w-kernel.journal.pruned", Argument.numeric("count", deleted), Argument.numeric("days", days)));
      }
    });
  }

  private void quietly(Runnable step) {
    try {
      step.run();
    } catch (RuntimeException | LinkageError e) {
      host.getLogger().log(java.util.logging.Level.SEVERE, log("w-kernel.stop-failed"), e);
    }
  }

  private static String log(String key, ComponentLike... args) {
    return Messages.plain(Component.translatable(key, args));
  }

  @EventHandler
  public void onServerLoad(ServerLoadEvent event) {
    guard.arm();
    DebugGuard.Mode mode = guardMode.apply(config.get());
    if (mode != DebugGuard.Mode.OFF) {
      host.getLogger().info(log("w-kernel.guard.on", Argument.string("mode", mode.name().toLowerCase())));
    }
  }

  @EventHandler
  public void onPluginDisable(PluginDisableEvent event) {
    if (event.getPlugin() == host) {
      return;
    }
    modules.remove(event.getPlugin().getName());
    messages.unload(event.getPlugin());
    moduleConfigs.unload(event.getPlugin());
    placeholders.unload(event.getPlugin());
  }

  @Override
  public SemVer apiVersion() {
    return API_VERSION;
  }

  @Override
  public void register(Plugin module, String apiRange) throws IncompatibleModuleException {
    register(module.getName(), module.getPluginMeta().getVersion(), apiRange);
  }

  @Override
  public void register(String name, String version, String apiRange) throws IncompatibleModuleException {
    checkRange(API_VERSION, name + " " + version, name, apiRange);
    modules.put(name, new Module(name, version, apiRange.trim()));
  }

  /** Throws with what to update when {@code kernel} is outside {@code apiRange}. */
  public static void checkRange(SemVer kernel, String who, String name, String apiRange) throws IncompatibleModuleException {
    SemVer min;
    try {
      if (kernel.satisfies(apiRange)) return;
      min = SemVer.parse(apiRange.trim().substring(1));
    } catch (IllegalArgumentException e) {
      throw new IncompatibleModuleException(who + " declares an invalid w-api range: " + e.getMessage());
    }
    String fix = kernel.compareTo(min) < 0
        ? "update the W Kernel to " + min + " or newer"
        : "update " + name + " to a build made for w-api " + kernel;
    throw new IncompatibleModuleException(
        who + " needs w-api " + apiRange.trim() + ", but this W Kernel provides " + kernel + "; " + fix + ".");
  }

  @Override
  public WScheduler scheduler() {
    return scheduler;
  }

  @Override
  public WStorage storage() {
    return storage;
  }

  @Override
  public ConfigService config() {
    return moduleConfigs;
  }

  @Override
  public MessageService messages() {
    return messages;
  }

  @Override
  public JournalService journal() {
    return journal;
  }

  @Override
  public PlaceholderService placeholders() {
    return placeholders;
  }

  @Override
  public SoundService sounds() {
    return sounds;
  }

  @Override
  public void assertOffTickThread(String what) {
    guard.assertOffTickThread(what);
  }

  @Override
  public void assertOwns(Location location, String what) {
    guard.assertOwns(location, what);
  }

  public Placeholders placeholderStore() {
    return placeholders;
  }

  public StudioBridge studioBridge() {
    return studioBridge;
  }

  private LiteralCommandNode<CommandSourceStack> command() {
    var studio = Commands.literal("studio").requires(permission("w.kernel.studio"))
        .then(Commands.literal("export").executes(this::studioExport))
        .then(Commands.literal("preview")
            .then(Commands.argument("file", StringArgumentType.string()).executes(this::studioPreview)))
        .then(Commands.literal("apply")
            .then(Commands.argument("file", StringArgumentType.string()).executes(this::studioApply)))
        .then(Commands.literal("rollback")
            .then(Commands.argument("id", StringArgumentType.word()).executes(this::studioRollback)))
        .then(Commands.literal("serve")
            .executes(ctx -> studioServe(ctx.getSource().getSender(), 38100))
            .then(Commands.argument("port", IntegerArgumentType.integer(1024, 65535))
                .executes(ctx -> studioServe(ctx.getSource().getSender(), IntegerArgumentType.getInteger(ctx, "port")))))
        .then(Commands.literal("stop").executes(this::studioStop));

    var root = Commands.literal("wplugins")
        .requires(permission("w.kernel.version"))
        .executes(this::version)
        .then(Commands.literal("version").executes(this::version))
        .then(Commands.literal("modules").requires(permission("w.kernel.modules")).executes(this::modules))
        .then(Commands.literal("reload").requires(permission("w.kernel.reload")).executes(this::reload))
        .then(studio);
    subcommands.forEach(root::then);
    return root.build();
  }

  private int studioExport(CommandContext<CommandSourceStack> ctx) {
    CommandSender sender = ctx.getSource().getSender();
    scheduler.runAsync(() -> studioBridge.exportSnapshotToDisk().whenComplete((path, err) -> {
      if (err != null) {
        sender.sendMessage(Component.text("Studio export failed: " + err.getMessage(), NamedTextColor.RED));
      } else {
        sender.sendMessage(Component.translatable("w-kernel.studio.exported",
            Argument.string("path", path.toString())));
      }
    }));
    return Command.SINGLE_SUCCESS;
  }

  private int studioPreview(CommandContext<CommandSourceStack> ctx) {
    CommandSender sender = ctx.getSource().getSender();
    String fileArg = StringArgumentType.getString(ctx, "file");
    scheduler.runAsync(() -> {
      Path file = resolvePatchFile(fileArg);
      if (!Files.isRegularFile(file)) {
        sender.sendMessage(Component.translatable("w-kernel.studio.patch-missing", Argument.string("path", file.toString())));
        return;
      }
      try {
        StudioBridge.PatchPlan plan = studioBridge.previewPatch(Files.readString(file, StandardCharsets.UTF_8));
        if (!plan.ok()) {
          plan.errors().forEach(e -> sender.sendMessage(Component.text("ERROR: " + e, NamedTextColor.RED)));
          return;
        }
        if (plan.diffs().isEmpty()) {
          sender.sendMessage(Component.translatable("w-kernel.studio.no-changes"));
          return;
        }
        sender.sendMessage(Component.text("Studio preview (" + plan.diffs().size() + " change(s)):", NamedTextColor.GOLD));
        for (StudioBridge.FieldDiff d : plan.diffs()) {
          sender.sendMessage(Component.text("  " + d.module() + "." + d.path() + ": " + d.before() + " -> " + d.after(), NamedTextColor.GRAY));
        }
      } catch (IOException e) {
        sender.sendMessage(Component.text("Could not read patch: " + e.getMessage(), NamedTextColor.RED));
      }
    });
    return Command.SINGLE_SUCCESS;
  }

  private int studioApply(CommandContext<CommandSourceStack> ctx) {
    CommandSender sender = ctx.getSource().getSender();
    String fileArg = StringArgumentType.getString(ctx, "file");
    scheduler.runAsync(() -> {
      Path file = resolvePatchFile(fileArg);
      if (!Files.isRegularFile(file)) {
        sender.sendMessage(Component.translatable("w-kernel.studio.patch-missing", Argument.string("path", file.toString())));
        return;
      }
      try {
        StudioBridge.ApplyResult res = studioBridge.applyPatch(
            Files.readString(file, StandardCharsets.UTF_8), sender, () -> reloadNow(sender));
        if (!res.ok()) {
          res.errors().forEach(e -> sender.sendMessage(Component.text("ERROR: " + e, NamedTextColor.RED)));
        } else if (res.rollbackId() == null) {
          sender.sendMessage(Component.translatable("w-kernel.studio.no-changes"));
        } else {
          sender.sendMessage(Component.translatable("w-kernel.studio.applied",
              Argument.numeric("count", res.diffs().size()), Argument.string("id", res.rollbackId())));
        }
      } catch (IOException e) {
        sender.sendMessage(Component.text("Could not read patch: " + e.getMessage(), NamedTextColor.RED));
      }
    });
    return Command.SINGLE_SUCCESS;
  }

  private int studioRollback(CommandContext<CommandSourceStack> ctx) {
    CommandSender sender = ctx.getSource().getSender();
    String id = StringArgumentType.getString(ctx, "id");
    scheduler.runAsync(() -> {
      List<String> errs = studioBridge.rollback(id, sender, () -> reloadNow(sender));
      if (!errs.isEmpty()) {
        errs.forEach(e -> sender.sendMessage(Component.text("ERROR: " + e, NamedTextColor.RED)));
      } else {
        sender.sendMessage(Component.translatable("w-kernel.studio.rolled-back", Argument.string("id", id)));
      }
    });
    return Command.SINGLE_SUCCESS;
  }

  private int studioServe(CommandSender sender, int port) {
    if (studioHttp != null) {
      studioHttp.stop();
      studioHttp = null;
    }
    try {
      StudioHttpServer srv = new StudioHttpServer(studioBridge, sender, () -> reloadNow(sender), port);
      srv.start();
      studioHttp = srv;
      sender.sendMessage(Component.translatable("w-kernel.studio.serving",
          Argument.numeric("port", srv.port()), Argument.string("token", srv.token())));
    } catch (IOException e) {
      sender.sendMessage(Component.text("Could not start Studio bridge: " + e.getMessage(), NamedTextColor.RED));
    }
    return Command.SINGLE_SUCCESS;
  }

  private int studioStop(CommandContext<CommandSourceStack> ctx) {
    CommandSender sender = ctx.getSource().getSender();
    if (studioHttp == null) {
      sender.sendMessage(Component.translatable("w-kernel.studio.not-running"));
    } else {
      studioHttp.stop();
      studioHttp = null;
      sender.sendMessage(Component.translatable("w-kernel.studio.stopped"));
    }
    return Command.SINGLE_SUCCESS;
  }

  private Path resolvePatchFile(String arg) {
    Path base = studioBridge.studioDir().toAbsolutePath().normalize();
    Path resolved = base.resolve(arg).normalize();
    if (!resolved.startsWith(base)) {
      // Strictly reject path traversal escaping plugins/WPlugins/studio/.
      return base.resolve("__invalid_traversal__");
    }
    return resolved;
  }

  private static Predicate<CommandSourceStack> permission(String node) {
    return source -> source.getSender().hasPermission(node);
  }

  private int version(CommandContext<CommandSourceStack> ctx) {
    ctx.getSource().getSender().sendMessage(Component.translatable("w-kernel.version",
        Argument.string("kernel", host.getPluginMeta().getVersion()),
        Argument.string("api", API_VERSION.toString()),
        Argument.string("server", host.getServer().getName() + " " + host.getServer().getMinecraftVersion())));
    return Command.SINGLE_SUCCESS;
  }

  private int modules(CommandContext<CommandSourceStack> ctx) {
    CommandSender sender = ctx.getSource().getSender();
    if (modules.isEmpty()) {
      sender.sendMessage(Component.translatable("w-kernel.modules.none"));
    }
    modules.values().forEach(m -> sender.sendMessage(Component.translatable("w-kernel.modules.line",
        Argument.string("name", m.name()),
        Argument.string("version", m.version()),
        Argument.string("range", m.apiRange()))));
    return Command.SINGLE_SUCCESS;
  }

  private int reload(CommandContext<CommandSourceStack> ctx) {
    CommandSender sender = ctx.getSource().getSender();
    scheduler.runAsync(() -> reloadNow(sender));
    return Command.SINGLE_SUCCESS;
  }

  /** Reloads config.yml, theme.yml and every module's messages, tells {@code sender}, and journals it. Blocking I/O. */
  public CompletableFuture<Long> reloadNow(CommandSender sender) {
    C before = config.get();
    List<Problem> problems = new ArrayList<>(config.reload());
    problems.addAll(moduleConfigs.reloadAll());
    problems.addAll(theme.reload());
    boolean failed = problems.stream().anyMatch(Problem::isError);
    problems.addAll(messages.reloadAll());
    Component summary = Component.translatable(failed ? "w-kernel.reload.failed" : "w-kernel.reload.done");
    problems.forEach(p -> {
      host.getLogger().log(p.isError() ? java.util.logging.Level.SEVERE : java.util.logging.Level.WARNING, p.toString());
      sender.sendMessage(Component.translatable(p.isError() ? "w-kernel.reload.error" : "w-kernel.reload.warning",
          Argument.string("problem", p.toString())));
    });
    host.getLogger().info(sender.getName() + ": " + Messages.plain(summary));
    sender.sendMessage(summary);
    sounds.play(sender, failed ? "error" : "success");
    JournalEvent event = new JournalEvent("kernel.reload", JournalEvent.Actor.sender(sender), null, "/wplugins reload",
        ConfigWriter.json(before).toString(), ConfigWriter.json(config.get()).toString());
    return journal.record(kernelModuleName, event).whenComplete((id, error) -> {
      if (error != null) {
        host.getLogger().log(java.util.logging.Level.WARNING,
            log("w-kernel.journal.record-failed", Argument.string("type", event.type())), error);
      }
    });
  }
}
