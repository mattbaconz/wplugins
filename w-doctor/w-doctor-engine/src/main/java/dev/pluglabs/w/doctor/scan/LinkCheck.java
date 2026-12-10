package dev.pluglabs.w.doctor.scan;

import dev.pluglabs.w.doctor.model.RuleHit;
import dev.pluglabs.w.doctor.scan.Platform.ClassInfo;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Link check: verifies every class, method and field a plugin uses against a target server (or KB signature index).
 */
public final class LinkCheck {
    private static final int MAX_EVIDENCE = 5;
    private static final Pattern NMS_CLASS_NAME = Pattern.compile("(?:net\\.minecraft\\.)?((?:[a-z][a-z0-9_]*\\.)+[A-Z][A-Za-z0-9_$]*)");
    // v1_21_R1, Adapter_26_1, and AnvilGUI's Wrapper1_10_R1 / Wrapper26_R1 (a prefix glued to the version needs _R<n>).
    private static final Pattern VERSION_NAME = Pattern.compile(
            "^(?:(?:[A-Za-z]+_)?[vV]?(1_\\d{1,2}(?:_\\d{1,2})?|2[6-9](?:_\\d{1,2}){0,2})(?:_R\\d+)?"
                    + "|[A-Za-z]+(1_\\d{1,2}(?:_\\d{1,2})?|2[6-9](?:_\\d{1,2}){0,2})_R\\d+)(?:_[A-Za-z]+)?$");
    private static final Pattern VERSION_IN_LABEL = Pattern.compile("(\\d+\\.\\d+(?:\\.\\d+)?)");
    private static final List<String> SERVER_API = List.of("org/bukkit/", "org/spigotmc/", "io/papermc/", "com/destroystokyo/",
            "net/minecraft/", "net/kyori/", "com/mojang/brigadier/");

    private final Platform target;
    private final Platform baseline;
    private final String targetVersion;
    private final String baselineVersion;

    public LinkCheck(Platform target, Platform baseline) {
        this.target = target;
        this.baseline = baseline;
        this.targetVersion = versionIn(target);
        this.baselineVersion = baseline == null ? null : versionIn(baseline);
    }

    public String targetVersion() {
        return targetVersion;
    }

    public String baselineVersion() {
        return baselineVersion;
    }

    public String targetLabel() {
        return target.label();
    }

    public String baselineLabel() {
        return baseline == null ? null : baseline.label();
    }

    private static String versionIn(Platform platform) {
        Matcher version = VERSION_IN_LABEL.matcher(platform.label());
        return version.find() ? version.group(1) : null;
    }

    record MemberRef(boolean field, String owner, String name, String descriptor) {
        @Override
        public String toString() {
            return owner + "." + name + (field ? ":" : "") + descriptor;
        }
    }

    enum Status { OK, MISSING, UNKNOWN }

    record Resolution(Status status, String declarer) {}

    List<RuleHit> hits(JarFacts facts) {
        List<RuleHit> hits = new ArrayList<>();
        adapterHit(facts).ifPresent(hits::add);
        versionTableHit(facts).ifPresent(hits::add);
        List<String> api = new ArrayList<>();
        List<String> lib = new ArrayList<>();
        Set<String> missingClasses = new HashSet<>();
        for (Map.Entry<String, Map<String, String>> ref : facts.linkTypes.entrySet()) {
            String type = ref.getKey();
            String user = countedUser(ref.getValue(), facts);
            if (user == null || facts.ownClasses.containsKey(type) || Platform.isJdk(type)) {
                continue;
            }
            if (classGone(type)) {
                missingClasses.add(type);
                (isLibrary(type) ? lib : api).add(type + " (class, in " + user + ")");
            }
        }
        for (Map.Entry<MemberRef, Map<String, String>> ref : facts.linkMembers.entrySet()) {
            MemberRef member = ref.getKey();
            String user = countedUser(ref.getValue(), facts);
            if (user == null || missingClasses.contains(member.owner()) || Platform.isJdk(member.owner())) {
                continue;
            }
            String from = goneFrom(member, facts.ownClasses);
            if (from != null) {
                (isLibrary(from) ? lib : api).add(member + " (in " + user + ")");
            }
        }
        if (!api.isEmpty()) {
            hits.add(baseline != null
                    ? hit("API_REMOVED", RuleHit.BROKEN, "uses %d classes or members that %s has and %s removed, throws when that code runs",
                            api, baseline.label(), target.label())
                    : hit("API_MISSING", RuleHit.CHECK, "uses %d classes or members %s does not have, throws if that code runs",
                            api, target.label()));
        }
        if (!lib.isEmpty()) {
            hits.add(hit("LIB_REMOVED", RuleHit.CHECK,
                    "uses %d classes or members from libraries %s shipped and %s dropped or changed, throws if that code runs without checking first",
                    lib, baseline.label(), target.label()));
        }
        if (baseline != null) {
            // Reflection by name (e.g. cloud's needMCClass("commands.synchronization.ArgumentTypeInfos")): bytecode links
            // can't see it, so match string constants against classes the target removed.
            List<String> byName = new ArrayList<>();
            facts.strings.forEach((string, user) -> {
                Matcher name = NMS_CLASS_NAME.matcher(string);
                String version = versionOf(user);
                if (name.matches() && runs(version == null ? "" : version, facts)) {
                    // Slash form keeps WDoctor from matching its own REFLECTION_NMS check.
                    String type = "net/minecraft/" + name.group(1).replace('.', '/');
                    if (!missingClasses.contains(type) && classGone(type)) {
                        byName.add(type + " (by name, in " + user + ")");
                    }
                }
            });
            if (!byName.isEmpty()) {
                hits.add(hit("REFLECTION_REMOVED", RuleHit.CHECK,
                        "looks up %d Minecraft classes by name that %s has and %s removed, fails if that code runs",
                        byName, baseline.label(), target.label()));
            }
        }
        return hits;
    }

    private static RuleHit hit(String rule, String verdict, String reason, List<String> found, String... labels) {
        found.sort(null);
        Object[] args = new Object[labels.length + 1];
        args[0] = found.size();
        System.arraycopy(labels, 0, args, 1, labels.length);
        return new RuleHit(rule, verdict, String.format(reason, args), found.size(), found.stream().limit(MAX_EVIDENCE).toList());
    }

    private Optional<RuleHit> versionTableHit(JarFacts facts) {
        if (baselineVersion == null || targetVersion == null
                || facts.adapterVersions.stream().anyMatch(v -> covers(v, targetVersion))) {
            return Optional.empty();
        }
        Pattern targetPattern = versionPattern(targetVersion);
        if (facts.strings.keySet().stream().anyMatch(string -> targetPattern.matcher(string).find())) {
            return Optional.empty();
        }
        Pattern basePattern = versionPattern(baselineVersion);
        List<String> found = new ArrayList<>();
        facts.strings.forEach((string, user) -> {
            if (basePattern.matcher(string).find()) {
                found.add(excerpt(string) + " (in " + user + ")");
            }
        });
        return found.isEmpty() ? Optional.empty() : Optional.of(hit("VERSION_TABLE", RuleHit.CHECK,
                "has %d strings naming Minecraft %s and none naming %s, a version list that stops at %s may refuse to start or fall back",
                found, baselineVersion, targetVersion, baselineVersion));
    }

    private static Pattern versionPattern(String version) {
        return Pattern.compile("(?<![0-9.])" + Pattern.quote(version) + "(?:\\.[0-9]+)?(?![0-9])");
    }

    private static String excerpt(String string) {
        String flat = string.replaceAll("\\s+", " ").strip();
        return "\"" + (flat.length() > 60 ? flat.substring(0, 57) + "..." : flat) + "\"";
    }

    private boolean isLibrary(String type) {
        if (baseline == null) {
            return false;
        }
        if (SERVER_API.stream().anyMatch(type::startsWith)) {
            return false;
        }
        return true;
    }

    private Optional<RuleHit> adapterHit(JarFacts facts) {
        Set<String> versions = facts.adapterVersions;
        if (targetVersion == null || versions.isEmpty() || versions.stream().anyMatch(v -> covers(v, targetVersion))) {
            return Optional.empty();
        }
        if (baseline != null && (baselineVersion == null || versions.stream().noneMatch(v -> covers(v, baselineVersion)))) {
            return Optional.empty();
        }
        List<String> list = new ArrayList<>(versions);
        return Optional.of(baseline != null
                ? new RuleHit("ADAPTER_MISSING", RuleHit.BROKEN, String.format("has version adapters for %s but none for %s",
                        String.join(", ", list), targetVersion), list.size(), list.stream().limit(MAX_EVIDENCE).toList())
                : new RuleHit("ADAPTER_MISSING", RuleHit.CHECK, String.format(
                        "has version adapters for %s but none for %s, features that need one may be off",
                        String.join(", ", list), targetVersion), list.size(), list.stream().limit(MAX_EVIDENCE).toList()));
    }

    Map<String, String> runnableRefs(JarFacts facts) {
        Map<String, String> runnable = new TreeMap<>();
        facts.typeRefs.forEach((type, user) -> {
            Map<String, String> users = facts.linkTypes.get(type);
            String version = versionOf(user);
            String counted = users != null ? countedUser(users, facts) : runs(version == null ? "" : version, facts) ? user : null;
            if (counted != null) {
                runnable.put(type, counted);
            }
        });
        return runnable;
    }

    private String countedUser(Map<String, String> users, JarFacts facts) {
        for (Map.Entry<String, String> user : users.entrySet()) {
            if (runs(user.getKey(), facts)) {
                return user.getValue();
            }
        }
        return null;
    }

    private boolean runs(String adapterVersion, JarFacts facts) {
        return adapterVersion.isEmpty() || !facts.adapterVersions.contains(adapterVersion) || covers(adapterVersion, targetVersion);
    }

    private static boolean covers(String adapterVersion, String version) {
        return version != null && (version.equals(adapterVersion) || version.startsWith(adapterVersion + "."));
    }

    public static String versionOf(String className) {
        String[] segments = className.split("/");
        for (int i = 0; i < segments.length; i++) {
            String segment = i == segments.length - 1 ? segments[i].split("\\$", 2)[0] : segments[i];
            Matcher matcher = VERSION_NAME.matcher(segment);
            if (matcher.matches()) {
                return (matcher.group(1) != null ? matcher.group(1) : matcher.group(2)).replace('_', '.');
            }
        }
        return null;
    }

    private boolean classGone(String type) {
        if (target.contains(type)) {
            return false;
        }
        return baseline != null ? baseline.contains(type) : target.hasPackage(Platform.packageOf(type));
    }

    private String goneFrom(MemberRef member, Map<String, ClassInfo> own) {
        if (resolve(target, member, own).status() != Status.MISSING) {
            return null;
        }
        if (baseline == null) {
            return member.owner();
        }
        Resolution old = resolve(baseline, member, own);
        return old.status() == Status.OK ? old.declarer() : null;
    }

    static Resolution resolve(Platform platform, MemberRef member, Map<String, ClassInfo> own) {
        String key = member.name() + " " + member.descriptor();
        boolean constructor = member.name().startsWith("<");
        Deque<String> queue = new ArrayDeque<>(List.of(member.owner()));
        Set<String> seen = new HashSet<>();
        boolean touchedPlatform = false;
        boolean unknown = false;
        while (!queue.isEmpty()) {
            String type = queue.poll();
            if (!seen.add(type)) {
                continue;
            }
            ClassInfo info = Platform.jdk(type);
            if (info == null) {
                info = platform.info(type);
                touchedPlatform |= info != null;
            }
            if (info == null) {
                info = own.get(type);
            }
            if (info == null) {
                unknown = true;
                continue;
            }
            if ((member.field() ? info.fields() : info.methods()).contains(key)) {
                return new Resolution(Status.OK, type);
            }
            if (!constructor) {
                queue.addAll(info.supertypes());
            }
        }
        return new Resolution(unknown || !touchedPlatform ? Status.UNKNOWN : Status.MISSING, null);
    }

    void collect(ClassReader reader, JarFacts facts) {
        reader.accept(new Collector(facts), ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    private final class Collector extends ClassInfo.Builder {
        private final JarFacts facts;
        private String version = "";
        private boolean shadowed;

        Collector(JarFacts facts) {
            this.facts = facts;
        }

        @Override
        public void visit(int classVersion, int access, String name, String signature, String superName, String[] interfaces) {
            super.visit(classVersion, access, name, signature, superName, interfaces);
            String adapter = versionOf(name);
            version = adapter == null ? "" : adapter;
            shadowed = target.contains(name);
            type(superName);
            if (interfaces != null) {
                for (String type : interfaces) {
                    type(type);
                }
            }
        }

        @Override
        public org.objectweb.asm.FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            super.visitField(access, name, descriptor, signature, value);
            descriptor(descriptor);
            return null;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
            super.visitMethod(access, name, descriptor, signature, exceptions);
            descriptor(descriptor);
            return new MethodVisitor(Opcodes.ASM9) {
                @Override
                public void visitTypeInsn(int opcode, String type) {
                    type(type);
                }

                @Override
                public void visitFieldInsn(int opcode, String owner, String fieldName, String fieldDescriptor) {
                    member(true, owner, fieldName, fieldDescriptor);
                }

                @Override
                public void visitMethodInsn(int opcode, String owner, String methodName, String methodDescriptor, boolean isInterface) {
                    member(false, owner, methodName, methodDescriptor);
                }

                @Override
                public void visitInvokeDynamicInsn(String indyName, String indyDescriptor, Handle bootstrap, Object... arguments) {
                    handle(bootstrap);
                    for (Object argument : arguments) {
                        constant(argument);
                    }
                }

                @Override
                public void visitLdcInsn(Object value) {
                    constant(value);
                }

                @Override
                public void visitMultiANewArrayInsn(String arrayDescriptor, int dimensions) {
                    descriptor(arrayDescriptor);
                }

                @Override
                public void visitTryCatchBlock(Label start, Label end, Label handler, String type) {
                    type(type);
                }
            };
        }

        @Override
        public void visitEnd() {
            ClassInfo info = build();
            facts.ownClasses.put(info.name(), info);
        }

        private void constant(Object value) {
            if (value instanceof Handle handle) {
                handle(handle);
            } else if (value instanceof Type type) {
                if (type.getSort() == Type.METHOD) {
                    descriptor(type.getDescriptor());
                } else {
                    typeOf(type);
                }
            }
        }

        private void handle(Handle handle) {
            boolean field = handle.getTag() <= Opcodes.H_PUTSTATIC;
            member(field, handle.getOwner(), handle.getName(), handle.getDesc());
        }

        private void member(boolean field, String owner, String memberName, String memberDescriptor) {
            if (shadowed || owner.startsWith("[")) {
                return;
            }
            type(owner);
            descriptor(memberDescriptor);
            facts.linkMembers.computeIfAbsent(new MemberRef(field, owner, memberName, memberDescriptor), key -> new LinkedHashMap<>(2))
                    .putIfAbsent(version, name);
        }

        private void descriptor(String descriptor) {
            if (descriptor.startsWith("(")) {
                for (Type argument : Type.getArgumentTypes(descriptor)) {
                    typeOf(argument);
                }
                typeOf(Type.getReturnType(descriptor));
            } else {
                typeOf(Type.getType(descriptor));
            }
        }

        private void typeOf(Type type) {
            Type element = type.getSort() == Type.ARRAY ? type.getElementType() : type;
            if (element.getSort() == Type.OBJECT) {
                type(element.getInternalName());
            }
        }

        private void type(String internalName) {
            if (internalName == null || shadowed) {
                return;
            }
            if (internalName.startsWith("[")) {
                typeOf(Type.getType(internalName));
                return;
            }
            if (!version.isEmpty() && (internalName.startsWith("net/minecraft/") || internalName.startsWith("org/bukkit/craftbukkit/"))) {
                facts.adapterVersions.add(version);
            }
            facts.linkTypes.computeIfAbsent(internalName, key -> new LinkedHashMap<>(2)).putIfAbsent(version, name);
        }
    }
}
