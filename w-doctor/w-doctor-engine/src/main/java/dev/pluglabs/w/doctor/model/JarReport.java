package dev.pluglabs.w.doctor.model;

import dev.pluglabs.w.doctor.kb.KnowledgeBase.MaliciousEntry;
import dev.pluglabs.w.doctor.kb.KnowledgeBase.PluginFact;
import java.util.List;
import java.util.Map;

/**
 * Scan result for one jar.
 *
 * <p>Capabilities (formerly noisy REVIEW hits) live strictly in details and never inflate headline counts.
 * Only a SHA-256 match against a known malicious release triggers {@link #maliciousAlarm()}.
 */
public record JarReport(
        String file,
        String sha256,
        PluginMeta plugin,
        Map<String, String> manifest,
        Compat compat,
        String topReason,
        List<RuleHit> hits,
        List<RuleHit> capabilities,
        MaliciousEntry maliciousAlarm,
        PluginFact fact,
        List<String> notes,
        List<String> errors) {

    public static JarReport of(String file, String sha256, PluginMeta plugin, Map<String, String> manifest,
            List<RuleHit> allHits, MaliciousEntry maliciousAlarm, PluginFact fact,
            List<String> notes, List<String> errors) {
        List<RuleHit> compatHits = allHits.stream()
                .filter(h -> !RuleHit.CAPABILITY.equals(h.verdict()) && !RuleHit.MALICIOUS.equals(h.verdict()))
                .toList();
        List<RuleHit> caps = allHits.stream()
                .filter(h -> RuleHit.CAPABILITY.equals(h.verdict()))
                .toList();
        Compat compat = compat(compatHits, errors);
        return new JarReport(file, sha256, plugin, manifest, compat, topReason(compat, compatHits, errors),
                compatHits, caps, maliciousAlarm, fact, notes, errors);
    }

    public static JarReport of(String file, String sha256, PluginMeta plugin, Map<String, String> manifest,
            List<RuleHit> allHits, List<String> notes, List<String> errors) {
        return of(file, sha256, plugin, manifest, allHits, null, null, notes, errors);
    }

    public static JarReport error(String file, String message) {
        return of(file, null, null, Map.of(), List.of(), null, null, List.of(), List.of(message));
    }

    /** BROKEN beats everything; a partial scan is never reported as fine; then N/A, CHECK, LIKELY OK. */
    static Compat compat(List<RuleHit> hits, List<String> errors) {
        if (firstReason(hits, RuleHit.BROKEN) != null) {
            return Compat.BROKEN;
        }
        if (!errors.isEmpty()) {
            return Compat.ERROR;
        }
        if (firstReason(hits, RuleHit.NA) != null) {
            return Compat.NA;
        }
        return firstReason(hits, RuleHit.CHECK) != null ? Compat.CHECK : Compat.LIKELY_OK;
    }

    private static String topReason(Compat compat, List<RuleHit> hits, List<String> errors) {
        return switch (compat) {
            case BROKEN -> firstReason(hits, RuleHit.BROKEN);
            case ERROR -> errors.get(0);
            case NA -> firstReason(hits, RuleHit.NA);
            case CHECK -> firstReason(hits, RuleHit.CHECK);
            case LIKELY_OK -> "Nothing in its code touches what changed.";
        };
    }

    private static String firstReason(List<RuleHit> hits, String verdict) {
        return hits.stream().filter(hit -> hit.verdict().equals(verdict)).map(RuleHit::reason).findFirst().orElse(null);
    }

    public String displayName() {
        return plugin != null && plugin.name() != null ? plugin.name() : file;
    }

    public String displayVersion() {
        return plugin != null && plugin.version() != null ? plugin.version() : "-";
    }

    public String label() {
        return plugin != null && plugin.version() != null ? displayName() + " " + plugin.version() : displayName();
    }

    public boolean isBlockedOnly() {
        return compat == Compat.BROKEN && !hits.isEmpty() && hits.stream()
                .filter(h -> RuleHit.BROKEN.equals(h.verdict()))
                .allMatch(h -> "DEPEND_BROKEN".equals(h.rule()));
    }
}
