package dev.pluglabs.w.doctor.scan;

import dev.pluglabs.w.doctor.kb.PlatformIndex;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The classes a Paper server gives its plugins. Backed by either:
 * <ul>
 *   <li>a booted server folder ({@code versions/} and {@code libraries/}) or server jar ({@link #open(Path)});</li>
 *   <li>a full KB target signature index ({@link #fromIndex(PlatformIndex)}); or</li>
 *   <li>a removal-only delta KB index layered on top of a baseline server ({@link #fromDeltaIndex(PlatformIndex, Platform)}).</li>
 * </ul>
 * Classes are parsed with ASM on demand or read from the signature index; nothing is ever class-loaded.
 */
public final class Platform implements Closeable {
    private static final List<String> JDK_PREFIXES = List.of("java/", "javax/", "jdk/", "sun/", "com/sun/");
    private static final Map<String, Optional<ClassInfo>> JDK_CACHE = new HashMap<>();

    private final String label;
    private final List<ZipFile> zips = new ArrayList<>();
    private final Map<String, ZipFile> zipClasses = new HashMap<>();
    private final Set<String> packages = new HashSet<>();
    private final Map<String, Optional<ClassInfo>> cache = new HashMap<>();
    private final Set<String> libraryClasses = new HashSet<>();

    // Optional KB index backing (full or removal-delta)
    private final PlatformIndex index;
    private final Platform deltaBaseline;

    private Platform(String label, PlatformIndex index, Platform deltaBaseline) {
        this.label = label;
        this.index = index;
        this.deltaBaseline = deltaBaseline;
    }

    public static Platform open(Path path) throws IOException {
        if (!Files.exists(path)) {
            throw new NoSuchFileException(path.toString());
        }
        Platform platform = new Platform(label(path), null, null);
        try {
            if (Files.isDirectory(path)) {
                Path versions = path.resolve("versions");
                Path libraries = path.resolve("libraries");
                if (Files.isDirectory(versions) || Files.isDirectory(libraries)) {
                    for (Path jar : jarsIn(versions)) {
                        platform.add(jar, false);
                    }
                    for (Path jar : jarsIn(libraries)) {
                        platform.add(jar, true);
                    }
                } else {
                    for (Path jar : jarsIn(path)) {
                        platform.add(jar, false);
                    }
                }
            } else {
                platform.add(path, false);
            }
        } catch (IOException | RuntimeException e) {
            platform.close();
            throw e;
        }
        if (platform.zipClasses.isEmpty()) {
            platform.close();
            throw new IOException("no classes found in " + path + " (run the server once so versions/ and libraries/ exist)");
        }
        return platform;
    }

    /** Creates a target platform backed by a full zero-bytecode KB signature index (G3). */
    public static Platform fromIndex(PlatformIndex index) {
        if (index.isDelta()) {
            throw new IllegalArgumentException("Delta index requires a baseline platform; use fromDeltaIndex()");
        }
        Platform platform = new Platform(labelOf(index), index, null);
        if (index.packages() != null) {
            platform.packages.addAll(index.packages());
        }
        if (index.classes() != null) {
            for (Map.Entry<String, PlatformIndex.ClassSig> e : index.classes().entrySet()) {
                platform.packages.add(packageOf(e.getKey()));
                if (e.getValue().lib()) {
                    platform.libraryClasses.add(e.getKey());
                }
            }
        }
        return platform;
    }

    /**
     * Creates a target platform from a removal-only delta KB index (G16 fallback) layered over the
     * running server's baseline platform. Any class or member NOT in the removal delta resolves via baseline.
     */
    public static Platform fromDeltaIndex(PlatformIndex deltaIndex, Platform baseline) {
        if (!deltaIndex.isDelta()) {
            return fromIndex(deltaIndex);
        }
        Platform platform = new Platform(labelOf(deltaIndex), deltaIndex, baseline);
        platform.packages.addAll(baseline.packages);
        return platform;
    }

    private static List<Path> jarsIn(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(file -> Files.isRegularFile(file) && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted().toList();
        }
    }

    private static String labelOf(PlatformIndex index) {
        String build = index.build() != null && !index.build().isBlank() ? " build " + index.build() : "";
        return "Paper " + index.version() + build + (index.experimental() ? " (experimental)" : "");
    }

    private static String label(Path path) throws IOException {
        Path versions = path.resolve("versions");
        if (Files.isDirectory(versions)) {
            try (Stream<Path> children = Files.list(versions)) {
                List<Path> dirs = children.filter(Files::isDirectory).toList();
                if (dirs.size() == 1) {
                    return dirs.get(0).getFileName().toString();
                }
            }
        }
        return path.getFileName().toString();
    }

    private void add(Path jar, boolean isLibrary) throws IOException {
        ZipFile zip = new ZipFile(jar.toFile());
        zips.add(zip);
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            String name = entries.nextElement().getName();
            if (!name.endsWith(".class") || name.startsWith("META-INF/") || name.endsWith("module-info.class")) {
                continue;
            }
            String className = name.substring(0, name.length() - ".class".length());
            if (zipClasses.putIfAbsent(className, zip) == null) {
                packages.add(packageOf(className));
                if (isLibrary) {
                    libraryClasses.add(className);
                }
            }
        }
    }

    public String label() {
        return label;
    }

    public boolean contains(String className) {
        if (index != null) {
            if (index.isDelta()) {
                if (index.removedClasses() != null && index.removedClasses().contains(className)) {
                    return false;
                }
                if (index.classes() != null && index.classes().containsKey(className)) {
                    return true;
                }
                return deltaBaseline != null && deltaBaseline.contains(className);
            }
            return index.classes() != null && index.classes().containsKey(className);
        }
        return zipClasses.containsKey(className);
    }

    boolean hasPackage(String packageName) {
        return packages.contains(packageName);
    }

    boolean isLibraryClass(String className) {
        if (index != null && index.isDelta()) {
            PlatformIndex.RemovedMembers rem = index.removedMembers() == null ? null : index.removedMembers().get(className);
            if (rem != null) return rem.lib();
            PlatformIndex.ClassSig added = index.classes() == null ? null : index.classes().get(className);
            if (added != null) return added.lib();
            return deltaBaseline != null && deltaBaseline.isLibraryClass(className);
        }
        return libraryClasses.contains(className);
    }

    /** Public accessor for {@link PlatformIndex} delta generation and {@link LinkCheck}. */
    public ClassInfo classInfo(String className) {
        return info(className);
    }

    ClassInfo info(String className) {
        if (index != null) {
            return cache.computeIfAbsent(className, this::fromIndexInfo).orElse(null);
        }
        ZipFile zip = zipClasses.get(className);
        if (zip == null) {
            return null;
        }
        return cache.computeIfAbsent(className, name -> Optional.of(read(zip, name))).orElse(null);
    }

    private Optional<ClassInfo> fromIndexInfo(String className) {
        if (index.isDelta()) {
            if (index.removedClasses() != null && index.removedClasses().contains(className)) {
                return Optional.empty();
            }
            Optional<ClassInfo> table = sigInfo(className); // full target table: class gained members or is new
            if (table.isPresent()) {
                return table;
            }
            ClassInfo base = deltaBaseline == null ? null : deltaBaseline.info(className);
            if (base == null) {
                return Optional.empty();
            }
            PlatformIndex.RemovedMembers rem = index.removedMembers() == null ? null : index.removedMembers().get(className);
            if (rem == null) {
                return Optional.of(base);
            }
            Set<String> methods = new HashSet<>(base.methods());
            if (rem.m() != null) methods.removeAll(rem.m());
            Set<String> fields = new HashSet<>(base.fields());
            if (rem.f() != null) fields.removeAll(rem.f());
            String superName = rem.newSuper() != null ? rem.newSuper() : base.superName();
            List<String> ifaces = rem.newInterfaces() != null ? rem.newInterfaces() : base.interfaces();
            return Optional.of(new ClassInfo(base.name(), superName, ifaces,
                    Set.copyOf(methods), Set.copyOf(fields)));
        }
        return sigInfo(className);
    }

    private Optional<ClassInfo> sigInfo(String className) {
        PlatformIndex.ClassSig sig = index.classes() == null ? null : index.classes().get(className);
        if (sig == null) {
            return Optional.empty();
        }
        String superName = sig.s() == null && !"java/lang/Object".equals(className) ? "java/lang/Object" : sig.s();
        List<String> ifaces = sig.i() == null ? List.of() : sig.i();
        Set<String> methods = sig.m() == null ? Set.of() : Set.copyOf(sig.m());
        Set<String> fields = sig.f() == null ? Set.of() : Set.copyOf(sig.f());
        return Optional.of(new ClassInfo(className, superName, ifaces, methods, fields));
    }

    public static boolean isJdk(String className) {
        return JDK_PREFIXES.stream().anyMatch(className::startsWith);
    }

    public static ClassInfo jdkInfo(String className) {
        return jdk(className);
    }

    static synchronized ClassInfo jdk(String className) {
        if (!isJdk(className)) {
            return null;
        }
        return JDK_CACHE.computeIfAbsent(className, name -> {
            try (InputStream in = ClassLoader.getSystemResourceAsStream(name + ".class")) {
                return in == null ? Optional.empty() : Optional.of(ClassInfo.parse(in.readAllBytes()));
            } catch (IOException | RuntimeException e) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    private static ClassInfo read(ZipFile zip, String className) {
        try (InputStream in = zip.getInputStream(zip.getEntry(className + ".class"))) {
            return ClassInfo.parse(in.readAllBytes());
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("cannot read " + className + " from the server jars: " + e.getMessage(), e);
        }
    }

    static String packageOf(String className) {
        int slash = className.lastIndexOf('/');
        return slash < 0 ? "" : className.substring(0, slash);
    }

    @Override
    public void close() throws IOException {
        for (ZipFile zip : zips) {
            zip.close();
        }
    }

    /** A class's supertypes and declared members, keyed "name descriptor". */
    public record ClassInfo(String name, String superName, List<String> interfaces, Set<String> methods, Set<String> fields) {
        static ClassInfo parse(byte[] bytes) {
            Builder builder = new Builder();
            new ClassReader(bytes).accept(builder, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return builder.build();
        }

        public List<String> supertypes() {
            List<String> types = new ArrayList<>(interfaces);
            if (superName != null) {
                types.add(0, superName);
            }
            return types;
        }

        static class Builder extends ClassVisitor {
            String name;
            String superName;
            List<String> interfaces = List.of();
            final Set<String> methods = new HashSet<>();
            final Set<String> fields = new HashSet<>();

            Builder() {
                super(Opcodes.ASM9);
            }

            @Override
            public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
                this.name = name;
                this.superName = superName;
                this.interfaces = interfaces == null ? List.of() : List.of(interfaces);
            }

            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                // Private members are invisible to plugin code (IllegalAccessError), matching PlatformIndex.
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

            ClassInfo build() {
                return new ClassInfo(name, superName, interfaces, Set.copyOf(methods), Set.copyOf(fields));
            }
        }
    }
}
