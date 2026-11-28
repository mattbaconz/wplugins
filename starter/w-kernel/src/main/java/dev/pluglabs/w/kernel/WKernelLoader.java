package dev.pluglabs.w.kernel;

import io.papermc.paper.plugin.loader.PluginClasspathBuilder;
import io.papermc.paper.plugin.loader.PluginLoader;
import io.papermc.paper.plugin.loader.library.impl.MavenLibraryResolver;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Predicate;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.graph.Exclusion;
import org.eclipse.aether.repository.RemoteRepository;

/**
 * Adds the Kernel's libraries before it loads, from Paper's Maven Central mirror at the exact
 * versions in {@code gradle/libs.versions.toml}. Paper loads the server's own libraries ahead of a
 * plugin's, so one the server already ships (sqlite-jdbc on 26.2 and 26.3) is used, not downloaded.
 */
public final class WKernelLoader implements PluginLoader {

  @Override
  public void classloader(PluginClasspathBuilder classpath) {
    MavenLibraryResolver maven = new MavenLibraryResolver();
    maven.addRepository(new RemoteRepository.Builder(
        "central", "default", MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR).build());
    // The server's slf4j carries the libraries' log lines into the server log.
    List<Exclusion> slf4j = List.of(new Exclusion("org.slf4j", "slf4j-api", "*", "*"));
    for (String coords : missing(WKernelLoader::onServer)) {
      maven.addDependency(new Dependency(new DefaultArtifact(coords), null, false, slf4j));
    }
    classpath.addLibrary(maven);
  }

  /**
   * The libraries the server lacks. Each line of {@code w-kernel-libraries.txt} is {@code
   * group:artifact:version} and a class from that library.
   */
  static List<String> missing(Predicate<String> onServer) {
    try (InputStream in = WKernelLoader.class.getResourceAsStream("/w-kernel-libraries.txt")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
          .map(String::strip)
          .filter(line -> !line.isEmpty())
          .map(line -> line.split("\\s+"))
          .filter(parts -> !onServer.test(parts[1]))
          .map(parts -> parts[0])
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static boolean onServer(String className) {
    try {
      Class.forName(className, false, WKernelLoader.class.getClassLoader());
      return true;
    } catch (ClassNotFoundException e) {
      return false;
    }
  }
}
