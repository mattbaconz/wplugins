package dev.pluglabs.w.doctor.scan;

import com.google.gson.GsonBuilder;
import dev.pluglabs.w.doctor.model.Compat;
import dev.pluglabs.w.doctor.model.ConfigFinding;
import dev.pluglabs.w.doctor.model.JarReport;
import dev.pluglabs.w.doctor.model.RuleHit;
import dev.pluglabs.w.doctor.model.ScanSummary;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Owner-first Markdown, JSON, Discord (<= 1,900 chars), and Console renderings of a WDoctor scan.
 *
 * <p>Implements G8: no noisy REVIEW column in the summary table; capabilities appear neutrally in
 * each plugin's details section with a link to jarsnitch; known malicious SHA-256 hashes trigger
 * an explicit top-of-report alarm.
 */
public final class Reports {
    public static final int DISCORD_LIMIT = 1900;
    private static final int DISCORD_LINE = 110;
    private static final int TABLE_CELL = 80;
    private static final String BLOCKED = "BLOCKED";
    private static final String ISSUE_BASE = "https://github.com/mattbaconz/wplugins/issues/new?template=false-positive.yml";
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[ -/]*[@-~]");
    private static final Pattern UNPRINTABLE = Pattern.compile("[\\p{Cc}\\p{Cf}]+");

    private Reports() {}

    public static String markdown(List<JarReport> reports) {
        return markdown(new ScanSummary(null, null, null, ScanSummary.DEFAULT_ACCURACY_LINE, reports, List.of()));
    }

    public static String markdown(ScanSummary summary) {
        List<JarReport> sorted = sorted(summary.plugins());
        StringBuilder out = new StringBuilder("# WDoctor Readiness Check\n\n");
        if (summary.targetLabel() != null) {
            out.append("Target: **").append(clean(summary.targetLabel(), 80)).append("**");
            if (summary.baselineLabel() != null) {
                out.append(" (baseline: `").append(clean(summary.baselineLabel(), 60)).append("`)");
            }
            if (summary.kbSerial() != null) {
                out.append(" · KB serial `").append(summary.kbSerial()).append("`");
            }
            out.append("\n\n");
        } else {
            out.append("No newer Paper target checked (local health & dependency scan).\n\n");
        }

        // Known-malicious SHA-256 alarm banner (G8).
        List<JarReport> alarms = sorted.stream().filter(r -> r.maliciousAlarm() != null).toList();
        if (!alarms.isEmpty()) {
            out.append("> [!CAUTION]\n");
            for (JarReport r : alarms) {
                out.append("> **").append(clean(r.label(), 80))
                        .append("** matches a known malicious release (`").append(clean(r.maliciousAlarm().name(), 60))
                        .append("`). Remove it and check your server. Source: ")
                        .append(clean(r.maliciousAlarm().sourceUrl(), 160)).append('\n');
            }
            out.append('\n');
        }

        out.append(counts(summary.plugins())).append("\n\n");

        // Host & Paper 26.4 config-merge audit section (G6 + 26.4 #14304).
        if (!summary.configFindings().isEmpty()) {
            out.append("## Host & Server Config Checks\n\n");
            for (ConfigFinding f : summary.configFindings()) {
                out.append("- **").append(f.severity()).append("** `").append(clean(f.code(), 50))
                        .append("` (").append(clean(f.file(), 60)).append("): ")
                        .append(clean(f.message(), 220)).append('\n');
                out.append("  - Fix: ").append(clean(f.fix(), 220)).append('\n');
            }
            out.append('\n');
        }

        List<List<String>> rows = new ArrayList<>();
        for (JarReport report : sorted) {
            String tag = report.isBlockedOnly() ? "blocked" : report.compat().toString();
            String reason = ownerHeadline(report);
            rows.add(List.of(clean(report.displayName(), 40), clean(report.displayVersion(), 20), tag, clean(reason, TABLE_CELL)));
        }
        out.append(table(List.of("Plugin", "Version", "Verdict", "Summary"), rows));
        for (JarReport report : sorted) {
            section(out, report, summary.targetLabel());
        }

        out.append("\n---\n");
        out.append("- A scan can't see protocol or data changes, so test big updates on a copy of your server.\n");
        if (summary.accuracyLine() != null && !summary.accuracyLine().isBlank()) {
            out.append("- Measured accuracy: ").append(summary.accuracyLine()).append('\n');
        }
        return out.toString();
    }

    private static void section(StringBuilder out, JarReport report, String targetLabel) {
        out.append("\n## ").append(clean(report.label(), 110)).append("\n\n");
        out.append("- File: `").append(clean(report.file(), 120)).append("`\n");
        out.append("- SHA-256: ").append(report.sha256() == null ? "-" : "`" + report.sha256() + "`").append('\n');
        out.append("- Verdict: **").append(report.isBlockedOnly() ? "blocked" : report.compat()).append("** — ")
                .append(clean(ownerHeadline(report), 200)).append('\n');
        out.append("- Action: ").append(ownerAction(report)).append('\n');
        if (report.maliciousAlarm() != null) {
            out.append("- **ALARM**: This file matches a known malicious release (`")
                    .append(clean(report.maliciousAlarm().name(), 80))
                    .append("`). Remove it and check your server. Source: ")
                    .append(clean(report.maliciousAlarm().sourceUrl(), 160)).append('\n');
        }
        if (report.fact() != null && report.fact().latestForTarget() != null) {
            out.append("- Known update: **").append(clean(report.fact().latestForTarget(), 40))
                    .append("** adds ").append(clean(report.fact().targetVersion(), 20)).append(" support");
            if (report.fact().projectUrl() != null) {
                out.append(" (").append(clean(report.fact().projectUrl(), 140)).append(')');
            }
            out.append('\n');
        }
        if (report.plugin() != null) {
            out.append("- main: `").append(clean(report.plugin().main(), 120))
                    .append("`, api-version: `").append(clean(report.plugin().apiVersion(), 20)).append("`\n");
            out.append("- depend: ").append(joined(report.plugin().depend()))
                    .append(", softdepend: ").append(joined(report.plugin().softdepend())).append('\n');
            if (!report.plugin().provides().isEmpty()) {
                out.append("- provides: ").append(joined(report.plugin().provides())).append('\n');
            }
            out.append("- authors: ").append(joined(report.plugin().authors()))
                    .append(", website: ").append(clean(report.plugin().website(), 120)).append('\n');
        }
        String mappings = report.manifest().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(Rules.MAPPINGS_ATTRIBUTE))
                .map(Map.Entry::getValue).findFirst().orElse(null);
        out.append("- Mappings attribute: ").append(mappings == null ? "none" : clean(mappings, 40)).append('\n');
        report.notes().forEach(note -> out.append("- Note: ").append(clean(note, 200)).append('\n'));
        report.errors().forEach(error -> out.append("- Error: ").append(clean(error, 200)).append('\n'));
        for (RuleHit hit : report.hits()) {
            out.append("- `").append(hit.rule()).append("` ").append(hit.verdict()).append(": ").append(clean(hit.reason(), 200));
            if (hit.count() > hit.evidence().size()) {
                out.append(" (").append(hit.count()).append(" references)");
            }
            out.append('\n');
            hit.evidence().forEach(evidence -> out.append("  - `").append(clean(evidence, 160)).append("`\n"));
        }
        // G8: neutral capabilities strictly in details, never in the summary.
        if (!report.capabilities().isEmpty()) {
            out.append("- Capabilities observed (neutral; for deep reachability analysis use jarsnitch):\n");
            for (RuleHit cap : report.capabilities()) {
                out.append("  - ").append(clean(cap.reason(), 160)).append(" (`").append(cap.rule()).append("`)\n");
            }
        }
        if (report.compat() == Compat.BROKEN && !report.isBlockedOnly() && !report.hits().isEmpty()) {
            out.append("- [Report wrong verdict](").append(correctionUrl(report, report.hits().get(0), targetLabel)).append(")\n");
        }
    }

    public static String ownerHeadline(JarReport report) {
        if (report.isBlockedOnly()) {
            return "Fine on its own, but " + report.topReason() + ".";
        }
        if (report.compat() == Compat.BROKEN && report.fact() != null && report.fact().latestForTarget() != null) {
            return report.topReason() + " (" + report.fact().latestForTarget() + " adds support)";
        }
        return report.topReason();
    }

    public static String ownerAction(JarReport report) {
        if (report.isBlockedOnly()) {
            return "Update the broken dependency first.";
        }
        return switch (report.compat()) {
            case BROKEN -> report.fact() != null && report.fact().latestForTarget() != null
                    ? "Update to " + report.fact().latestForTarget() + " before upgrading Paper."
                    : "Update it before upgrading the server. If no update exists yet, send the developer this section.";
            case CHECK -> "Test it on a copy of your server before upgrading.";
            case ERROR -> "Download the jar again from its official page.";
            case LIKELY_OK -> "No action needed.";
            case NA -> "None (not a Paper plugin).";
        };
    }

    /** Crisp 4-line console/chat summary matching PUBLIC-SHAPE §2. */
    public static List<String> consoleSummary(ScanSummary summary, String reportPath) {
        List<String> lines = new ArrayList<>();
        String target = summary.targetLabel() == null ? "local health check" : summary.targetLabel();
        String base = summary.baselineLabel() == null ? "" : " (this server runs " + summary.baselineLabel() + ")";
        lines.add("Checked " + summary.plugins().size() + " plugins against " + target + base + ".");

        for (ConfigFinding f : summary.configFindings()) {
            if (f.severity() == ConfigFinding.Severity.BLOCKER) {
                lines.add("BLOCKER (" + f.file() + "): " + f.message());
            }
        }
        for (JarReport r : summary.plugins()) {
            if (r.maliciousAlarm() != null) {
                lines.add("ALARM: " + r.label() + " matches known malicious release " + r.maliciousAlarm().name()
                        + " (" + r.maliciousAlarm().sourceUrl() + ")");
            }
        }

        Map<String, Integer> c = countMap(summary.plugins());
        int rootBroken = c.get(Compat.BROKEN.toString()) - c.get(BLOCKED);
        lines.add("BROKEN " + rootBroken + " · blocked by them " + c.get(BLOCKED)
                + " · CHECK " + c.get(Compat.CHECK.toString())
                + " · LIKELY OK " + c.get(Compat.LIKELY_OK.toString()));

        // Highlight the highest-impact root broken plugin (one that blocks the most dependents, or first root BROKEN).
        sorted(summary.plugins()).stream()
                .filter(r -> r.compat() == Compat.BROKEN && !r.isBlockedOnly())
                .findFirst()
                .ifPresent(first -> {
                    String updateHint = first.fact() != null && first.fact().latestForTarget() != null
                            ? " (" + first.fact().latestForTarget() + " adds it)" : "";
                    lines.add("Start with " + first.label() + ": " + clean(first.topReason(), 90) + updateHint + ".");
                });

        long configWarns = summary.configFindings().stream().filter(f -> f.severity() == ConfigFinding.Severity.WARN).count();
        if (configWarns > 0) {
            lines.add("Config audit: " + configWarns + " Paper upgrade/config-merge warning(s) — see report or /wdoctor audit.");
        }
        if (reportPath != null) {
            lines.add("Full report: " + reportPath);
        }
        return lines;
    }

    public static String json(List<JarReport> reports) {
        return json(new ScanSummary(null, null, null, ScanSummary.DEFAULT_ACCURACY_LINE, reports, List.of()));
    }

    public static String json(ScanSummary summary) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("baseline", summary.baselineLabel());
        root.put("target", summary.targetLabel());
        root.put("kbSerial", summary.kbSerial());
        root.put("accuracyLine", summary.accuracyLine());
        root.put("counts", countMap(summary.plugins()));
        root.put("configFindings", summary.configFindings());
        root.put("plugins", sorted(summary.plugins()));
        return new GsonBuilder().setPrettyPrinting().serializeNulls().disableHtmlEscaping().create().toJson(root);
    }

    public static String discord(List<JarReport> reports) {
        return discord(new ScanSummary(null, null, null, ScanSummary.DEFAULT_ACCURACY_LINE, reports, List.of()));
    }

    /** Compact ticket summary, strictly <= DISCORD_LIMIT characters regardless of scan size. */
    public static String discord(ScanSummary summary) {
        List<JarReport> reports = summary.plugins();
        List<String> lines = new ArrayList<>();
        for (ConfigFinding f : summary.configFindings()) {
            if (f.severity() == ConfigFinding.Severity.BLOCKER) {
                lines.add("- BLOCKER: " + clean(f.message(), DISCORD_LINE).replace("@", "@\u200B"));
            }
        }
        for (JarReport r : sorted(reports)) {
            if (r.maliciousAlarm() != null) {
                lines.add(bullet("ALARM", r, "matches known malicious release " + r.maliciousAlarm().name()));
            }
        }
        for (Compat compat : List.of(Compat.BROKEN, Compat.ERROR, Compat.CHECK)) {
            for (JarReport report : sorted(reports)) {
                if (report.compat() == compat) {
                    String tag = report.isBlockedOnly() ? "blocked" : compat.toString();
                    lines.add(bullet(tag, report, report.topReason()));
                }
            }
        }
        String end = "full report attached";
        StringBuilder out = new StringBuilder("**WDoctor Readiness Check:** ").append(reports.size()).append(" plugins\n")
                .append(counts(reports)).append('\n');
        int reserve = "...and 000000 more\n".length() + end.length();
        int shown = 0;
        for (String line : lines) {
            if (out.length() + line.length() + 1 + reserve > DISCORD_LIMIT) {
                break;
            }
            out.append(line).append('\n');
            shown++;
        }
        if (shown < lines.size()) {
            out.append("...and ").append(lines.size() - shown).append(" more\n");
        }
        return out.append(end).toString();
    }

    private static String correctionUrl(JarReport r, RuleHit hit, String targetLabel) {
        return ISSUE_BASE
                + "&plugin=" + enc(r.displayName())
                + "&version=" + enc(r.displayVersion())
                + "&sha256=" + enc(r.sha256() == null ? "" : r.sha256())
                + "&rule=" + enc(hit.rule())
                + "&target=" + enc(targetLabel == null ? "" : targetLabel);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String bullet(String verdict, JarReport report, String reason) {
        String line = verdict + ": " + report.label() + ": " + reason;
        return "- " + clean(line, DISCORD_LINE).replace("@", "@\u200B");
    }

    public static String counts(List<JarReport> reports) {
        Map<String, Integer> counts = countMap(reports);
        int blocked = counts.remove(BLOCKED);
        return counts.entrySet().stream()
                .map(entry -> entry.getKey() + " " + entry.getValue()
                        + (entry.getKey().equals(Compat.BROKEN.toString()) && blocked > 0 ? " (" + blocked + " blocked by a dependency)" : ""))
                .collect(Collectors.joining(" · "));
    }

    public static Map<String, Integer> countMap(List<JarReport> reports) {
        Map<Compat, Integer> byCompat = new EnumMap<>(Compat.class);
        reports.forEach(report -> byCompat.merge(report.compat(), 1, Integer::sum));
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Compat compat : Compat.values()) {
            counts.put(compat.toString(), byCompat.getOrDefault(compat, 0));
            if (compat == Compat.BROKEN) {
                counts.put(BLOCKED, (int) reports.stream().filter(JarReport::isBlockedOnly).count());
            }
        }
        return counts;
    }

    public static List<JarReport> sorted(List<JarReport> reports) {
        return reports.stream()
                .sorted(Comparator.comparing(JarReport::compat)
                        .thenComparing(JarReport::isBlockedOnly)
                        .thenComparing(JarReport::displayName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    private static String joined(List<String> values) {
        return values.isEmpty() ? "-" : clean(String.join(", ", values), 200);
    }

    public static String table(List<String> headers, List<List<String>> rows) {
        int[] widths = headers.stream().mapToInt(header -> Math.max(header.length(), 3)).toArray();
        for (List<String> row : rows) {
            for (int i = 0; i < widths.length; i++) {
                widths[i] = Math.max(widths[i], row.get(i).length());
            }
        }
        StringBuilder out = new StringBuilder();
        tableRow(out, headers, widths);
        List<String> rule = new ArrayList<>();
        for (int width : widths) {
            rule.add("-".repeat(width));
        }
        tableRow(out, rule, widths);
        rows.forEach(row -> tableRow(out, row, widths));
        return out.toString();
    }

    private static void tableRow(StringBuilder out, List<String> cells, int[] widths) {
        out.append('|');
        for (int i = 0; i < widths.length; i++) {
            out.append(' ').append(cells.get(i)).append(" ".repeat(widths[i] - cells.get(i).length())).append(" |");
        }
        out.append('\n');
    }

    public static String clean(String text, int max) {
        if (text == null) {
            return "-";
        }
        String out = UNPRINTABLE.matcher(ANSI.matcher(text).replaceAll("")).replaceAll(" ").trim()
                .replace('|', '/').replace('`', '\'');
        return out.length() > max ? out.substring(0, max - 3) + "..." : out;
    }
}
