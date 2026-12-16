package dev.pluglabs.w.kernel.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.pluglabs.w.api.config.Doc;
import dev.pluglabs.w.api.config.Privileged;
import dev.pluglabs.w.api.config.Range;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Writes a config record's commented YAML defaults and its JSON Schema (2020-12). */
public final class ConfigWriter {

  private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
  private static final Gson PRETTY = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

  private ConfigWriter() {}

  /** YAML for {@code defaults}, with each {@link Doc} as a comment and a schema modeline for editors. */
  public static String defaultsYaml(Record defaults, String schemaFile) {
    StringBuilder out = new StringBuilder();
    out.append("# yaml-language-server: $schema=").append(schemaFile).append("\n\n");
    writeRecord(out, defaults, 0, true);
    return out.toString();
  }

  public static String schemaJson(Record defaults, String title) {
    JsonObject root = new JsonObject();
    root.addProperty("$schema", "https://json-schema.org/draft/2020-12/schema");
    root.addProperty("title", title);
    schema(defaults.getClass(), defaults, null, null, null).entrySet().forEach(e -> root.add(e.getKey(), e.getValue()));
    return PRETTY.toJson(root) + "\n";
  }

  /** Collects every kebab-case dot-path marked with {@link Privileged} on {@code type} (and nested records). */
  public static Set<String> privilegedPaths(Class<? extends Record> type) {
    Set<String> out = new LinkedHashSet<>();
    collectPrivileged(type, "", false, out);
    return Set.copyOf(out);
  }

  private static void collectPrivileged(Class<?> type, String prefix, boolean parentPriv, Set<String> out) {
    if (!type.isRecord()) return;
    for (RecordComponent c : type.getRecordComponents()) {
      String path = prefix.isEmpty() ? ConfigLoader.kebab(c.getName()) : prefix + "." + ConfigLoader.kebab(c.getName());
      boolean priv = parentPriv || c.isAnnotationPresent(Privileged.class);
      if (priv) {
        out.add(path);
      }
      Class<?> raw = ConfigLoader.raw(c.getGenericType());
      if (raw.isRecord()) {
        collectPrivileged(raw, path, priv, out);
      }
    }
  }

  private static void writeRecord(StringBuilder out, Record r, int indent, boolean docs) {
    // Inside lists and maps, settings left empty are left out, so an entry shows only what it uses.
    Object defaults = docs ? null : ConfigLoader.elementDefaults(r.getClass());
    for (RecordComponent c : r.getClass().getRecordComponents()) {
      if (defaults != null && empty(ConfigLoader.accessor(c, r))
          && ConfigLoader.accessor(c, r).equals(ConfigLoader.accessor(c, defaults))) {
        continue;
      }
      Doc doc = c.getAnnotation(Doc.class);
      if (docs && doc != null) {
        for (String line : doc.value().split("\n")) {
          out.append(" ".repeat(indent)).append("# ").append(line.strip()).append('\n');
        }
      }
      writeEntry(out, indent, ConfigLoader.kebab(c.getName()), ConfigLoader.accessor(c, r), docs);
    }
  }

  private static void writeEntry(StringBuilder out, int indent, String key, Object v, boolean docs) {
    String pad = " ".repeat(indent);
    out.append(pad).append(key).append(':');
    if (v instanceof Record r) {
      out.append('\n');
      writeRecord(out, r, indent + 2, docs);
    } else if (v instanceof List<?> list) {
      if (list.isEmpty()) {
        out.append(" []\n");
        return;
      }
      out.append('\n');
      for (Object e : list) {
        out.append(pad).append("  - ");
        if (e instanceof Record r) {
          StringBuilder sub = new StringBuilder();
          writeRecord(sub, r, indent + 4, false);
          out.append(sub, indent + 4, sub.length());
        } else {
          out.append(scalar(e)).append('\n');
        }
      }
    } else if (v instanceof Map<?, ?> map) {
      if (map.isEmpty()) {
        out.append(" {}\n");
        return;
      }
      out.append('\n');
      for (Map.Entry<?, ?> e : map.entrySet()) {
        String k = e.getKey().toString();
        writeEntry(out, indent + 2, k.matches("[A-Za-z0-9_.-]+") ? k : JSON.toJson(k), e.getValue(), false);
      }
    } else {
      out.append(' ').append(scalar(v)).append('\n');
    }
  }

  private static boolean empty(Object v) {
    return v.equals("") || v.equals(false) || v.equals(0) || v instanceof List<?> l && l.isEmpty() || v instanceof Map<?, ?> m && m.isEmpty();
  }

  private static String scalar(Object v) {
    if (v instanceof String s) return JSON.toJson(s);
    if (v instanceof Enum<?> e) return ConfigLoader.enumName(e);
    if (v instanceof Boolean || v instanceof Number) return v.toString();
    throw new IllegalArgumentException("unsupported config value " + v);
  }

  private static JsonObject schema(Type type, Object def, Doc doc, Range range, Privileged privileged) {
    Class<?> raw = ConfigLoader.raw(type);
    JsonObject o = new JsonObject();
    if (doc != null) o.addProperty("description", doc.value());
    if (privileged != null) {
      o.addProperty("x-w-privileged", true);
      o.addProperty("x-w-privileged-reason", privileged.reason());
    }
    if (raw.isRecord()) {
      o.addProperty("type", "object");
      JsonObject properties = new JsonObject();
      JsonArray required = new JsonArray();
      for (RecordComponent c : raw.getRecordComponents()) {
        String name = ConfigLoader.kebab(c.getName());
        Object d = def == null ? null : ConfigLoader.accessor(c, def);
        properties.add(name, schema(c.getGenericType(), d, c.getAnnotation(Doc.class),
            c.getAnnotation(Range.class), c.getAnnotation(Privileged.class)));
        if (def == null) required.add(name);
      }
      o.add("properties", properties);
      if (!required.isEmpty()) o.add("required", required);
      o.addProperty("additionalProperties", false);
      return o;
    }
    if (raw == List.class) {
      o.addProperty("type", "array");
      o.add("items", schema(ConfigLoader.arg(type, 0), ConfigLoader.elementDefaults(ConfigLoader.arg(type, 0)), null, null, null));
    } else if (raw == Map.class) {
      o.addProperty("type", "object");
      o.add("additionalProperties", schema(ConfigLoader.arg(type, 1), ConfigLoader.elementDefaults(ConfigLoader.arg(type, 1)), null, null, null));
    } else if (raw == String.class) {
      o.addProperty("type", "string");
    } else if (raw == boolean.class || raw == Boolean.class) {
      o.addProperty("type", "boolean");
    } else if (raw == int.class || raw == Integer.class || raw == long.class || raw == Long.class) {
      o.addProperty("type", "integer");
    } else if (raw == double.class || raw == Double.class) {
      o.addProperty("type", "number");
    } else if (raw.isEnum()) {
      o.addProperty("type", "string");
      JsonArray values = new JsonArray();
      for (Object c : raw.getEnumConstants()) values.add(ConfigLoader.enumName((Enum<?>) c));
      o.add("enum", values);
    } else {
      throw new IllegalArgumentException("unsupported config type " + type);
    }
    if (range != null && Double.isFinite(range.min())) o.addProperty("minimum", ConfigLoader.number(range.min()));
    if (range != null && Double.isFinite(range.max())) o.addProperty("maximum", ConfigLoader.number(range.max()));
    if (def != null) o.add("default", json(def));
    return o;
  }

  /** A config value as JSON with its YAML keys, such as {@code {"debug-guard":"off"}}. */
  public static JsonElement json(Object v) {
    if (v instanceof Enum<?> e) return new JsonPrimitive(ConfigLoader.enumName(e));
    if (v instanceof List<?> list) {
      JsonArray a = new JsonArray();
      list.forEach(e -> a.add(json(e)));
      return a;
    }
    if (v instanceof Map<?, ?> map) {
      JsonObject o = new JsonObject();
      map.forEach((k, e) -> o.add(k.toString(), json(e)));
      return o;
    }
    if (v instanceof Record r) {
      JsonObject o = new JsonObject();
      for (RecordComponent c : r.getClass().getRecordComponents()) {
        o.add(ConfigLoader.kebab(c.getName()), json(ConfigLoader.accessor(c, r)));
      }
      return o;
    }
    return JSON.toJsonTree(v);
  }
}
