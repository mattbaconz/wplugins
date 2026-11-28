package dev.pluglabs.w.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SemVerTest {

  @Test
  void parsesAndPrints() {
    assertEquals(new SemVer(0, 1, 0, ""), SemVer.parse("0.1.0"));
    assertEquals("1.2.3-beta.1", SemVer.parse(" 1.2.3-beta.1 ").toString());
  }

  @Test
  void rejectsJunk() {
    for (String s : List.of("1.2", "1.2.3.4", "v1.2.3", "1.2.3-", "1.2.3-a..b", "")) {
      assertThrows(IllegalArgumentException.class, () -> SemVer.parse(s), s);
    }
  }

  @Test
  void precedence() {
    List<String> ordered = List.of(
        "0.1.0-alpha", "0.1.0-alpha.1", "0.1.0-alpha.beta", "0.1.0-beta.2", "0.1.0-beta.10",
        "0.1.0", "0.1.1", "0.2.0", "1.0.0");
    for (int i = 0; i + 1 < ordered.size(); i++) {
      String a = ordered.get(i);
      String b = ordered.get(i + 1);
      assertTrue(SemVer.parse(a).compareTo(SemVer.parse(b)) < 0, a + " < " + b);
      assertTrue(SemVer.parse(b).compareTo(SemVer.parse(a)) > 0, b + " > " + a);
    }
  }

  @ParameterizedTest
  @CsvSource({
    "0.1.0, ^0.1.0, true",
    "0.1.7, ^0.1.0, true",
    "0.2.0, ^0.1.0, false",
    "0.0.9, ^0.1.0, false",
    "1.9.0, ^1.2.0, true",
    "1.1.9, ^1.2.0, false",
    "2.0.0, ^1.2.0, false",
    "0.0.3, ^0.0.3, true",
    "0.0.4, ^0.0.3, false",
    "0.1.0-beta.2, ^0.1.0-beta.1, true",
    "0.1.0, ^0.1.0-beta.1, true",
    "0.1.0-beta.1, ^0.1.0, false",
    "0.1.1-beta.1, ^0.1.0, false",
  })
  void caretRanges(String version, String range, boolean expected) {
    assertEquals(expected, SemVer.parse(version).satisfies(range));
  }

  @Test
  void onlyCaretRanges() {
    assertThrows(IllegalArgumentException.class, () -> SemVer.parse("0.1.0").satisfies(">=0.1.0"));
  }
}
