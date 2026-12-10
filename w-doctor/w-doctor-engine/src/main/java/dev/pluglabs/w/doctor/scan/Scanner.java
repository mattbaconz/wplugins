package dev.pluglabs.w.doctor.scan;

import dev.pluglabs.w.doctor.kb.KnowledgeBase;
import dev.pluglabs.w.doctor.model.JarReport;
import dev.pluglabs.w.doctor.model.PluginMeta;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

/**
 * Static jar analysis with ASM. Class files are never class-loaded or executed, and zip-bomb limits apply.
 */
public final class Scanner {
    private static final List<String> OTHER_DESCRIPTORS = List.of("velocity-plugin.json", "bungee.yml", "fabric.mod.json",
            "quilt.mod.json", "META-INF/mods.toml", "META-INF/neoforge.mods.toml");
    /** Package segments of other loaders' code in a multi-loader jar; Paper never loads those classes. */
    private static final List<String> OTHER_LOADER_SEGMENTS = List.of("/fabric/", "/quilt/", "/forge/", "/neoforge/");

    public record Limits(int maxEntries, long maxTotalBytes, long maxEntryBytes) {
        public static final Limits DEFAULT = new Limits(50_000, 500L * 1024 * 1024, 200L * 1024 * 1024);
    }

    private Scanner() {}

    public static List<JarReport> scan(Path path) throws IOException {
        return scan(path, Limits.DEFAULT, null, null);
    }

    public static List<JarReport> scan(Path path, Limits limits) throws IOException {
        return scan(path, limits, null, null);
    }

    public static List<JarReport> scan(Path path, Limits limits, LinkCheck link) throws IOException {
        return scan(path, limits, link, null);
    }

    public static List<JarReport> scan(Path path, Limits limits, LinkCheck link, KnowledgeBase kb) throws IOException {
        if (Files.isDirectory(path)) {
            List<JarReport> reports = new ArrayList<>();
            try (Stream<Path> files = Files.list(path)) {
                for (Path jar : files.filter(file -> Files.isRegularFile(file) && isJarName(file.getFileName().toString())).sorted().toList()) {
                    reports.add(scanJar(jar, jar.getFileName().toString(), limits, link, kb));
                }
            }
            return Dependencies.apply(reports);
        }
        if (!Files.exists(path)) {
            throw new NoSuchFileException(path.toString());
        }
        String name = path.getFileName().toString();
        return name.toLowerCase(Locale.ROOT).endsWith(".zip")
                ? Dependencies.apply(scanZip(path, name, limits, link, kb))
                : List.of(scanJar(path, name, limits, link, kb));
    }

    private static List<JarReport> scanZip(Path path, String zipName, Limits limits, LinkCheck link, KnowledgeBase kb) {
        List<JarReport> reports = new ArrayList<>();
        try (ZipFile zip = new ZipFile(path.toFile())) {
            Budget budget = new Budget(limits);
            Path tmp = Files.createTempFile("wdoctor-scan", ".jar");
            try {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    budget.countEntry();
                    if (entry.isDirectory() || !isJarName(entry.getName())) {
                        continue;
                    }
                    try (InputStream in = zip.getInputStream(entry); OutputStream out = Files.newOutputStream(tmp)) {
                        budget.drain(in, out, entry.getName());
                    }
                    reports.add(scanJar(tmp, entry.getName(), limits, link, kb));
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException | RuntimeException e) {
            reports.add(JarReport.error(zipName, "scan stopped: " + describe(e)));
        }
        return reports;
    }

    private static JarReport scanJar(Path file, String display, Limits limits, LinkCheck link, KnowledgeBase kb) {
        JarFacts facts = new JarFacts(display);
        try {
            facts.sha256 = sha256(file);
            try (ZipFile zip = new ZipFile(file.toFile())) {
                facts.opened = true;
                Budget budget = new Budget(limits);
                readDescriptors(zip, facts, budget);
                boolean multiLoader = facts.hasDescriptor && facts.otherDescriptors.stream()
                        .anyMatch(d -> !d.equals("velocity-plugin.json") && !d.equals("bungee.yml"));
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    budget.countEntry();
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String name = entry.getName().toLowerCase(Locale.ROOT);
                    if (name.endsWith(".class") && !name.endsWith("module-info.class")) {
                        if (multiLoader && OTHER_LOADER_SEGMENTS.stream().anyMatch(name::contains)) {
                            budget.countDeclared(entry);
                            continue;
                        }
                        analyzeClass(budget.read(zip, entry), entry.getName(), facts, link);
                    } else {
                        budget.countDeclared(entry);
                        if (name.endsWith(".jar")) {
                            facts.nestedJars++;
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            facts.errors.add(describe(e));
        }
        facts.finish();
        List<dev.pluglabs.w.doctor.model.RuleHit> linkHits = List.of();
        if (link != null && facts.hasDescriptor) {
            try {
                linkHits = link.hits(facts);
            } catch (RuntimeException e) {
                facts.errors.add("link check stopped: " + describe(e));
            }
        }
        return Rules.report(facts, linkHits, link, kb);
    }

    private static void readDescriptors(ZipFile zip, JarFacts facts, Budget budget) throws IOException {
        ZipEntry manifest = zip.getEntry("META-INF/MANIFEST.MF");
        if (manifest != null) {
            byte[] bytes = budget.read(zip, manifest);
            try {
                var attributes = new Manifest(new ByteArrayInputStream(bytes)).getMainAttributes();
                attributes.forEach((key, value) -> facts.manifest.put(key.toString(), String.valueOf(value)));
                facts.mappingsNamespace = attributes.getValue(Rules.MAPPINGS_ATTRIBUTE);
            } catch (IOException e) {
                facts.errors.add("MANIFEST.MF unreadable: " + describe(e));
            }
        }
        for (String descriptor : List.of("paper-plugin.yml", "plugin.yml")) {
            ZipEntry entry = zip.getEntry(descriptor);
            if (entry != null) {
                facts.hasDescriptor = true;
                facts.paperPluginYml = descriptor.startsWith("paper");
                byte[] bytes = budget.read(zip, entry);
                try {
                    facts.plugin = PluginMeta.parse(bytes);
                } catch (RuntimeException | StackOverflowError e) {
                    facts.errors.add(descriptor + " unreadable: " + describe(e));
                }
                break;
            }
        }
        OTHER_DESCRIPTORS.stream().filter(name -> zip.getEntry(name) != null).forEach(facts.otherDescriptors::add);
    }

    private static void analyzeClass(byte[] bytes, String entryName, JarFacts facts, LinkCheck link) {
        try {
            ClassReader reader = new ClassReader(bytes);
            String className = reader.getClassName();
            facts.classes.add(className);
            reader.accept(new ClassRemapper(new CallCollector(facts, className), new RefRecorder(facts, className)),
                    ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            if (link != null) {
                link.collect(reader, facts);
            }
        } catch (RuntimeException | StackOverflowError e) {
            facts.classError(entryName + ": " + describe(e));
        }
    }

    private static final class RefRecorder extends Remapper {
        private final JarFacts facts;
        private final String className;
        private final boolean legacyAdapter;

        RefRecorder(JarFacts facts, String className) {
            super(Opcodes.ASM9);
            this.facts = facts;
            this.className = className;
            String version = LinkCheck.versionOf(className);
            this.legacyAdapter = version != null && version.startsWith("1.");
        }

        @Override
        public String map(String internalName) {
            facts.typeRefs.putIfAbsent(internalName, className);
            if (!legacyAdapter) {
                facts.currentRefs.putIfAbsent(internalName, className);
            }
            return internalName;
        }

        @Override
        public Object mapValue(Object value) {
            if (value instanceof String string) {
                facts.strings.putIfAbsent(string, className);
            } else if (value instanceof Handle handle) {
                facts.calls.putIfAbsent(handle.getOwner() + "." + handle.getName(), className);
            }
            return super.mapValue(value);
        }
    }

    private static final class CallCollector extends ClassVisitor {
        private static final AnnotationVisitor ANNOTATIONS = new AnnotationVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String name, String descriptor) {
                return this;
            }

            @Override
            public AnnotationVisitor visitArray(String name) {
                return this;
            }
        };

        private final JarFacts facts;
        private final String className;

        CallCollector(JarFacts facts, String className) {
            super(Opcodes.ASM9);
            this.facts = facts;
            this.className = className;
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            return ANNOTATIONS;
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            return new FieldVisitor(Opcodes.ASM9) {
                @Override
                public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                    return ANNOTATIONS;
                }
            };
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public AnnotationVisitor visitAnnotationDefault() {
                    return ANNOTATIONS;
                }

                @Override
                public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                    return ANNOTATIONS;
                }

                @Override
                public void visitMethodInsn(int opcode, String owner, String method, String desc, boolean isInterface) {
                    facts.calls.putIfAbsent(owner + "." + method, className);
                }
            };
        }
    }

    private static boolean isJarName(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".jar");
    }

    private static String describe(Throwable e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }

    public static String sha256(Path file) throws IOException {
        try (DigestInputStream in = new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(in.getMessageDigest().digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class CapExceeded extends IOException {
        CapExceeded(String message) {
            super(message + " (zip-bomb guard), scan stopped");
        }
    }

    private static final class Budget {
        private final Limits limits;
        private int entries;
        private long total;

        Budget(Limits limits) {
            this.limits = limits;
        }

        void countEntry() throws CapExceeded {
            if (++entries > limits.maxEntries()) {
                throw new CapExceeded("more than " + limits.maxEntries() + " entries");
            }
        }

        void countDeclared(ZipEntry entry) throws CapExceeded {
            long size = Math.max(entry.getSize(), 0);
            if (size > limits.maxEntryBytes()) {
                throw new CapExceeded(entry.getName() + " is larger than " + limits.maxEntryBytes() + " bytes");
            }
            addTotal(size);
        }

        byte[] read(ZipFile zip, ZipEntry entry) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = zip.getInputStream(entry)) {
                drain(in, out, entry.getName());
            }
            return out.toByteArray();
        }

        void drain(InputStream in, OutputStream out, String name) throws IOException {
            byte[] buffer = new byte[64 * 1024];
            long size = 0;
            for (int read; (read = in.read(buffer)) >= 0; ) {
                size += read;
                if (size > limits.maxEntryBytes()) {
                    throw new CapExceeded(name + " is larger than " + limits.maxEntryBytes() + " bytes");
                }
                addTotal(read);
                out.write(buffer, 0, read);
            }
        }

        private void addTotal(long bytes) throws CapExceeded {
            total += bytes;
            if (total > limits.maxTotalBytes()) {
                throw new CapExceeded("more than " + limits.maxTotalBytes() + " uncompressed bytes");
            }
        }
    }
}
