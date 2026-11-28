package dev.pluglabs.w.doctor.paper;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.tree.LiteralCommandNode;
import dev.pluglabs.w.doctor.kb.KbFetcher;
import dev.pluglabs.w.doctor.kb.KbSigner;
import dev.pluglabs.w.doctor.kb.KnowledgeBase;
import dev.pluglabs.w.doctor.kb.PlatformIndex;
import dev.pluglabs.w.doctor.model.ConfigFinding;
import dev.pluglabs.w.doctor.model.JarReport;
import dev.pluglabs.w.doctor.model.ScanSummary;
import dev.pluglabs.w.doctor.scan.ConfigAuditor;
import dev.pluglabs.w.doctor.scan.LinkCheck;
import dev.pluglabs.w.doctor.scan.Platform;
import dev.pluglabs.w.doctor.scan.Reports;
import dev.pluglabs.w.doctor.scan.Scanner;
import dev.pluglabs.w.doctor.support.SupportBundle;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * WDoctor Paper &amp; Purpur plugin (G4): scans {@code plugins/*.jar} asynchronously using ASM
 * (never class-loads), checks host Java 25 readiness (G6) and Paper 26.4 config-merge gotchas,
 * verifies Ed25519-signed KBs (G10), and produces redacted support bundles (G12).
 */
public class WDoctorPlugin extends JavaPlugin implements Listener {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ISO_LOCAL_DATE;

    private WDoctorConfig config;
    private PublicKey pinnedKey;
    private final AtomicReference<KnowledgeBase> activeKb = new AtomicReference<>();
    private final AtomicReference<ScanSummary> lastSummary = new AtomicReference<>();
    private final AtomicReference<String> lastReportPath = new AtomicReference<>();
    private final AtomicBoolean scanning = new AtomicBoolean(false);

    @Override
    public void onEnable() {
        Path data = getDataFolder().toPath();
        try {
            config = WDoctorConfig.load(data.resolve("config.yml"));
        } catch (IOException e) {
            getLogger().warning("Could not read plugins/WDoctor/config.yml, using defaults: " + e.getMessage());
            config = WDoctorConfig.defaults();
        }
        loadPinnedKeyAndKb(data);

        getServer().getPluginManager().registerEvents(this, this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
                event.registrar().register(command(), "WDoctor upgrade readiness scanner", List.of("wdoc")));

        if (config.kbFetch()) {
            getServer().getAsyncScheduler().runAtFixedRate(this, t -> refreshKb(getServer().getConsoleSender()),
                    1, 24, TimeUnit.HOURS);
        }
        getLogger().info("WDoctor " + getPluginMeta().getVersion() + " enabled (" + kbStatusLine() + ").");
    }

    @EventHandler
    public void onServerLoad(ServerLoadEvent event) {
        if (!config.firstStartScanDone()) {
            int delay = config.firstStartDelaySeconds();
            getServer().getAsyncScheduler().runDelayed(this, task -> {
                runScan(getServer().getConsoleSender(), null, true);
                config.setFirstStartScanDone(true);
                try {
                    config.save(getDataFolder().toPath().resolve("config.yml"));
                } catch (IOException e) {
                    getLogger().warning("Could not save first-start flag: " + e.getMessage());
                }
            }, Math.max(1, delay), TimeUnit.SECONDS);
        }
    }

    private LiteralCommandNode<CommandSourceStack> command() {
        return Commands.literal("wdoctor")
                .requires(src -> src.getSender().isOp() || src.getSender().hasPermission("wdoctor.use"))
                .executes(ctx -> {
                    CommandSender s = ctx.getSource().getSender();
                    s.sendMessage(Component.text("WDoctor " + getPluginMeta().getVersion()
                            + " — /wdoctor scan [version] | report | audit | support | kb [on|off|update]", NamedTextColor.GOLD));
                    return Command.SINGLE_SUCCESS;
                })
                .then(Commands.literal("scan")
                        .executes(ctx -> startScan(ctx.getSource().getSender(), null))
                        .then(Commands.argument("version", StringArgumentType.word())
                                .executes(ctx -> startScan(ctx.getSource().getSender(), StringArgumentType.getString(ctx, "version")))))
                .then(Commands.literal("report")
                        .executes(ctx -> showReport(ctx.getSource().getSender())))
                .then(Commands.literal("audit")
                        .executes(ctx -> runAudit(ctx.getSource().getSender())))
                .then(Commands.literal("support")
                        .executes(ctx -> buildSupport(ctx.getSource().getSender())))
                .then(Commands.literal("kb")
                        .executes(ctx -> showKb(ctx.getSource().getSender()))
                        .then(Commands.literal("status").executes(ctx -> showKb(ctx.getSource().getSender())))
                        .then(Commands.literal("on").executes(ctx -> setKbFetch(ctx.getSource().getSender(), true)))
                        .then(Commands.literal("off").executes(ctx -> setKbFetch(ctx.getSource().getSender(), false)))
                        .then(Commands.literal("update").executes(ctx -> {
                            CommandSender s = ctx.getSource().getSender();
                            s.sendMessage(Component.text("[WDoctor] Checking for signed KB update...", NamedTextColor.GRAY));
                            getServer().getAsyncScheduler().runNow(this, t -> refreshKb(s));
                            return Command.SINGLE_SUCCESS;
                        })))
                .build();
    }

    private int startScan(CommandSender sender, String targetVersion) {
        if (!scanning.compareAndSet(false, true)) {
            sender.sendMessage(Component.text("[WDoctor] A scan is already running.", NamedTextColor.YELLOW));
            return Command.SINGLE_SUCCESS;
        }
        sender.sendMessage(Component.text("[WDoctor] Scanning plugins/ on a low-priority async thread...", NamedTextColor.GRAY));
        getServer().getAsyncScheduler().runNow(this, t -> {
            int prevPriority = Thread.currentThread().getPriority();
            try {
                Thread.currentThread().setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
                runScan(sender, targetVersion, false);
            } finally {
                Thread.currentThread().setPriority(prevPriority);
                scanning.set(false);
            }
        });
        return Command.SINGLE_SUCCESS;
    }

    private void runScan(CommandSender sender, String requestedTarget, boolean firstRun) {
        Path serverRoot = Path.of("").toAbsolutePath().normalize();
        Path pluginsDir = getDataFolder().toPath().toAbsolutePath().normalize().getParent();
        KnowledgeBase kb = activeKb.get();
        String mcVersion = getServer().getMinecraftVersion();
        String baselineLabel = getServer().getName() + " " + mcVersion;
        String targetVersion = requestedTarget;
        if (targetVersion == null && kb != null) {
            targetVersion = kb.nextTargetFor(mcVersion).orElse(null);
        }

        try {
            List<JarReport> reports;
            String targetLabel = null;
            PlatformIndex idx = (kb != null && targetVersion != null) ? kb.target(targetVersion).orElse(null) : null;

            if (idx != null) {
                try (Platform baseline = tryOpenServer(serverRoot)) {
                    try (Platform target = idx.isDelta() && baseline != null
                            ? Platform.fromDeltaIndex(idx, baseline)
                            : (idx.isDelta() ? null : Platform.fromIndex(idx))) {
                        if (target != null) {
                            LinkCheck link = new LinkCheck(target, baseline);
                            reports = Scanner.scan(pluginsDir, Scanner.Limits.DEFAULT, link, kb);
                            targetLabel = target.label();
                        } else {
                            reports = Scanner.scan(pluginsDir, Scanner.Limits.DEFAULT, null, kb);
                        }
                    }
                }
            } else {
                reports = Scanner.scan(pluginsDir, Scanner.Limits.DEFAULT, null, kb);
            }

            List<ConfigFinding> configFindings = ConfigAuditor.audit(serverRoot,
                    targetVersion != null ? targetVersion : mcVersion, Runtime.version().feature());

            ScanSummary summary = new ScanSummary(
                    baselineLabel,
                    targetLabel,
                    kb == null ? null : kb.serial(),
                    kb != null && kb.measuredAccuracy() != null ? kb.measuredAccuracy() : ScanSummary.DEFAULT_ACCURACY_LINE,
                    reports,
                    configFindings);

            String slug = targetVersion != null ? targetVersion.replaceAll("[^A-Za-z0-9._-]", "_") : "local";
            String baseName = DAY.format(LocalDate.now()) + "_" + slug;
            Path reportsDir = getDataFolder().toPath().resolve("reports");
            Files.createDirectories(reportsDir);
            Path mdFile = reportsDir.resolve(baseName + ".md");
            Path jsonFile = reportsDir.resolve(baseName + ".json");
            Files.writeString(mdFile, Reports.markdown(summary), StandardCharsets.UTF_8);
            Files.writeString(jsonFile, Reports.json(summary), StandardCharsets.UTF_8);

            String relPath = "plugins/WDoctor/reports/" + baseName + ".md";
            lastSummary.set(summary);
            lastReportPath.set(relPath);

            for (String line : Reports.consoleSummary(summary, relPath)) {
                NamedTextColor color = line.startsWith("ALARM") || line.startsWith("BLOCKER")
                        ? NamedTextColor.RED
                        : line.startsWith("BROKEN") ? NamedTextColor.GOLD : NamedTextColor.GRAY;
                sender.sendMessage(Component.text("[WDoctor] " + line, color));
            }
            if (targetLabel == null) {
                sender.sendMessage(Component.text("[WDoctor] No newer Paper target in KB yet. "
                        + "WDoctor checked installed dependencies, patterns, and server configs.", NamedTextColor.GRAY));
            }
            if (firstRun && !config.kbFetch()) {
                sender.sendMessage(Component.text("[WDoctor] Tip: run /wdoctor kb on to opt into signed daily KB updates (sends zero server data).", NamedTextColor.DARK_GRAY));
            }
        } catch (IOException | RuntimeException e) {
            sender.sendMessage(Component.text("[WDoctor] Scan failed: " + e.getMessage(), NamedTextColor.RED));
            getLogger().warning("Scan failed: " + e.getMessage());
        }
    }

    private static Platform tryOpenServer(Path serverRoot) {
        try {
            return Platform.open(serverRoot);
        } catch (IOException e) {
            return null;
        }
    }

    private int showReport(CommandSender sender) {
        ScanSummary s = lastSummary.get();
        if (s == null) {
            sender.sendMessage(Component.text("[WDoctor] No scan report yet. Run /wdoctor scan.", NamedTextColor.YELLOW));
            return Command.SINGLE_SUCCESS;
        }
        for (String line : Reports.consoleSummary(s, lastReportPath.get())) {
            sender.sendMessage(Component.text("[WDoctor] " + line, NamedTextColor.GRAY));
        }
        return Command.SINGLE_SUCCESS;
    }

    private int runAudit(CommandSender sender) {
        getServer().getAsyncScheduler().runNow(this, t -> {
            Path serverRoot = Path.of("").toAbsolutePath().normalize();
            KnowledgeBase kb = activeKb.get();
            String target = kb != null ? kb.nextTargetFor(getServer().getMinecraftVersion()).orElse("26.4") : "26.4";
            List<ConfigFinding> findings = ConfigAuditor.audit(serverRoot, target, Runtime.version().feature());
            sender.sendMessage(Component.text("[WDoctor] Host & Paper " + target + " config-merge audit ("
                    + findings.size() + " finding(s)):", NamedTextColor.GOLD));
            if (findings.isEmpty()) {
                sender.sendMessage(Component.text("[WDoctor] No blockers or Paper config-merge issues detected.", NamedTextColor.GREEN));
            } else {
                for (ConfigFinding f : findings) {
                    NamedTextColor c = f.severity() == ConfigFinding.Severity.BLOCKER ? NamedTextColor.RED
                            : f.severity() == ConfigFinding.Severity.WARN ? NamedTextColor.YELLOW : NamedTextColor.GRAY;
                    sender.sendMessage(Component.text(" - [" + f.severity() + "] " + f.file() + ": " + f.message(), c));
                    sender.sendMessage(Component.text("   Fix: " + f.fix(), NamedTextColor.GRAY));
                }
            }
        });
        return Command.SINGLE_SUCCESS;
    }

    private int buildSupport(CommandSender sender) {
        getServer().getAsyncScheduler().runNow(this, t -> {
            ScanSummary summary = lastSummary.get();
            if (summary == null) {
                runScan(sender, null, false);
                summary = lastSummary.get();
            }
            if (summary == null) {
                sender.sendMessage(Component.text("[WDoctor] Cannot create support bundle without a scan.", NamedTextColor.RED));
                return;
            }
            Path serverRoot = Path.of("").toAbsolutePath().normalize();
            Path zip = getDataFolder().toPath().resolve("support").resolve(DAY.format(LocalDate.now()) + ".zip");
            try {
                SupportBundle.write(serverRoot, zip, summary,
                        getServer().getName() + " " + getServer().getVersion(),
                        System.getProperty("java.version"),
                        System.getProperty("os.name"));
                sender.sendMessage(Component.text("[WDoctor] Redacted support bundle written to plugins/WDoctor/support/"
                        + zip.getFileName() + " (review before sharing; nothing was uploaded).", NamedTextColor.GREEN));
            } catch (IOException e) {
                sender.sendMessage(Component.text("[WDoctor] Failed to write support bundle: " + e.getMessage(), NamedTextColor.RED));
            }
        });
        return Command.SINGLE_SUCCESS;
    }

    private int showKb(CommandSender sender) {
        sender.sendMessage(Component.text("[WDoctor] " + kbStatusLine(), NamedTextColor.GRAY));
        return Command.SINGLE_SUCCESS;
    }

    private int setKbFetch(CommandSender sender, boolean enabled) {
        config.setKbFetch(enabled);
        getServer().getAsyncScheduler().runNow(this, t -> {
            try {
                config.save(getDataFolder().toPath().resolve("config.yml"));
                sender.sendMessage(Component.text("[WDoctor] Daily signed KB fetch is now "
                        + (enabled ? "ON" : "OFF") + ".", enabled ? NamedTextColor.GREEN : NamedTextColor.YELLOW));
            } catch (IOException e) {
                sender.sendMessage(Component.text("[WDoctor] Failed to save config: " + e.getMessage(), NamedTextColor.RED));
            }
        });
        return Command.SINGLE_SUCCESS;
    }

    private void refreshKb(CommandSender sender) {
        if (pinnedKey == null) {
            sender.sendMessage(Component.text("[WDoctor] No pinned KB public key configured.", NamedTextColor.YELLOW));
            return;
        }
        long serial = activeKb.get() == null ? -1 : activeKb.get().serial();
        Path kbDir = getDataFolder().toPath().resolve("kb");
        try {
            KbFetcher fetcher = new KbFetcher(getPluginMeta().getVersion());
            KbFetcher.FetchResult res = fetcher.fetch(config.kbUrl(), pinnedKey, serial,
                    kbDir.resolve("latest.json.gz"), kbDir.resolve("latest.json.gz.sig"));
            if (res.updated()) {
                activeKb.set(res.kb());
            }
            sender.sendMessage(Component.text("[WDoctor] " + res.message(), NamedTextColor.GREEN));
        } catch (Exception e) {
            sender.sendMessage(Component.text("[WDoctor] KB update check skipped/failed: " + e.getMessage(), NamedTextColor.YELLOW));
        }
    }

    private void loadPinnedKeyAndKb(Path dataDir) {
        try (InputStream keyStream = getResource("kb/wdoctor-kb-public.pem")) {
            if (keyStream != null) {
                pinnedKey = KbSigner.decodePublicKey(new String(keyStream.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            getLogger().warning("Could not load pinned KB public key: " + e.getMessage());
        }

        // Prefer verified downloaded KB on disk if newer than bundled KB.
        KnowledgeBase bundled = loadBundledKb();
        if (bundled != null) {
            activeKb.set(bundled);
        }
        Path diskGz = dataDir.resolve("kb/latest.json.gz");
        Path diskSig = dataDir.resolve("kb/latest.json.gz.sig");
        if (pinnedKey != null && Files.isRegularFile(diskGz) && Files.isRegularFile(diskSig)) {
            long minSerial = activeKb.get() == null ? -1 : activeKb.get().serial();
            try {
                KnowledgeBase verified = KbSigner.verifyAndLoad(
                        Files.readAllBytes(diskGz), Files.readString(diskSig, StandardCharsets.UTF_8), pinnedKey, minSerial);
                activeKb.set(verified);
            } catch (IOException e) {
                getLogger().warning("Ignoring cached KB on disk: " + e.getMessage());
            }
        }
    }

    private KnowledgeBase loadBundledKb() {
        try (InputStream gz = getResource("kb/bundled.json.gz");
             InputStream sig = getResource("kb/bundled.json.gz.sig")) {
            if (gz == null) return null;
            byte[] bytes = gz.readAllBytes();
            if (pinnedKey != null && sig != null) {
                return KbSigner.verifyAndLoad(bytes, new String(sig.readAllBytes(), StandardCharsets.UTF_8), pinnedKey, -1);
            }
            return KnowledgeBase.fromGzipBytes(bytes);
        } catch (Exception e) {
            getLogger().warning("Could not load bundled KB: " + e.getMessage());
            return null;
        }
    }

    private String kbStatusLine() {
        KnowledgeBase kb = activeKb.get();
        String loaded = kb == null ? "no KB loaded" : "KB serial " + kb.serial() + " (" + kb.generatedAt() + ", targets: " + kb.targets().keySet() + ")";
        return loaded + " · auto-fetch: " + (config.kbFetch() ? "ON" : "OFF");
    }
}
