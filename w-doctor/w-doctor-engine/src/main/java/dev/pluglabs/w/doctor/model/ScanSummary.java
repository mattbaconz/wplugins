package dev.pluglabs.w.doctor.model;

import java.util.List;

/** Complete result of a WDoctor scan: plugins, host/config readiness findings, and metadata. */
public record ScanSummary(
        String baselineLabel,
        String targetLabel,
        Long kbSerial,
        String accuracyLine,
        List<JarReport> plugins,
        List<ConfigFinding> configFindings) {

    public static final String DEFAULT_ACCURACY_LINE =
            "On 147 plugins for 26.3, 22 of 26 BROKEN calls were confirmed by the developer's next build.";
}
