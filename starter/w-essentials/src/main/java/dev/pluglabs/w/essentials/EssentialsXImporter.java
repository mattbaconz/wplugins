package dev.pluglabs.w.essentials;

import dev.pluglabs.w.api.JournalEvent.Actor;
import dev.pluglabs.w.essentials.EssentialsStore.SavedLoc;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Imports player homes ({@code Essentials/userdata/<uuid>.yml}) and server warps
 * ({@code Essentials/warps/<name>.yml}) into {@link EssentialsStore}.
 */
final class EssentialsXImporter {

  record Result(int homes, int warps, int skipped) {}

  private EssentialsXImporter() {}

  static Result importFrom(Path essentialsDir, EssentialsStore store, boolean dryRun, Actor actor) throws IOException {
    int homes = 0;
    int warps = 0;
    int skipped = 0;
    Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));

    Path userdata = essentialsDir.resolve("userdata");
    if (Files.isDirectory(userdata)) {
      List<Path> files;
      try (Stream<Path> s = Files.list(userdata)) {
        files = s.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".yml")).sorted().toList();
      }
      for (Path file : files) {
        String base = file.getFileName().toString();
        String stem = base.substring(0, base.length() - 4);
        UUID playerUuid;
        try {
          playerUuid = UUID.fromString(stem);
        } catch (IllegalArgumentException e) {
          skipped++;
          continue;
        }
        Map<?, ?> root = loadMap(yaml, file);
        if (root == null) {
          skipped++;
          continue;
        }
        String playerName = root.get("last-account-name") instanceof String s ? s : stem;
        if (root.get("homes") instanceof Map<?, ?> homeMap) {
          for (Map.Entry<?, ?> entry : homeMap.entrySet()) {
            String homeName = String.valueOf(entry.getKey());
            if (!EssentialsStore.validName(homeName) || !(entry.getValue() instanceof Map<?, ?> locMap)) {
              skipped++;
              continue;
            }
            Optional<SavedLoc> loc = parseLocation(locMap);
            if (loc.isEmpty()) {
              skipped++;
              continue;
            }
            if (!dryRun) {
              store.setHome(playerUuid, playerName, homeName, loc.get(), actor, "import-essentialsx");
            }
            homes++;
          }
        }
      }
    }

    Path warpsDir = essentialsDir.resolve("warps");
    if (Files.isDirectory(warpsDir)) {
      List<Path> files;
      try (Stream<Path> s = Files.list(warpsDir)) {
        files = s.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".yml")).sorted().toList();
      }
      for (Path file : files) {
        String base = file.getFileName().toString();
        String warpName = base.substring(0, base.length() - 4);
        if (!EssentialsStore.validName(warpName)) {
          skipped++;
          continue;
        }
        Map<?, ?> root = loadMap(yaml, file);
        Optional<SavedLoc> loc = root == null ? Optional.empty() : parseLocation(root);
        if (loc.isEmpty()) {
          skipped++;
          continue;
        }
        if (!dryRun) {
          store.setWarp(warpName, loc.get(), actor, "import-essentialsx");
        }
        warps++;
      }
    }

    return new Result(homes, warps, skipped);
  }

  private static Map<?, ?> loadMap(Yaml yaml, Path file) {
    try {
      Object parsed = yaml.load(Files.readString(file, StandardCharsets.UTF_8));
      return parsed instanceof Map<?, ?> m ? m : null;
    } catch (IOException | RuntimeException e) {
      return null;
    }
  }

  private static Optional<SavedLoc> parseLocation(Map<?, ?> map) {
    World world = resolveWorld(map.get("world"), map.get("world-name"));
    Double x = num(map.get("x"));
    Double y = num(map.get("y"));
    Double z = num(map.get("z"));
    if (world == null || x == null || y == null || z == null) {
      return Optional.empty();
    }
    Double yaw = num(map.get("yaw"));
    Double pitch = num(map.get("pitch"));
    return Optional.of(new SavedLoc(
        world.getUID(),
        world.getKey().asString(),
        x, y, z,
        yaw == null ? 0f : yaw.floatValue(),
        pitch == null ? 0f : pitch.floatValue()));
  }

  private static World resolveWorld(Object worldField, Object worldNameField) {
    if (worldField instanceof String s) {
      try {
        World byUuid = Bukkit.getWorld(UUID.fromString(s));
        if (byUuid != null) return byUuid;
      } catch (IllegalArgumentException ignored) {
        // Essentials older format puts world name in "world".
      }
    }
    String want = worldNameField instanceof String s ? s : (worldField instanceof String s ? s : null);
    if (want != null) {
      for (World w : Bukkit.getWorlds()) {
        if (w.getName().equalsIgnoreCase(want) || w.getKey().asString().equalsIgnoreCase(want)) {
          return w;
        }
      }
    }
    return null;
  }

  private static Double num(Object v) {
    if (v instanceof Number n) return n.doubleValue();
    if (v instanceof String s) {
      try { return Double.parseDouble(s.trim()); } catch (NumberFormatException ignored) {}
    }
    return null;
  }
}
