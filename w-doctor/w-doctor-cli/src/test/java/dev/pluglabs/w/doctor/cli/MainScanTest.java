package dev.pluglabs.w.doctor.cli;

import static org.junit.jupiter.api.Assertions.*;

import dev.pluglabs.w.doctor.kb.KnowledgeBase;
import dev.pluglabs.w.doctor.kb.PlatformIndex;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class MainScanTest {

    @TempDir
    Path temp;

    private record Run(int exit, String out, String err) {}

    private static Run run(String... args) {
        PrintStream oldOut = System.out, oldErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            int exit = Main.commandLine().execute(args);
            return new Run(exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(oldOut);
            System.setErr(oldErr);
        }
    }

    private static void writeJar(Path dir, String name, Map<String, byte[]> entries) throws IOException {
        Files.createDirectories(dir);
        try (OutputStream out = Files.newOutputStream(dir.resolve(name)); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue());
                zip.closeEntry();
            }
        }
    }

    private static byte[] classCalling(String internalName, String owner, String method) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object", null);
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "()V", null, null);
        mv.visitCode();
        if (owner != null) mv.visitMethodInsn(Opcodes.INVOKESTATIC, owner, method, "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private Path plugins(Path dir) throws IOException {
        writeJar(dir, "Plug.jar", Map.of(
                "plugin.yml", "name: Plug\nversion: 1.0\nmain: a.Main\napi-version: '1.21'\n".getBytes(StandardCharsets.UTF_8),
                "a/Main.class", classCalling("a/Main", "org/bukkit/Stable", "ok")));
        return dir;
    }

    private Path startedServer(String name) throws IOException {
        return startedServer(name, "26.1.2");
    }

    private Path startedServer(String name, String version) throws IOException {
        Path server = temp.resolve(name);
        writeJar(server.resolve("versions/" + version), "paper-" + version + ".jar", Map.of(
                "org/bukkit/Stable.class", classCalling("org/bukkit/Stable", null, null)));
        plugins(server.resolve("plugins"));
        return server;
    }

    @Test
    void serverPluginsFolderNeedsNoFlags() throws IOException {
        Path server = startedServer("server");
        Run r = run("scan", server.resolve("plugins").toString());
        assertEquals(0, r.exit(), r.err());
        assertTrue(r.out().contains("Target: **"), r.out());
        assertTrue(r.out().contains("26.3"), "built-in KB picks the next Paper for a 26.1.2 server:\n" + r.out());
        assertTrue(r.out().contains("baseline: `"), "baseline inferred from the server folder:\n" + r.out());
        assertFalse(r.err().contains("not checked"), r.err());

        Run one = run("scan", server.resolve("plugins/Plug.jar").toString());
        assertEquals(0, one.exit(), one.err());
        assertTrue(one.out().contains("baseline: `"), "a jar in <server>/plugins finds its server too:\n" + one.out());
    }

    @Test
    void olderServerIsToldWhatTheKbDoesNotCover() throws IOException {
        Path server = startedServer("old", "1.21.4");
        Run r = run("scan", server.resolve("plugins").toString());
        assertEquals(0, r.exit(), r.err());
        assertTrue(r.err().contains("this server runs 1.21.4") && r.err().contains("--against"), r.err());
    }

    @Test
    void loneJarFallsBackToStaticScanWithNote() throws IOException {
        Path dir = plugins(temp.resolve("loose"));
        Run r = run("scan", dir.resolve("Plug.jar").toString());
        assertEquals(0, r.exit(), r.err());
        assertTrue(r.err().contains("static scan only"), r.err());
        assertFalse(r.out().contains("Target: **"), r.out());
    }

    @Test
    void explicitDeltaKbWithoutBaselineIsAClearError() throws IOException {
        Path base = startedServer("base");
        Path target = temp.resolve("target");
        writeJar(target.resolve("versions/26.3"), "paper-26.3.jar", Map.of(
                "org/bukkit/Stable.class", classCalling("org/bukkit/Stable", null, null)));
        PlatformIndex delta = PlatformIndex.delta(base, target, "26.1.2", "26.3", "1", false);
        KnowledgeBase kb = new KnowledgeBase(KnowledgeBase.CURRENT_FORMAT, 1, "2026-11-29T00:00:00Z",
                KnowledgeBase.DEFAULT_NOTICE, null, Map.of(), Map.of("26.3", delta), Map.of(), Map.of(), Map.of());
        Path kbFile = temp.resolve("kb.json.gz");
        Files.write(kbFile, kb.toGzipBytes());

        Run r = run("scan", plugins(temp.resolve("loose")).toString(), "--kb", kbFile.toString(), "--target", "26.3");
        assertEquals(2, r.exit());
        assertTrue(r.err().contains("--baseline"), r.err());
        assertFalse(r.err().contains("NullPointerException"), r.err());
    }
}
