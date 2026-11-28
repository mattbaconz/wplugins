package dev.pluglabs.w.api;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A semantic version, {@code MAJOR.MINOR.PATCH} with an optional {@code -pre} tag. */
public record SemVer(int major, int minor, int patch, String pre) implements Comparable<SemVer> {

  private static final Pattern FORMAT =
      Pattern.compile("(\\d+)\\.(\\d+)\\.(\\d+)(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?");

  public static SemVer parse(String text) {
    Matcher m = FORMAT.matcher(text.trim());
    if (!m.matches()) {
      throw new IllegalArgumentException("not a semantic version: " + text);
    }
    return new SemVer(
        Integer.parseInt(m.group(1)),
        Integer.parseInt(m.group(2)),
        Integer.parseInt(m.group(3)),
        m.group(4) == null ? "" : m.group(4));
  }

  /**
   * Whether this version satisfies a caret range such as {@code ^0.1.0}: the same leftmost
   * non-zero part, and not lower. Pre-releases only satisfy a range that names the same major,
   * minor and patch.
   */
  public boolean satisfies(String caretRange) {
    String r = caretRange.trim();
    if (!r.startsWith("^")) {
      throw new IllegalArgumentException("only caret ranges are supported, like ^0.1.0: " + r);
    }
    SemVer min = parse(r.substring(1));
    if (compareTo(min) < 0) {
      return false;
    }
    if (!pre.isEmpty() && (major != min.major || minor != min.minor || patch != min.patch)) {
      return false;
    }
    if (min.major > 0) {
      return major == min.major;
    }
    if (min.minor > 0) {
      return major == 0 && minor == min.minor;
    }
    return major == 0 && minor == 0 && patch == min.patch;
  }

  /** Semver precedence: a pre-release is lower than its release; pre tags compare per dot part. */
  @Override
  public int compareTo(SemVer o) {
    int c = Integer.compare(major, o.major);
    if (c == 0) c = Integer.compare(minor, o.minor);
    if (c == 0) c = Integer.compare(patch, o.patch);
    if (c != 0) return c;
    if (pre.isEmpty() || o.pre.isEmpty()) {
      return Boolean.compare(pre.isEmpty(), o.pre.isEmpty());
    }
    String[] a = pre.split("\\.");
    String[] b = o.pre.split("\\.");
    for (int i = 0; i < Math.min(a.length, b.length); i++) {
      boolean an = a[i].chars().allMatch(Character::isDigit);
      boolean bn = b[i].chars().allMatch(Character::isDigit);
      if (an && bn) c = Long.compare(Long.parseLong(a[i]), Long.parseLong(b[i]));
      else if (an || bn) c = an ? -1 : 1;
      else c = a[i].compareTo(b[i]);
      if (c != 0) return c;
    }
    return Integer.compare(a.length, b.length);
  }

  @Override
  public String toString() {
    return major + "." + minor + "." + patch + (pre.isEmpty() ? "" : "-" + pre);
  }
}
