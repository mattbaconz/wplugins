package dev.pluglabs.w.kernel.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.kernel.config.Problem;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.minimessage.translation.Argument;
import net.kyori.adventure.text.renderer.TranslatableComponentRenderer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.Translator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MessagesTest {

  @TempDir Path dir;

  private Path jar() throws IOException {
    Path lang = Files.createDirectories(dir.resolve("jar/lang"));
    Files.writeString(lang.resolve("en_us.properties"), """
        # comment
        w-test.hello=<gray>Hello <name>!
        w-test.bye=Bye
        w-test.count=<count> coins
        """);
    Files.writeString(lang.resolve("de_de.properties"), "w-test.hello=<gray>Hallo <name>!\n");
    return lang;
  }

  private Path owner(String file, String text) throws IOException {
    Path lang = Files.createDirectories(dir.resolve("owner/lang"));
    Files.writeString(lang.resolve(file), text);
    return lang;
  }

  private static String render(Translator store, Locale locale, String key, ComponentLike... args) {
    Component out = TranslatableComponentRenderer.usingTranslationSource(store).render(Component.translatable(key, args), locale);
    // Untranslated keys stay translatable components, which the client shows as the key.
    return out instanceof TranslatableComponent t ? t.key() : PlainTextComponentSerializer.plainText().serialize(out);
  }

  @Test
  void clientLanguageFallsBackToTheBareLanguageThenEnglish() throws IOException {
    List<Problem> problems = new ArrayList<>();
    Translator store = Messages.store("w-test", Messages.read("w-test", jar(), dir.resolve("none"), problems));
    assertEquals(List.of(), problems);
    assertEquals("Hallo Steve!", render(store, Locale.GERMANY, "w-test.hello", Argument.string("name", "Steve")));
    assertEquals("Hallo Steve!", render(store, Locale.of("de", "AT"), "w-test.hello", Argument.string("name", "Steve")));
    assertEquals("Hello Steve!", render(store, Locale.FRANCE, "w-test.hello", Argument.string("name", "Steve")));
    assertEquals("Bye", render(store, Locale.GERMANY, "w-test.bye"));
    assertEquals("5 coins", render(store, Locale.US, "w-test.count", Argument.numeric("count", 5)));
  }

  @Test
  void argumentsAreTextNotTags() throws IOException {
    Translator store = Messages.store("w-test", Messages.read("w-test", jar(), null, new ArrayList<>()));
    assertEquals("Hello <red>Steve</red>!",
        render(store, Locale.US, "w-test.hello", Argument.string("name", "<red>Steve</red>")));
  }

  @Test
  void aKeyNoLanguageHasShowsAsTheKey() throws IOException {
    List<Problem> problems = new ArrayList<>();
    Translator store = Messages.store("w-test", Messages.read("w-test", null, dir.resolve("none"), problems));
    assertEquals("w-test.hello", render(store, Locale.US, "w-test.hello"));
    assertEquals("w-test.jar: error: has no lang/en_us.properties, so its messages show as keys", problems.getFirst().toString());
  }

  @Test
  void ownerEditsWinAndUnknownKeysAreReportedWithTheirLine() throws IOException {
    List<Problem> problems = new ArrayList<>();
    Path owner = owner("en_us.properties", "w-test.bye=<red>Later\nw-test.byee=Typo\n");
    Translator store = Messages.store("w-test", Messages.read("w-test", jar(), owner, problems));
    assertEquals("Later", render(store, Locale.US, "w-test.bye"));
    assertEquals("Later", render(store, Locale.GERMANY, "w-test.bye"));
    assertEquals("Hello Alex!", render(store, Locale.US, "w-test.hello", Argument.string("name", "Alex")));
    assertEquals(List.of("w-test/lang/en_us.properties:2:1: warning: w-test.byee is not a message of this plugin, "
        + "so it is ignored (did you mean w-test.bye?)"), problems.stream().map(Problem::toString).toList());
  }

  @Test
  void smallCapsAreFlaggedButKept() throws IOException {
    List<Problem> problems = new ArrayList<>();
    String smallCaps = "ʙʏᴇ";
    Path owner = owner("de_de.properties", "\n\nw-test.bye=" + smallCaps + "\n");
    Translator store = Messages.store("w-test", Messages.read("w-test", jar(), owner, problems));
    assertEquals(smallCaps, render(store, Locale.GERMANY, "w-test.bye"));
    assertEquals(List.of("w-test/lang/de_de.properties:3:1: warning: w-test.bye uses unicode small caps, "
        + "which screen readers can't read (use plain letters)"), problems.stream().map(Problem::toString).toList());
    assertTrue(Messages.hasSmallCaps("ꜱᴛᴏɴᴋᴢ"));
    assertFalse(Messages.hasSmallCaps("Stonkz <gray>Grüße, 你好, Ωμέγα"));
  }

  @Test
  void jarKeysNeedThePrefixAndFilesALocaleName() throws IOException {
    Path lang = jar();
    Files.writeString(lang.resolve("en_us.properties"), "w-test.hello=Hi\nother.key=Clash\n");
    Files.writeString(lang.resolve("messages.properties"), "w-test.hello=Hey\n");
    List<Problem> problems = new ArrayList<>();
    Translator store = Messages.store("w-test", Messages.read("w-test", lang, null, problems));
    assertEquals("other.key", render(store, Locale.US, "other.key"));
    assertEquals(List.of(
        "w-test.jar!/lang/en_us.properties:2:1: warning: other.key does not start with w-test., so it is ignored "
            + "(another plugin's message could clash with it)",
        "w-test.jar!/lang/messages.properties: warning: is not named after a Minecraft locale, so it is ignored "
            + "(use a code like de_de.properties)"), problems.stream().map(Problem::toString).toList());
  }

  @Test
  void theKernelsOwnEnglishIsClean() throws IOException, URISyntaxException {
    Path lang = Path.of(Messages.class.getClassLoader().getResource("lang/en_us.properties").toURI()).getParent();
    List<Problem> problems = new ArrayList<>();
    Map<Locale, Map<String, String>> bundles = Messages.read("w-kernel", lang, null, problems);
    assertEquals(List.of(), problems);
    assertTrue(bundles.get(Locale.US).size() >= 10, "" + bundles.get(Locale.US).keySet());
    // The argument names SqliteStorage passes.
    Translator store = Messages.store("w-kernel", bundles);
    assertEquals("Applied w-economy migration 1-3.", render(store, Locale.US, "w-kernel.storage.migrated",
        Argument.string("module", "w-economy"), Argument.string("versions", "1-3")));
    assertEquals("Backed up w.db to backups/w-x.db before w-economy migration 3.", render(store, Locale.US,
        "w-kernel.storage.backup", Argument.string("file", "w-x.db"), Argument.string("module", "w-economy"),
        Argument.numeric("version", 3)));
  }
}
