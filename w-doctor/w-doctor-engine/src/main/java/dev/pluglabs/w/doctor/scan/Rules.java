package dev.pluglabs.w.doctor.scan;

import dev.pluglabs.w.doctor.kb.KnowledgeBase;
import dev.pluglabs.w.doctor.kb.KnowledgeBase.MaliciousEntry;
import dev.pluglabs.w.doctor.kb.KnowledgeBase.PluginFact;
import dev.pluglabs.w.doctor.kb.KnowledgeBase.VerdictOverride;
import dev.pluglabs.w.doctor.model.JarReport;
import dev.pluglabs.w.doctor.model.PluginMeta;
import dev.pluglabs.w.doctor.model.RuleHit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compatibility rules, G8 neutral capabilities (never inflating summary counts), KB false-positive
 * overrides, KB plugin facts, and known-malicious SHA-256 alarm.
 */
final class Rules {
    static final String MAPPINGS_ATTRIBUTE = "paperweight-mappings-namespace";

    private static final int MAX_EVIDENCE = 5;
    private static final String NMS = "net/minecraft/";
    private static final String CRAFTBUKKIT = "org/bukkit/craftbukkit/";
    private static final Pattern NMS_VERSIONED = Pattern.compile("^net/minecraft/server/v1_\\d+_R\\d+/");
    private static final Pattern CB_VERSIONED = Pattern.compile("^org/bukkit/craftbukkit/v1_\\d+_R\\d+/");
    private static final Pattern REFLECTION = Pattern.compile("net\\.minecraft\\.|org\\.bukkit\\.craftbukkit|v1_\\d+_R\\d+");
    private static final Pattern API_MAJOR = Pattern.compile("^(\\d{1,5})\\.");
    private static final List<String> PACKET_LIBS = List.of("protocollib", "packetevents");
    private static final Map<String, String> SHADED_LIBS = Map.of(
            "de/tr7zw/", "NBT-API",
            "dev/jorel/commandapi/", "CommandAPI",
            "com/cryptomorin/xseries/", "XSeries");
    private static final List<String> EXFIL_STRINGS = List.of("discord.com/api/webhooks", "discordapp.com/api/webhooks", "pastebin.com/raw");
    private static final int OBFUSCATION_MIN_CLASSES = 20;
    private static final double OBFUSCATION_SHARE = 0.6;

    private Rules() {}

    static JarReport report(JarFacts facts, List<RuleHit> linkHits, LinkCheck link, KnowledgeBase kb) {
        List<RuleHit> hits = new ArrayList<>(linkHits);
        if (facts.hasDescriptor) {
            compatibility(facts, link == null ? staticRefs(facts) : link.runnableRefs(facts), hits);
        } else if (facts.opened) {
            hits.add(new RuleHit("NOT_PAPER", RuleHit.NA, notPaperReason(facts), facts.otherDescriptors.size(), facts.otherDescriptors));
        }

        // Apply KB false-positive overrides (matched by jar SHA-256 + rule + targetVersion).
        List<String> notes = new ArrayList<>();
        if (kb != null && facts.sha256 != null) {
            String targetVersion = link == null ? null : link.targetVersion();
            List<VerdictOverride> overrides = kb.overrides(facts.sha256);
            if (!overrides.isEmpty()) {
                hits = applyOverrides(hits, overrides, targetVersion, notes);
            }
        }

        // Neutral capabilities (G8): details-only, never a summary verdict.
        capabilities(facts, hits);

        // Known-malicious SHA-256 alarm (G8): the sole security alarm.
        MaliciousEntry malicious = kb == null ? null : kb.malicious(facts.sha256).orElse(null);
        PluginFact fact = kb == null ? null : kb.fact(facts.sha256).orElse(null);
        if (fact != null && fact.abandoned()) {
            notes.add("No release since the last two Minecraft drops (marked inactive in KB)");
        }
        if (facts.nestedJars > 0) {
            notes.add("contains " + facts.nestedJars + " nested jars, not scanned");
        }
        return JarReport.of(facts.file, facts.sha256, facts.plugin, facts.manifest, hits, malicious, fact, notes, facts.errors);
    }

    private static List<RuleHit> applyOverrides(List<RuleHit> hits, List<VerdictOverride> overrides,
            String targetVersion, List<String> notes) {
        List<RuleHit> out = new ArrayList<>(hits.size());
        for (RuleHit hit : hits) {
            VerdictOverride match = overrides.stream()
                    .filter(o -> o.rule().equalsIgnoreCase(hit.rule()))
                    .filter(o -> o.targetVersion() == null || o.targetVersion().isBlank()
                            || (targetVersion != null && targetVersion.startsWith(o.targetVersion())))
                    .findFirst().orElse(null);
            if (match != null) {
                notes.add("KB override on " + hit.rule() + ": " + match.reason());
                if (!"IGNORE".equalsIgnoreCase(match.newVerdict())) {
                    out.add(new RuleHit(hit.rule(), match.newVerdict(),
                            hit.reason() + " [KB override: " + match.reason() + "]", hit.count(), hit.evidence()));
                }
            } else {
                out.add(hit);
            }
        }
        return out;
    }

    private static String notPaperReason(JarFacts facts) {
        return facts.otherDescriptors.isEmpty() ? "Not a Paper plugin (no plugin.yml or paper-plugin.yml)"
                : "Not a Paper plugin (" + String.join(", ", facts.otherDescriptors) + ")";
    }

    private static void compatibility(JarFacts facts, Map<String, String> types, List<RuleHit> hits) {
        refs(hits, types, "NMS_LEGACY", RuleHit.BROKEN,
                "pre-1.17 versioned NMS, will not load on current Paper", ref -> NMS_VERSIONED.matcher(ref).find());
        refs(hits, types, "CB_VERSIONED", RuleHit.BROKEN,
                "versioned CraftBukkit package, will not load on current Paper", ref -> CB_VERSIONED.matcher(ref).find());

        Predicate<String> nms = ref -> ref.startsWith(NMS) && !NMS_VERSIONED.matcher(ref).find();
        String mojang = "NMS with Mojang names, internals drift between drops";
        if (isMojangNamed(facts)) {
            refs(hits, types, "NMS_MOJANG", RuleHit.CHECK, mojang, nms);
        } else {
            // Minecraft 26.1 ships unobfuscated, so an adapter written for 26 or newer uses Mojang names whatever the jar declares.
            Map<String, String> adapter26 = new TreeMap<>();
            Map<String, String> rest = new TreeMap<>();
            types.forEach((type, user) -> (is26Adapter(user) ? adapter26 : rest).put(type, user));
            refs(hits, adapter26, "NMS_MOJANG", RuleHit.CHECK, mojang, nms);
            refs(hits, rest, "NMS_SPIGOT_MAPPED", RuleHit.BROKEN,
                    "NMS compiled against Spigot mappings, Paper removed its remapper in 26.1", nms);
        }

        refs(hits, types, "CB_INTERNAL", RuleHit.CHECK, "unversioned CraftBukkit internals",
                ref -> ref.startsWith(CRAFTBUKKIT) && !ref.startsWith(CRAFTBUKKIT + "v1_"));
        refs(hits, facts.strings, "REFLECTION_NMS", RuleHit.CHECK, "reflection to NMS or CraftBukkit internals",
                string -> REFLECTION.matcher(string).find());
        packetLibs(facts, hits);
        shadedLibs(facts, hits);
    }

    /**
     * With no target, judge against current Paper. A multi-version library (AnvilGUI) loads only the adapter for the
     * running server, so once the jar has one for 26 or newer, the adapters for 1.x versions are left out.
     */
    private static Map<String, String> staticRefs(JarFacts facts) {
        return facts.classes.stream().anyMatch(Rules::is26Adapter) ? facts.currentRefs : facts.typeRefs;
    }

    private static boolean is26Adapter(String className) {
        String version = LinkCheck.versionOf(className);
        return version != null && !version.startsWith("1.");
    }

    private static boolean isMojangNamed(JarFacts facts) {
        if (facts.mappingsNamespace != null) {
            return facts.mappingsNamespace.trim().toLowerCase(Locale.ROOT).startsWith("mojang");
        }
        return facts.paperPluginYml || declaresApi26OrNewer(facts.plugin);
    }

    private static boolean declaresApi26OrNewer(PluginMeta plugin) {
        if (plugin == null || plugin.apiVersion() == null) {
            return false;
        }
        Matcher major = API_MAJOR.matcher(plugin.apiVersion().trim());
        return major.find() && Integer.parseInt(major.group(1)) >= 26;
    }

    private static void packetLibs(JarFacts facts, List<RuleHit> hits) {
        if (facts.plugin == null) {
            return;
        }
        List<String> dependencies = new ArrayList<>(facts.plugin.depend());
        dependencies.addAll(facts.plugin.softdepend());
        List<String> found = dependencies.stream()
                .filter(dependency -> PACKET_LIBS.contains(dependency.toLowerCase(Locale.ROOT))).distinct().toList();
        if (!found.isEmpty()) {
            hits.add(new RuleHit("PACKET_LIB_DEP", RuleHit.CHECK, "needs " + String.join(", ", found) + " updated first",
                    found.size(), found));
        }
    }

    private static void shadedLibs(JarFacts facts, List<RuleHit> hits) {
        List<String> libs = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        int count = 0;
        for (Map.Entry<String, String> lib : SHADED_LIBS.entrySet().stream().sorted(Map.Entry.comparingByValue()).toList()) {
            List<String> classes = facts.classes.stream()
                    .filter(name -> name.startsWith(lib.getKey()) || name.contains("/" + lib.getKey())).sorted().toList();
            if (!classes.isEmpty()) {
                libs.add(lib.getValue());
                count += classes.size();
                evidence.add(classes.get(0));
            }
        }
        if (!libs.isEmpty()) {
            hits.add(new RuleHit("SHADED_LIB", RuleHit.CHECK, "shaded " + String.join(", ", libs) + ", check its version", count, evidence));
        }
    }

    /** Neutral capability descriptions (G8): never claim "malware", "safe" or "clean". */
    private static void capabilities(JarFacts facts, List<RuleHit> hits) {
        List<String> exec = new ArrayList<>(evidence(facts.calls, call -> call.equals("java/lang/Runtime.exec")));
        exec.addAll(evidence(facts.typeRefs, ref -> ref.equals("java/lang/ProcessBuilder")));
        if (!exec.isEmpty()) {
            hits.add(new RuleHit("SEC_EXEC", RuleHit.CAPABILITY, "Can start programs on the host",
                    exec.size(), exec.stream().limit(MAX_EVIDENCE).toList()));
        }
        refs(hits, facts.calls, "SEC_CLASSLOAD", RuleHit.CAPABILITY, "Loads code at runtime", Rules::loadsCode);
        refs(hits, facts.strings, "SEC_EXFIL", RuleHit.CAPABILITY, "Contains a Discord webhook or paste URL", string -> {
            String lower = string.toLowerCase(Locale.ROOT);
            return EXFIL_STRINGS.stream().anyMatch(lower::contains);
        });
        obfuscation(facts, hits);
    }

    private static boolean loadsCode(String call) {
        String name = call.substring(call.lastIndexOf('.') + 1);
        return name.equals("defineClass") || name.equals("defineHiddenClass")
                || call.equals("java/net/URLClassLoader.<init>") || call.equals("java/net/URLClassLoader.newInstance");
    }

    private static void obfuscation(JarFacts facts, List<RuleHit> hits) {
        List<String> simpleNames = facts.classes.stream()
                .map(name -> name.substring(name.lastIndexOf('/') + 1))
                .filter(name -> !name.contains("$") && !name.equals("package-info")).toList();
        List<String> tiny = simpleNames.stream().filter(name -> name.length() <= 2).sorted().toList();
        if (simpleNames.size() >= OBFUSCATION_MIN_CLASSES && tiny.size() > simpleNames.size() * OBFUSCATION_SHARE) {
            String reason = String.format(Locale.ROOT, "Most class names are 1-2 characters (%d%% of %d classes)",
                    tiny.size() * 100 / simpleNames.size(), simpleNames.size());
            hits.add(new RuleHit("SEC_OBFUSCATED", RuleHit.CAPABILITY, reason, tiny.size(), tiny.stream().limit(MAX_EVIDENCE).toList()));
        }
    }

    private static void refs(List<RuleHit> hits, Map<String, String> source, String rule, String verdict, String reason, Predicate<String> match) {
        List<String> all = evidence(source, match);
        if (!all.isEmpty()) {
            hits.add(new RuleHit(rule, verdict, reason, all.size(), all.stream().limit(MAX_EVIDENCE).toList()));
        }
    }

    private static List<String> evidence(Map<String, String> source, Predicate<String> match) {
        return source.entrySet().stream().filter(entry -> match.test(entry.getKey()))
                .map(entry -> entry.getKey() + " (in " + entry.getValue() + ")").toList();
    }
}
