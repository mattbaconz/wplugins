package dev.pluglabs.w.doctor.scan;

import dev.pluglabs.w.doctor.model.ConfigFinding;
import dev.pluglabs.w.doctor.model.ConfigFinding.Severity;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Host JVM check (G6) + Paper 26.4 config-merge (#14304) &amp; upgrade gotcha auditor.
 *
 * <p>Reads only standard Paper/Spigot/Bukkit server config files (never secrets or plugin configs)
 * and flags concrete blockers or migration traps before the owner upgrades.
 */
public final class ConfigAuditor {
    private static final Pattern MAJOR = Pattern.compile("(\\d+)\\.(\\d+)");

    private ConfigAuditor() {}

    /**
     * Audits the host JVM and (when {@code serverDir} is non-null) the Paper server config files.
     *
     * @param serverDir server root containing server.properties, bukkit.yml, spigot.yml, config/
     * @param targetVersion target Paper version string, e.g. "26.3" or "26.4" (may be null)
     * @param javaMajor running JVM feature version (e.g. 21 or 25), or {@code <= 0} to skip JVM check
     */
    public static List<ConfigFinding> audit(Path serverDir, String targetVersion, int javaMajor) {
        List<ConfigFinding> findings = new ArrayList<>();

        // G6: Java 25 host check for Paper 26.x upgrades.
        if (javaMajor > 0 && isTarget26OrNewer(targetVersion) && javaMajor < 25) {
            findings.add(new ConfigFinding(
                    Severity.BLOCKER,
                    "JAVA_25_REQUIRED",
                    "host",
                    "java.version",
                    "Paper " + targetVersion + " requires Java 25; this server runs Java " + javaMajor + ".",
                    "Switch your startup runtime / Pterodactyl Docker image to Java 25 (Temurin 25) before upgrading."));
        }

        if (serverDir == null || !Files.isDirectory(serverDir)) {
            return findings;
        }

        Properties props = readProperties(serverDir.resolve("server.properties"));
        Map<String, Object> bukkit = readYamlMap(serverDir.resolve("bukkit.yml"));
        Map<String, Object> spigot = readYamlMap(serverDir.resolve("spigot.yml"));
        Map<String, Object> paperGlobal = readYamlMap(serverDir.resolve("config/paper-global.yml"));
        Map<String, Object> paperWorld = readYamlMap(serverDir.resolve("config/paper-world-defaults.yml"));

        // 1. Legacy pre-1.19 paper.yml still sitting in server root.
        if (Files.isRegularFile(serverDir.resolve("paper.yml"))) {
            findings.add(new ConfigFinding(
                    Severity.WARN,
                    "LEGACY_PAPER_YML",
                    "paper.yml",
                    "*",
                    "Legacy root paper.yml exists alongside Paper's config/ directory and is ignored or blocks clean config merge.",
                    "Confirm your settings live in config/paper-global.yml and config/paper-world-defaults.yml, then archive and remove paper.yml."));
        }

        // 2. Paper 26.4 config-merge (#14304): bukkit.yml + spigot.yml + paper-*.yml consolidation checks.
        boolean target264 = isAtLeast(targetVersion, 26, 4);
        Severity mergeSev = target264 ? Severity.WARN : Severity.INFO;

        if (!spigot.isEmpty() && !paperWorld.isEmpty()) {
            Map<String, Object> spigotDefault = mapAt(spigot, "world-settings", "default");
            List<String> overlapping = new ArrayList<>();
            if (spigotDefault.containsKey("merge-radius") && pathExists(paperWorld, "entities", "behavior")) {
                overlapping.add("world-settings.default.merge-radius");
            }
            if (spigotDefault.containsKey("view-distance") && !isDefault(spigotDefault.get("view-distance"))) {
                overlapping.add("world-settings.default.view-distance");
            }
            if (spigotDefault.containsKey("simulation-distance") && !isDefault(spigotDefault.get("simulation-distance"))) {
                overlapping.add("world-settings.default.simulation-distance");
            }
            if (spigotDefault.containsKey("entity-activation-range")) {
                overlapping.add("world-settings.default.entity-activation-range");
            }
            if (!overlapping.isEmpty()) {
                findings.add(new ConfigFinding(
                        mergeSev,
                        "PAPER_26_4_CONFIG_MERGE_OVERLAP",
                        "spigot.yml",
                        String.join(", ", overlapping),
                        "spigot.yml sets world keys (" + String.join(", ", overlapping)
                                + ") affected by Paper's 26.4 config consolidation (bukkit.yml + spigot.yml + paper-*.yml).",
                        "Back up bukkit.yml, spigot.yml and config/ before upgrading to 26.4, and verify world overrides in the merged config."));
            }
        }

        // 3. Deprecated spigot.yml save-structure-info: false (causes world-upgrade data loss).
        Object saveStructure = valueAt(spigot, "world-settings", "default", "save-structure-info");
        if (Boolean.FALSE.equals(saveStructure)) {
            findings.add(new ConfigFinding(
                    Severity.BLOCKER,
                    "SPIGOT_SAVE_STRUCTURE_INFO_FALSE",
                    "spigot.yml",
                    "world-settings.default.save-structure-info",
                    "save-structure-info is false; Minecraft world upgrades cannot reliably migrate witch huts / fortresses / monuments.",
                    "Set save-structure-info: true in spigot.yml before upgrading Minecraft versions."));
        }

        // 4. Proxy mismatch: both spigot.yml bungeecord: true AND paper-global.yml proxies.velocity.enabled: true.
        boolean bungee = Boolean.TRUE.equals(valueAt(spigot, "settings", "bungeecord"));
        boolean velocity = Boolean.TRUE.equals(valueAt(paperGlobal, "proxies", "velocity", "enabled"));
        if (bungee && velocity) {
            findings.add(new ConfigFinding(
                    Severity.BLOCKER,
                    "PROXY_CONFLICT_BUNGEE_VELOCITY",
                    "spigot.yml + config/paper-global.yml",
                    "settings.bungeecord / proxies.velocity.enabled",
                    "Both Spigot bungeecord and Paper Velocity modern forwarding are enabled at once; players may fail auth or lose UUIDs.",
                    "Disable settings.bungeecord in spigot.yml when using Velocity forwarding."));
        }

        // 5. Offline mode without proxy forwarding.
        if (props != null && "false".equalsIgnoreCase(props.getProperty("online-mode", "true").trim())
                && !bungee && !velocity) {
            findings.add(new ConfigFinding(
                    Severity.WARN,
                    "OFFLINE_MODE_NO_PROXY",
                    "server.properties",
                    "online-mode",
                    "online-mode=false with neither Velocity nor BungeeCord enabled in server config.",
                    "If behind a proxy, enable proxies.velocity.enabled in config/paper-global.yml; otherwise set online-mode=true."));
        }

        // 6. Paper 26.3+ whitelist trap: white-list=true but enforce-whitelist=false.
        if (props != null
                && "true".equalsIgnoreCase(props.getProperty("white-list", "false").trim())
                && "false".equalsIgnoreCase(props.getProperty("enforce-whitelist", "false").trim())) {
            findings.add(new ConfigFinding(
                    Severity.WARN,
                    "WHITELIST_NOT_ENFORCED",
                    "server.properties",
                    "enforce-whitelist",
                    "white-list=true but enforce-whitelist=false; players online during reload or upgrade won't be kicked when unlisted.",
                    "Set enforce-whitelist=true in server.properties if this server is private/whitelisted."));
        }

        // 7. bukkit.yml deprecated / merge-sensitive keys.
        if (bukkit.containsKey("settings")) {
            Map<String, Object> bSettings = mapAt(bukkit, "settings");
            if (bSettings.containsKey("allow-end") && Boolean.FALSE.equals(bSettings.get("allow-end"))) {
                findings.add(new ConfigFinding(
                        mergeSev,
                        "BUKKIT_ALLOW_END_OVERRIDE",
                        "bukkit.yml",
                        "settings.allow-end",
                        "bukkit.yml disables The End (settings.allow-end: false); verify this setting carries across Paper's 26.4 config merge.",
                        "Double-check End dimension access after upgrading (or enforce it explicitly in WRules)."));
            }
            if (bSettings.containsKey("query-plugins") && Boolean.TRUE.equals(bSettings.get("query-plugins")) && target264) {
                findings.add(new ConfigFinding(
                        Severity.INFO,
                        "BUKKIT_QUERY_PLUGINS",
                        "bukkit.yml",
                        "settings.query-plugins",
                        "bukkit.yml settings.* keys are part of Paper 26.4's unified config migration.",
                        "Keep a backup of bukkit.yml before running Paper 26.4 for the first time."));
            }
        }

        return findings;
    }

    static boolean isTarget26OrNewer(String targetVersion) {
        return isAtLeast(targetVersion, 26, 0);
    }

    static boolean isAtLeast(String version, int minMajor, int minMinor) {
        if (version == null || version.isBlank()) {
            return false;
        }
        Matcher m = MAJOR.matcher(version);
        if (!m.find()) {
            return false;
        }
        int major = Integer.parseInt(m.group(1));
        int minor = Integer.parseInt(m.group(2));
        return major > minMajor || (major == minMajor && minor >= minMinor);
    }

    private static boolean isDefault(Object val) {
        return val == null || "default".equalsIgnoreCase(String.valueOf(val).trim());
    }

    private static Properties readProperties(Path file) {
        if (!Files.isRegularFile(file)) return null;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
            return p;
        } catch (IOException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readYamlMap(Path file) {
        if (!Files.isRegularFile(file)) return Map.of();
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(raw);
            return loaded instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        } catch (IOException | RuntimeException e) {
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapAt(Map<String, Object> root, String... keys) {
        Object cur = root;
        for (String k : keys) {
            if (!(cur instanceof Map<?, ?> m)) return Map.of();
            cur = m.get(k);
        }
        return cur instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static Object valueAt(Map<String, Object> root, String... keys) {
        Object cur = root;
        for (String k : keys) {
            if (!(cur instanceof Map<?, ?> m)) return null;
            cur = m.get(k);
        }
        return cur;
    }

    private static boolean pathExists(Map<String, Object> root, String... keys) {
        return valueAt(root, keys) != null;
    }
}
