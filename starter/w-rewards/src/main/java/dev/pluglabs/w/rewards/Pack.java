package dev.pluglabs.w.rewards;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import net.kyori.adventure.resource.ResourcePackInfo;
import net.kyori.adventure.resource.ResourcePackRequest;
import net.kyori.adventure.text.Component;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * The W resource pack with the crate models. A copy goes in the module's folder for servers that send
 * their own pack, and players get it when they join, from GitHub unless the owner hosts it elsewhere.
 */
final class Pack implements Listener {

  static final String RESOURCE = "wplugins-pack.zip";
  static final String FILE = "WPlugins-pack.zip";
  /** One id for every version, so that a new one replaces the old one on the client. */
  private static final UUID ID = UUID.nameUUIDFromBytes("wplugins:pack".getBytes(StandardCharsets.UTF_8));

  private final Supplier<RewardsConfig> config;
  /** Whether any crate has a model: without one the pack only costs players a prompt. */
  private final BooleanSupplier used;
  private final String version;
  private final String sha1;

  private Pack(Supplier<RewardsConfig> config, BooleanSupplier used, String version, String sha1) {
    this.config = config;
    this.used = used;
    this.version = version;
    this.sha1 = sha1;
  }

  /** Copies the pack into {@code folder}. Null when the jar has no pack, which only happens in a broken build. */
  static Pack load(InputStream zip, Path folder, Supplier<RewardsConfig> config, BooleanSupplier used, String version, Logger log) {
    if (zip == null) {
      log.warning("This jar has no resource pack, so crates show without their models.");
      return null;
    }
    try (zip) {
      byte[] bytes = zip.readAllBytes();
      Files.createDirectories(folder);
      Files.write(folder.resolve(FILE), bytes);
      return new Pack(config, used, version, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes)));
    } catch (IOException | NoSuchAlgorithmException e) {
      log.warning("Couldn't copy the resource pack to " + folder + ": " + e);
      return null;
    }
  }

  /** Where players get the pack, with the hash when it is this exact file. Null when sending is off or no crate has a model. */
  ResourcePackRequest request(Component prompt) {
    RewardsConfig.Pack pack = config.get().pack();
    if (!pack.send() || !used.getAsBoolean()) return null;
    boolean ours = pack.url().isBlank();
    String url = ours ? "https://github.com/mattbaconz/wplugins/releases/download/wplugins-v" + version + "/WPlugins-pack-" + version + ".zip" : pack.url();
    return ResourcePackRequest.resourcePackRequest()
        .packs(ResourcePackInfo.resourcePackInfo(ID, URI.create(url), ours ? sha1 : ""))
        .required(pack.required())
        .prompt(prompt)
        .replace(false)
        .build();
  }

  @EventHandler
  void onJoin(PlayerJoinEvent event) {
    ResourcePackRequest request = request(Text.render(event.getPlayer(), Component.translatable("w-rewards.pack.prompt")));
    if (request != null) event.getPlayer().sendResourcePacks(request);
  }
}
