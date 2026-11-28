package dev.pluglabs.w.kernel.text;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every shipped lang line of every W module uses the theme: no raw colours, the prefix once at the
 * start, and no {@code <tag>} inside a click value, where MiniMessage would send it literally.
 */
class LangStyleTest {

  private static final Pattern RAW_COLOR = Pattern.compile(
      "</?(black|dark_blue|dark_green|dark_aqua|dark_red|dark_purple|gold|gray|grey|dark_gray|dark_grey|blue|green|aqua|red"
          + "|light_purple|yellow|white)>|<(color|colour|c):|<#[0-9a-fA-F]{6}>|<gradient");
  private static final Pattern CLICK = Pattern.compile("<click:[a-z_]+:('[^']*'|\"[^\"]*\"|[^>]*)>");

  /** The lang files of the modules next to this one, as {@code module/file: key=value} lines. */
  static List<String> shippedLines() throws IOException {
    List<String> lines = new ArrayList<>();
    try (Stream<Path> modules = Files.list(Path.of("..").toAbsolutePath().normalize())) {
      for (Path module : modules.filter(m -> m.getFileName().toString().startsWith("w-")).sorted().toList()) {
        Path lang = module.resolve("src/main/resources/lang");
        if (!Files.isDirectory(lang)) continue;
        try (Stream<Path> files = Files.list(lang)) {
          for (Path file : files.filter(f -> f.toString().endsWith(".properties")).sorted().toList()) {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
              if (!line.isBlank() && !line.startsWith("#") && line.contains("=")) {
                lines.add(module.getFileName() + "/" + file.getFileName() + ": " + line);
              }
            }
          }
        }
      }
    }
    return lines;
  }

  @Test
  void everyShippedLineUsesTheTheme() throws IOException {
    List<String> lines = shippedLines();
    assertTrue(lines.stream().map(l -> l.substring(0, l.indexOf('/'))).distinct().count() >= 5,
        "the lang files of all five modules were found");
    List<String> bad = new ArrayList<>();
    for (String line : lines) {
      String value = line.substring(line.indexOf('=') + 1);
      if (RAW_COLOR.matcher(value).find()) bad.add("raw colour, use a theme tag: " + line);
      int prefixes = value.split("<prefix>", -1).length - 1;
      if (prefixes > 1 || prefixes == 1 && !value.startsWith("<prefix>")) bad.add("<prefix> goes once, first: " + line);
      Matcher click = CLICK.matcher(value);
      while (click.find()) {
        if (click.group(1).contains("<")) bad.add("a click value is sent as written, so pass it as an Argument.tag: " + line);
      }
    }
    assertEquals(List.of(), bad);
  }
}
