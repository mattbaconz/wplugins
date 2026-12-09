package dev.pluglabs.w.doctor.kb;

import dev.pluglabs.w.doctor.scan.Platform;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Compact, zero-bytecode target signature index for a Paper version (G3).
 *
 * <p>Supports two modes:
 * <ul>
 *   <li><b>Full names-only index</b> ({@code deltaFrom == null}): every class shipped by the target server's
 *       {@code versions/} and {@code libraries/}, storing only superName, interfaces, field/method names+descriptors,
 *       and whether it came from a bundled library.</li>
 *   <li><b>Removal-only delta index</b> ({@code deltaFrom != null}): legal/size fallback (G16) storing ONLY classes
 *       and members that existed in {@code deltaFrom} and were removed or altered in {@code version}.</li>
 * </ul>
 */
public record PlatformIndex(
        String version,
        String build,
        boolean experimental,
        String deltaFrom,
        List<String> packages,
        Map<String, ClassSig> classes,
        Set<String> removedClasses,
        Map<String, RemovedMembers> removedMembers) {

    /** Minimal structural signature for JVM-style member resolution: zero bytecode. */
    public record ClassSig(String s, List<String> i, List<String> m, List<String> f, boolean lib) {}

    /** Members and hierarchy changes in target (used in removal-only delta mode). */
    public record RemovedMembers(List<String> m, List<String> f, boolean lib, String newSuper, List<String> newInterfaces) {
        public RemovedMembers(List<String> m, List<String> f, boolean lib) {
            this(m, f, lib, null, null);
        }
    }

    public boolean isDelta() {
        return deltaFrom != null && !deltaFrom.isBlank();
    }

    /** Builds a full names-only index from a Paper server folder that has booted once (has versions/ and libraries/). */
    public static PlatformIndex fromServer(Path serverDir, String version, String build, boolean experimental) throws IOException {
        Map<String, ClassSig> classes = new TreeMap<>();
        Set<String> packages = new TreeSet<>();
        readGroup(serverDir.resolve("versions"), false, classes, packages);
        readGroup(serverDir.resolve("libraries"), true, classes, packages);
        if (classes.isEmpty() && Files.isRegularFile(serverDir)) {
            readJar(serverDir, false, classes, packages);
        }
        if (classes.isEmpty()) {
            throw new IOException("No server classes found under " + serverDir + " (run Paper once so versions/ and libraries/ exist)");
        }
        return new PlatformIndex(version, build, experimental, null, List.copyOf(packages), classes, Set.of(), Map.of());
    }

    /**
     * Builds a removal-only delta index from {@code baselineDir} to {@code targetDir} (G16 fallback).
     * Holds only removed classes and removed members, never a complete map of Minecraft or Paper classes.
     */
    public static PlatformIndex delta(Path baselineDir, Path targetDir,
            String baselineVersion, String targetVersion, String targetBuild, boolean experimental) throws IOException {
        PlatformIndex base = fromServer(baselineDir, baselineVersion, "", false);
        PlatformIndex target = fromServer(targetDir, targetVersion, targetBuild, experimental);

        Set<String> removedClasses = new TreeSet<>();
        Map<String, RemovedMembers> removedMembers = new TreeMap<>();
        // Full target tables, only for classes that gained declared members (a member can move into a class
        // while the supertype it used to come from goes away) and for supertypes that are new in the target.
        Map<String, ClassSig> added = new TreeMap<>();

        try (Platform targetPlat = Platform.fromIndex(target)) {
            for (Map.Entry<String, ClassSig> entry : base.classes().entrySet()) {
                String cls = entry.getKey();
                ClassSig baseSig = entry.getValue();
                if (!target.classes().containsKey(cls)) {
                    removedClasses.add(cls);
                    continue;
                }
                ClassSig targetSig = target.classes().get(cls);
                if (!new java.util.HashSet<>(baseSig.m()).containsAll(targetSig.m())
                        || !new java.util.HashSet<>(baseSig.f()).containsAll(targetSig.f())) {
                    added.put(cls, targetSig);
                }
                boolean superChanged = !java.util.Objects.equals(baseSig.s(), targetSig.s());
                boolean ifacesChanged = !java.util.Objects.equals(baseSig.i(), targetSig.i());
                List<String> goneMethods = new ArrayList<>();
                for (String m : baseSig.m()) {
                    if (!hasMemberInHierarchy(targetPlat, cls, m, false)) {
                        goneMethods.add(m);
                    }
                }
                List<String> goneFields = new ArrayList<>();
                for (String f : baseSig.f()) {
                    if (!hasMemberInHierarchy(targetPlat, cls, f, true)) {
                        goneFields.add(f);
                    }
                }
                if (!goneMethods.isEmpty() || !goneFields.isEmpty() || superChanged || ifacesChanged) {
                    removedMembers.put(cls, new RemovedMembers(
                            goneMethods,
                            goneFields,
                            baseSig.lib(),
                            superChanged ? (targetSig.s() == null ? "java/lang/Object" : targetSig.s()) : null,
                            ifacesChanged ? targetSig.i() : null));
                }
            }
        }
        // Supertypes that are new in the target: without them a changed class's hierarchy is unknown and
        // the link check cannot prove a removed member missing.
        java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>();
        for (RemovedMembers r : removedMembers.values()) {
            if (r.newSuper() != null) pending.add(r.newSuper());
            if (r.newInterfaces() != null) pending.addAll(r.newInterfaces());
        }
        while (!pending.isEmpty()) {
            String cls = pending.poll();
            ClassSig sig = target.classes().get(cls);
            if (sig == null || base.classes().containsKey(cls) || added.putIfAbsent(cls, sig) != null) continue;
            if (sig.s() != null) pending.add(sig.s());
            if (sig.i() != null) pending.addAll(sig.i());
        }
        return new PlatformIndex(targetVersion, targetBuild, experimental, baselineVersion,
                List.of(), added, removedClasses, removedMembers);
    }

    private static boolean hasMemberInHierarchy(Platform platform, String owner, String key, boolean field) {
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>(List.of(owner));
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            if (!seen.add(cur)) continue;
            Platform.ClassInfo info = Platform.jdkInfo(cur);
            if (info == null) info = platform.classInfo(cur);
            if (info == null) continue;
            if ((field ? info.fields() : info.methods()).contains(key)) return true;
            queue.addAll(info.supertypes());
        }
        return false;
    }

    private static void readGroup(Path root, boolean isLib, Map<String, ClassSig> classes, Set<String> packages) throws IOException {
        if (!Files.isDirectory(root)) {
            return;
        }
        List<Path> jars;
        try (Stream<Path> walk = Files.walk(root)) {
            jars = walk.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted().toList();
        }
        for (Path jar : jars) {
            readJar(jar, isLib, classes, packages);
        }
    }

    private static void readJar(Path jar, boolean isLib, Map<String, ClassSig> classes, Set<String> packages) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !name.endsWith(".class") || name.startsWith("META-INF/") || name.endsWith("module-info.class")) {
                    continue;
                }
                String internalName = name.substring(0, name.length() - ".class".length());
                if (classes.containsKey(internalName)) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    ClassSig sig = parseClass(in.readAllBytes(), isLib);
                    if (sig != null) {
                        classes.put(internalName, sig);
                        int slash = internalName.lastIndexOf('/');
                        packages.add(slash < 0 ? "" : internalName.substring(0, slash));
                    }
                }
            }
        }
    }

    private static ClassSig parseClass(byte[] bytes, boolean isLib) {
        SigCollector c = new SigCollector();
        new ClassReader(bytes).accept(c, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (c.name == null) {
            return null;
        }
        return new ClassSig(c.superName, c.interfaces, c.methods, c.fields, isLib);
    }

    private static final class SigCollector extends ClassVisitor {
        String name;
        String superName;
        List<String> interfaces = List.of();
        final List<String> methods = new ArrayList<>();
        final List<String> fields = new ArrayList<>();

        SigCollector() {
            super(Opcodes.ASM9);
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            this.name = name;
            this.superName = "java/lang/Object".equals(superName) ? null : superName;
            this.interfaces = interfaces == null || interfaces.length == 0 ? List.of() : List.of(interfaces);
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            // Keep public/protected/package-visible or any non-synthetic member that bytecode could reference.
            if ((access & Opcodes.ACC_PRIVATE) == 0) {
                fields.add(name + " " + descriptor);
            }
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
            if ((access & Opcodes.ACC_PRIVATE) == 0) {
                methods.add(name + " " + descriptor);
            }
            return null;
        }
    }
}
