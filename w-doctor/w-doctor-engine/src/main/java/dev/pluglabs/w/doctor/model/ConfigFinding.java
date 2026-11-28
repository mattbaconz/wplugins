package dev.pluglabs.w.doctor.model;

/**
 * One host or server-configuration readiness finding (Java 25 requirement, Paper 26.4 config merge,
 * 26.3 whitelist traps, proxy conflicts).
 */
public record ConfigFinding(Severity severity, String code, String file, String key, String message, String fix) {
    public enum Severity {
        BLOCKER,
        WARN,
        INFO
    }
}
