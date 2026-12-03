package dev.pluglabs.w.essentials;

import java.time.Duration;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Short durations like {@code 30s}, {@code 10m}, {@code 2h}, {@code 1d12h} or {@code 2w}. */
final class Durations {

  private static final Pattern PART = Pattern.compile("(\\d{1,6})([smhdw])");

  private Durations() {}

  /** Seconds in {@code text}, or empty when it isn't a duration. {@code 0} is allowed. */
  static OptionalLong parseSeconds(String text) {
    if (text == null) return OptionalLong.empty();
    String s = text.trim().toLowerCase(Locale.ROOT);
    if (s.equals("0")) return OptionalLong.of(0);
    Matcher m = PART.matcher(s);
    long total = 0;
    int end = 0;
    while (m.find()) {
      if (m.start() != end) return OptionalLong.empty();
      long n = Long.parseLong(m.group(1));
      total += switch (m.group(2)) {
        case "s" -> n;
        case "m" -> n * 60;
        case "h" -> n * 3600;
        case "d" -> n * 86_400;
        default -> n * 604_800;
      };
      end = m.end();
    }
    return end == 0 || end != s.length() ? OptionalLong.empty() : OptionalLong.of(total);
  }

  /** {@code 1d 2h 5m}, at most the two largest units; under a minute shows seconds. */
  static String format(long seconds) {
    Duration d = Duration.ofSeconds(Math.max(0, seconds));
    long days = d.toDays();
    int hours = d.toHoursPart();
    int minutes = d.toMinutesPart();
    if (days > 0) return hours > 0 ? days + "d " + hours + "h" : days + "d";
    if (hours > 0) return minutes > 0 ? hours + "h " + minutes + "m" : hours + "h";
    int secs = d.toSecondsPart();
    if (minutes > 0) return secs > 0 ? minutes + "m " + secs + "s" : minutes + "m";
    return secs + "s";
  }
}
