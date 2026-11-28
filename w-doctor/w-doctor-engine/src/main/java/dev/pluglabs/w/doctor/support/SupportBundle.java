package dev.pluglabs.w.doctor.support;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.pluglabs.w.doctor.model.JarReport;
import dev.pluglabs.w.doctor.model.ScanSummary;
import dev.pluglabs.w.doctor.scan.Reports;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes a local, manually-shareable redacted support bundle ({@code support/<date>.zip}, G12).
 *
 * <p>Never uploads anything and never includes raw plugin configs. Contains:
 * <ul>
 *   <li>the last scan report (Markdown + JSON);</li>
 *   <li>the plugin list (name, version, SHA-256);</li>
 *   <li>Paper version, Java version, and OS family;</li>
 *   <li>the last 500 lines of {@code logs/latest.log}, redacted via {@link RedactionService}.</li>
 * </ul>
 */
public final class SupportBundle {
    private static final int MAX_LOG_LINES = 500;
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private SupportBundle() {}

    public static Path write(Path serverDir, Path outputZip, ScanSummary summary,
            String serverVersion, String javaVersion, String osFamily) throws IOException {
        Files.createDirectories(outputZip.toAbsolutePath().getParent());
        RedactionService redactor = new RedactionService();
        Set<String> players = readUserCachePlayers(serverDir.resolve("usercache.json"));
        String localHost = detectHostname();

        Map<String, Object> env = new LinkedHashMap<>();
        env.put("generatedAt", Instant.now().toString());
        env.put("serverVersion", serverVersion);
        env.put("javaVersion", javaVersion);
        env.put("osFamily", osFamily);
        env.put("pluginCount", summary.plugins().size());

        List<Map<String, String>> pluginList = new ArrayList<>();
        for (JarReport r : Reports.sorted(summary.plugins())) {
            Map<String, String> row = new LinkedHashMap<>();
            row.put("name", r.displayName());
            row.put("version", r.displayVersion());
            row.put("file", r.file());
            row.put("sha256", r.sha256());
            row.put("verdict", r.isBlockedOnly() ? "blocked" : r.compat().toString());
            pluginList.add(row);
        }

        String redactedLog = readAndRedactLog(serverDir.resolve("logs/latest.log"), redactor, players, localHost);

        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(outputZip))) {
            addText(zip, "environment.json", PRETTY.toJson(env) + "\n");
            addText(zip, "plugins.json", PRETTY.toJson(pluginList) + "\n");
            addText(zip, "report.md", Reports.markdown(summary));
            addText(zip, "report.json", Reports.json(summary));
            addText(zip, "latest-redacted.log", redactedLog);
        }
        return outputZip;
    }

    static Set<String> readUserCachePlayers(Path userCache) {
        Set<String> names = new LinkedHashSet<>();
        if (userCache == null || !Files.isRegularFile(userCache)) {
            return names;
        }
        try {
            JsonElement parsed = JsonParser.parseString(Files.readString(userCache, StandardCharsets.UTF_8));
            if (parsed.isJsonArray()) {
                JsonArray arr = parsed.getAsJsonArray();
                for (JsonElement el : arr) {
                    if (el.isJsonObject()) {
                        JsonObject obj = el.getAsJsonObject();
                        if (obj.has("name") && obj.get("name").isJsonPrimitive()) {
                            names.add(obj.get("name").getAsString());
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Unreadable usercache shouldn't block support bundle creation.
        }
        return names;
    }

    private static String readAndRedactLog(Path logFile, RedactionService redactor, Set<String> players, String localHost) {
        if (logFile == null || !Files.isRegularFile(logFile)) {
            return "(logs/latest.log not found)\n";
        }
        try {
            List<String> lines = Files.readAllLines(logFile, StandardCharsets.UTF_8);
            int start = Math.max(0, lines.size() - MAX_LOG_LINES);
            String joined = String.join("\n", lines.subList(start, lines.size()));
            return redactor.redact(joined, players, localHost) + "\n";
        } catch (IOException e) {
            return "(could not read logs/latest.log: " + e.getMessage() + ")\n";
        }
    }

    private static String detectHostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return null;
        }
    }

    private static void addText(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
