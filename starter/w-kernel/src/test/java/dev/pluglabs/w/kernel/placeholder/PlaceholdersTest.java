package dev.pluglabs.w.kernel.placeholder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.PlaceholderService;
import dev.pluglabs.w.kernel.WKernelPlugin;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class PlaceholdersTest {

  ServerMock server;
  Plugin economy;
  Placeholders placeholders;

  @BeforeEach
  void setUp() {
    server = MockBukkit.mock();
    economy = MockBukkit.createMockPlugin("w-economy");
    placeholders = new Placeholders();
    placeholders.register(economy, "balance", (player, arg) -> player == null ? null : player.getName() + " balance" + arg);
    placeholders.register(economy, "balance_raw", (player, arg) -> "raw");
    placeholders.register(economy, "top_name", (player, arg) -> arg.equals("1") ? "Alex" : null);
  }

  @AfterEach
  void tearDown() {
    MockBukkit.unmock();
  }

  @Test
  void keysAreTheModuleWithoutItsPrefixThenTheName() {
    assertEquals("economy", Placeholders.prefix(economy));
    assertEquals("stonkz", Placeholders.prefix(MockBukkit.createMockPlugin("Stonkz")));
    assertEquals("my_plugin", Placeholders.prefix(MockBukkit.createMockPlugin("My-Plugin")));
    assertThrows(IllegalArgumentException.class, () -> placeholders.register(economy, "Top Name", (p, a) -> ""));
  }

  @Test
  void resolvesAnExactKeyBeforeTheLongestKeyWithAnArgument() {
    PlayerMock alex = server.addPlayer("Alex");
    assertEquals("Alex balance", placeholders.resolve(alex, "economy_balance"));
    assertEquals("raw", placeholders.resolve(alex, "economy_balance_raw"), "a longer exact key wins over balance + argument");
    assertEquals("Alex balancefoo", placeholders.resolve(alex, "economy_balance_foo"));
    assertEquals("Alex", placeholders.resolve(null, "economy_top_name_1"));
    assertNull(placeholders.resolve(null, "economy_top_name_x"), "the placeholder rejects the argument");
    assertNull(placeholders.resolve(null, "economy_balance"), "needs a player");
    assertNull(placeholders.resolve(alex, "economy_nope"));
    assertNull(placeholders.resolve(alex, "economy"));
  }

  @Test
  void dropsAModulesPlaceholdersWhenItIsDisabled() {
    int[] changes = {0};
    placeholders.onChange(() -> changes[0]++);
    placeholders.unload(MockBukkit.createMockPlugin("w-claims"));
    assertEquals(0, changes[0], "nothing of its own to remove");
    placeholders.unload(economy);
    assertEquals(1, changes[0]);
    assertTrue(placeholders.all().isEmpty());
  }

  @Test
  void placeholderApiExpansionAnswersForW() {
    PapiBridge bridge = new PapiBridge(economy, placeholders);
    assertEquals("w", bridge.getIdentifier());
    assertTrue(bridge.persist());
    assertEquals("Alex", bridge.onRequest(null, "economy_top_name_1"));
  }

  @Test
  void miniPlaceholdersTagsTakeTheArgumentAfterAColonAndInsertPlainText() {
    PlayerMock alex = server.addPlayer("<red>Alex");
    MiniBridge bridge = new MiniBridge(economy, placeholders);
    bridge.refresh();
    assertTrue(bridge.expansion().registered());
    MiniMessage mm = MiniMessage.miniMessage();
    var resolver = bridge.expansion().audiencePlaceholders();
    assertEquals("Alex", plain(mm.deserialize("<w_economy_top_name:1>", alex, resolver)));
    assertEquals("<red>Alex balance", plain(mm.deserialize("<w_economy_balance>", alex, resolver)), "values are never parsed");

    placeholders.onChange(bridge::refresh);
    placeholders.register(economy, "rank", (player, arg) -> "7");
    assertEquals("7", plain(mm.deserialize("<w_economy_rank>", alex, bridge.expansion().audiencePlaceholders())));
    bridge.unregister();
    assertFalse(bridge.expansion().registered());
  }

  @Test
  void theKernelServesThePlaceholderService() {
    WKernelPlugin kernel = MockBukkit.load(WKernelPlugin.class);
    PlaceholderService service = server.getServicesManager().load(PlaceholderService.class);
    assertSame(kernel.placeholders(), service);
    Plugin module = MockBukkit.createMockPlugin("w-rules");
    service.register(module, "count", (player, arg) -> "3");
    assertEquals("3", ((Placeholders) service).resolve(null, "rules_count"));
    server.getPluginManager().disablePlugin(module);
    assertNull(((Placeholders) service).resolve(null, "rules_count"), "gone with its module");
  }

  private static String plain(net.kyori.adventure.text.Component component) {
    return PlainTextComponentSerializer.plainText().serialize(component);
  }
}
