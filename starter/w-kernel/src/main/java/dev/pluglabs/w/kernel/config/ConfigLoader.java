package dev.pluglabs.w.kernel.config;

import dev.pluglabs.w.api.config.Range;
import java.io.StringReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * Loads a typed config record from YAML. Keys are the record components in kebab-case. Every
 * problem is collected with its line and column instead of stopping at the first.
 *
 * <p>Supported types: {@code boolean}, {@code int}, {@code long}, {@code double}, {@code String},
 * enums (written in kebab-case), nested records, {@code List<T>} and {@code Map<String, T>}. A
 * record inside a list or map may leave keys out when its type has a static {@code DEFAULTS}.
 */
public final class ConfigLoader {

  private static final Object INVALID = new Object();

  /** The loaded value, or the defaults when there is any error, plus every problem found. */
  public record Result<R>(R value, List<Problem> problems) {
    public boolean ok() {
      return problems.stream().noneMatch(Problem::isError);
    }
  }

  private ConfigLoader() {}

  /**
   * Parses {@code yaml} into a record shaped like {@code defaults}. Missing keys keep their default;
   * unknown keys are warnings. A record's compact constructor may throw to reject a combination of
   * values, and its message becomes the error.
   */
  public static <R extends Record> Result<R> load(String file, String yaml, R defaults) {
    List<Problem> problems = new ArrayList<>();
    Node root;
    try {
      root = new Yaml(new SafeConstructor(new LoaderOptions())).compose(new StringReader(yaml));
    } catch (MarkedYAMLException e) {
      Mark m = e.getProblemMark() != null ? e.getProblemMark() : e.getContextMark();
      problems.add(
          new Problem(
              Problem.Severity.ERROR,
              file,
              m == null ? 0 : m.getLine() + 1,
              m == null ? 0 : m.getColumn() + 1,
              "",
              "is not valid YAML: " + e.getProblem(),
              "check the indentation, colons and quotes on this line and the one before"));
      return new Result<>(defaults, List.copyOf(problems));
    } catch (YAMLException e) {
      problems.add(
          new Problem(
              Problem.Severity.ERROR, file, 0, 0, "", "is not valid YAML: " + e.getMessage(), ""));
      return new Result<>(defaults, List.copyOf(problems));
    }
    if (root == null) {
      return new Result<>(defaults, List.of());
    }
    Object value = new Reader(file, problems).read(root, defaults.getClass(), defaults, null, "");
    @SuppressWarnings("unchecked")
    R loaded = value == INVALID ? defaults : (R) value;
    boolean ok = problems.stream().noneMatch(Problem::isError);
    return new Result<>(ok ? loaded : defaults, List.copyOf(problems));
  }

  private record Reader(String file, List<Problem> problems) {

    Object read(Node node, Type type, Object fallback, Range range, String path) {
      Class<?> raw = raw(type);
      if (raw.isRecord()) return readRecord(node, raw, fallback, path);
      if (raw == List.class) return readList(node, arg(type, 0), path);
      if (raw == Map.class) return readMap(node, type, path);
      return readScalar(node, raw, range, path);
    }

    Object readRecord(Node node, Class<?> type, Object fallback, String path) {
      if (!(node instanceof MappingNode map)) {
        error(node, path, "must be a section of settings", "put its keys on the lines below it, indented");
        return INVALID;
      }
      RecordComponent[] components = type.getRecordComponents();
      List<String> names = Arrays.stream(components).map(c -> kebab(c.getName())).toList();
      Map<String, Node> given = readKeys(map, path);
      given.forEach(
          (key, value) -> {
            if (!names.contains(key)) {
              warn(keyNode(map, key), join(path, key), "is not a setting here and is ignored", suggest(key, names));
            }
          });
      Object[] args = new Object[components.length];
      boolean bad = false;
      for (int i = 0; i < components.length; i++) {
        RecordComponent c = components[i];
        String name = names.get(i);
        Node n = given.get(name);
        Object def = fallback == null ? null : accessor(c, fallback);
        Object v;
        if (n != null) {
          v = read(n, c.getGenericType(), def, c.getAnnotation(Range.class), join(path, name));
        } else if (fallback != null) {
          v = def;
        } else {
          error(map, join(path, name), "is missing", "add a line " + name + ": <value>");
          v = INVALID;
        }
        bad |= v == INVALID;
        args[i] = v;
      }
      if (bad) return INVALID;
      try {
        Class<?>[] types = Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
        Constructor<?> constructor = type.getDeclaredConstructor(types);
        constructor.setAccessible(true);
        return constructor.newInstance(args);
      } catch (InvocationTargetException e) {
        error(map, path, String.valueOf(e.getCause().getMessage()), "");
        return INVALID;
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException("cannot construct config record " + type.getName(), e);
      }
    }

    Object readList(Node node, Type element, String path) {
      if (!(node instanceof SequenceNode seq)) {
        error(node, path, "must be a list", "write it as [a, b], or as lines that start with - ");
        return INVALID;
      }
      List<Object> out = new ArrayList<>();
      boolean bad = false;
      for (Node n : seq.getValue()) {
        Object v = read(n, element, elementDefaults(element), null, path + "[" + out.size() + "]");
        bad |= v == INVALID;
        out.add(v);
      }
      return bad ? INVALID : List.copyOf(out);
    }

    Object readMap(Node node, Type type, String path) {
      if (arg(type, 0) != String.class) {
        throw new IllegalArgumentException("config maps need String keys: " + type);
      }
      if (!(node instanceof MappingNode map)) {
        error(node, path, "must be a section of key: value lines", "");
        return INVALID;
      }
      Map<String, Object> out = new LinkedHashMap<>();
      boolean bad = false;
      for (Map.Entry<String, Node> e : readKeys(map, path).entrySet()) {
        Object v = read(e.getValue(), arg(type, 1), elementDefaults(arg(type, 1)), null, join(path, e.getKey()));
        bad |= v == INVALID;
        out.put(e.getKey(), v);
      }
      return bad ? INVALID : Collections.unmodifiableMap(out);
    }

    Map<String, Node> readKeys(MappingNode map, String path) {
      Map<String, Node> out = new LinkedHashMap<>();
      for (NodeTuple t : map.getValue()) {
        if (!(t.getKeyNode() instanceof ScalarNode k)) {
          error(t.getKeyNode(), path, "has a key that is not a plain name", "");
        } else if (out.containsKey(k.getValue())) {
          error(k, join(path, k.getValue()), "is set twice", "delete one of the two lines");
        } else {
          out.put(k.getValue(), t.getValueNode());
        }
      }
      return out;
    }

    Object readScalar(Node node, Class<?> type, Range range, String path) {
      if (!(node instanceof ScalarNode s)) {
        error(node, path, "must be a single value, not a " + (node instanceof SequenceNode ? "list" : "section"), "");
        return INVALID;
      }
      if (s.getTag().equals(Tag.NULL)) {
        error(s, path, "is empty", type == String.class
            ? "write \"\" for empty text, or delete the line to use the default"
            : "give it a value, or delete the line to use the default");
        return INVALID;
      }
      if (type == String.class) return s.getValue();
      String v = s.getValue().trim();
      if (type == boolean.class || type == Boolean.class) {
        if (v.equalsIgnoreCase("true")) return true;
        if (v.equalsIgnoreCase("false")) return false;
        error(s, path, "must be true or false, got \"" + v + "\"", "");
        return INVALID;
      }
      if (type.isEnum()) {
        List<String> values = Arrays.stream(type.getEnumConstants()).map(c -> enumName((Enum<?>) c)).toList();
        int i = values.indexOf(v.toLowerCase(Locale.ROOT).replace('_', '-'));
        if (i >= 0) return type.getEnumConstants()[i];
        String hint = suggest(v, values);
        error(s, path, "must be one of " + String.join(", ", values) + ", got \"" + v + "\"", hint.startsWith("did") ? hint : "");
        return INVALID;
      }
      boolean decimal = type == double.class || type == Double.class;
      Number n;
      try {
        if (type == int.class || type == Integer.class) n = Integer.parseInt(v);
        else if (type == long.class || type == Long.class) n = Long.parseLong(v);
        else if (decimal) n = Double.parseDouble(v);
        else throw new IllegalArgumentException("unsupported config type " + type.getName() + " at " + path);
        if (!Double.isFinite(n.doubleValue())) throw new NumberFormatException();
      } catch (NumberFormatException e) {
        error(s, path, "must be a " + (decimal ? "number" : "whole number") + ", got \"" + v + "\"", "");
        return INVALID;
      }
      if (range != null && (n.doubleValue() < range.min() || n.doubleValue() > range.max())) {
        error(s, path, "must be " + rangeText(range) + ", got " + v, "");
        return INVALID;
      }
      return n;
    }

    void error(Node at, String path, String message, String hint) {
      add(Problem.Severity.ERROR, at, path, message, hint);
    }

    void warn(Node at, String path, String message, String hint) {
      add(Problem.Severity.WARNING, at, path, message, hint);
    }

    void add(Problem.Severity severity, Node at, String path, String message, String hint) {
      Mark m = at.getStartMark();
      problems.add(new Problem(severity, file, m.getLine() + 1, m.getColumn() + 1, path, message, hint));
    }

    static Node keyNode(MappingNode map, String key) {
      for (NodeTuple t : map.getValue()) {
        if (t.getKeyNode() instanceof ScalarNode k && k.getValue().equals(key)) return k;
      }
      return map;
    }
  }

  // Shared with ConfigWriter.

  static String kebab(String camel) {
    return camel.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
  }

  static String enumName(Enum<?> e) {
    return e.name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  static Object accessor(RecordComponent c, Object record) {
    try {
      var m = c.getAccessor();
      m.setAccessible(true);
      return m.invoke(record);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("cannot read " + c.getName(), e);
    }
  }

  /**
   * What a record inside a list or map falls back to for a key it leaves out: the record's static
   * {@code DEFAULTS}, or null when it has none and every key is required.
   */
  static Object elementDefaults(Type element) {
    Class<?> raw = raw(element);
    if (!raw.isRecord()) return null;
    try {
      Field defaults = raw.getDeclaredField("DEFAULTS");
      defaults.setAccessible(true);
      return defaults.getType() == raw && Modifier.isStatic(defaults.getModifiers()) ? defaults.get(null) : null;
    } catch (NoSuchFieldException e) {
      return null;
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("cannot read " + raw.getName() + ".DEFAULTS", e);
    }
  }

  static Class<?> raw(Type type) {
    if (type instanceof Class<?> c) return c;
    if (type instanceof ParameterizedType p) return (Class<?>) p.getRawType();
    throw new IllegalArgumentException("unsupported config type " + type);
  }

  static Type arg(Type type, int i) {
    if (type instanceof ParameterizedType p) return p.getActualTypeArguments()[i];
    throw new IllegalArgumentException("config collections need type arguments: " + type);
  }

  static String rangeText(Range r) {
    boolean lo = Double.isFinite(r.min());
    boolean hi = Double.isFinite(r.max());
    if (lo && hi) return "between " + number(r.min()) + " and " + number(r.max());
    return lo ? "at least " + number(r.min()) : "at most " + number(r.max());
  }

  static Number number(double d) {
    return d == Math.rint(d) && Math.abs(d) < 1e15 ? (Number) (long) d : (Number) d;
  }

  private static String join(String path, String key) {
    return path.isEmpty() ? key : path + "." + key;
  }

  /** "did you mean x?" for a near miss (camelCase or 2 edits), else the list of valid keys. */
  static String suggest(String given, Collection<String> names) {
    String best = null;
    int bestDistance = 3;
    for (String name : names) {
      int d = kebab(given).equals(name) ? 0 : distance(given.toLowerCase(Locale.ROOT), name);
      if (d < bestDistance) {
        best = name;
        bestDistance = d;
      }
    }
    return best != null ? "did you mean " + best + "?" : "valid keys: " + String.join(", ", names);
  }

  public static int distance(String a, String b) {
    int[] prev = new int[b.length() + 1];
    int[] cur = new int[b.length() + 1];
    for (int j = 0; j <= b.length(); j++) prev[j] = j;
    for (int i = 1; i <= a.length(); i++) {
      cur[0] = i;
      for (int j = 1; j <= b.length(); j++) {
        int swap = prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1);
        cur[j] = Math.min(Math.min(cur[j - 1], prev[j]) + 1, swap);
      }
      int[] t = prev;
      prev = cur;
      cur = t;
    }
    return prev[b.length()];
  }
}
