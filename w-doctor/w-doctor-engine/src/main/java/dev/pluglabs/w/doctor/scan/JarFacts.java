package dev.pluglabs.w.doctor.scan;

import dev.pluglabs.w.doctor.model.PluginMeta;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Everything collected from one jar. Maps go from a reference to the first class that used it. */
final class JarFacts {
    private static final int MAX_CLASS_ERRORS = 5;

    final String file;
    String sha256;
    boolean opened;
    boolean hasDescriptor;
    boolean paperPluginYml;
    PluginMeta plugin;
    String mappingsNamespace;
    final Map<String, String> manifest = new LinkedHashMap<>();
    final List<String> otherDescriptors = new ArrayList<>();
    final TreeMap<String, String> typeRefs = new TreeMap<>();
    /** typeRefs without the ones only used by adapter classes named for a 1.x version. */
    final TreeMap<String, String> currentRefs = new TreeMap<>();
    final TreeMap<String, String> strings = new TreeMap<>();
    final TreeMap<String, String> calls = new TreeMap<>();
    final List<String> classes = new ArrayList<>();
    final Map<String, Platform.ClassInfo> ownClasses = new HashMap<>();
    final TreeMap<String, Map<String, String>> linkTypes = new TreeMap<>();
    final Map<LinkCheck.MemberRef, Map<String, String>> linkMembers = new LinkedHashMap<>();
    final Set<String> adapterVersions = new TreeSet<>();
    int nestedJars;
    final List<String> errors = new ArrayList<>();
    private int classErrors;

    JarFacts(String file) {
        this.file = file;
    }

    void classError(String message) {
        if (++classErrors <= MAX_CLASS_ERRORS) {
            errors.add(message);
        }
    }

    void finish() {
        if (classErrors > MAX_CLASS_ERRORS) {
            errors.add((classErrors - MAX_CLASS_ERRORS) + " more classes could not be parsed");
        }
    }
}
