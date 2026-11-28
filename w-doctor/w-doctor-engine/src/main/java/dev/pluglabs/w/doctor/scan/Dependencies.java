package dev.pluglabs.w.doctor.scan;

import dev.pluglabs.w.doctor.model.Compat;
import dev.pluglabs.w.doctor.model.JarReport;
import dev.pluglabs.w.doctor.model.PluginMeta;
import dev.pluglabs.w.doctor.model.RuleHit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Folder-wide hard dependency analysis (G1 & G2): resolves {@code provides:}, flags missing hard
 * dependencies, cascades BROKEN to hard dependents as "blocked", and adds notes for soft dependents.
 */
public final class Dependencies {
    public static final String MISSING = "DEPEND_MISSING";
    public static final String BLOCKED = "DEPEND_BROKEN";

    private Dependencies() {}

    public static List<JarReport> apply(List<JarReport> reports) {
        int size = reports.size();
        Map<String, Integer> byName = new HashMap<>();
        for (int i = 0; i < size; i++) {
            PluginMeta plugin = reports.get(i).plugin();
            if (plugin != null) {
                for (String name : names(plugin)) {
                    byName.putIfAbsent(key(name), i);
                }
            }
        }
        long unreadable = reports.stream().filter(report -> report.plugin() == null && !report.errors().isEmpty()).count();

        List<List<RuleHit>> hits = new ArrayList<>();
        List<List<String>> notes = new ArrayList<>();
        boolean[] root = new boolean[size];
        String[] rootReason = new String[size];
        for (int i = 0; i < size; i++) {
            JarReport report = reports.get(i);
            List<RuleHit> combined = new ArrayList<>(report.hits());
            combined.addAll(report.capabilities());
            hits.add(combined);
            notes.add(new ArrayList<>(report.notes()));
            if (report.compat() == Compat.BROKEN) {
                root[i] = true;
                rootReason[i] = report.topReason();
            }
            List<String> missing = hard(report).stream().filter(dep -> !byName.containsKey(key(dep))).distinct().toList();
            if (!missing.isEmpty()) {
                String names = String.join(", ", missing);
                RuleHit hit = unreadable == 0
                        ? new RuleHit(MISSING, RuleHit.BROKEN, "needs " + names + (missing.size() == 1 ? ", which isn't" : ", which aren't")
                                + " installed, so Paper won't enable it", missing.size(), first(missing))
                        : new RuleHit(MISSING, RuleHit.CHECK, "needs " + names + ", which isn't installed or is one of the "
                                + unreadable + " unreadable jars", missing.size(), first(missing));
                hits.get(i).add(hit);
                if (hit.verdict().equals(RuleHit.BROKEN) && !root[i]) {
                    root[i] = true;
                    rootReason[i] = hit.reason();
                }
            }
        }

        boolean[] blocked = new boolean[size];
        for (int i = 0; i < size; i++) {
            List<Integer> chain = chainToBroken(i, reports, byName, root);
            if (chain != null) {
                blocked[i] = true;
                int cause = chain.get(chain.size() - 1);
                StringBuilder reason = new StringBuilder();
                for (int step : chain) {
                    reason.append(reason.isEmpty() ? "needs " : ", which needs ").append(reports.get(step).displayName());
                }
                hits.get(i).add(new RuleHit(BLOCKED, RuleHit.BROKEN, reason.append(", which is BROKEN").toString(), 1,
                        List.of(reports.get(cause).displayName() + ": " + rootReason[cause])));
            }
        }

        for (int i = 0; i < size; i++) {
            PluginMeta plugin = reports.get(i).plugin();
            if (plugin == null) {
                continue;
            }
            for (String dep : plugin.softdepend().stream().distinct().toList()) {
                Integer j = byName.get(key(dep));
                if (j != null && j != i && (root[j] || blocked[j])) {
                    notes.get(i).add("soft-depends on " + reports.get(j).displayName() + ", which is BROKEN: features that use it may fail");
                }
            }
        }

        List<JarReport> out = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            JarReport r = reports.get(i);
            out.add(JarReport.of(r.file(), r.sha256(), r.plugin(), r.manifest(), hits.get(i),
                    r.maliciousAlarm(), r.fact(), notes.get(i), r.errors()));
        }
        return out;
    }

    public static boolean onlyBlocked(JarReport report) {
        return report.isBlockedOnly();
    }

    private static List<Integer> chainToBroken(int from, List<JarReport> reports, Map<String, Integer> byName, boolean[] root) {
        Map<Integer, Integer> parent = new HashMap<>();
        Deque<Integer> queue = new ArrayDeque<>();
        parent.put(from, from);
        queue.add(from);
        while (!queue.isEmpty()) {
            int current = queue.poll();
            for (String dep : hard(reports.get(current))) {
                Integer next = byName.get(key(dep));
                if (next == null || parent.containsKey(next)) {
                    continue;
                }
                parent.put(next, current);
                if (root[next]) {
                    List<Integer> chain = new ArrayList<>();
                    for (int step = next; step != from; step = parent.get(step)) {
                        chain.add(0, step);
                    }
                    return chain;
                }
                queue.add(next);
            }
        }
        return null;
    }

    private static List<String> hard(JarReport report) {
        return report.plugin() == null ? List.of() : report.plugin().depend();
    }

    private static List<String> names(PluginMeta plugin) {
        List<String> names = new ArrayList<>(plugin.provides());
        if (plugin.name() != null) {
            names.add(0, plugin.name());
        }
        return names;
    }

    private static String key(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }

    private static List<String> first(List<String> values) {
        return values.subList(0, Math.min(5, values.size()));
    }
}
