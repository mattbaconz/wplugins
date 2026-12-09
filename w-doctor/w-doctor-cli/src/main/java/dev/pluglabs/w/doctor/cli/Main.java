package dev.pluglabs.w.doctor.cli;

import dev.pluglabs.w.doctor.kb.KbSigner;
import dev.pluglabs.w.doctor.kb.KnowledgeBase;
import dev.pluglabs.w.doctor.kb.PlatformIndex;
import dev.pluglabs.w.doctor.model.Compat;
import dev.pluglabs.w.doctor.model.ConfigFinding;
import dev.pluglabs.w.doctor.model.JarReport;
import dev.pluglabs.w.doctor.model.ScanSummary;
import dev.pluglabs.w.doctor.scan.ConfigAuditor;
import dev.pluglabs.w.doctor.scan.LinkCheck;
import dev.pluglabs.w.doctor.scan.Platform;
import dev.pluglabs.w.doctor.scan.Reports;
import dev.pluglabs.w.doctor.scan.Scanner;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Command(name = "wdoctor", mixinStandardHelpOptions = true, version = "WDoctor CLI 0.2.0",
        description = "Static Paper upgrade readiness scanner, Paper 26.4 config auditor, and signed KB toolchain. "
                + "Exit codes: 0 ok, 1 --fail-on match, 2 error.",
        subcommands = {Main.Scan.class, Main.Audit.class, Main.Kb.class})
public final class Main implements Runnable {

    public static void main(String[] args) {
        System.setOut(new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8));
        System.exit(commandLine().execute(args));
    }

    static CommandLine commandLine() {
        return new CommandLine(new Main()).setExecutionExceptionHandler((e, command, parsed) -> {
            System.err.println("error: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
            return 2;
        });
    }

    @Override
    public void run() {
        new CommandLine(this).usage(System.out);
    }

    @Command(name = "scan", description = "Scan a plugin jar, plugins/ folder, or .zip for Paper upgrade break risk.")
    static final class Scan implements Callable<Integer> {
        @Parameters(paramLabel = "<path>", description = "A plugin jar, a plugins/ directory, or a .zip of plugins.")
        Path path;

        @Option(names = "--md", paramLabel = "FILE", description = "Write full Markdown report to FILE.")
        Path markdown;

        @Option(names = "--json", paramLabel = "FILE", description = "Write full JSON report to FILE.")
        Path json;

        @Option(names = "--discord", description = "Print compact <=1900-char Discord summary.")
        boolean discord;

        @Option(names = "--against", paramLabel = "SERVER", description = "Booted target Paper server folder or jar.")
        Path against;

        @Option(names = "--baseline", paramLabel = "SERVER",
                description = "Booted baseline Paper server folder or jar (default: the server that <path> sits in, when it has been started once).")
        Path baseline;

        @Option(names = "--kb", paramLabel = "FILE", description = "Path to doctor-kb-<serial>.json.gz (default without --against: the signed KB built into this jar).")
        Path kbFile;

        @Option(names = "--kb-sig", paramLabel = "SIG", description = "Detached Ed25519 .sig file (defaults to <kb>.sig when --kb-pubkey is set).")
        Path kbSig;

        @Option(names = "--kb-pubkey", paramLabel = "B64|FILE", description = "Verify --kb against this Ed25519 public key before loading.")
        String kbPubkey;

        @Option(names = "--target", paramLabel = "VERSION", description = "Target Paper version to select from --kb (e.g. 26.3 or 26.4).")
        String targetVersion;

        @Option(names = "--server-dir", paramLabel = "DIR", description = "Server root to run host/config-merge audit against.")
        Path serverDir;

        @Option(names = "--java-version", paramLabel = "MAJOR", defaultValue = "0",
                description = "Override host Java major version for G6 check (default: auto when --server-dir set).")
        int javaVersion;

        enum FailOn {
            broken(Compat.BROKEN), check(Compat.CHECK);
            final Compat worst;
            FailOn(Compat worst) { this.worst = worst; }
        }

        @Option(names = "--fail-on", paramLabel = "broken|check", description = "Exit 1 when any plugin matches (for CI).")
        FailOn failOn;

        @Override
        public Integer call() throws IOException {
            if (!Files.exists(path)) throw new IllegalArgumentException("Not found: " + path);
            boolean builtInKb = kbFile == null && against == null;
            KnowledgeBase kb = builtInKb ? loadBuiltInKb() : loadKb();
            if (baseline != null && against == null && kb == null) {
                throw new IllegalArgumentException("--baseline needs --against or --kb");
            }

            List<JarReport> reports;
            String baseLabel = null;
            String targetLabel = null;
            String effectiveTargetVersion = targetVersion;

            if (against != null) {
                try (Platform target = Platform.open(against);
                     Platform base = baseline == null ? null : Platform.open(baseline)) {
                    LinkCheck link = new LinkCheck(target, base);
                    reports = Scanner.scan(path, Scanner.Limits.DEFAULT, link, kb);
                    baseLabel = link.baselineLabel();
                    targetLabel = link.targetLabel();
                    if (effectiveTargetVersion == null) effectiveTargetVersion = link.targetVersion();
                }
            } else if (kb != null) {
                Platform base = baseline != null ? Platform.open(baseline) : serverAround(path);
                try {
                    String resolvedTarget = targetVersion;
                    if (resolvedTarget == null && base != null) {
                        resolvedTarget = kb.nextTargetFor(base.label()).orElse(null);
                    }
                    if (resolvedTarget == null && !kb.targets().isEmpty()) {
                        resolvedTarget = kb.targets().keySet().iterator().next();
                    }
                    PlatformIndex idx = resolvedTarget == null ? null : kb.target(resolvedTarget).orElse(null);
                    if (targetVersion != null && idx == null) {
                        throw new IllegalArgumentException("The KB has no Paper " + targetVersion + " data. It has: "
                                + String.join(", ", kb.targets().keySet()));
                    }
                    if (idx != null && idx.isDelta() && base == null) {
                        // The KB stores only what changed since the server's current Paper, so it needs that server.
                        String hint = "scan <server>/plugins of a server that has been started once, or pass --baseline <server folder>";
                        if (!builtInKb) {
                            throw new IllegalArgumentException("The Paper " + idx.version() + " data compares against your server's current Paper: " + hint + ".");
                        }
                        System.err.println("note: no started server found around " + path + ", so this is a static scan only. "
                                + "For the Paper " + idx.version() + " check, " + hint + ".");
                        idx = null;
                    }
                    if (idx == null) {
                        reports = Scanner.scan(path, Scanner.Limits.DEFAULT, null, kb);
                    } else {
                        try (Platform target = idx.isDelta() ? Platform.fromDeltaIndex(idx, base) : Platform.fromIndex(idx)) {
                            LinkCheck link = new LinkCheck(target, base);
                            if (idx.isDelta() && !idx.deltaFrom().equals(link.baselineVersion())) {
                                // Printed to stderr only; move it into the report if owners miss it.
                                System.err.println("note: the KB covers what changed from Paper " + idx.deltaFrom() + " to " + idx.version()
                                        + ", and this server runs " + (link.baselineVersion() == null ? "an unknown version" : link.baselineVersion())
                                        + ", so changes outside that range are not checked. For a full check, add --against <a booted "
                                        + idx.version() + " server folder>.");
                            }
                            reports = Scanner.scan(path, Scanner.Limits.DEFAULT, link, kb);
                            baseLabel = link.baselineLabel();
                            targetLabel = link.targetLabel();
                            effectiveTargetVersion = idx.version();
                        }
                    }
                } finally {
                    if (base != null) base.close();
                }
            } else {
                reports = Scanner.scan(path, Scanner.Limits.DEFAULT, null, null);
            }

            if (reports.isEmpty()) {
                throw new IllegalArgumentException("No plugin jars found in " + path);
            }

            int jvm = javaVersion > 0 ? javaVersion : (serverDir != null ? Runtime.version().feature() : 0);
            List<ConfigFinding> configFindings = ConfigAuditor.audit(serverDir, effectiveTargetVersion, jvm);
            ScanSummary summary = new ScanSummary(
                    baseLabel,
                    targetLabel,
                    kb == null ? null : kb.serial(),
                    kb != null && kb.measuredAccuracy() != null ? kb.measuredAccuracy() : ScanSummary.DEFAULT_ACCURACY_LINE,
                    reports,
                    configFindings);

            String md = Reports.markdown(summary);
            if (markdown != null) writeText(markdown, md);
            if (json != null) writeText(json, Reports.json(summary));
            System.out.println(discord ? Reports.discord(summary) : md);

            if (failOn != null) {
                long matched = reports.stream().filter(r -> r.compat().compareTo(failOn.worst) <= 0).count();
                if (matched > 0) {
                    System.err.println("--fail-on " + failOn + ": " + matched + " plugin(s) matched");
                    return 1;
                }
            }
            return 0;
        }

        /** {@code <server>/plugins} or a jar in it, scanned on its own: the started server it sits in is the baseline. */
        private static Platform serverAround(Path path) {
            Path folder = path.toAbsolutePath().normalize();
            if (!Files.isDirectory(folder)) folder = folder.getParent();
            Path server = folder == null ? null : folder.getParent();
            if (server == null || !Files.isDirectory(server.resolve("versions"))) return null;
            try {
                return Platform.open(server);
            } catch (IOException | RuntimeException e) {
                return null;
            }
        }

        /** The same signed KB the plugin ships, verified against its pinned key. */
        private static KnowledgeBase loadBuiltInKb() throws IOException {
            try (InputStream gz = Main.class.getResourceAsStream("/kb/bundled.json.gz");
                 InputStream sig = Main.class.getResourceAsStream("/kb/bundled.json.gz.sig");
                 InputStream pem = Main.class.getResourceAsStream("/kb/wdoctor-kb-public.pem")) {
                if (gz == null || sig == null || pem == null) {
                    throw new IOException("this jar has no built-in KB; pass --kb or --against");
                }
                PublicKey key = KbSigner.decodePublicKey(new String(pem.readAllBytes(), StandardCharsets.UTF_8));
                return KbSigner.verifyAndLoad(gz.readAllBytes(), new String(sig.readAllBytes(), StandardCharsets.UTF_8), key, -1);
            }
        }

        private KnowledgeBase loadKb() throws IOException {
            if (kbFile == null) return null;
            byte[] gz = Files.readAllBytes(kbFile);
            if (kbPubkey != null && !kbPubkey.isBlank()) {
                PublicKey key = readPublicKey(kbPubkey);
                Path sigPath = kbSig != null ? kbSig : kbFile.resolveSibling(kbFile.getFileName() + ".sig");
                String sig = Files.readString(sigPath, StandardCharsets.UTF_8);
                return KbSigner.verifyAndLoad(gz, sig, key, -1);
            }
            return KnowledgeBase.fromGzipBytes(gz);
        }
    }

    @Command(name = "audit", description = "Run host JVM (G6) and Paper 26.4 config-merge (#14304) audit on a server directory.")
    static final class Audit implements Callable<Integer> {
        @Parameters(paramLabel = "<server-dir>", description = "Server root directory.")
        Path serverDir;

        @Option(names = "--target", paramLabel = "VERSION", defaultValue = "26.4", description = "Target Paper version (default: 26.4).")
        String targetVersion;

        @Option(names = "--java-version", paramLabel = "MAJOR", defaultValue = "0", description = "Host Java major version (default: current JVM).")
        int javaVersion;

        @Option(names = "--json", description = "Emit JSON instead of Markdown.")
        boolean json;

        @Override
        public Integer call() {
            int jvm = javaVersion > 0 ? javaVersion : Runtime.version().feature();
            List<ConfigFinding> findings = ConfigAuditor.audit(serverDir, targetVersion, jvm);
            if (json) {
                System.out.println(new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(findings));
            } else {
                System.out.println("# WDoctor Config & Host Audit (target Paper " + targetVersion + ", Java " + jvm + ")\n");
                if (findings.isEmpty()) {
                    System.out.println("No blockers or Paper config-merge issues found.");
                } else {
                    for (ConfigFinding f : findings) {
                        System.out.println("- [" + f.severity() + "] " + f.code() + " (" + f.file() + "): " + f.message());
                        System.out.println("  Fix: " + f.fix());
                    }
                }
            }
            return findings.stream().anyMatch(f -> f.severity() == ConfigFinding.Severity.BLOCKER) ? 1 : 0;
        }
    }

    @Command(name = "kb", description = "Build, sign, verify, and inspect Ed25519-signed WDoctor Knowledge Bases.",
            subcommands = {Kb.Keygen.class, Kb.Build.class, Kb.Sign.class, Kb.Verify.class, Kb.Info.class})
    static final class Kb implements Runnable {
        @Override
        public void run() {
            new CommandLine(this).usage(System.out);
        }

        @Command(name = "keygen", description = "Generate an offline Ed25519 signing keypair.")
        static final class Keygen implements Callable<Integer> {
            @Option(names = "--out-dir", required = true, description = "Output folder for wdoctor-kb-private.pem and wdoctor-kb-public.pem.")
            Path outDir;

            @Override
            public Integer call() throws IOException {
                Files.createDirectories(outDir);
                KeyPair kp = KbSigner.generateKeyPair();
                Files.writeString(outDir.resolve("wdoctor-kb-private.pem"),
                        KbSigner.toPem("PRIVATE KEY", kp.getPrivate().getEncoded()), StandardCharsets.UTF_8);
                Files.writeString(outDir.resolve("wdoctor-kb-public.pem"),
                        KbSigner.toPem("PUBLIC KEY", kp.getPublic().getEncoded()), StandardCharsets.UTF_8);
                System.out.println("Generated Ed25519 keypair in " + outDir.toAbsolutePath());
                System.out.println("Public key (base64): " + KbSigner.encodePublicKey(kp.getPublic()));
                return 0;
            }
        }

        @Command(name = "build", description = "Build a compressed KB index from a booted Paper server folder (full or removal-only delta).")
        static final class Build implements Callable<Integer> {
            @Option(names = "--server", required = true, description = "Booted target Paper server folder (has versions/ and libraries/).")
            Path serverDir;

            @Option(names = "--version", required = true, description = "Target version label (e.g. 26.3 or 26.4).")
            String version;

            @Option(names = "--build", defaultValue = "", description = "Target Paper build number.")
            String build;

            @Option(names = "--experimental", description = "Mark this target build as experimental.")
            boolean experimental;

            @Option(names = "--delta-from-server", description = "Optional baseline server folder to emit a G16 removal-only delta index.")
            Path deltaFromServer;

            @Option(names = "--delta-from-version", description = "Baseline version label for --delta-from-server.")
            String deltaFromVersion;

            @Option(names = "--serial", defaultValue = "1", description = "Monotonic KB serial number.")
            long serial;

            @Option(names = "--out", required = true, description = "Output .json.gz path.")
            Path out;

            @Option(names = "--sign-key", description = "Optional private key PEM to also write <out>.sig.")
            Path signKey;

            @Option(names = "--merge", description = "Existing KB to extend: keeps its targets and version lines, adds this target, and points its newest line here.")
            Path merge;

            @Override
            public Integer call() throws IOException {
                PlatformIndex idx = deltaFromServer != null
                        ? PlatformIndex.delta(deltaFromServer, serverDir,
                                deltaFromVersion != null ? deltaFromVersion : deltaFromServer.getFileName().toString(),
                                version, build, experimental)
                        : PlatformIndex.fromServer(serverDir, version, build, experimental);

                Map<String, KnowledgeBase.VersionLine> lines = new LinkedHashMap<>();
                Map<String, PlatformIndex> targets = new LinkedHashMap<>();
                targets.put(version, idx); // newest first: scan falls back to the first target
                KnowledgeBase base = null;
                if (merge != null) {
                    base = KnowledgeBase.fromGzipBytes(Files.readAllBytes(merge));
                    if (serial <= base.serial()) {
                        throw new IllegalArgumentException("--serial must be above the merged KB's serial " + base.serial());
                    }
                    base.targets().forEach(targets::putIfAbsent);
                    // The merged KB's last line (nextTarget null) was its newest version; it now upgrades to this target.
                    base.versions().forEach((line, v) -> lines.put(line, v.nextTarget() == null
                            ? new KnowledgeBase.VersionLine(version, v.latestStable(), experimental) : v));
                } else {
                    lines.put("1.21", new KnowledgeBase.VersionLine(version, version, experimental));
                    lines.put("26.1", new KnowledgeBase.VersionLine(version, version, experimental));
                    lines.put("26.2", new KnowledgeBase.VersionLine(version, version, experimental));
                }
                lines.put(version, new KnowledgeBase.VersionLine(null, version, experimental));

                KnowledgeBase kb = new KnowledgeBase(
                        KnowledgeBase.CURRENT_FORMAT,
                        serial,
                        Instant.now().toString(),
                        KnowledgeBase.DEFAULT_NOTICE,
                        ScanSummary.DEFAULT_ACCURACY_LINE,
                        lines,
                        targets,
                        base != null ? base.pluginFacts() : Map.of(),
                        base != null ? base.verdictOverrides() : Map.of(),
                        base != null ? base.maliciousHashes() : Map.of());

                byte[] gz = kb.toGzipBytes();
                Files.createDirectories(out.toAbsolutePath().getParent());
                Files.write(out, gz);
                System.out.println("Wrote KB serial=" + serial + " mode=" + (idx.isDelta() ? "delta" : "full")
                        + " classes=" + (idx.isDelta() ? idx.removedClasses().size() + " removed, " + idx.removedMembers().size() + " modified" : idx.classes().size())
                        + " size=" + gz.length + " bytes -> " + out);

                if (signKey != null) {
                    PrivateKey pk = KbSigner.decodePrivateKey(Files.readString(signKey, StandardCharsets.UTF_8));
                    String sig = KbSigner.sign(gz, pk);
                    Path sigPath = out.resolveSibling(out.getFileName() + ".sig");
                    Files.writeString(sigPath, sig + "\n", StandardCharsets.UTF_8);
                    System.out.println("Signed -> " + sigPath);
                }
                return 0;
            }
        }

        @Command(name = "sign", description = "Sign an existing doctor-kb-<serial>.json.gz with an Ed25519 private key.")
        static final class Sign implements Callable<Integer> {
            @Option(names = "--kb", required = true) Path kbFile;
            @Option(names = "--key", required = true) Path keyFile;

            @Override
            public Integer call() throws IOException {
                byte[] gz = Files.readAllBytes(kbFile);
                PrivateKey pk = KbSigner.decodePrivateKey(Files.readString(keyFile, StandardCharsets.UTF_8));
                String sig = KbSigner.sign(gz, pk);
                Path sigPath = kbFile.resolveSibling(kbFile.getFileName() + ".sig");
                Files.writeString(sigPath, sig + "\n", StandardCharsets.UTF_8);
                System.out.println("Signed " + kbFile + " -> " + sigPath);
                return 0;
            }
        }

        @Command(name = "verify", description = "Verify a KB .json.gz and detached .sig against an Ed25519 public key.")
        static final class Verify implements Callable<Integer> {
            @Option(names = "--kb", required = true) Path kbFile;
            @Option(names = "--sig") Path sigFile;
            @Option(names = "--pubkey", required = true) String pubkey;

            @Override
            public Integer call() throws IOException {
                Path sig = sigFile != null ? sigFile : kbFile.resolveSibling(kbFile.getFileName() + ".sig");
                KnowledgeBase kb = KbSigner.verifyAndLoad(
                        Files.readAllBytes(kbFile),
                        Files.readString(sig, StandardCharsets.UTF_8),
                        readPublicKey(pubkey),
                        -1);
                System.out.println("VERIFIED: serial=" + kb.serial() + " generatedAt=" + kb.generatedAt()
                        + " targets=" + kb.targets().keySet());
                return 0;
            }
        }

        @Command(name = "info", description = "Print metadata and target sizes of a KB file.")
        static final class Info implements Callable<Integer> {
            @Parameters(paramLabel = "<kb.json.gz>") Path kbFile;

            @Override
            public Integer call() throws IOException {
                byte[] gz = Files.readAllBytes(kbFile);
                KnowledgeBase kb = KnowledgeBase.fromGzipBytes(gz);
                System.out.println("Serial: " + kb.serial());
                System.out.println("Generated: " + kb.generatedAt());
                System.out.println("Compressed size: " + gz.length + " bytes");
                kb.targets().forEach((ver, idx) -> System.out.println("  target " + ver
                        + (idx.isDelta() ? " [delta from " + idx.deltaFrom() + ": " + idx.removedClasses().size() + " classes, " + idx.removedMembers().size() + " modified]"
                                : " [full: " + idx.classes().size() + " classes]")));
                return 0;
            }
        }
    }

    private static PublicKey readPublicKey(String spec) throws IOException {
        Path maybeFile = Path.of(spec);
        String text = Files.isRegularFile(maybeFile) ? Files.readString(maybeFile, StandardCharsets.UTF_8) : spec;
        return KbSigner.decodePublicKey(text);
    }

    private static void writeText(Path file, String content) throws IOException {
        if (file.toAbsolutePath().getParent() != null) {
            Files.createDirectories(file.toAbsolutePath().getParent());
        }
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
