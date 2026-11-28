package dev.pluglabs.w.doctor.support;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Redaction service reused from PlugTrace (Apache-2.0) and extended for WDoctor support bundles (G12).
 *
 * <p>Strips secrets, bearer tokens, AWS keys, emails, UUIDs, IPv4 &amp; IPv6 addresses, Windows/home/Linux
 * system paths, hostnames, player names (from usercache.json and join/leave lines), and ANSI/control sequences.
 */
public final class RedactionService {
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(password|passwd|token|api[_-]?key|secret|dsn|webhook|license[_-]?key|private[_-]?key|aws[_-]?access[_-]?key[_-]?id|aws[_-]?secret[_-]?access[_-]?key)\\s*[:=]\\s*\\S+"
    );
    private static final Pattern BEARER = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._\\-]+");
    private static final Pattern AWS_ACCESS_KEY = Pattern.compile("\\b(AKIA|ASIA)[0-9A-Z]{16}\\b");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern UUID = Pattern.compile(
            "(?i)\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b");
    private static final Pattern IPV4 = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?\\b");
    // Full and compressed IPv6 (with optional bracket + port).
    private static final Pattern IPV6 = Pattern.compile(
            "(?i)\\[?(?:(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}|(?:[0-9a-f]{1,4}:){1,7}:|(?:[0-9a-f]{1,4}:){1,6}:[0-9a-f]{1,4}|(?:[0-9a-f]{1,4}:){1,5}(?::[0-9a-f]{1,4}){1,2}|(?:[0-9a-f]{1,4}:){1,4}(?::[0-9a-f]{1,4}){1,3}|::(?:[0-9a-f]{1,4}:){0,5}[0-9a-f]{1,4}|::1)\\]?(?::\\d{1,5})?");
    private static final Pattern WINDOWS_PATH = Pattern.compile("(?i)[A-Z]:\\\\(?:[^\\s\\\\]+\\\\?)+");
    private static final Pattern LINUX_PATH = Pattern.compile(
            "(?<![A-Za-z0-9_])/(?:home|Users|root|srv|var|opt|etc|mnt|tmp)/[^\\s\"'<>|]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern HOSTNAME = Pattern.compile(
            "(?i)\\b[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9-]+)*\\.(?:local|internal|lan|home|corp|localdomain|compute\\.internal|amazonaws\\.com|googleusercontent\\.com)\\b");
    private static final Pattern JOIN_LEAVE = Pattern.compile(
            "([A-Za-z0-9_\\.]{3,24})(\\[/[^\\]]+\\]\\s+logged in with entity id|\\s+(?:joined the game|left the game|lost connection:))");
    private static final Pattern UUID_OF_PLAYER = Pattern.compile(
            "(UUID of player\\s+)([A-Za-z0-9_\\.]{3,24})(\\s+is\\s+)");
    private static final Pattern ANSI_ESCAPE = Pattern.compile("\\u001B\\[[0-?]*[ -/]*[@-~]");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}&&[^\\r\\n\\t]]");

    public String redact(String input) {
        return redact(input, Set.of(), null);
    }

    public String redact(String input, Collection<String> knownPlayers, String localHostname) {
        if (input == null || input.isBlank()) {
            return input;
        }
        String value = ANSI_ESCAPE.matcher(input).replaceAll("");
        value = CONTROL.matcher(value).replaceAll("");

        // Capture any additional player names appearing on join/leave/UUID lines.
        Set<String> players = new LinkedHashSet<>();
        if (knownPlayers != null) {
            for (String p : knownPlayers) {
                if (p != null && p.length() >= 3) {
                    players.add(p);
                }
            }
        }
        Matcher jl = JOIN_LEAVE.matcher(value);
        while (jl.find()) {
            players.add(jl.group(1));
        }
        Matcher uo = UUID_OF_PLAYER.matcher(value);
        while (uo.find()) {
            players.add(uo.group(2));
        }

        value = SECRET.matcher(value).replaceAll("$1=<redacted>");
        value = BEARER.matcher(value).replaceAll("Bearer <redacted>");
        value = AWS_ACCESS_KEY.matcher(value).replaceAll("<aws-key>");
        value = EMAIL.matcher(value).replaceAll("<email>");
        value = UUID.matcher(value).replaceAll("<uuid>");
        value = IPV6.matcher(value).replaceAll("<ip>");
        value = IPV4.matcher(value).replaceAll("<ip>");
        value = WINDOWS_PATH.matcher(value).replaceAll("<path>");
        value = LINUX_PATH.matcher(value).replaceAll("<path>");
        value = HOSTNAME.matcher(value).replaceAll("<host>");

        if (localHostname != null && localHostname.length() >= 3 && !localHostname.equalsIgnoreCase("localhost")) {
            value = Pattern.compile("(?i)(?<![A-Za-z0-9_-])" + Pattern.quote(localHostname) + "(?![A-Za-z0-9_-])")
                    .matcher(value).replaceAll("<host>");
        }
        for (String player : players) {
            value = Pattern.compile("(?i)(?<![A-Za-z0-9_])" + Pattern.quote(player) + "(?![A-Za-z0-9_])")
                    .matcher(value).replaceAll("<player>");
        }
        return value;
    }
}
