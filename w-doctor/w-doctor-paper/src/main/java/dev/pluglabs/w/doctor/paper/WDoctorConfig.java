package dev.pluglabs.w.doctor.paper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Simple self-documenting config for WDoctor ({@code plugins/WDoctor/config.yml}). */
public final class WDoctorConfig {
    public static final String DEFAULT_KB_URL = "https://kb.pluglabs.dev/wdoctor";

    private boolean kbFetch;
    private String kbUrl;
    private int firstStartDelaySeconds;
    private boolean firstStartScanDone;

    public WDoctorConfig(boolean kbFetch, String kbUrl, int firstStartDelaySeconds, boolean firstStartScanDone) {
        this.kbFetch = kbFetch;
        this.kbUrl = kbUrl;
        this.firstStartDelaySeconds = firstStartDelaySeconds;
        this.firstStartScanDone = firstStartScanDone;
    }

    public static WDoctorConfig defaults() {
        return new WDoctorConfig(false, DEFAULT_KB_URL, 60, false);
    }

    public boolean kbFetch() { return kbFetch; }
    public void setKbFetch(boolean kbFetch) { this.kbFetch = kbFetch; }
    public String kbUrl() { return kbUrl; }
    public int firstStartDelaySeconds() { return firstStartDelaySeconds; }
    public boolean firstStartScanDone() { return firstStartScanDone; }
    public void setFirstStartScanDone(boolean done) { this.firstStartScanDone = done; }

    public static WDoctorConfig load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            WDoctorConfig cfg = defaults();
            cfg.save(file);
            return cfg;
        }
        String raw = Files.readString(file, StandardCharsets.UTF_8);
        Object parsed = new Yaml(new SafeConstructor(new LoaderOptions())).load(raw);
        if (!(parsed instanceof Map<?, ?> map)) {
            return defaults();
        }
        boolean fetch = bool(map.get("kb-fetch"), false);
        String url = str(map.get("kb-url"), DEFAULT_KB_URL);
        int delay = integer(map.get("first-start-delay-seconds"), 60);
        boolean done = bool(map.get("first-start-scan-done"), false);
        return new WDoctorConfig(fetch, url, Math.max(0, delay), done);
    }

    public void save(Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        String content = """
                # WDoctor configuration
                # Opt-in daily Knowledge Base fetch (false by default; sends zero server data).
                kb-fetch: %s
                # Static KB host serving latest.json.gz and latest.json.gz.sig.
                kb-url: "%s"
                # Delay after server Done before the one-time first-start scan (seconds).
                first-start-delay-seconds: %d
                # Set to true automatically after the first-start scan completes.
                first-start-scan-done: %s
                """.formatted(kbFetch, kbUrl.replace("\"", ""), firstStartDelaySeconds, firstStartScanDone);
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static boolean bool(Object v, boolean def) {
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) return Boolean.parseBoolean(s.trim());
        return def;
    }

    private static String str(Object v, String def) {
        return v instanceof String s && !s.isBlank() ? s.trim() : def;
    }

    private static int integer(Object v, int def) {
        if (v instanceof Number n) return n.intValue();
        if (v instanceof String s) {
            try { return Integer.parseInt(s.trim()); } catch (NumberFormatException ignored) {}
        }
        return def;
    }
}
