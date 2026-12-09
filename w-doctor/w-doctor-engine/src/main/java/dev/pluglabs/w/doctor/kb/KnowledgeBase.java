package dev.pluglabs.w.doctor.kb;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Signed Knowledge Base ({@code doctor-kb-<serial>.json.gz}) describing known Paper versions,
 * target signature indexes, plugin facts, false-positive overrides, and known-malicious SHA-256 alarms.
 */
public record KnowledgeBase(
        int formatVersion,
        long serial,
        String generatedAt,
        String notice,
        String measuredAccuracy,
        Map<String, VersionLine> versions,
        Map<String, PlatformIndex> targets,
        Map<String, PluginFact> pluginFacts,
        Map<String, List<VerdictOverride>> verdictOverrides,
        Map<String, MaliciousEntry> maliciousHashes) {

    public static final int CURRENT_FORMAT = 1;
    public static final String DEFAULT_NOTICE =
            "Free to use. Redistribute only unmodified with its detached Ed25519 signature.";

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    public record VersionLine(String nextTarget, String latestStable, boolean experimental) {}

    public record PluginFact(
            String project,
            String slug,
            String officialVersion,
            String latestForTarget,
            String targetVersion,
            boolean abandoned,
            String projectUrl) {}

    /** Corrects a confirmed false positive for a specific jar SHA-256 + rule + target version. */
    public record VerdictOverride(String rule, String targetVersion, String newVerdict, String reason) {}

    /** Known malicious release hash with a mandatory public source link (G8). */
    public record MaliciousEntry(String name, String sourceUrl, String summary) {}

    public static KnowledgeBase empty(long serial, String generatedAt) {
        return new KnowledgeBase(CURRENT_FORMAT, serial, generatedAt, DEFAULT_NOTICE,
                "On 147 plugins for 26.3, 22 of 26 BROKEN calls were confirmed by the developer's next build.",
                Map.of(), Map.of(), Map.of(), Map.of(), Map.of());
    }

    public byte[] toGzipBytes() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out);
             OutputStreamWriter writer = new OutputStreamWriter(gz, StandardCharsets.UTF_8)) {
            GSON.toJson(this, writer);
        }
        return out.toByteArray();
    }

    public static KnowledgeBase fromGzipBytes(byte[] gzipBytes) throws IOException {
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(gzipBytes));
             InputStreamReader reader = new InputStreamReader(gz, StandardCharsets.UTF_8)) {
            KnowledgeBase kb = GSON.fromJson(reader, KnowledgeBase.class);
            if (kb == null || kb.formatVersion() != CURRENT_FORMAT) {
                throw new IOException("Unsupported or invalid WDoctor KB format");
            }
            return new KnowledgeBase(
                    kb.formatVersion(),
                    kb.serial(),
                    kb.generatedAt(),
                    kb.notice() == null ? DEFAULT_NOTICE : kb.notice(),
                    kb.measuredAccuracy(),
                    kb.versions() == null ? Map.of() : kb.versions(),
                    kb.targets() == null ? Map.of() : kb.targets(),
                    kb.pluginFacts() == null ? Map.of() : kb.pluginFacts(),
                    kb.verdictOverrides() == null ? Map.of() : kb.verdictOverrides(),
                    kb.maliciousHashes() == null ? Map.of() : kb.maliciousHashes());
        }
    }

    /** Resolves the recommended next Paper target for a server running {@code currentVersion}. */
    public Optional<String> nextTargetFor(String currentVersion) {
        if (currentVersion == null || versions.isEmpty()) {
            return Optional.empty();
        }
        // Try exact, then major.minor (e.g. "26.1.2" -> "26.1", "1.21.11" -> "1.21").
        VersionLine exact = versions.get(currentVersion);
        if (exact != null && exact.nextTarget() != null && !exact.nextTarget().isBlank()) {
            return Optional.of(exact.nextTarget());
        }
        String[] parts = currentVersion.split("\\.");
        if (parts.length >= 2) {
            VersionLine line = versions.get(parts[0] + "." + parts[1]);
            if (line != null && line.nextTarget() != null && !line.nextTarget().isBlank()) {
                return Optional.of(line.nextTarget());
            }
        }
        return Optional.empty();
    }

    public Optional<PlatformIndex> target(String version) {
        if (version == null) return Optional.empty();
        PlatformIndex exact = targets.get(version);
        if (exact != null) return Optional.of(exact);
        return targets.entrySet().stream()
                .filter(e -> e.getKey().startsWith(version + ".") || version.startsWith(e.getKey() + "."))
                .map(Map.Entry::getValue)
                .findFirst();
    }

    public Optional<PluginFact> fact(String sha256) {
        return sha256 == null ? Optional.empty() : Optional.ofNullable(pluginFacts.get(sha256));
    }

    public Optional<MaliciousEntry> malicious(String sha256) {
        return sha256 == null ? Optional.empty() : Optional.ofNullable(maliciousHashes.get(sha256));
    }

    public List<VerdictOverride> overrides(String sha256) {
        return sha256 == null ? List.of() : verdictOverrides.getOrDefault(sha256, List.of());
    }
}
