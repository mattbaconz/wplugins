package dev.pluglabs.w.doctor;

import static org.junit.jupiter.api.Assertions.*;

import dev.pluglabs.w.doctor.model.Compat;
import dev.pluglabs.w.doctor.model.JarReport;
import dev.pluglabs.w.doctor.model.PluginMeta;
import dev.pluglabs.w.doctor.scan.Dependencies;
import dev.pluglabs.w.doctor.scan.LinkCheck;
import dev.pluglabs.w.doctor.scan.Platform;
import dev.pluglabs.w.doctor.scan.Scanner;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class WDoctorScanSafetyAndRulesTest {

    @TempDir
    Path temp;

    private static Path jar(Path dir, String fileName, Map<String, byte[]> entries) throws IOException {
        Path p = dir.resolve(fileName);
        Files.createDirectories(dir);
        try (OutputStream out = Files.newOutputStream(p); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
        return p;
    }

    private static byte[] cls(String name, String constant, String refType) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "()V", null, null);
        mv.visitCode();
        if (constant != null) {
            mv.visitLdcInsn(constant);
            mv.visitInsn(Opcodes.POP);
        }
        if (refType != null) {
            mv.visitFieldInsn(Opcodes.GETSTATIC, refType, "X", "I");
            mv.visitInsn(Opcodes.POP);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    @Test
    void hostileYamlCannotInstantiateArbitraryObjectsAndBecomesErrorRow() throws Exception {
        String hostile = "!!javax.script.ScriptEngineManager [!!java.net.URLClassLoader [[!!java.net.URL [\"http://127.0.0.1/\"]]]]\n";
        Path p = jar(temp, "Hostile.jar", Map.of("plugin.yml", hostile.getBytes(StandardCharsets.UTF_8)));
        List<JarReport> reports = Scanner.scan(p);
        assertEquals(Compat.ERROR, reports.get(0).compat());
    }

    @Test
    void zipBombEntryLimitStopsSafelyWithErrorRow() throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("plugin.yml", "name: Tiny\nversion: 1\nmain: a.Main\n".getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 30; i++) {
            entries.put("f" + i + ".txt", "x".getBytes(StandardCharsets.UTF_8));
        }
        Path p = jar(temp, "Bomb.jar", entries);
        List<JarReport> reports = Scanner.scan(p, new Scanner.Limits(10, 1024 * 1024, 1024 * 1024));
        assertEquals(Compat.ERROR, reports.get(0).compat());
        assertTrue(reports.get(0).errors().get(0).contains("zip-bomb"));
    }

    @Test
    void providesSatisfiesHardDependencyCaseInsensitivelyAndMissingHardDepIsBroken() throws Exception {
        Path plugins = temp.resolve("plugins");
        jar(plugins, "WPlugins.jar", Map.of(
                "paper-plugin.yml", "name: WPlugins\nversion: 0.1.0\nmain: dev.pluglabs.w.Main\nprovides:\n  - w-kernel\n".getBytes(StandardCharsets.UTF_8)));
        jar(plugins, "Addon.jar", Map.of(
                "paper-plugin.yml", "name: Addon\nversion: 1.0\nmain: a.Main\ndependencies:\n  server:\n    W-KERNEL:\n      required: true\n".getBytes(StandardCharsets.UTF_8)));
        jar(plugins, "Orphan.jar", Map.of(
                "plugin.yml", "name: Orphan\nversion: 1.0\nmain: o.Main\ndepend: [DoesNotExist]\n".getBytes(StandardCharsets.UTF_8)));

        List<JarReport> reports = Scanner.scan(plugins);
        JarReport addon = reports.stream().filter(r -> r.displayName().equals("Addon")).findFirst().orElseThrow();
        JarReport orphan = reports.stream().filter(r -> r.displayName().equals("Orphan")).findFirst().orElseThrow();
        assertEquals(Compat.LIKELY_OK, addon.compat(), "provides: w-kernel must satisfy W-KERNEL");
        assertEquals(Compat.BROKEN, orphan.compat());
        assertTrue(orphan.hits().stream().anyMatch(h -> Dependencies.MISSING.equals(h.rule())));
    }

    @Test
    void versionTableAndAdapterRulesDetectMissing264Support() throws Exception {
        Path base = temp.resolve("base-26.3");
        jar(base.resolve("versions/26.3"), "paper.jar", Map.of("org/bukkit/Server.class", cls("org/bukkit/Server", null, null)));
        Path target = temp.resolve("target-26.4");
        jar(target.resolve("versions/26.4"), "paper.jar", Map.of("org/bukkit/Server.class", cls("org/bukkit/Server", null, null)));

        Path p = jar(temp, "Versioned.jar", Map.of(
                "paper-plugin.yml", "name: Versioned\nversion: 1.0\nmain: v.Main\napi-version: '26.3'\n".getBytes(StandardCharsets.UTF_8),
                "v/v26_3/Adapter.class", cls("v/v26_3/Adapter", "26.3", "net/minecraft/server/MinecraftServer")));

        try (Platform bp = Platform.open(base); Platform tp = Platform.open(target)) {
            List<JarReport> res = Scanner.scan(p, Scanner.Limits.DEFAULT, new LinkCheck(tp, bp));
            assertEquals(Compat.BROKEN, res.get(0).compat());
            assertTrue(res.get(0).hits().stream().anyMatch(h -> "ADAPTER_MISSING".equals(h.rule())));
            assertTrue(res.get(0).hits().stream().anyMatch(h -> "VERSION_TABLE".equals(h.rule())));
        }
    }

    @Test
    void nonPaperVelocityOrFabricModIsMarkedNA() throws Exception {
        Path mod = jar(temp, "FabricMod.jar", Map.of("fabric.mod.json", "{\"id\":\"demo\"}".getBytes(StandardCharsets.UTF_8)));
        List<JarReport> res = Scanner.scan(mod);
        assertEquals(Compat.NA, res.get(0).compat());
        assertNull(PluginMeta.fromJar(mod));
    }
}
