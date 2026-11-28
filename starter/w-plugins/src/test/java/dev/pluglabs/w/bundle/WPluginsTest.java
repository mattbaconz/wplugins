package dev.pluglabs.w.bundle;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.pluglabs.w.api.EconomyService;
import dev.pluglabs.w.api.EconomyService.Account;
import dev.pluglabs.w.api.GroupService;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.LedgerService;
import dev.pluglabs.w.api.RegionService;
import dev.pluglabs.w.api.WKernel;
import dev.pluglabs.w.kernel.studio.StudioBridge;
import dev.pluglabs.w.kernel.studio.StudioHttpServer;
import dev.pluglabs.w.kernel.text.Messages;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class WPluginsTest {

  @AfterEach
  void stop() {
    MockBukkit.unmock();
  }

  @Test
  void bootsAllFourModulesFromOneJarWithScopedConfigsLangPlaceholdersAndJournal() throws Exception {
    ServerMock server = MockBukkit.mock();
    server.addSimpleWorld("world");
    WPluginsPlugin bundle = MockBukkit.load(WPluginsPlugin.class);

    assertSame(bundle, server.getServicesManager().load(WKernel.class));
    assertNotNull(server.getServicesManager().load(EconomyService.class));
    assertNotNull(server.getServicesManager().load(LedgerService.class));
    assertNotNull(server.getServicesManager().load(RegionService.class));
    assertNotNull(server.getServicesManager().load(GroupService.class));
    assertNotNull(bundle.essentialsModule());

    // Scoped config files under plugins/WPlugins/<module>/config.yml.
    Path root = bundle.getDataFolder().toPath();
    assertTrue(Files.exists(root.resolve("config.yml")));
    assertTrue(Files.exists(root.resolve("economy/config.yml")));
    assertTrue(Files.exists(root.resolve("claims/config.yml")));
    assertTrue(Files.exists(root.resolve("rules/config.yml")));
    assertTrue(Files.exists(root.resolve("essentials/config.yml")));

    // Every bundled module's English lang loaded without collisions.
    assertEquals("WPlugins » No W modules are installed yet.", Messages.plain(Component.translatable("w-kernel.modules.none")));
    assertEquals("Economy » You can't pay yourself.", Messages.plain(Component.translatable("w-economy.pay.self")));
    assertEquals("the server", Messages.plain(Component.translatable("w-claims.server")));
    assertEquals("Rules » How this server plays", Messages.plain(Component.translatable("w-rules.rules.header")));
    assertEquals("Essentials » Server spawn set here.", Messages.plain(Component.translatable("w-essentials.spawn.set")));

    // Cross-module flow: give money, check placeholder, reload config, verify journal.
    PlayerMock alex = server.addPlayer("Alex");
    server.dispatchCommand(server.getConsoleSender(), "eco give Alex 100");
    assertEquals("100.00 coins", bundle.runtime().placeholderStore().resolve(alex, "economy_balance"));
    assertEquals("0", bundle.runtime().placeholderStore().resolve(alex, "claims_claims"));
    assertEquals("0", bundle.runtime().placeholderStore().resolve(alex, "essentials_homes"));
    assertEquals("false", bundle.runtime().placeholderStore().resolve(alex, "rules_in_combat"));

    Files.writeString(root.resolve("economy/config.yml"), "starting-balance: 25\n");
    bundle.reloadNow(server.getConsoleSender()).join();
    assertEquals("25", bundle.economyModule().config().get().startingBalance());

    EconomyService economy = server.getServicesManager().load(EconomyService.class);
    economy.flush().join();
    List<JournalService.Entry> entries = bundle.journal().recent("economy.transfer", alex.getUniqueId(), 5).join();
    assertEquals(1, entries.size());
    assertEquals("w-economy", entries.getFirst().module());
    assertEquals(10_000, economy.balance(Account.player(alex.getUniqueId()), economy.currency()));
  }

  @Test
  void studioBridgeExportsAnalyticsEnforcesPrivilegedFieldsAppliesAndRollsBack() throws Exception {
    ServerMock server = MockBukkit.mock();
    server.addSimpleWorld("world");
    WPluginsPlugin bundle = MockBukkit.load(WPluginsPlugin.class);
    PlayerMock alex = server.addPlayer("Alex");
    server.dispatchCommand(server.getConsoleSender(), "eco give Alex 500");
    server.getServicesManager().load(EconomyService.class).flush().join();

    StudioBridge bridge = bundle.runtime().studioBridge();
    JsonObject snap = bridge.buildSnapshot().join();
    assertEquals(1, snap.get("formatVersion").getAsInt());
    assertTrue(snap.getAsJsonObject("modules").has("w-rules"));
    assertTrue(snap.getAsJsonObject("modules").has("w-essentials"));
    assertEquals(50_000, snap.getAsJsonObject("economy").get("totalSupply").getAsLong());

    // @Privileged fields must be hard-rejected by remote Studio patches!
    String privilegedPatch = """
        {"modules": {"w-kernel": {"debug-guard": "fail", "modules": {"economy": false}}}}
        """;
    StudioBridge.PatchPlan denied = bridge.previewPatch(privilegedPatch);
    assertFalse(denied.ok());
    assertTrue(denied.errors().stream().anyMatch(e -> e.contains("privileged")));

    // Valid Studio patch edits w-rules combat-tag + lifesteal, applies atomically, reloads, then rolls back!
    String validPatch = """
        {"modules": {"w-rules": {"combat-tag": {"enabled": true, "duration-seconds": 20}, "lifesteal": {"enabled": true}}}}
        """;
    StudioBridge.PatchPlan plan = bridge.previewPatch(validPatch);
    assertTrue(plan.ok(), "errors: " + plan.errors());
    assertEquals(3, plan.diffs().size());

    StudioBridge.ApplyResult applied = bridge.applyPatch(validPatch, server.getConsoleSender(),
        () -> bundle.reloadNow(server.getConsoleSender()).join());
    assertTrue(applied.ok());
    assertNotNull(applied.rollbackId());
    assertTrue(bundle.rulesModule().config().get().combatTag().enabled());
    assertEquals(20, bundle.rulesModule().config().get().combatTag().durationSeconds());
    assertTrue(bundle.rulesModule().config().get().lifesteal().enabled());

    // Rollback restores pre-apply config atomically.
    List<String> rollbackErrs = bridge.rollback(applied.rollbackId(), server.getConsoleSender(),
        () -> bundle.reloadNow(server.getConsoleSender()).join());
    assertTrue(rollbackErrs.isEmpty(), "errs: " + rollbackErrs);
    assertFalse(bundle.rulesModule().config().get().combatTag().enabled());
    assertFalse(bundle.rulesModule().config().get().lifesteal().enabled());

    // Loopback StudioHttpServer authenticates Bearer token and serves live snapshot + preview.
    StudioHttpServer http = new StudioHttpServer(bridge, server.getConsoleSender(),
        () -> bundle.reloadNow(server.getConsoleSender()).join(), 0);
    http.start();
    try {
      HttpClient client = HttpClient.newHttpClient();
      URI snapUri = URI.create("http://127.0.0.1:" + http.port() + "/api/snapshot");
      HttpResponse<String> unauth = client.send(HttpRequest.newBuilder(snapUri).GET().build(), HttpResponse.BodyHandlers.ofString());
      assertEquals(401, unauth.statusCode());

      HttpResponse<String> auth = client.send(
          HttpRequest.newBuilder(snapUri).header("Authorization", "Bearer " + http.token()).GET().build(),
          HttpResponse.BodyHandlers.ofString());
      assertEquals(200, auth.statusCode());
      JsonObject body = JsonParser.parseString(auth.body()).getAsJsonObject();
      assertTrue(body.getAsJsonObject("modules").has("w-essentials"));
    } finally {
      http.stop();
    }
  }

  /** Test-only bundle subclass that boots with Economy, Rules and Essentials turned off. */
  public static class ClaimsOnlyBundle extends WPluginsPlugin {
    @Override
    protected WPluginsConfig defaultConfig() {
      return new WPluginsConfig(WPluginsConfig.DEFAULTS.debugGuard(), WPluginsConfig.DEFAULTS.journal(),
          new WPluginsConfig.Modules(false, true, false, false));
    }
  }

  @Test
  void disabledModulesDoNotRegisterServices() {
    ServerMock server = MockBukkit.mock();
    server.addSimpleWorld("world");
    WPluginsPlugin bundle = MockBukkit.load(ClaimsOnlyBundle.class);

    assertNull(bundle.economyModule());
    assertNotNull(bundle.claimsModule());
    assertNull(bundle.rulesModule());
    assertNull(bundle.essentialsModule());
    assertNull(server.getServicesManager().load(EconomyService.class));
    assertNull(server.getServicesManager().load(LedgerService.class));
    assertNotNull(server.getServicesManager().load(RegionService.class));
    assertNotNull(server.getServicesManager().load(GroupService.class));
  }
}
