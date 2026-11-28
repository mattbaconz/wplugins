package dev.pluglabs.w.doctor.model;

import java.util.List;

/**
 * One scan rule that fired on a jar.
 *
 * @param verdict BROKEN, CHECK, N/A, CAPABILITY (neutral details-only), or MALICIOUS (known-bad hash alarm)
 * @param count total matching references; evidence holds at most five of them
 */
public record RuleHit(String rule, String verdict, String reason, int count, List<String> evidence) {
    public static final String BROKEN = "BROKEN";
    public static final String CHECK = "CHECK";
    public static final String NA = "N/A";
    public static final String CAPABILITY = "CAPABILITY";
    public static final String MALICIOUS = "MALICIOUS";
}
