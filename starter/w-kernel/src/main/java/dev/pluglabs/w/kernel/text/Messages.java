package dev.pluglabs.w.kernel.text;

import dev.pluglabs.w.api.MessageService;
import dev.pluglabs.w.kernel.DebugGuard;
import dev.pluglabs.w.kernel.config.ConfigLoader;
import dev.pluglabs.w.kernel.config.Problem;
import dev.pluglabs.w.kernel.config.Problem.Severity;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.translation.MiniMessageTranslationStore;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import net.kyori.adventure.translation.Translator;
import org.bukkit.plugin.Plugin;

/**
 * {@link MessageService} on Adventure's {@link GlobalTranslator}: one MiniMessage translation store
 * per module, so Paper renders each message in the receiver's client language.
 */
public final class Messages implements MessageService, AutoCloseable {

  /** The fallback language, and the language of the server log. */
  public static final Locale ENGLISH = Locale.US;

  // Small capitals outside U+1D00-U+1D22: IPA and Latin Extended-D small capitals.
  private static final String SMALL_CAPS =
      "\u0262\u026A\u0274\u0276\u0280\u0281\u028F\u0299\u029B\u029C\u029F\uA730\uA731\uA7AF";

  private record Loaded(Plugin owner, String moduleName, Translator store) {}

  private final DebugGuard guard;
  private final Supplier<ThemeConfig> theme;
  private final Map<String, Loaded> loaded = new ConcurrentHashMap<>();

  public Messages(DebugGuard guard, Supplier<ThemeConfig> theme) {
    this.guard = guard;
    this.theme = theme;
  }

  @Override
  public void load(Plugin module) {
    load(module, module.getName());
  }

  @Override
  public void load(Plugin owner, String moduleName) {
    reload(owner, moduleName).forEach(p -> owner.getLogger().log(p.isError() ? Level.SEVERE : Level.WARNING, p.toString()));
  }

  /** Loads the module's messages, replacing any loaded before, and returns the problems unlogged. */
  public List<Problem> reload(Plugin module) {
    return reload(module, module.getName());
  }

  /** Loads a named module's messages hosted inside {@code owner}. */
  public List<Problem> reload(Plugin owner, String moduleName) {
    guard.assertOffTickThread("reading the " + moduleName + " lang files");
    List<Problem> problems = new ArrayList<>();
    Map<Locale, Map<String, String>> bundles = read(owner, moduleName, problems);
    ThemeConfig t = theme.get();
    bundles.values().forEach(b -> b.replaceAll((key, value) -> t.expand(value, moduleName)));
    Translator store = store(moduleName, bundles);
    Loaded old = loaded.put(moduleName, new Loaded(owner, moduleName, store));
    // Remove before adding: stores with the same messages are equal, so adding first could be a no-op.
    if (old != null) GlobalTranslator.translator().removeSource(old.store());
    GlobalTranslator.translator().addSource(store);
    return problems;
  }

  static Translator store(String module, Map<Locale, Map<String, String>> bundles) {
    MiniMessageTranslationStore store = MiniMessageTranslationStore.create(
        Key.key("w", module.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_")));
    store.defaultLocale(ENGLISH);
    bundles.forEach(store::registerAll);
    return store;
  }

  /** Reloads every loaded module, for {@code /wplugins reload}. */
  public List<Problem> reloadAll() {
    List<Problem> problems = new ArrayList<>();
    loaded.values().forEach(l -> problems.addAll(reload(l.owner(), l.moduleName())));
    return problems;
  }

  public void unload(Plugin owner) {
    List<String> keys = loaded.entrySet().stream()
        .filter(e -> e.getValue().owner() == owner)
        .map(Map.Entry::getKey)
        .toList();
    for (String key : keys) {
      Loaded l = loaded.remove(key);
      if (l != null) GlobalTranslator.translator().removeSource(l.store());
    }
  }

  @Override
  public void close() {
    List<String> keys = List.copyOf(loaded.keySet());
    for (String key : keys) {
      Loaded l = loaded.remove(key);
      if (l != null) GlobalTranslator.translator().removeSource(l.store());
    }
  }

  /** The message as plain English text (with the owner's {@code en_us} edits), for the server log. */
  public static String plain(Component message) {
    return PlainTextComponentSerializer.plainText().serialize(GlobalTranslator.render(message, ENGLISH));
  }

  private static Map<Locale, Map<String, String>> read(Plugin owner, String moduleName, List<Problem> problems) {
    boolean bundled = !owner.getName().equalsIgnoreCase(moduleName);
    Path ownerLang = bundled
        ? owner.getDataFolder().toPath().resolve("lang").resolve(moduleName)
        : owner.getDataFolder().toPath().resolve("lang");
    try {
      CodeSource code = owner.getClass().getProtectionDomain().getCodeSource();
      Path source = code == null || code.getLocation() == null ? null : Path.of(code.getLocation().toURI());
      if (source != null && Files.isRegularFile(source)) {
        try (FileSystem jar = FileSystems.newFileSystem(source)) {
          Path scoped = jar.getPath("lang", moduleName);
          Path jarLang = Files.isDirectory(scoped) ? scoped : jar.getPath("lang");
          return read(moduleName, jarLang, ownerLang, problems);
        }
      }
      // Test and IDE runs keep classes and resources in separate folders, and MockBukkit's plugin subclass has no code source.
      ClassLoader cl = owner.getClass().getClassLoader();
      URL english = cl.getResource("lang/" + moduleName + "/en_us.properties");
      if (english == null) {
        english = ownEnglish(cl, moduleName.toLowerCase(Locale.ROOT) + ".");
      }
      if (english != null && english.getProtocol().equals("jar")) {
        // A sibling module's jar on the test classpath.
        Path jarFile = Path.of(((JarURLConnection) english.openConnection()).getJarFileURL().toURI());
        try (FileSystem jar = FileSystems.newFileSystem(jarFile)) {
          return read(moduleName, jar.getPath(english.getPath().substring(english.getPath().indexOf("!/") + 1)).getParent(),
              ownerLang, problems);
        }
      }
      return read(moduleName, english == null ? null : Path.of(english.toURI()).getParent(), ownerLang, problems);
    } catch (IOException | URISyntaxException | RuntimeException e) {
      problems.add(problem(Severity.ERROR, moduleName + ".jar", 0, "", "lang files could not be read: " + e, ""));
      return Map.of();
    }
  }

  /** On a shared test classpath every module has a lang/en_us.properties: the one with this module's keys. */
  private static URL ownEnglish(ClassLoader cl, String prefix) throws IOException {
    URL first = null;
    Pattern own = Pattern.compile("(?m)^" + Pattern.quote(prefix));
    for (URL url : Collections.list(cl.getResources("lang/en_us.properties"))) {
      if (first == null) first = url;
      try (InputStream in = url.openStream()) {
        if (own.matcher(new String(in.readAllBytes(), StandardCharsets.UTF_8)).find()) return url;
      }
    }
    return first;
  }

  /**
   * Reads {@code jarLang} (null when there is none) and then {@code ownerLang}, whose values win key
   * by key. Keys are checked against the jar's English, and every value for small caps.
   */
  static Map<Locale, Map<String, String>> read(String module, Path jarLang, Path ownerLang, List<Problem> problems)
      throws IOException {
    Map<Locale, Map<String, String>> bundles = new HashMap<>();
    String prefix = module.toLowerCase(Locale.ROOT) + ".";
    Path jarEnglish = jarLang == null ? null : jarLang.resolve("en_us.properties");
    Map<String, String> englishValues = Map.of();
    Set<String> english = null;
    if (jarEnglish != null && Files.isRegularFile(jarEnglish)) {
      englishValues = readFile(jarEnglish, module + ".jar!/lang/en_us.properties", prefix, null, problems);
      english = englishValues.keySet();
    } else {
      problems.add(problem(Severity.ERROR, module + ".jar", 0, "", "has no lang/en_us.properties, so its messages show as keys", ""));
    }
    for (Path dir : new Path[] {jarLang, ownerLang}) {
      if (dir == null || !Files.isDirectory(dir)) continue;
      String label = dir == jarLang ? module + ".jar!/lang/" : module + "/lang/";
      List<Path> files;
      try (Stream<Path> list = Files.list(dir)) {
        files = list.filter(f -> f.getFileName().toString().endsWith(".properties")).sorted().toList();
      }
      for (Path file : files) {
        String fileName = file.getFileName().toString();
        String code = fileName.substring(0, fileName.length() - ".properties".length());
        if (!code.matches("[a-z]{2,3}(_[a-z0-9]{2,3})?")) {
          problems.add(problem(Severity.WARNING, label + fileName, 0, "",
              "is not named after a Minecraft locale, so it is ignored", "use a code like de_de.properties"));
          continue;
        }
        Map<String, String> values = file.equals(jarEnglish)
            ? englishValues
            : readFile(file, label + fileName, prefix, english, problems);
        bundles.computeIfAbsent(Translator.parseLocale(code), l -> new HashMap<>()).putAll(values);
      }
    }
    // de_de also answers de_at and de_ch: the store tries the bare language before English.
    List.copyOf(bundles.keySet()).forEach(l -> bundles.putIfAbsent(Locale.of(l.getLanguage()), bundles.get(l)));
    return bundles;
  }

  /** One file's usable messages; {@code known} is the English keys, or null when reading the English. */
  private static Map<String, String> readFile(Path file, String label, String prefix, Set<String> known, List<Problem> problems) {
    String text;
    Properties props = new Properties();
    try {
      text = Files.readString(file);
      props.load(new StringReader(text));
    } catch (IOException | IllegalArgumentException e) {
      problems.add(problem(Severity.ERROR, label, 0, "", "could not be read, so it is ignored: " + e.getMessage(), "save it as UTF-8"));
      return Map.of();
    }
    Map<String, Integer> lines = lines(text);
    Map<String, String> values = new HashMap<>();
    props.stringPropertyNames().stream().sorted(Comparator.comparingInt(k -> lines.getOrDefault(k, 0))).forEach(key -> {
      int line = lines.getOrDefault(key, 0);
      String value = props.getProperty(key);
      if (known == null && !key.startsWith(prefix)) {
        problems.add(problem(Severity.WARNING, label, line, key,
            "does not start with " + prefix + ", so it is ignored", "another plugin's message could clash with it"));
        return;
      }
      if (known != null && !known.contains(key)) {
        problems.add(problem(Severity.WARNING, label, line, key, "is not a message of this plugin, so it is ignored", nearest(key, known)));
        return;
      }
      if (hasSmallCaps(value)) {
        problems.add(problem(Severity.WARNING, label, line, key,
            "uses unicode small caps, which screen readers can't read", "use plain letters"));
      }
      values.put(key, value);
    });
    return values;
  }

  /** The line each key is on; keys holding escapes are not found, and their problems get no line. */
  private static Map<String, Integer> lines(String text) {
    Map<String, Integer> lines = new HashMap<>();
    String[] raw = text.split("\\R", -1);
    boolean continued = false;
    for (int i = 0; i < raw.length; i++) {
      String line = raw[i].stripLeading();
      boolean comment = !continued && (line.startsWith("#") || line.startsWith("!"));
      if (!continued && !comment && !line.isEmpty()) lines.putIfAbsent(line.split("[=:\\s]", 2)[0], i + 1);
      int slashes = 0;
      while (slashes < raw[i].length() && raw[i].charAt(raw[i].length() - 1 - slashes) == '\\') slashes++;
      continued = !comment && slashes % 2 == 1;
    }
    return lines;
  }

  private static String nearest(String key, Set<String> known) {
    return known.stream()
        .filter(k -> ConfigLoader.distance(key, k) <= 2)
        .min(Comparator.comparingInt(k -> ConfigLoader.distance(key, k)))
        .map(k -> "did you mean " + k + "?")
        .orElse("");
  }

  static boolean hasSmallCaps(String text) {
    return text.codePoints().anyMatch(c -> (c >= 0x1D00 && c <= 0x1D22) || SMALL_CAPS.indexOf(c) >= 0);
  }

  private static Problem problem(Severity severity, String file, int line, String key, String message, String hint) {
    return new Problem(severity, file, line, 1, key, message, hint);
  }
}
