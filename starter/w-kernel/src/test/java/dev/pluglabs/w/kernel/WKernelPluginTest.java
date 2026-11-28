package dev.pluglabs.w.kernel;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.pluglabs.w.api.IncompatibleModuleException;
import dev.pluglabs.w.api.JournalEvent;
import dev.pluglabs.w.api.JournalService;
import dev.pluglabs.w.api.MessageService;
import dev.pluglabs.w.api.SemVer;
import dev.pluglabs.w.api.WKernel;
import dev.pluglabs.w.kernel.text.Messages;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

class WKernelPluginTest {

  static final SemVer KERNEL = SemVer.parse("0.1.0");

  @Test
  void rangeCheckSaysWhatToUpdate() {
    assertDoesNotThrow(() -> WKernelPlugin.checkRange(KERNEL, "w-economy 1.0.0", "w-economy", "^0.1.0"));

    IncompatibleModuleException kernelTooOld = assertThrows(IncompatibleModuleException.class,
        () -> WKernelPlugin.checkRange(KERNEL, "w-economy 1.0.0", "w-economy", "^0.2.0"));
    assertEquals("w-economy 1.0.0 needs w-api ^0.2.0, but this W Kernel provides 0.1.0; "
        + "update the W Kernel to 0.2.0 or newer.", kernelTooOld.getMessage());

    IncompatibleModuleException moduleTooOld = assertThrows(IncompatibleModuleException.class,
        () -> WKernelPlugin.checkRange(SemVer.parse("0.3.0"), "w-economy 1.0.0", "w-economy", "^0.2.0"));
    assertEquals("w-economy 1.0.0 needs w-api ^0.2.0, but this W Kernel provides 0.3.0; "
        + "update w-economy to a build made for w-api 0.3.0.", moduleTooOld.getMessage());

    IncompatibleModuleException invalid = assertThrows(IncompatibleModuleException.class,
        () -> WKernelPlugin.checkRange(KERNEL, "w-economy 1.0.0", "w-economy", "0.1.0"));
    assertTrue(invalid.getMessage().startsWith("w-economy 1.0.0 declares an invalid w-api range"), invalid.getMessage());
  }

  @Test
  void enablesAndRegistersItsService() throws Exception {
    ServerMock server = MockBukkit.mock();
    try {
      WKernelPlugin kernel = MockBukkit.load(WKernelPlugin.class);
      assertSame(kernel, server.getServicesManager().load(WKernel.class));
      assertEquals(KERNEL, kernel.apiVersion());
      assertEquals(1, kernel.storage().read(c -> 1).join());
      assertSame(kernel.messages(), server.getServicesManager().load(MessageService.class));
      assertEquals("WPlugins » No W modules are installed yet.", Messages.plain(Component.translatable("w-kernel.modules.none")));
      Plugin module = MockBukkit.createMockPlugin("w-economy");
      kernel.register(module, "^0.1.0");
      assertThrows(IncompatibleModuleException.class, () -> kernel.register(module, "^1.0.0"));

      assertSame(kernel.journal(), server.getServicesManager().load(JournalService.class));
      PlayerMock steve = server.addPlayer("Steve");
      long id = kernel.reloadNow(steve).join();
      List<JournalService.Entry> reloads = kernel.journal().recent("kernel", steve.getUniqueId(), 10).join();
      assertEquals(List.of(id), reloads.stream().map(JournalService.Entry::id).toList());
      JournalService.Entry reload = reloads.getFirst();
      assertEquals("w-kernel", reload.module());
      String config = "{\"debug-guard\":\"off\",\"journal\":{\"keep-days\":90}}";
      assertEquals(new JournalEvent("kernel.reload", new JournalEvent.Actor(steve.getUniqueId(), "Steve"), null,
          "/wplugins reload", config, config), reload.event());
      assertEquals(new JournalEvent.Actor(null, "CONSOLE"), JournalEvent.Actor.sender(server.getConsoleSender()));
    } finally {
      MockBukkit.unmock();
    }
    // Disabling the Kernel takes its messages out of the global translator.
    assertInstanceOf(TranslatableComponent.class, GlobalTranslator.render(Component.translatable("w-kernel.modules.none"), Locale.US));
  }
}
