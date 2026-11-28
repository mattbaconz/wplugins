package dev.pluglabs.w.kernel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class WKernelLoaderTest {

  @Test
  void pinsExactVersionsAndSkipsWhatTheServerShips() {
    List<String> all = WKernelLoader.missing(className -> false);
    assertEquals(2, all.size(), all.toString());
    all.forEach(coords -> assertTrue(coords.matches("[\\w.-]+:[\\w.-]+:\\d[\\w.-]*"), coords));

    List<String> onPaper = WKernelLoader.missing(className -> className.equals("org.sqlite.JDBC"));
    assertEquals(1, onPaper.size());
    assertTrue(onPaper.getFirst().startsWith("com.zaxxer:HikariCP:"), onPaper.toString());

    assertEquals(List.of(), WKernelLoader.missing(WKernelLoaderTest::loadable), "every marker class is real");
  }

  private static boolean loadable(String className) {
    try {
      Class.forName(className, false, WKernelLoaderTest.class.getClassLoader());
      return true;
    } catch (ClassNotFoundException e) {
      return false;
    }
  }
}
