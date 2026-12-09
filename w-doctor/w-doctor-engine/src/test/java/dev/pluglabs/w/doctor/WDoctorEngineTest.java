package dev.pluglabs.w.doctor;

import static org.junit.jupiter.api.Assertions.*;

import dev.pluglabs.w.doctor.kb.KbSigner;
import dev.pluglabs.w.doctor.kb.KnowledgeBase;
import dev.pluglabs.w.doctor.kb.PlatformIndex;
import dev.pluglabs.w.doctor.model.Compat;
import dev.pluglabs.w.doctor.model.ConfigFinding;
import dev.pluglabs.w.doctor.model.JarReport;
import dev.pluglabs.w.doctor.model.RuleHit;
import dev.pluglabs.w.doctor.model.ScanSummary;
import dev.pluglabs.w.doctor.scan.ConfigAuditor;
import dev.pluglabs.w.doctor.scan.LinkCheck;
import dev.pluglabs.w.doctor.scan.Platform;
import dev.pluglabs.w.doctor.scan.Reports;
import dev.pluglabs.w.doctor.scan.Scanner;
import dev.pluglabs.w.doctor.support.RedactionService;
import dev.pluglabs.w.doctor.support.SupportBundle;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class WDoctorEngineTest {

    @TempDir
    Path temp;

    private static Path writeJar(Path dir, String name, Map<String, byte[]> entries) throws IOException {
        Path jar = dir.resolve(name);
        Files.createDirectories(dir);
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        return jar;
    }

    private static byte[] classWithMethod(String internalName, String methodName, String desc, Consumer<MethodVisitor> body) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, methodName, desc, null, null);
        mv.visitCode();
        if (body != null) body.accept(mv);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    @Test
    void kbIndexMatchesLivePlatformForRemovedApiInFullAndDeltaModes() throws Exception {
        // Build fake baseline 26.2 server with org/bukkit/OldApi.gone()V and org/bukkit/Stable.ok()V.
        Path baseServer = temp.resolve("server-26.2");
        writeJar(baseServer.resolve("versions/26.2"), "paper-26.2.jar", Map.of(
                "org/bukkit/OldApi.class", classWithMethod("org/bukkit/OldApi", "gone", "()V", null),
                "org/bukkit/Stable.class", classWithMethod("org/bukkit/Stable", "ok", "()V", null)));

        // Target 26.3 removes OldApi.gone()V (keeps Stable.ok()V).
        Path targetServer = temp.resolve("server-26.3");
        writeJar(targetServer.resolve("versions/26.3"), "paper-26.3.jar", Map.of(
                "org/bukkit/OldApi.class", classWithMethod("org/bukkit/OldApi", "other", "()V", null),
                "org/bukkit/Stable.class", classWithMethod("org/bukkit/Stable", "ok", "()V", null)));

        // Build plugin calling OldApi.gone()V and another calling Stable.ok()V.
        Path plugins = temp.resolve("plugins");
        writeJar(plugins, "BrokenPlug.jar", Map.of(
                "plugin.yml", "name: BrokenPlug\nversion: 1.0\nmain: a.Main\napi-version: '1.21'\n".getBytes(StandardCharsets.UTF_8),
                "a/Main.class", classWithMethod("a/Main", "run", "()V",
                        mv -> mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/bukkit/OldApi", "gone", "()V", false))));
        writeJar(plugins, "DependentPlug.jar", Map.of(
                "plugin.yml", "name: DependentPlug\nversion: 1.0\nmain: b.Main\ndepend: [BrokenPlug]\n".getBytes(StandardCharsets.UTF_8),
                "b/Main.class", classWithMethod("b/Main", "run", "()V",
                        mv -> mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/bukkit/Stable", "ok", "()V", false))));

        // 1. Live Platform scan
        List<JarReport> live;
        try (Platform base = Platform.open(baseServer); Platform target = Platform.open(targetServer)) {
            live = Scanner.scan(plugins, Scanner.Limits.DEFAULT, new LinkCheck(target, base));
        }
        assertEquals(Compat.BROKEN, byName(live, "BrokenPlug").compat());
        assertFalse(byName(live, "BrokenPlug").isBlockedOnly());
        assertEquals(Compat.BROKEN, byName(live, "DependentPlug").compat());
        assertTrue(byName(live, "DependentPlug").isBlockedOnly());
        assertTrue(Reports.markdown(live).contains("](https://github.com/mattbaconz/wplugins/issues/new?template=false-positive.yml&plugin=BrokenPlug&"),
                "wrong-verdict link opens the public repo's issue form");

        // 2. Full zero-bytecode KB PlatformIndex scan (G3)
        PlatformIndex fullIdx = PlatformIndex.fromServer(targetServer, "26.3", "242", false);
        List<JarReport> fullKb;
        try (Platform base = Platform.open(baseServer); Platform target = Platform.fromIndex(fullIdx)) {
            fullKb = Scanner.scan(plugins, Scanner.Limits.DEFAULT, new LinkCheck(target, base));
        }
        assertEquals(Compat.BROKEN, byName(fullKb, "BrokenPlug").compat());
        assertTrue(byName(fullKb, "DependentPlug").isBlockedOnly());

        // 3. Removal-only Delta KB PlatformIndex scan (G16 fallback)
        PlatformIndex deltaIdx = PlatformIndex.delta(baseServer, targetServer, "26.2", "26.3", "242", false);
        assertTrue(deltaIdx.isDelta());
        assertEquals(Set.of("org/bukkit/OldApi"), deltaIdx.classes().keySet(), "only classes that gained members carry a table");
        List<JarReport> deltaKb;
        try (Platform base = Platform.open(baseServer); Platform target = Platform.fromDeltaIndex(deltaIdx, base)) {
            deltaKb = Scanner.scan(plugins, Scanner.Limits.DEFAULT, new LinkCheck(target, base));
        }
        assertEquals(Compat.BROKEN, byName(deltaKb, "BrokenPlug").compat());
        assertTrue(byName(deltaKb, "DependentPlug").isBlockedOnly());
    }

    private static byte[] type(String name, int access, String[] interfaces, String method, String desc) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V21, access, name, null, "java/lang/Object", interfaces);
        if (method != null) {
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, method, desc, null, null);
            mv.visitCode();
            mv.visitInsn(Opcodes.ACONST_NULL);
            mv.visitInsn(Opcodes.ARETURN);
            mv.visitMaxs(0, 0);
            mv.visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }

    @Test
    void deltaScanFlagsRemovedMemberWhenClassGainsNewSupertype() throws Exception {
        // 26.4-style change: Arg.id() changes return type and Arg now implements an interface that 26.3 lacks.
        Path baseServer = temp.resolve("server-26.3");
        writeJar(baseServer.resolve("versions/26.3"), "paper-26.3.jar", Map.of(
                "org/bukkit/Arg.class", type("org/bukkit/Arg", Opcodes.ACC_PUBLIC, null, "id", "()Lorg/bukkit/Arg;")));
        Path targetServer = temp.resolve("server-26.4");
        writeJar(targetServer.resolve("versions/26.4"), "paper-26.4.jar", Map.of(
                "org/bukkit/Arg.class", type("org/bukkit/Arg", Opcodes.ACC_PUBLIC, new String[] {"org/bukkit/NewIface"}, "id", "()Lorg/bukkit/NewIface;"),
                "org/bukkit/NewIface.class", type("org/bukkit/NewIface", Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT, null, null, null)));
        Path plugins = temp.resolve("plugins");
        writeJar(plugins, "ArgUser.jar", Map.of(
                "plugin.yml", "name: ArgUser\nversion: 1.0\nmain: a.Main\n".getBytes(StandardCharsets.UTF_8),
                "a/Main.class", classWithMethod("a/Main", "run", "()V", mv -> {
                    mv.visitMethodInsn(Opcodes.INVOKESTATIC, "org/bukkit/Arg", "id", "()Lorg/bukkit/Arg;", false);
                    mv.visitInsn(Opcodes.POP);
                })));

        PlatformIndex deltaIdx = PlatformIndex.delta(baseServer, targetServer, "26.3", "26.4", "53", true);
        assertEquals(Set.of("org/bukkit/Arg", "org/bukkit/NewIface"), deltaIdx.classes().keySet(), "changed class and new supertype only");
        try (Platform base = Platform.open(baseServer); Platform target = Platform.fromDeltaIndex(deltaIdx, base)) {
            assertEquals("Paper 26.4 build 53 (experimental)", target.label(), "alpha targets say so");
            assertEquals(Compat.BROKEN, byName(Scanner.scan(plugins, Scanner.Limits.DEFAULT, new LinkCheck(target, base)), "ArgUser").compat());
        }
    }

    @Test
    void ed25519KbSigningRejectsTamperingAndDowngrades() throws Exception {
        KeyPair kp = KbSigner.generateKeyPair();
        KnowledgeBase kb2 = KnowledgeBase.empty(2, "2026-11-24T00:00:00Z");
        byte[] gz2 = kb2.toGzipBytes();
        String sig2 = KbSigner.sign(gz2, kp.getPrivate());

        KnowledgeBase loaded = KbSigner.verifyAndLoad(gz2, sig2, kp.getPublic(), 1);
        assertEquals(2L, loaded.serial());

        // Downgrade / replay of serial <= current must fail.
        assertThrows(IOException.class, () -> KbSigner.verifyAndLoad(gz2, sig2, kp.getPublic(), 2));
        assertThrows(IOException.class, () -> KbSigner.verifyAndLoad(gz2, sig2, kp.getPublic(), 5));

        // Tampering a single byte invalidates the signature.
        byte[] tampered = gz2.clone();
        tampered[tampered.length - 1] ^= 0x01;
        assertThrows(IOException.class, () -> KbSigner.verifyAndLoad(tampered, sig2, kp.getPublic(), 0));
    }

    @Test
    void capabilitiesStayOffSummaryAndMaliciousHashTriggersAlarmAndOverridesWork() throws Exception {
        Path jar = writeJar(temp, "Helper.jar", Map.of(
                "plugin.yml", "name: Helper\nversion: 2.0\nmain: h.Main\n".getBytes(StandardCharsets.UTF_8),
                "h/Main.class", classWithMethod("h/Main", "exec", "()V", mv -> {
                    mv.visitTypeInsn(Opcodes.NEW, "java/lang/ProcessBuilder");
                    mv.visitInsn(Opcodes.POP);
                })));
        String hash = Scanner.sha256(jar);

        // Without malicious hash, capability is neutral details-only and plugin stays LIKELY OK.
        List<JarReport> clean = Scanner.scan(jar);
        assertEquals(Compat.LIKELY_OK, clean.get(0).compat());
        assertEquals(1, clean.get(0).capabilities().size());
        assertEquals("Can start programs on the host", clean.get(0).capabilities().get(0).reason());
        String mdClean = Reports.markdown(clean);
        assertFalse(mdClean.contains("REVIEW, needs a human look"));
        assertTrue(mdClean.contains("Can start programs on the host"));

        // With known malicious hash in KB, explicit alarm fires with public source link.
        KnowledgeBase maliciousKb = new KnowledgeBase(
                KnowledgeBase.CURRENT_FORMAT, 1, "2026-11-24T00:00:00Z", KnowledgeBase.DEFAULT_NOTICE,
                ScanSummary.DEFAULT_ACCURACY_LINE, Map.of(), Map.of(),
                Map.of(hash, new KnowledgeBase.PluginFact("Helper", "helper", "2.0", "2.1", "26.4", false, "https://modrinth.com/plugin/helper")),
                Map.of(),
                Map.of(hash, new KnowledgeBase.MaliciousEntry("Fractureiser-demo", "https://example.org/advisory", "Known compromised build")));
        List<JarReport> alarmed = Scanner.scan(jar, Scanner.Limits.DEFAULT, null, maliciousKb);
        assertNotNull(alarmed.get(0).maliciousAlarm());
        String mdAlarm = Reports.markdown(alarmed);
        assertTrue(mdAlarm.contains("known malicious release"));
        assertTrue(mdAlarm.contains("https://example.org/advisory"));

        // Verdict override demotes BROKEN -> CHECK via signed KB.
        Path nmsJar = writeJar(temp, "LegacyNms.jar", Map.of(
                "plugin.yml", "name: LegacyNms\nversion: 1.0\nmain: n.Main\n".getBytes(StandardCharsets.UTF_8),
                "n/Main.class", classWithMethod("n/Main", "go", "()V", mv -> {
                    mv.visitFieldInsn(Opcodes.GETSTATIC, "net/minecraft/server/v1_16_R3/Entity", "X", "I");
                    mv.visitInsn(Opcodes.POP);
                })));
        String nmsHash = Scanner.sha256(nmsJar);
        KnowledgeBase overrideKb = new KnowledgeBase(
                KnowledgeBase.CURRENT_FORMAT, 2, "2026-11-24T00:00:00Z", KnowledgeBase.DEFAULT_NOTICE,
                ScanSummary.DEFAULT_ACCURACY_LINE, Map.of(), Map.of(), Map.of(),
                Map.of(nmsHash, List.of(new KnowledgeBase.VerdictOverride("NMS_LEGACY", null, RuleHit.CHECK, "fallback path only"))),
                Map.of());
        List<JarReport> overridden = Scanner.scan(nmsJar, Scanner.Limits.DEFAULT, null, overrideKb);
        assertEquals(Compat.CHECK, overridden.get(0).compat());
    }

    @Test
    void configAuditorCatchesJava25AndPaper264MergeGotchas() throws Exception {
        Path srv = temp.resolve("srv");
        Files.createDirectories(srv.resolve("config"));
        Files.writeString(srv.resolve("paper.yml"), "legacy: true\n");
        Files.writeString(srv.resolve("server.properties"), "online-mode=false\nwhite-list=true\nenforce-whitelist=false\n");
        Files.writeString(srv.resolve("bukkit.yml"), "settings:\n  allow-end: false\n");
        Files.writeString(srv.resolve("spigot.yml"), """
                settings:
                  bungeecord: true
                world-settings:
                  default:
                    save-structure-info: false
                    view-distance: 8
                    merge-radius:
                      item: 2.5
                """);
        Files.writeString(srv.resolve("config/paper-global.yml"), """
                proxies:
                  velocity:
                    enabled: true
                """);
        Files.writeString(srv.resolve("config/paper-world-defaults.yml"), """
                entities:
                  behavior:
                    zombie-villager-infection-chance: -1.0
                """);

        List<ConfigFinding> findings = ConfigAuditor.audit(srv, "26.4", 21);
        Set<String> codes = findings.stream().map(ConfigFinding::code).collect(java.util.stream.Collectors.toSet());
        assertTrue(codes.contains("JAVA_25_REQUIRED"), "G6 Java 25 blocker");
        assertTrue(codes.contains("LEGACY_PAPER_YML"));
        assertTrue(codes.contains("PAPER_26_4_CONFIG_MIGRATION"));
        assertTrue(codes.contains("SPIGOT_SAVE_STRUCTURE_INFO_FALSE"));
        assertTrue(codes.contains("PROXY_CONFLICT_BUNGEE_VELOCITY"));
        assertTrue(codes.contains("WHITELIST_NOT_ENFORCED"));
    }

    @Test
    void redactionAndSupportBundleStripSecretsPlayerNamesIpv6PathsAndHostnames() throws Exception {
        RedactionService redactor = new RedactionService();
        String raw = """
                [12:00:00 INFO]: UUID of player AliceGamer is 550e8400-e29b-41d4-a716-446655440000
                [12:00:01 INFO]: AliceGamer[/2001:db8::1:54321] logged in with entity id 42
                [12:00:02 INFO]: Loaded from /srv/mc/prod/plugins and C:\\Users\\matt\\secret\\key.pem on prod-node-01.internal
                [12:00:03 INFO]: token=supersecret123 Bearer eyJhbGciOi.abc AKIA1234567890ABCDEF alice@example.com 192.168.1.42
                """;
        String clean = redactor.redact(raw, Set.of("BobCached"), "MY-LAPTOP");
        assertFalse(clean.contains("AliceGamer"), clean);
        assertFalse(clean.contains("550e8400"), clean);
        assertFalse(clean.contains("2001:db8"), clean);
        assertFalse(clean.contains("/srv/mc/prod"), clean);
        assertFalse(clean.contains("C:\\Users\\matt"), clean);
        assertFalse(clean.contains("prod-node-01.internal"), clean);
        assertFalse(clean.contains("supersecret123"), clean);
        assertFalse(clean.contains("eyJhbGciOi"), clean);
        assertFalse(clean.contains("AKIA1234567890ABCDEF"), clean);
        assertFalse(clean.contains("alice@example.com"), clean);
        assertFalse(clean.contains("192.168.1.42"), clean);

        // SupportBundle produces a self-contained redacted zip without raw configs.
        Path srv = temp.resolve("support-srv");
        Files.createDirectories(srv.resolve("logs"));
        Files.writeString(srv.resolve("usercache.json"), "[{\"name\":\"CachedPlayer\",\"uuid\":\"550e8400-e29b-41d4-a716-446655440000\"}]");
        Files.writeString(srv.resolve("logs/latest.log"), "CachedPlayer joined from 10.0.0.99 with api_key=XYZ999\n");
        Path outZip = temp.resolve("out/support.zip");
        ScanSummary summary = new ScanSummary("Paper 26.1.2", "Paper 26.3", 1L,
                ScanSummary.DEFAULT_ACCURACY_LINE, List.of(), List.of());
        SupportBundle.write(srv, outZip, summary, "Paper 26.1.2", "25.0.1", "Windows 11");
        try (ZipFile zip = new ZipFile(outZip.toFile())) {
            assertNotNull(zip.getEntry("environment.json"));
            assertNotNull(zip.getEntry("plugins.json"));
            assertNotNull(zip.getEntry("report.md"));
            assertNotNull(zip.getEntry("report.json"));
            String log = new String(zip.getInputStream(zip.getEntry("latest-redacted.log")).readAllBytes(), StandardCharsets.UTF_8);
            assertFalse(log.contains("CachedPlayer"));
            assertFalse(log.contains("10.0.0.99"));
            assertFalse(log.contains("XYZ999"));
        }
    }

    @Test
    void discordSummaryStaysUnder1900CharsEvenWithHundredsOfPlugins() {
        List<JarReport> many = new java.util.ArrayList<>();
        for (int i = 0; i < 120; i++) {
            many.add(JarReport.of("plug-" + i + ".jar", "abc" + i,
                    new dev.pluglabs.w.doctor.model.PluginMeta("Plugin" + i, "1.0.0", "p.Main", "1.21",
                            List.of(), List.of(), List.of(), List.of(), null),
                    Map.of(),
                    List.of(new RuleHit("API_REMOVED", RuleHit.BROKEN, "removed method @everyone test " + i, 1, List.of())),
                    List.of(), List.of()));
        }
        String out = Reports.discord(many);
        assertTrue(out.length() <= Reports.DISCORD_LIMIT, "length=" + out.length());
        assertFalse(out.contains("@everyone"), "mentions must be broken with ZWSP");
    }

    private static JarReport byName(List<JarReport> reports, String name) {
        return reports.stream().filter(r -> r.displayName().equals(name)).findFirst().orElseThrow();
    }
}
