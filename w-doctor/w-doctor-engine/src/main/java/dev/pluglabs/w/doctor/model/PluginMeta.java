package dev.pluglabs.w.doctor.model;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.representer.Representer;
import org.yaml.snakeyaml.resolver.Resolver;

/** Fields from plugin.yml or paper-plugin.yml. Every value is kept as the exact text in the file. */
public record PluginMeta(String name, String version, String main, String apiVersion, List<String> depend,
        List<String> softdepend, List<String> provides, List<String> authors, String website) {

    public static PluginMeta parse(byte[] yaml) {
        Object root = yaml().load(new String(yaml, StandardCharsets.UTF_8));
        if (!(root instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("not a YAML mapping");
        }
        List<String> depend = new ArrayList<>(list(map.get("depend")));
        List<String> softdepend = new ArrayList<>(list(map.get("softdepend")));
        // paper-plugin.yml: dependencies: { bootstrap|server: { Name: { required: true } } }, required defaults to true.
        if (map.get("dependencies") instanceof Map<?, ?> sections) {
            for (Object section : sections.values()) {
                if (section instanceof Map<?, ?> deps) {
                    deps.forEach((dep, options) -> {
                        boolean optional = options instanceof Map<?, ?> o && "false".equalsIgnoreCase(str(o.get("required")));
                        (optional ? softdepend : depend).add(String.valueOf(dep));
                    });
                }
            }
        }
        List<String> authors = new ArrayList<>(list(map.get("author")));
        authors.addAll(list(map.get("authors")));
        return new PluginMeta(str(map.get("name")), str(map.get("version")), str(map.get("main")),
                str(map.get("api-version")), depend, softdepend, list(map.get("provides")), authors, str(map.get("website")));
    }

    public static PluginMeta fromJar(Path jar) throws IOException {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (String descriptor : List.of("paper-plugin.yml", "plugin.yml")) {
                ZipEntry entry = zip.getEntry(descriptor);
                if (entry != null) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        return parse(in.readAllBytes());
                    }
                }
            }
        }
        return null;
    }

    private static Yaml yaml() {
        LoaderOptions loader = new LoaderOptions();
        DumperOptions dumper = new DumperOptions();
        // SafeConstructor: untrusted input must never instantiate types. No implicit resolvers: "api-version: 1.20" stays "1.20".
        return new Yaml(new SafeConstructor(loader), new Representer(dumper), dumper, loader, new Resolver() {
            @Override
            protected void addImplicitResolvers() {
            }
        });
    }

    private static String str(Object value) {
        return value instanceof String s ? s : null;
    }

    private static List<String> list(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> items) {
            items.forEach(item -> out.add(String.valueOf(item)));
        } else if (value instanceof String s) {
            out.add(s);
        }
        return out;
    }
}
